package com.nx.android.game.input

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Virtual gamepad model: layout, hit testing, and touch routing.
 *
 * Hit testing used to live in the host (ctl_at in front_player.c): rounded-rectangle distance,
 * touch reach, and which control is deeper when two overlap. The App now does it itself using the
 * same values—the host supplies each control's corner radius and reach together
 * (dm_pad_layout_json), so the App no longer derives them and both sides make identical decisions.
 *
 * All lengths use the window height as their unit (the layout's own unit): the host calculates them
 * for its window, and the App multiplies them by its own view height.
 */

/** One control: name, type, button bits, position, and size. */
data class PadControl(
    val name: String,
    val kind: String,          // stick / dpad / button / menu
    val btn: Long,
    val cx: Float, val cy: Float,   // Center (in window-height units).
    val hw: Float, val hh: Float,   // Half-width and half-height.
    val r: Float,               // Corner radius.
    val reach: Float,           // Touch capture range beyond the edges.
    val s: Float,               // Player's size multiplier (1 = the layout's size).
    val hidden: Boolean = false,   // The player hid it in the editor (it remains in the control table but does not appear during play).
) {
    val isMenu: Boolean get() = kind == "menu"
    val isStick: Boolean get() = kind == "stick"
    val isDpad: Boolean get() = kind == "dpad"
    /** The smaller half-size: reach and corner radius are derived from it. */
    val m: Float get() = min(hw, hh)
}

/** Layout: controls, window width and height, scale factor, and version (supplied by the host). */
data class PadLayout(
    val name: String = "tablet",
    val ver: Int = -1,
    val opacity: Int = 60,
    val w: Float = 0f,
    val h: Float = 0f,
    val scale: Float = 1f,
    val controls: List<PadControl> = emptyList(),
) {
    companion object {
        /** Layout supplied by the host (JSON; see dm_pad_layout_json in front_player.c). */
        fun parse(json: String): PadLayout {
            val o = JSONObject(json)
            val arr = o.optJSONArray("controls") ?: return PadLayout()
            val list = ArrayList<PadControl>(arr.length())
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                list.add(
                    PadControl(
                        name = c.optString("n"),
                        kind = c.optString("k", "button"),
                        btn = c.optLong("b"),
                        cx = c.optDouble("cx", 0.0).toFloat(),
                        cy = c.optDouble("cy", 0.0).toFloat(),
                        hw = c.optDouble("hw", 0.0).toFloat(),
                        hh = c.optDouble("hh", 0.0).toFloat(),
                        r = c.optDouble("r", 0.0).toFloat(),
                        reach = c.optDouble("reach", 0.0).toFloat(),
                        s = c.optDouble("s", 1.0).toFloat(),
                    )
                )
            }
            return PadLayout(
                name = o.optString("layout", "tablet"),
                ver = o.optInt("ver", -1),
                opacity = o.optInt("opacity", 60),
                w = o.optDouble("w", 0.0).toFloat(),
                h = o.optDouble("h", 0.0).toFloat(),
                scale = o.optDouble("scale", 1.0).toFloat(),
                controls = list,
            )
        }
    }
}

/** Lower and upper bounds for a control's size multiplier relative to the layout: the same two values the host used before (OVE_SCALE_MIN/MAX). */
const val PAD_SIZE_MIN = 0.5f
const val PAD_SIZE_MAX = 2.0f

/**
 * Center of a control being dragged: keep it on screen (all lengths use the window height).
 * Follows the same rules as the host's original ov_drag_pos: keep the whole control on screen.
 */
fun padDragPos(p: Float, half: Float, extent: Float): Float {
    val lo = min(half, extent / 2); val hi = extent - lo
    return min(max(p, lo), hi)
}

/**
 * Hit testing: rounded-rectangle distance (negative inside) and touch reach.
 *
 * It handles geometry only: hidden controls are still hit so the editor can select them and bring
 * them back; "hidden controls do not respond" is decided in the gameplay routing (PadRouter.route).
 */
object PadHit {
    /** Which control (x, y) lands on (-1 = none); H is the view height in pixels, and layout values use the window height. */
    fun at(ctrls: List<PadControl>, x: Float, y: Float, H: Float): Int {
        var best = -1
        var bd = Float.MAX_VALUE
        for (i in ctrls.indices) {
            val c = ctrls[i]
            val hw = c.hw * H; val hh = c.hh * H
            val rad = c.r * H; val reach = c.reach * H
            val dx = x - c.cx * H; val dy = y - c.cy * H
            val qx = abs(dx) - hw + rad; val qy = abs(dy) - hh + rad
            val px = max(qx, 0f); val py = max(qy, 0f)
            val d = sqrt(px * px + py * py) + min(max(qx, qy), 0f) - rad
            val m = min(hw, hh)
            // Within reach and "deeper" than other controls in the overlap (normalized by size).
            if (d < reach) {
                val score = (d + m) / (m + reach)
                if (score < bd) { bd = score; best = i }
            }
        }
        return best
    }
}

/**
 * A control's appearance after its size multiplier changes or it is dragged: width, height, corner
 * radius, and reach all follow (reach uses the layout's density factor, following the same rules as
 * the host's ov_reach).
 */
fun padResized(c: PadControl, size: Float, scale: Float, cx: Float = c.cx, cy: Float = c.cy): PadControl {
    val old = if (c.s > 0f) c.s else 1f
    val f = size / old
    val hw = c.hw * f; val hh = c.hh * f
    val m = min(hw, hh)
    val reach = if (c.kind == "button" || c.kind == "menu") max(m * 0.25f, 0.045f * scale - m) else m * 0.5f
    return c.copy(cx = cx, cy = cy, hw = hw, hh = hh, r = c.r * f, reach = reach, s = size)
}

/** Result of one touch routing pass: button bits, two sticks, and game-owned touch points (the array is reused: the caller consumes it immediately). */
class PadOutput {
    var buttons = 0L
    var lx = 0; var ly = 0; var rx = 0; var ry = 0
    var ids: IntArray = EMPTY_IDS
    var xs: FloatArray = EMPTY_F
    var ys: FloatArray = EMPTY_F

    companion object {
        val EMPTY_IDS = IntArray(0)
        val EMPTY_F = FloatArray(0)
    }
}

/**
 * Touch routing: remember which control each finger lands on when pressed, until it is lifted;
 * fingers on controls become button bits and stick values, while the rest remain the game's
 * touchscreen. Extra fingers (more than 16) are also limited to 16 by the host.
 */
class PadRouter {

    /** Held fingers: pointer id → control index (-1 = the game's touchscreen). */
    private val held = HashMap<Int, Int>()
    /** Stick origin: the point where the finger went down (pointer id → touch point). Offset is measured from there, not from the control center. */
    private val stickOx = HashMap<Int, Float>()
    private val stickOy = HashMap<Int, Float>()
    /** Held controls (used for drawing). */
    private val pressed = LinkedHashSet<Int>()
    /** Caps for the two sticks (-1..1, window coordinates, positive downward). */
    val knobs = floatArrayOf(0f, 0f, 0f, 0f)

    /** Menu button: the pressed finger, whether it was dragged, the press position, and the finger's offset from the button center. */
    var menuPointer = -1
        private set
    var menuDragged = false
        private set
    /** The menu button was tapped (not dragged): the App opens its own drawer. */
    var menuTapped = false
        private set

    /** Take the "menu button tapped" signal (once taken, it is gone). */
    fun takeMenuTap(): Boolean {
        val t = menuTapped
        menuTapped = false
        return t
    }
    private var menuX0 = 0f
    private var menuY0 = 0f
    private var menuOffX = 0f
    private var menuOffY = 0f

    /** The result of the last routing pass (so the App knows what is being held). */
    var buttons: Long = 0
        private set

    /** Directions currently held on the D-pad (as button bits), used to draw highlights (a diagonal is two bits). */
    var dpadDir = 0L
        private set

    fun pressedControls(): Set<Int> = pressed

    /** Routing scratch space: reused arrays (filled once per touch, with no allocation). */
    private val knob = FloatArray(4)
    private val gids = IntArray(16)
    private val gxs = FloatArray(16)
    private val gys = FloatArray(16)

    /**
     * Process one touch: the action and all pointers (a snapshot of MotionEvent, n pointers).
     * Fill the result into out (reused): the game's result (button bits, sticks, and game touch points).
     */
    fun route(action: Int, actionIndex: Int, ids: IntArray, xs: FloatArray, ys: FloatArray, n: Int,
              ctrls: List<PadControl>, H: Float, out: PadOutput) {
        val down = action == ACTION_DOWN || action == ACTION_POINTER_DOWN
        val up = action == ACTION_UP || action == ACTION_POINTER_UP
        if (down) {
            val id = if (actionIndex < n) ids[actionIndex] else -1
            val x = if (actionIndex < n) xs[actionIndex] else 0f
            val y = if (actionIndex < n) ys[actionIndex] else 0f
            val hit = PadHit.at(ctrls, x, y, H)
            // Hidden controls do not respond: their area behaves as if they were absent, and touches go to the game.
            val c = if (hit >= 0 && ctrls[hit].hidden) -1 else hit
            held[id] = c
            if (c >= 0) {
                pressed.add(c)
                if (ctrls[c].isMenu) {
                    menuPointer = id; menuDragged = false
                    menuX0 = x; menuY0 = y
                    menuOffX = ctrls[c].cx * H - x
                    menuOffY = ctrls[c].cy * H - y
                } else if (ctrls[c].isStick) {
                    // The stick origin is where the finger went down (clamped inside the stick's circle): touching the edge still counts, and offset is measured from that point.
                    val k = ctrls[c]
                    val hw = k.hw * H; val hh = k.hh * H
                    stickOx[id] = x.coerceIn(k.cx * H - hw, k.cx * H + hw)
                    stickOy[id] = y.coerceIn(k.cy * H - hh, k.cy * H + hh)
                }
            }
        } else if (up) {
            val id = if (actionIndex < n) ids[actionIndex] else -1
            val c = held.remove(id) ?: -1
            stickOx.remove(id); stickOy.remove(id)
            if (c >= 0) pressed.remove(c)
            if (id == menuPointer) {
                if (c >= 0 && c < ctrls.size && ctrls[c].isMenu && !menuDragged) menuTapped = true   // Tap: open the drawer.
                menuPointer = -1
            }
        } else if (action == ACTION_CANCEL) {
            release()
            out.buttons = 0; out.lx = 0; out.ly = 0; out.rx = 0; out.ry = 0
            out.ids = PadOutput.EMPTY_IDS; out.xs = PadOutput.EMPTY_F; out.ys = PadOutput.EMPTY_F
            return
        }

        // Each held finger: what the control it holds provides.
        var btn = 0L
        var dpad = 0L   // Directions held on the D-pad itself (used to draw highlights).
        var lx = 0; var ly = 0; var rx = 0; var ry = 0
        knob[0] = 0f; knob[1] = 0f; knob[2] = 0f; knob[3] = 0f
        var gn = 0
        for (i in 0 until n) {
            if (up && i == actionIndex) continue   // Lifted fingers no longer count.
            val id = ids[i]
            val x = xs[i]; val y = ys[i]
            val c = held[id] ?: -1
            if (c < 0 || c >= ctrls.size) {   // The game's touchscreen.
                if (gn < 16) { gids[gn] = id; gxs[gn] = x; gys[gn] = y; gn++ }
                continue
            }
            val k = ctrls[c]
            if (k.isMenu) continue   // The menu button is not sent to the game.
            val hw = k.hw * H
            val dx = (x - k.cx * H) / hw; val dy = (y - k.cy * H) / hw
            val m = sqrt(dx * dx + dy * dy)
            when {
                k.kind == "button" -> btn = btn or k.btn
                k.isDpad -> {
                    if (m > 0.25f) {
                        val a = atan2(dy, dx)
                        val s = ((a / (Math.PI / 4)).roundToInt()) and 7   // Eight directions: 0 = right, clockwise (y points down).
                        btn = btn or DPAD_DIRS[s]
                        dpad = dpad or DPAD_DIRS[s]   // A diagonal is two directions (the host also uses two bits).
                    }
                }
                else -> {   // Sticks.
                    val right = if (k.name == "stick_r") 1 else 0
                    // Offset is measured from the finger-down point, not the control center: pressing on the stick's edge still produces output.
                    val ox = stickOx[id] ?: k.cx * H
                    val oy = stickOy[id] ?: k.cy * H
                    val sx0 = (x - ox) / hw; val sy0 = (y - oy) / hw
                    val mm = sqrt(sx0 * sx0 + sy0 * sy0)
                    var ux = 0f; var uy = 0f
                    if (mm > STICK_DEAD) {
                        // The 5% around the touch point is a dead zone; beyond it, recalibrate over the remaining travel, with the stick's edge at full scale.
                        var v = min((mm - STICK_DEAD) / (1f - STICK_DEAD), 1f)
                        if (right == 1) v *= 0.7f + 0.3f * v   // The right stick is more precise in its outer ring.
                        ux = sx0 / mm * v; uy = sy0 / mm * v
                        // Rounding in division and sqrt can push the value slightly out of range; clamp it (the game receives a 16-bit integer).
                        if (ux > 1f) ux = 1f else if (ux < -1f) ux = -1f
                        if (uy > 1f) uy = 1f else if (uy < -1f) uy = -1f
                    }
                    knob[right * 2] = ux; knob[right * 2 + 1] = uy   // Draw the value the game receives.
                    val sx = (ux * STICK_MAX).toInt(); val sy = (-uy * STICK_MAX).toInt()
                    if (right == 1) { rx = sx; ry = sy } else { lx = sx; ly = sy }
                }
            }
        }
        buttons = btn
        dpadDir = dpad
        knobs[0] = knob[0]; knobs[1] = knob[1]; knobs[2] = knob[2]; knobs[3] = knob[3]
        out.buttons = btn; out.lx = lx; out.ly = ly; out.rx = rx; out.ry = ry
        // Game touch points: the array length is the count (JNI reads it); reuse the array when the count is unchanged.
        if (gn == 0) {
            out.ids = PadOutput.EMPTY_IDS; out.xs = PadOutput.EMPTY_F; out.ys = PadOutput.EMPTY_F
        } else {
            if (out.ids.size != gn) { out.ids = IntArray(gn); out.xs = FloatArray(gn); out.ys = FloatArray(gn) }
            System.arraycopy(gids, 0, out.ids, 0, gn)
            System.arraycopy(gxs, 0, out.xs, 0, gn)
            System.arraycopy(gys, 0, out.ys, 0, gn)
        }
    }

    /** Menu button: whether the finger has dragged (dragging moves the button instead of opening the drawer). */
    fun menuMoved(x: Float, y: Float, H: Float): Boolean {
        if (menuPointer < 0) return false
        val dx = x - menuX0; val dy = y - menuY0
        if (!menuDragged && sqrt(dx * dx + dy * dy) < DRAG_SLOP * H) return false
        menuDragged = true
        return true
    }

    /** New menu-button position (as a fraction of the window): preserve the offset from the press point to the button center, and keep the whole button on screen. */
    fun menuPosition(x: Float, y: Float, ctl: PadControl, W: Float, H: Float): Pair<Float, Float> {
        val px = dragPos(x + menuOffX, ctl.hw * H, W)
        val py = dragPos(y + menuOffY, ctl.hh * H, H)
        return Pair(px / W, py / H)
    }

    /** Center of a control being dragged: keep it on screen (all lengths use the window height). */
    fun dragPos(p: Float, half: Float, extent: Float): Float = padDragPos(p, half, extent)

    /** Cleanup on finger lift (end of a menu-button drag). */
    fun release() {
        held.clear(); pressed.clear()
        stickOx.clear(); stickOy.clear()
        menuPointer = -1; menuDragged = false
        dpadDir = 0L
        knobs[0] = 0f; knobs[1] = 0f; knobs[2] = 0f; knobs[3] = 0f
    }

    companion object {
        const val STICK_MAX = 32767
        const val STICK_DEAD = 0.05f    // Dead zone around the stick's touch point (as a fraction of the stick radius).
        const val DRAG_SLOP = 0.02f      // If a finger on the menu button moves this far (as a fraction of window height), it is a drag rather than a tap.
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3
        const val ACTION_POINTER_DOWN = 5
        const val ACTION_POINTER_UP = 6
        private val DPAD_DIRS = longArrayOf(
            1L shl 14,                                     // Right
            (1L shl 14) or (1L shl 15),                    // Down-right
            1L shl 15,                                     // Down
            (1L shl 15) or (1L shl 12),                    // Down-left
            1L shl 12,                                     // Left
            (1L shl 12) or (1L shl 13),                    // Up-left
            1L shl 13,                                     // Up
            (1L shl 13) or (1L shl 14),                    // Up-right
        )
        /** D-pad direction name → its button bits (direction names in theme textures, the same as DPAD_DIRS). */
        val DPAD_BITS = mapOf("right" to (1L shl 14), "down" to (1L shl 15), "left" to (1L shl 12), "up" to (1L shl 13))
    }
}
