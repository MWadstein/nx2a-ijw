package com.nx.android.game.input

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import com.nx.android.R
import com.nx.android.data.PrefsStore
import com.nx.android.game.Native
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Virtual-controller drawing layer (android-virtual-pad): drawing only; hit testing and input routing stay in the app
 * (PadModel's PadHit / PadRouter), and the host receives only the results (Native.padInput).
 *
 * The app knows what is held and where the stick cap is: there is no per-frame polling of host state and no "yield" flag.
 * The layout comes from the host (dm_pad_layout_json): control positions and sizes (already scaled by screen density),
 * plus corner radii and reachable ranges.
 * Drawing prefers theme textures bundled with the data pack (overlay/theme.tsv + atlas, the same data as the host theme),
 * falling back to vector drawing when no theme is available.
 *
 * Drawing allocates nothing per frame: textures are grouped by control when theme.tsv is read, as is the name-to-index map;
 * texture source and destination rectangles are reused, and the control table is cached (recomputed only when the editor changes it).
 */
class PadView(context: Context, private val prefs: PrefsStore, private val pack: File?, private val titleId: String?) : View(context) {

    companion object {
        const val KEY_SHOWN = "pad.shown"
        const val KEY_OPACITY = "pad.opacity"
        /** The default theme pack (ergo) is in the app's own assets: the porter bundled the entire nxnative tree into the APK */
        const val DEFAULT_THEME_DIR = "tool/nxnative/dm/android/themes/ergo"
        private const val TAG = "nx2a.pad"
        private val LABELS = mapOf("plus" to "+", "minus" to "−")
        private const val TAP_MS = 14      // Duration of the press pulse (matching the old host's vib_tap in haptics_android.c)
        private const val TAP_AMP = 140    // Its amplitude (1..255)
        private const val GHOST_ALPHA = 0.30f   // Hidden controls are drawn only this brightly in the editor (they are just shadows)
    }

    /** Theme source: bundled themes read the data pack's overlay/; the default reads the app's default theme pack */
    private class ThemeSource(
        /** Text of the theme table (theme.tsv) */
        val text: () -> String?,
        /** Bitmap of the atlas */
        val atlas: (String) -> Bitmap?,
    )

    /** One texture: position and size in the atlas, plus offset from the control center (design CSS px) */
    private class Sp(
        val part: String, val state: String,
        val ax: Int, val ay: Int, val aw: Int, val ah: Int, val ox: Float, val oy: Float,
    )

    /** One part of a control (one D-pad direction; a button is its own part): idle and pressed textures */
    private class Part(val part: String) {
        var idle: Sp? = null
        var held: Sp? = null
        /** D-pad direction bits (0 for other controls): draw the pressed texture when this direction is held */
        val dirBit: Long = PadRouter.DPAD_BITS[part] ?: 0L
    }

    /** Textures for one control: decoration (below other elements), stick cap, and its parts */
    private class CtlSp {
        val decor = ArrayList<Sp>(1)
        val knob = ArrayList<Sp>(1)
        val parts = ArrayList<Part>(4)
        fun part(name: String): Part {
            for (p in parts) if (p.part == name) return p
            val p = Part(name); parts.add(p); return p
        }
    }

    /** "Show controller" is per game (key pad.shown.<title id>) */
    private val shownKey = if (titleId.isNullOrEmpty()) KEY_SHOWN else "$KEY_SHOWN.$titleId"

    /** Controller settings: a dedicated file (written only by the game-page process; see PadPrefs) */
    private val padPrefs = PadPrefs(context)

    /** "Button style" is also per game (key pad.style.<title id>) */
    private val styleKey = PadStyle.key(titleId)

    /** Hidden controls: also per game (key pad.hidden.<title id>) */
    private val hiddenKey = PadHidden.key(titleId)
    private var hidden: MutableSet<String> = PadHidden.parse(padPrefs.str(hiddenKey)).toMutableSet()

    /** Current style: built-in (theme textures) or transparent (simplified translucent shapes). It changes drawing only, not input */
    private var styleState: PadStyle = PadStyle.PACK

    /** Layout (from the host) and routing (the app's own) */
    var layout: PadLayout = PadLayout()
        private set
    private val router = PadRouter()
    private var layoutName = "tablet"
    private var layoutVer = -1
    private var layoutW = 0f        // Host-window size calculated from the layout
    private var layoutH = 0f
    private var player1Taken = false // A physical controller occupies player 1 (if so, the virtual controller yields)

    /** Editor: control index → override (position while dragging, size-dialog preview). Changes stay in the app and are written to the host only on save */
    private class Pend(val cx: Float, val cy: Float, val s: Float)
    private val pend = HashMap<Int, Pend>()

    /** Control table (used for drawing): cached and invalidated by editor changes or a layout reload */
    private var controlsCache: List<PadControl>? = null

    /** Whether the editor is open (dim the image while drawing and outline each control with a thin white box) */
    var editing = false
        private set

    private var themeReady = false
    private var themeAlpha = 1f
    private var themeScale = 1f       // atlas texels per CSS px
    private var themeTravel = 10f     // CSS px
    private var designH = 0f
    private var atlas: Bitmap? = null

    /** Textures grouped by control: name → its textures (grouped when theme.tsv is read, not during drawing) */
    private val themeByCtl = HashMap<String, CtlSp>()
    /** Textures for each control (by index): one-to-one with the controls in the layout */
    private var spriteOf = ArrayList<CtlSp?>()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ghostLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }   // The ghost's dashed outline
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val spPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dimPaint = Paint()
    private val srcRect = Rect()
    private val dstRect = RectF()

    var shown: Boolean
        get() = padPrefs.bool(shownKey, true)
        set(v) { padPrefs.put(shownKey, v); pushPrefs(); answerControls(); invalidate() }
    var opacity: Int
        get() = padPrefs.str(KEY_OPACITY).toIntOrNull() ?: 60
        set(v) { padPrefs.put(KEY_OPACITY, v.coerceIn(10, 100).toString()); pushPrefs(); invalidate() }

    /**
     * Button style: built-in (the data pack's theme textures) or default (the app's default theme pack).
     * Changing style changes only the drawing's theme state—the router's button state is untouched (no "ghost presses").
     */
    var style: PadStyle
        get() = styleState
        set(v) {
            if (v == styleState) return
            styleState = v
            padPrefs.put(styleKey, v.key)
            applyStyle()
        }

    init {
        // Migration: older versions stored controller settings in nx2a (which the main process also wrote, causing overwrites),
        // so move them into the controller's own file the first time this game is seen.
        // --touch data packs set overlay=0 (the controller starts hidden), but the host rewrites settings.txt
        // (it no longer stores those two values), so the app takes them over the first time the game is seen
        if (!padPrefs.contains(shownKey)) {
            val old = prefs.prefs
            padPrefs.put(shownKey, when {
                old.contains(shownKey) -> old.getBoolean(shownKey, true)
                old.contains(KEY_SHOWN) -> old.getBoolean(KEY_SHOWN, true)   // The old global switch
                else -> packSaysHidden()
            })
        }
        if (!padPrefs.contains(KEY_OPACITY)) padPrefs.put(KEY_OPACITY, prefs.str(KEY_OPACITY, "60"))
        // Style: the player's last selection (built-in if none was selected or it is unrecognized)
        styleState = PadStyle.of(padPrefs.str(styleKey))
    }

    /** Does the data pack's initial settings contain overlay=0 (--touch games: the controller starts hidden)? */
    private fun packSaysHidden(): Boolean = runCatching {
        val f = pack?.let { File(it, "settings.txt") } ?: return@runCatching false
        if (!f.isFile) return@runCatching false
        f.readLines().any { it.trim().startsWith("overlay=0") }
    }.getOrDefault(false)

    /** Tell the host these two values (the host keeps only a runtime copy) */
    private fun pushPrefs() = runCatching { Native.padPrefs(shown, opacity) }   // Skip while the host is not loaded

    /**
     * Is the controller visible? (It yields only when a physical controller occupies player 1.)
     *
     * Player 1 is always the phone (as stated on the drawer's "Who plays whom" page): touchscreen virtual buttons are
     * player 1's controller. So it yields when a physical controller occupies player 1; once that physical controller is
     * assigned to player 2, the virtual buttons belong to player 1 again, allowing two people to play together
     * (as in It Takes Two).
     */
    fun visible(): Boolean = shown && !player1Taken

    /**
     * Does the controller answer touches? (If it does, they are button presses; otherwise every finger is a game touch.)
     *
     * The rule matches the old host's ov_answer in overlay_layout.h: visible = all controls answer, hidden = none answer.
     * The same applies while the controller yields (as noted in front_player.c: every touch then belongs to the game).
     * While hidden, the controller cannot be seen, so it must not keep a button held or keep stealing touches.
     */
    private fun answering(): Boolean = visible()

    /** Did it answer last time? (null = not checked yet: on the first check, only observe; do not release buttons) */
    private var answeringLast: Boolean? = null

    /** Empty control table: no control is hit, and every finger is a game touch (the empty list is a singleton; no allocation) */
    private val noCtrls = emptyList<PadControl>()

    /**
     * Which controls to send the host at this moment: all when the controller is visible, none when hidden
     * (the hidden area answers nothing: every finger is a game touch).
     *
     * Just after hiding (or showing) it, release held buttons (nobody can see them held while hidden),
     * release stick values and the held menu button, and tell the host "no buttons are held"
     * (the host receives only results from the app; game touch points remain as last routed in out).
     */
    private fun answerControls(): List<PadControl> {
        val a = answering()
        if (answeringLast != null && a != answeringLast) {
            answeringLast = a
            router.release()
            lastButtons = 0L
            runCatching { Native.padInput(0, 0, 0, 0, 0, out.ids, out.xs, out.ys) }
        }
        answeringLast = a
        return if (a) controls() else noCtrls
    }

    /** Whether a physical controller occupies player 1 (calculated by the app: one of the active controllers has the player-1 assignment) */
    fun setPlayer1Taken(taken: Boolean) {
        if (player1Taken == taken) return
        player1Taken = taken
        answerControls()
        invalidate()
    }

    // ---- Layout: supplied by the host; reload when its version or window size changes ----

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        fetchLayout()
        loadTheme()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w > 0 && h > 0 && (w != ow || h != oh)) fetchLayout()   // Reload the layout when the size changes (rotation / fullscreen toggle)
    }

    /** Reload the layout (the host's version number or window size changed) */
    fun fetchLayout() {
        runCatching {
            val o = JSONObject(Native.padLayout())
            val l = PadLayout.parse(o.toString())
            if (l.w <= 0f || l.h <= 0f) return   // The host does not have a window yet: this layout is meaningless, so wait for the next one
            layoutVer = l.ver
            layoutW = l.w; layoutH = l.h
            if (l.name != layoutName) { layoutName = l.name; loadTheme() }   // The layout changed (rotation crosses 1.9): the atlas and sprites change with it
            layout = l
            controlsCache = null
            buildCtlIndex()
            invalidate()
        }
    }

    /** Control name → its index in the layout (avoids searching the list every frame while drawing) */
    private fun buildCtlIndex() {
        spriteOf = ArrayList(layout.controls.size)
        for (c in layout.controls) spriteOf.add(themeByCtl[c.name])
    }

    // ---- Touch: route it, then send the result to the host ----

    /** Touch snapshot (reused: no allocation per touch) */
    private val tIds = IntArray(16)
    private val tXs = FloatArray(16)
    private val tYs = FloatArray(16)
    private val out = PadOutput()

    /**
     * One touch: determine which control each finger lands on, then provide button states, sticks, and touch points to the game.
     * Returns true: the app consumed this event (game touch points have already been routed).
     */
    fun onTouch(e: MotionEvent): Boolean {
        val n = minOf(e.pointerCount, 16)
        for (i in 0 until n) { tIds[i] = e.getPointerId(i); tXs[i] = e.getX(i); tYs[i] = e.getY(i) }
        // The controller answers touches only while visible; while hidden its area answers nothing and every finger is a game touch
        // (The old host's ov_answer in overlay_layout.h: visible = all controls answer, hidden = none answer;
        // the same applies while the controller yields.)
        val ctrls = answerControls()
        // actionMasked, not action: getAction() returns the combined value "action | finger index << 8",
        // so a second finger's POINTER_DOWN is 261 rather than 5, and routing would not recognize it (two buttons could not be held together)
        router.route(e.actionMasked, e.actionIndex, tIds, tXs, tYs, n, ctrls, height.toFloat(), out)
        // Menu button: dragging moves the button (immediately saved to the host's layout); tapping opens the drawer
        if (router.menuPointer >= 0) {
            val i = tIds.indexOf(router.menuPointer)
            if (i >= 0 && router.menuMoved(tXs[i], tYs[i], height.toFloat())) {
                val c = ctrls.indexOfFirst { it.isMenu }
                if (c >= 0) {
                    val pos = router.menuPosition(tXs[i], tYs[i], ctrls[c], width.toFloat(), height.toFloat())
                    runCatching {
                        Native.padLayoutSet(c, pos.first, pos.second, ctrls[c].s)
                        Native.padLayoutSave()
                    }
                    fetchLayout()
                }
            }
        }
        if (router.takeMenuTap()) onMenuTapped()
        runCatching {
            Native.padInput(out.buttons, out.lx, out.ly, out.rx, out.ry, out.ids, out.xs, out.ys)
        }
        // Haptic pulse on press: vibrate when a new button is held (the old host did the same: dm_haptics_android_tap)
        if ((out.buttons and lastButtons.inv()) != 0L) tapVibration()
        lastButtons = out.buttons
        invalidate()
        return true
    }

    /** Button state from the previous routing pass (used to determine which button was just pressed) */
    private var lastButtons = 0L

    /**
     * Short vibration on a button press: matching the old host's vib_tap in haptics_android.c (14 ms, amplitude 140;
     * use the system click effect if the device has no amplitude control). The system's own haptic feedback
     * (performHapticFeedback) follows the "Touch vibration" setting and often does not vibrate on many devices,
     * so use Vibrator directly here.
     */
    private fun tapVibration() {
        val v = vibrator ?: return
        if (!rumbleOn()) return
        runCatching {
            when {
                v.hasAmplitudeControl() -> v.vibrate(VibrationEffect.createOneShot(TAP_MS.toLong(), TAP_AMP))
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                else -> @Suppress("DEPRECATION") v.vibrate(TAP_MS.toLong())
            }
        }
    }

    /** The "Rumble" switch in the drawer: it is also the host's own setting (the old host used it for button ticks) */
    private fun rumbleOn(): Boolean = runCatching { Native.menuGet(2) != 0 }.getOrDefault(true)

    /** The device's vibrator (uses VibratorManager starting with API 31) */
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }.getOrNull()

    /** The menu button was tapped (the app opens its own drawer) */
    var onMenuTapped: () -> Unit = {}

    /** Which controls to draw (use the edited copy while the editor is open) */
    fun controls(): List<PadControl> {
        controlsCache?.let { return it }
        val base = layout.controls
        val outList: List<PadControl> = if (pend.isEmpty()) {
            // Hidden controls remain in the table (just flagged), so indices do not change and textures, overrides, and menu-button writes stay aligned
            if (hidden.isEmpty()) base else base.map { if (hidden.contains(it.name)) it.copy(hidden = true) else it }
        } else {
            val l = ArrayList<PadControl>(base.size)
            for ((i, c) in base.withIndex()) {
                val p = pend[i]
                val sized = if (p == null) c else padResized(c, p.s, layout.scale, p.cx, p.cy)
                l += if (hidden.contains(sized.name)) sized.copy(hidden = true) else sized
            }
            l
        }
        controlsCache = outList
        return outList
    }

    // ---- Editor: keep changes in the app; write them to the host's layout on save ----

    fun openEditor() {
        editing = true
        pend.clear()
        controlsCache = null
        invalidate()
    }

    fun closeEditor() {
        editing = false
        pend.clear()
        controlsCache = null
        invalidate()
    }

    /** Drag a control (in window-height units): change only the app's rendering */
    fun moveControl(ctl: Int, cx: Float, cy: Float) {
        val c = layout.controls.getOrNull(ctl) ?: return
        val p = pend[ctl]
        pend[ctl] = Pend(cx, cy, p?.s ?: c.s)
        controlsCache = null
        invalidate()
    }

    /** Release: write the position to the host and save it in the data pack's settings.txt */
    fun dropControl(ctl: Int, cx: Float, cy: Float) {
        val c = layout.controls.getOrNull(ctl) ?: return
        val s = pend[ctl]?.s ?: c.s
        writeLayout(ctl, cx, cy, s)
        pend.remove(ctl)
        controlsCache = null
        fetchLayout()
    }

    /** Size dialog: preview the size while dragging the slider (change only the app's rendering) */
    fun previewSize(ctl: Int, size: Float) {
        val c = layout.controls.getOrNull(ctl) ?: return
        val p = pend[ctl]
        pend[ctl] = Pend(p?.cx ?: c.cx, p?.cy ?: c.cy, size)
        controlsCache = null
        invalidate()
    }

    /** Size dialog: confirm, write the size to the host, and save it in the data pack's settings.txt */
    fun commitSize(ctl: Int, size: Float) {
        val c = layout.controls.getOrNull(ctl) ?: return
        val p = pend[ctl]
        writeLayout(ctl, p?.cx ?: c.cx, p?.cy ?: c.cy, size)
        pend.remove(ctl)
        controlsCache = null
        fetchLayout()
    }

    /** Size dialog: cancel and return to the previous size */
    fun cancelPreview(ctl: Int) {
        if (pend.remove(ctl) == null) return
        controlsCache = null
        invalidate()
    }

    /** Write to the host: positions are fractions of the window (adjusted horizontally for aspect ratio), and sizes are factors */
    private fun writeLayout(ctl: Int, cx: Float, cy: Float, size: Float) {
        val aspect = if (layout.w > 0f && layout.h > 0f) layout.w / layout.h else 1f
        runCatching {
            Native.padLayoutSet(ctl, cx / aspect, cy, size)
            Native.padLayoutSave()
        }
    }

    /** Reset to defaults (positions and sizes from the layout): the host clears stored offsets and controls return to their layout positions */
    fun resetControls() {
        pend.clear()
        controlsCache = null
        if (hidden.isNotEmpty()) {   // Resetting to defaults also restores hidden buttons
            hidden.clear()
            padPrefs.put(hiddenKey, PadHidden.format(hidden))
        }
        runCatching { Native.padLayoutReset(); Native.padLayoutSave() }
        fetchLayout()
        invalidate()
    }

    // ---- Hidden controls (long-press in the editor to hide; tap the ghost to restore) ----

    /** Hide a control: record it, omit it during gameplay, and give its touch area to the game */
    fun hideControl(ctl: Int): Boolean {
        val c = layout.controls.getOrNull(ctl) ?: return false
        if (c.isMenu) return false   // The menu button opens the drawer and is always visible
        if (!hidden.add(c.name)) return false
        padPrefs.put(hiddenKey, PadHidden.format(hidden))
        controlsCache = null
        invalidate()
        tellHidden(c)
        return true
    }

    /** Restore a hidden control (tap its translucent ghost in the editor) */
    fun showControl(ctl: Int): Boolean {
        val c = layout.controls.getOrNull(ctl) ?: return false
        if (!hidden.remove(c.name)) return false
        padPrefs.put(hiddenKey, PadHidden.format(hidden))
        controlsCache = null
        invalidate()
        return true
    }

    /** Give feedback when hiding: a short vibration + a Toast explaining which control was hidden and how to restore it */
    private fun tellHidden(c: PadControl) {
        tapVibration()
        runCatching {
            Toast.makeText(context, context.getString(R.string.editor_hidden_toast, padControlLabel(c, context)), Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Theme: data pack's overlay/theme.tsv + atlas (same source data as the host theme) ----

    /** Change style: change only the drawing's theme state; leave input state untouched */
    private fun applyStyle() {
        loadTheme()
        invalidate()
    }

    /** Discard the theme: use the vector fallback when no theme can be read */
    private fun clearTheme() {
        atlas = null
        themeReady = false
        themeAlpha = 1f
        themeByCtl.clear()
        buildCtlIndex()
    }

    /** Source of the current style's theme: built-in = the data pack's overlay/, default = the app's default theme pack */
    private fun themeSource(): ThemeSource? = when (styleState) {
        PadStyle.PACK -> pack?.let { p ->
            ThemeSource(
                text = { File(p, "overlay/theme.tsv").takeIf { it.isFile }?.readText() },
                atlas = { name -> BitmapFactory.decodeFile(File(File(p, "overlay"), name).absolutePath) },
            )
        }
        PadStyle.DEFAULT -> ThemeSource(
            text = {
                runCatching {
                    this.context.assets.open("$DEFAULT_THEME_DIR/theme.tsv").use { it.readBytes().toString(Charsets.UTF_8) }
                }.onFailure { Log.w(TAG, "the default theme pack is not in the assets ($DEFAULT_THEME_DIR): $it") }.getOrNull()
            },
            atlas = { name ->
                runCatching {
                    this.context.assets.open("$DEFAULT_THEME_DIR/$name").use { BitmapFactory.decodeStream(it) }
                }.onFailure { Log.w(TAG, "the default theme pack has no $name: $it") }.getOrNull()
            },
        )
    }

    /** Read the theme: built-in reads the data pack's overlay/, default reads the app's default theme pack; fall back to vectors if neither is available */
    private fun loadTheme() {
        clearTheme()
        val src = themeSource() ?: return
        runCatching {
            val tsv = src.text() ?: return@runCatching
            var atlasName: String? = null
            val groups = HashMap<String, CtlSp>()
            var dw = 0f; var dh = 0f
            for (raw in tsv.split('\n')) {
                val line = raw.trimEnd('\r')
                if (line.isEmpty() || line.startsWith("#")) continue
                val c = line.split('\t')
                when {
                    c.size >= 2 && c[0] == "alpha" -> themeAlpha = c[1].toFloatOrNull() ?: 1f
                    c.size >= 7 && c[0] == "layout" -> if (c[1] == layoutName) {
                        atlasName = c[4]; dh = c[3].toFloatOrNull() ?: 0f
                        themeScale = c[5].toFloatOrNull() ?: 1f; themeTravel = c[6].toFloatOrNull() ?: 10f
                    }
                    c.size >= 10 && c[0] == "sprite" && c[1] == layoutName -> {
                        // sprite <layout> <control> <part> <state> <atlas x> <y> <w> <h> <ox> <oy>
                        val set = groups.getOrPut(c[2]) { CtlSp() }
                        val sp = Sp(c[3], c[4], c[5].toIntOrNull() ?: 0, c[6].toIntOrNull() ?: 0,
                                    c[7].toIntOrNull() ?: 0, c[8].toIntOrNull() ?: 0,
                                    c[9].toFloatOrNull() ?: 0f, c.getOrNull(10)?.toFloatOrNull() ?: 0f)
                        when (sp.state) {
                            "decor" -> set.decor.add(sp)
                            "knob" -> set.knob.add(sp)
                            "idle" -> set.part(sp.part).idle = sp
                            "held" -> set.part(sp.part).held = sp
                        }
                    }
                }
            }
            val name = atlasName ?: return@runCatching
            val bmp = src.atlas(name) ?: return@runCatching
            atlas = bmp; designH = dh
            themeByCtl.clear(); themeByCtl.putAll(groups)
            themeReady = groups.isNotEmpty() && dh > 0
            buildCtlIndex()
        }
    }

    private fun label(n: String) = LABELS[n] ?: n.uppercase()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val ctrls = controls()
        if (editing) {
            // Editing mode: dim the image (the game is already waiting), draw the controller normally, and outline each control with a thin white box
            dimPaint.color = Color.argb(76, 0, 0, 0)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            drawPad(canvas, ctrls)
            drawFrames(canvas, ctrls)
            return
        }
        if (!visible() || ctrls.isEmpty()) return
        drawPad(canvas, ctrls)
    }

    /** The controller itself: theme textures (fall back to vectors when no theme is available) */
    private fun drawPad(canvas: Canvas, ctrls: List<PadControl>) {
        val H = height.toFloat()
        val a = (opacity / 100f) * themeAlpha
        text.textSize = H * 0.022f
        val pressed = router.pressedControls()

        val atlasB = atlas
        if (themeReady && atlasB != null) {
            // Theme textures: the sprite rectangle is in the atlas; position = control center (window height × view height) + offset (CSS px × scale).
            // Scaling matches the host's ov_tsp: window height / design height × density factor × the control's own size factor—without the latter two,
            // the texture is smaller than the hit box, so the button does not look larger
            val kBase = (H / designH) * layout.scale
            // Decoration: below other elements (the host's ov_theme_draw also draws decoration first)
            for ((i, c) in ctrls.withIndex()) {
                if (c.hidden && !editing) continue   // Hidden: not drawn during gameplay; drawn as ghosts in the editor
                val set = spriteOf.getOrNull(i) ?: continue
                spPaint.alpha = alphaOf(c, a)
                for (s in set.decor) drawSp(canvas, atlasB, s, c, kBase * c.s, 0f, 0f)
            }
            // Controls: one at a time, in layout order
            for ((i, c) in ctrls.withIndex()) {
                if (c.hidden && !editing) continue
                val set = spriteOf.getOrNull(i) ?: continue
                val kc = kBase * c.s
                spPaint.alpha = alphaOf(c, a)
                // Stick cap: follows the finger (the host's ov_theme_draw multiplies travel × its own scale)
                for (s in set.knob) {
                    val ki = if (c.name == "stick_r") 2 else 0
                    drawSp(canvas, atlasB, s, c, kc,
                           router.knobs[ki] * themeTravel * kc, router.knobs[ki + 1] * themeTravel * kc)
                }
                // The button itself: draw the pressed texture while held (D-pad: light the held direction; diagonals light two)
                for (p in set.parts) {
                    val on = if (c.isDpad) p.dirBit != 0L && (router.dpadDir and p.dirBit) != 0L
                             else pressed.contains(i)
                    val s = if (on) (p.held ?: p.idle) else p.idle
                    if (s != null) drawSp(canvas, atlasB, s, c, kc, 0f, 0f)
                }
            }
            return
        }

        // Vector fallback (when the pack has no theme)
        for ((i, c) in ctrls.withIndex()) {
            if (c.hidden && !editing) continue
            val cx = c.cx * H; val cy = c.cy * H; val rr = c.hw * H
            val held = pressed.contains(i)
            val f = if (c.hidden) GHOST_ALPHA else 1f
            fill.color = Color.argb(((if (held) 55 else 25) * a * f).toInt(), 255, 255, 255)
            canvas.drawCircle(cx, cy, rr, fill)
            line.color = Color.argb((190 * a * f).toInt(), 255, 255, 255); line.strokeWidth = 2.5f
            canvas.drawCircle(cx, cy, rr, line)
            if (!c.hidden) {   // The ghost's name is written beside its dashed outline, so do not duplicate it here
                text.color = Color.argb((220 * a).toInt(), 255, 255, 255)
                canvas.drawText(label(c.name), cx, cy + text.textSize / 3, text)
            }
        }
    }

    /** A control's opacity: hidden controls (ghosts in the editor) are only half as bright */
    private fun alphaOf(c: PadControl, a: Float): Int {
        val f = if (c.hidden) GHOST_ALPHA else 1f
        return (255 * a * f).toInt().coerceIn(0, 255)
    }

    /** One texture: source rectangle in the atlas, destination rectangle at the control center plus offset (rectangles are reused; no allocation) */
    private fun drawSp(canvas: Canvas, atlasB: Bitmap, s: Sp, c: PadControl, k: Float, ox: Float, oy: Float) {
        val vw = s.aw / themeScale * k; val vh = s.ah / themeScale * k
        val dx = s.ox * k + ox; val dy = s.oy * k + oy
        val cx = c.cx * height + dx; val cy = c.cy * height + dy
        srcRect.set(s.ax, s.ay, s.ax + s.aw, s.ay + s.ah)
        dstRect.set(cx, cy, cx + vw, cy + vh)
        canvas.drawBitmap(atlasB, srcRect, dstRect, spPaint)
    }

    /**
     * Editor outlines: a thin white box around each control to show its boundary (the host used to draw these too:
     * ov_render's edit branch, a thin SP_WHITE box at 0.35 opacity).
     *
     * Hidden controls get a dashed outline + their name: they are hidden but still there (tap to restore),
     * visually distinct from normal controls' solid outlines.
     */
    private fun drawFrames(canvas: Canvas, ctrls: List<PadControl>) {
        val H = height.toFloat()
        val t = max(2f, H * 0.003f)
        line.color = Color.argb(90, 255, 255, 255)
        line.strokeWidth = t
        for (c in ctrls) {
            val cx = c.cx * H; val cy = c.cy * H
            val hw = c.hw * H; val hh = c.hh * H
            if (c.hidden) {
                ghostLine.color = Color.argb(170, 255, 255, 255)
                ghostLine.strokeWidth = t
                ghostLine.pathEffect = DashPathEffect(floatArrayOf(t * 3f, t * 2f), 0f)
                canvas.drawRect(cx - hw, cy - hh, cx + hw, cy + hh, ghostLine)
                ghostLine.pathEffect = null
                text.color = Color.argb(210, 255, 255, 255)
                text.textSize = H * 0.024f
                canvas.drawText(padControlLabel(c, context), cx, cy + text.textSize / 3, text)
            } else {
                canvas.drawRect(cx - hw, cy - hh, cx + hw, cy + hh, line)
            }
        }
    }
}

/** A control's name (shown on its ghost and used as the size-dialog title) */
fun padControlLabel(c: PadControl, ctx: Context): String = when {
    c.kind == "stick" -> ctx.getString(if (c.name == "stick_r") R.string.editor_ctl_stick_r else R.string.editor_ctl_stick_l)
    c.kind == "dpad" -> ctx.getString(R.string.editor_ctl_dpad)
    c.kind == "menu" -> ctx.getString(R.string.editor_ctl_menu)
    c.name == "minus" -> ctx.getString(R.string.editor_ctl_minus)
    c.name == "plus" -> ctx.getString(R.string.editor_ctl_plus)
    c.name == "ls" -> "L3"
    c.name == "rs" -> "R3"
    else -> c.name.uppercase()
}
