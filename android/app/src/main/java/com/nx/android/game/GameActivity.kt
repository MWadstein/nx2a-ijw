package com.nx.android.game

import android.annotation.SuppressLint
import android.app.Activity
import android.app.GameManager
import android.content.Intent
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.nx.android.NxApp
import com.nx.android.R
import com.nx.android.core.storage.AppPaths
import com.nx.android.core.ui.ProvideAppLocale
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.core.ui.theme.NxTheme
import com.nx.android.data.AppLocale
import com.nx.android.data.AppLog
import com.nx.android.data.CheatRepo
import com.nx.android.data.CheatSettings
import com.nx.android.data.FrameGenSettings
import com.nx.android.data.GameLog
import com.nx.android.data.Gamespec
import com.nx.android.data.saves.SaveRoot
import com.nx.android.data.LosslessDll
import com.nx.android.data.MotionKnobs
import com.nx.android.data.MotionSettings
import com.nx.android.data.PadPlayers
import com.nx.android.data.PrefsStore
import com.nx.android.data.RatePin
import com.nx.android.data.RateSettings
import com.nx.android.data.RuntimeCompiler
import com.nx.android.data.RuntimeLibraries
import com.nx.android.data.RuntimeStorage
import com.nx.android.data.drivers.Drivers
import com.nx.android.data.hasGyroscope
import com.nx.android.data.library.LibraryFileScanner
import com.nx.android.data.playback.PackEnvStore
import com.nx.android.domain.RuntimeBuildMarker
import com.nx.android.game.GameActivity.Companion.prepareScope
import com.nx.android.game.hud.HudField
import com.nx.android.game.hud.HudOverlay
import com.nx.android.game.hud.loaderPresent
import com.nx.android.game.input.PadEditor
import com.nx.android.game.input.PadView
import com.nx.android.agent.runtime.AgentGate
import com.nx.android.agent.runtime.AgentSetup
import com.nx.android.agent.runtime.GamespecExporter
import com.nx.android.agent.runtime.openGamespecIssue
import com.nx.android.agent.ui.AgentConversationState
import com.nx.android.agent.ui.AgentDrawerHost
import com.nx.android.agent.ui.AgentEdgeBadge
import com.nx.android.appstate.PageFacts
import com.nx.android.appstate.PageState
import com.nx.android.appstate.PageStateStore
import com.nx.android.game.overlay.GameDrawer
import com.nx.android.game.overlay.TextPrompt
import com.nx.android.input.GamepadScan
import com.nx.android.input.PadAssignment
import com.nx.android.input.PadAxes
import com.nx.android.input.PadCalibration
import com.nx.android.input.PadProfileStore
import com.nx.android.input.PadSpec
import com.nx.android.input.ui.PadCenterController
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import javax.inject.Inject

/**
 * Volume keys belong to Android: game audio uses the media volume group (AAUDIO_USAGE_GAME), so without these keys the system can never adjust the volume
 * (no volume bar appears, and the game's sound does not change at all). All other keys still go to the game as before.
 */
internal fun forwardsKeyToGame(keyCode: Int): Boolean =
    keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
        keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
        keyCode != KeyEvent.KEYCODE_VOLUME_MUTE

/** The game page's preparation phase (Loading-page state): process-level, so a new instance created after page recreation reads the same state. */
internal enum class PreparePhase { IDLE, RUNNING, READY, FAILED }

/**
 * One game in this process (":play"): the launch lands here first as a Loading page, and a prepare of
 * the process's own ([prepareScope], outliving any activity instance) brings the host in — the fingerprint
 * is checked against the pack, a stale runtime is rebuilt by a porter subprocess right here, and the host
 * is copied into the app's private folder. Only when that is done does the page load the host
 * ([System.load]), build the game UI (the SurfaceView last: its surfaceCreated must not fire before the
 * host is in) and start it ([Native.start]). The drawer (Compose, over the surface) holds the game's live
 * switches — the frame generation among them; Back stays with the game's own pause menu once the game is
 * up. The host ends the process when the game ends (one game per process), and [endProcess] kills it too —
 * a started host cannot be started again in the same process, so a recreated activity of a running game
 * only re-hands its window ([hostRunning]).
 */
@AndroidEntryPoint
class GameActivity : ComponentActivity(), SurfaceHolder.Callback {

    companion object {
        const val EXTRA_PACK = "pack"          // the data pack folder (the port's output, shared storage)
        const val EXTRA_TITLE_ID = "title_id"  // keeps the saves, the temp and the log apart per game
        const val EXTRA_NAME = "name"
        const val EXTRA_REBUILD = "rebuild"    // the runtime is rebuilt first, whatever it looks like now
        const val EXTRA_SESSION_PADS = "session_pads" // ambiguous controllers' answers for this app session

        /** a start already happened in this process: a recreated activity takes the running game's window over */
        @Volatile var hostRunning = false

        /** the prepare runs on the process's own scope: an activity recreation does not kill it, and does not re-run it */
        private val prepareScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var prepareJob: Job? = null
        /** the first-run warm-up outlives an activity recreation, like the prepare does */
        private val prewarmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var prewarmJob: Job? = null
        internal var prewarmDone by mutableStateOf(0); private set
        internal var prewarmTotal by mutableStateOf(0); private set

        // ---- the prepare's states, process-level: the Loading page of whichever instance is current reads these ----
        internal var preparePhase by mutableStateOf(PreparePhase.IDLE); private set
        internal var prepareStep by mutableStateOf("")       // what the prepare is doing right now (the porter's line)
        internal var prepareReason by mutableStateOf("")     // the failure's own reason (why the rebuild stopped)
        @Volatile private var preparedHostPath = ""          // where the prepared host landed (READY)
        @Volatile private var startClaimed = false           // exactly one instance turns a READY prepare into a game
        private var currentInstance = WeakReference<GameActivity?>(null)

        /** the game again (back from the app): the running page comes to the front, no new one is made */
        fun resume(activity: Activity) {
            activity.startActivity(
                Intent(activity, GameActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    @Inject lateinit var compiler: RuntimeCompiler
    @Inject lateinit var runtimeStorage: RuntimeStorage
    /** Export the playthrough archive: the packager runs in the environment. */
    @Inject lateinit var exporter: GamespecExporter
    /** The player's nx2android folder: playthrough archives (gamespec/) are stored there. */
    @Inject lateinit var paths: AppPaths
    /** The assistant's session: one for the entire app—both the home drawer and the drawer here use it. */
    @Inject lateinit var agentConversation: AgentConversationState
    @Inject lateinit var agentGate: AgentGate
    @Inject lateinit var agentSetup: AgentSetup
    /** Page-state snapshot: the assistant reads it to find out which game session the player is currently in. */
    @Inject lateinit var pageState: PageStateStore

    /** UI language: the wording in toasts and drawers comes from here. */
    private val locale: AppLocale get() = (application as NxApp).locale

    private var paused by mutableStateOf(false)
    private var drawerOpen by mutableStateOf(false)
    /** Is the assistant's side drawer open? (Opened in-game from the badge on the right edge.) */
    private var agentDrawerOpen by mutableStateOf(false)
    /** Once the drawer has been opened the first time, keep it in the composition; before that, do not compose it (avoid this cost at game startup). */
    private var agentEverOpened by mutableStateOf(false)
    private var fgSettings: FrameGenSettings? = null
    private var rateSettings: RateSettings? = null
    private var motionSettings: MotionSettings? = null
    private var cheatSettings: CheatSettings? = null
    private var cheatStatus by mutableStateOf(CheatStatus())   // Cheats-page state (whether files exist, their source, and download status).
    private var padPlayers: PadPlayers? = null
    private var packPath: String? = null
    private var packTitleId: String? = null
    private var packName: String = ""
    /** This visit requests a runtime rebuild (the player tapped "Rebuild" after a crash): rebuild even if the directory copy does not match. */
    private var forceRebuild = false

    /** Which game session the player is in: the assistant uses this to identify the session and its runtime parameters. */
    private fun gamePageState(): PageState {
        val facts = mutableMapOf<String, String>()
        // Runtime parameters: stored in the package's env.txt (language and Vulkan driver).
        packPath?.let { pack ->
            val (lang, driver) = PackEnvStore.current(File(pack))
            if (!lang.isNullOrBlank()) facts[PageFacts.LANGUAGE] = lang
            if (!driver.isNullOrBlank()) facts[PageFacts.DRIVER] = driver
        }
        return PageState(
            page = "game",
            titleId = packTitleId.orEmpty(),
            name = packName,
            facts = facts,
        )
    }

    /** the game UI (surface, pad, drawer) is in the view tree: the native calls and the input paths are live */
    private var gameUiReady = false
    private lateinit var padView: PadView
    private var gameFrame: FrameLayout? = null
    private var prewarmOverlay: View? = null

    // Performance HUD: its two lines and the fields it displays (an app preference, persisted across restarts).
    private var hudStats by mutableStateOf(false)
    private var hudDevice by mutableStateOf(false)
    private var hudFields by mutableStateOf(HudField.DEFAULT)
    private var hudFahrenheit by mutableStateOf(false)

    // The assistant's in-game entry point (the handle on the right edge): players can hide it in settings.
    private var agentBadge by mutableStateOf(true)

    /** When the game requests text (host notification 3): the app asks the player using the system IME. */
    private data class TextReq(val title: String, val text: String, val max: Int)
    private var textReq by mutableStateOf<TextReq?>(null)

    /** Is the layout editor open? (The app's own panel: the game waits, and the editor owns touch input.) */
    private var editorOpen by mutableStateOf(false)

    // ---- External display: the game on the big screen, phone as gamepad ----
    private var externalDisplay: ExternalDisplay? = null
    private var externalOn by mutableStateOf(false)          // Has the player enabled this mode?
    private var externalSupported by mutableStateOf(false)   // Can this package's runtime drive a second window?
    private lateinit var screenBlank: View                  // Cover the old phone display when the external display takes over.

    // ---- Physical gamepads: the app watches system input devices and tells the host how many are in use (the host no longer polls the device list itself) ----
    private val inputManager: InputManager get() = getSystemService(InputManager::class.java)
    private val ctrlDevices = mutableSetOf<Int>()   // Gamepads that have actually sent input (only those count as in use).
    private var ctrlListener: InputManager.InputDeviceListener? = null
    private var ctrlCount = -1

    // ---- Gamepad hub: one profile per gamepad (app side), mapping tables pushed to the host ----
    private lateinit var padController: PadCenterController
    private var padSupported by mutableStateOf(false)   // Does the host expose those three entry points? (Older packages do not.)
    private var scanSupported = true   // The host's entry point that takes scan codes (older packages do not have it).

    private fun isGamepad(deviceId: Int): Boolean {
        val d = inputManager.getInputDevice(deviceId) ?: return false
        if (d.isVirtual) return false   // Virtual devices (such as Xiaomi's persistent uinput-xiaomi): they claim to be gamepads but never send input.
        val s = d.sources
        return (s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
               (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    /** A gamepad sent input: it counts as "in use"; virtual gamepads do not (the old frontend followed the same rule: issue #22).
     * When an "in use" gamepad occupies player 1, the virtual gamepad (the player-1 one) gives way. */
    private fun noteController(source: Int, deviceId: Int) {
        if ((source and (InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK)) == 0) return
        if (!isGamepad(deviceId)) return
        if (ctrlDevices.add(deviceId)) pushControllers()
    }

    private fun pushControllers() {
        val n = ctrlDevices.size
        if (n == ctrlCount) return
        ctrlCount = n
        runCatching { Native.padDevices(n) }   // Skip until the host has loaded.
        updatePadVisibility()
    }

    /**
     * Whether the virtual gamepad gives way: only when a physical gamepad occupies player 1.
     *
     * Player 1 is always the phone (as stated on the drawer's "Who's playing" page); the virtual
     * buttons are player 1's gamepad. It becomes free once physical gamepads are assigned to player 2, which is what makes local co-op possible (as in It Takes Two).
     * In-use gamepads are looked up via PadAssignment.playerOf: in automatic mode, any gamepad not assigned elsewhere counts as player 1.
     */
    private fun updatePadVisibility() {
        if (!::padView.isInitialized) return
        val assignment = padPlayers?.load() ?: PadAssignment()
        val infos = GamepadScan.devices.value
        val inUse = ctrlDevices.mapNotNull { id -> infos.firstOrNull { it.id == id }?.profileKey }
        padView.setPlayer1Taken(assignment.player1Taken(inUse))
    }

    private fun watchControllers() {
        val l = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) { pushControllers(); pushPadMapping() }   // Being connected does not mean in use: it must send input first.
            override fun onInputDeviceRemoved(id: Int) { if (ctrlDevices.remove(id)) pushControllers(); pushPadMapping() }
            override fun onInputDeviceChanged(id: Int) { pushControllers() }
        }
        ctrlListener = l
        runCatching { inputManager.registerInputDeviceListener(l, Handler(Looper.getMainLooper())) }
    }

    // ---- Gamepad hub: profiles, mappings, and capture ----

    /**
     * Profiles loaded (invalid ones become empty: fall back to default mappings, and the gamepad hub still opens).
     *
     * The hub shares one state object between the home screen and the game: changes here update the same file (the game reads it the next time it starts).
     */
    private fun loadPadProfiles() {
        val store = PadProfileStore(File(filesDir, "pads/${PadProfileStore.FILE_NAME}"))
        padController = PadCenterController(
            store,
            onChanged = { pushPadMapping() },   // Profile changed: push the new table to the host (effective immediately, no game restart needed).
        )
        val handedOff = intent.getStringExtra(EXTRA_SESSION_PADS)?.let { raw ->
            runCatching { store.decode(raw) }.getOrNull()
        }.orEmpty()
        padController.restoreSessionProfiles(handedOff, GamepadScan.devices.value)
    }

    /**
     * Push each gamepad's profile to the host: its table is addressed by device, so two gamepads of the same model use separate entries.
     * Older packages (without those two entry points) cannot accept the push; at this layer, treat the gamepad hub as absent.
     */
    private fun pushPadMapping(): Boolean {
        val devices = GamepadScan.devices.value
        // Player assignments (which gamepad is which player in this game): stores gamepad fingerprints, so unplugging and reconnecting preserves the assignment.
        val assignment = padPlayers?.load() ?: PadAssignment()
        val spec = PadSpec.build(devices.map { info ->
            val profile = padController.profiles[info.profileKey]
            PadSpec.Device(
                deviceId = info.id,
                face = profile?.face ?: emptyList(),
                faceKeys = profile?.faceKeys ?: emptyList(),
                player = assignment.playerOf(info.profileKey),
                calibration = profile?.calibration ?: PadCalibration(),
                zTrig = info.roles.zTrig,
                rxStick = info.roles.rxStick,
            )
        })
        val ok = runCatching { Native.padMapping(spec) }.isSuccess
        padSupported = ok
        return ok
    }

    private fun immersive() {
        window.decorView   // the decor must exist: the insets controller hangs off it (a plain Activity has none until it is asked for)
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else @Suppress("DEPRECATION") window.decorView.systemUiVisibility =
            (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    /**
     * In landscape, make the window fill the entire screen: under the default cutout policy, the system keeps the whole window away from the notch/cutout, leaving a narrow window.
     * The game image is centered inside that window, so the whole image is pushed right and a black strip appears on the left (the cutout happens to lie in that strip).
     * Once drawing into the cutout area is allowed, the window is the full screen, the image is centered on the full screen, the left and right black bars are equal width, and the cutout lies in a black bar.
     *
     * The content must also fill the screen: cutout insets are still reported to the app (for content to avoid),
     * but if the content frame is clipped by them, the game image remains narrow and the black bars remain asymmetrical.
     */
    private fun drawOverCutout() {
        if (Build.VERSION.SDK_INT < 28) return   // Cutouts only exist from Android 9 onward; older devices never avoided them anyway.
        val lp = window.attributes
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        window.attributes = lp
        WindowCompat.setDecorFitsSystemWindows(window, false)   // Fill the entire screen with content and handle the insets ourselves.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Logs from the game process itself (app logging is enabled only in the main process, so enable it here too to diagnose game problems).
        AppLog.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        currentInstance = WeakReference(this)
        packPath = intent.getStringExtra(EXTRA_PACK)
        packTitleId = intent.getStringExtra(EXTRA_TITLE_ID)?.ifEmpty { null }
        packName = intent.getStringExtra(EXTRA_NAME) ?: ""
        forceRebuild = intent.getBooleanExtra(EXTRA_REBUILD, false)
        immersive()
        drawOverCutout()
        if (hostRunning) {   // a recreation: the running game takes the new window, and an active warm-up keeps its overlay
            installGameUi()
            if (prewarmJob?.isActive == true) showPrewarmOverlay()
            setupExternalDisplay()
            return
        }
        // No package attached (resume self-healing): this process has neither a running game nor preparation in progress—
        // it is the cleanup path for the "never kill" model, removing ghost processes.
        if (packPath.isNullOrEmpty()) {
            toast(locale.str(R.string.game_no_game_to_run)); endProcess(); return
        }
        // The previous preparation is ready (the page was recreated during preparation, or the previous instance is gone): this instance takes over and starts immediately.
        if (preparePhase == PreparePhase.READY && !startClaimed && preparedHostPath.isNotEmpty()) {
            startClaimed = true
            startGame(preparedHostPath)
            return
        }
        // Start in Loading: Back is intercepted, and no game UI (SurfaceView/gamepad/drawer) enters the view tree—
        // surfaceCreated throws UnsatisfiedLinkError if it runs before System.load. Preparation runs in a process-level coroutine,
        // and is not rerun when the page is recreated (the new instance only takes over the Loading UI).
        showLoading()
        startPrepare()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ---- Start in Loading: the only screen during preparation (in progress / failed; replaced entirely by the game UI on success) ----

    private fun showLoading() {
        gameUiReady = false
        val loading = ComposeView(this)
        loading.setViewTreeLifecycleOwner(this)
        loading.setViewTreeViewModelStoreOwner(this)
        loading.setViewTreeSavedStateRegistryOwner(this)
        loading.setContent { NxTheme { ProvideAppLocale(locale) { LoadingPage() } } }
        setContentView(loading)
    }

    @Composable
    private fun LoadingPage() {
        val name = packName
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(
                Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (name.isNotBlank()) {
                    Text(name, color = Color.White,
                         style = MaterialTheme.typography.titleLarge,
                         maxLines = 1)
                    Spacer(Modifier.height(18.dp))
                }
                when (preparePhase) {
                    PreparePhase.RUNNING -> {
                        CircularProgressIndicator(color = NxPalette.Cream)
                        Spacer(Modifier.height(14.dp))
                        Text(stringResource(R.string.runtime_rebuilding), color = Color.White.copy(alpha = 0.75f),
                             style = MaterialTheme.typography.bodyMedium)
                        // Progress comes from reading the porter child process's stdout in the same process: whatever it reports is reflected here.
                        if (prepareStep.isNotBlank()) Text(prepareStep, color = Color.White.copy(alpha = 0.5f),
                             style = MaterialTheme.typography.bodySmall, maxLines = 2)
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.runtime_rebuild_hint), color = Color.White.copy(alpha = 0.5f),
                             style = MaterialTheme.typography.bodySmall,
                             textAlign = TextAlign.Center)
                    }
                    PreparePhase.FAILED -> {
                        Text(prepareReason.ifBlank { stringResource(R.string.runtime_update_failed) },
                             color = Color.White, style = MaterialTheme.typography.bodyMedium,
                             textAlign = TextAlign.Center)
                        Spacer(Modifier.height(22.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { startPrepare() }) {   // Retry: reassess and prepare again.
                                Text(stringResource(R.string.runtime_retry))
                            }
                            Button(onClick = { endProcess() }) {
                                Text(stringResource(R.string.drawer_exit))
                            }
                        }
                    }
                    PreparePhase.READY, PreparePhase.IDLE -> {}
                }
            }
        }
    }

    /** An opaque layer over the game while recorded pipelines are checked and warmed. */
    @Composable
    private fun PrewarmOverlay() {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                Text(stringResource(R.string.prewarming_pipelines), color = Color.White,
                     style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                if (prewarmTotal > 0) CircularProgressIndicator(color = NxPalette.Cream)
                Spacer(Modifier.height(14.dp))
                if (prewarmTotal > 0) Text(stringResource(R.string.prewarming_progress, prewarmDone, prewarmTotal),
                     color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    // ---- Preparation: fingerprint check → (rebuild in place on mismatch) → copy into private storage; all in a process-level coroutine ----

    private fun startPrepare() {
        if (prepareJob?.isActive == true) return   // Page recreated: the coroutine is still running, and the new instance only takes over the Loading UI.
        val pack = packPath ?: return
        startClaimed = false
        preparePhase = PreparePhase.RUNNING
        prepareStep = ""
        prepareReason = ""
        prepareJob = prepareScope.launch {
            // Every time the player enters a game, each individual cheat starts disabled: cheats enabled in a previous session are not automatically reapplied. Cheats are community code,
            // and sometimes crash the game—if the player re-enters after a crash with that cheat still enabled, they cannot get in or turn it off.
            clearCheatToggles()
            val outcome = prepareRuntime(File(pack))
            withContext(Dispatchers.Main) {
                if (outcome.ok) {
                    // Success: hide Loading. The "currently live instance" starts the game (a new instance takes over during recreation).
                    preparedHostPath = outcome.hostPath
                    val driver = currentInstance.get()
                    if (driver != null && !startClaimed) {
                        startClaimed = true
                        driver.startGame(outcome.hostPath)
                    } else preparePhase = PreparePhase.READY   // No live instance: the next onCreate takes over.
                } else {
                    preparePhase = PreparePhase.FAILED
                    prepareReason = outcome.reason
                    // A failure to start belongs to this game session: record it in that session's archive.
                    Gamespec.appendEvent(
                        paths.nxHome,
                        packTitleId.orEmpty(),
                        Gamespec.LAUNCH_FAILED,
                        outcome.reason,
                    )
                }
            }
        }
    }

    private data class PrepareOutcome(val ok: Boolean = false, val hostPath: String = "", val reason: String = "")

    private suspend fun prepareRuntime(pack: File): PrepareOutcome {
        val ported = LibraryFileScanner.portFromPack(pack)
            ?: return PrepareOutcome(reason = locale.str(R.string.main_cannot_run_not_a_pack, pack.name))
        val dir = runtimeStorage.dir(ported.titleId)
        // forceRebuild: the player explicitly requested a rebuild ("Rebuild" after a crash)—rebuild unconditionally, even if the directory copy does not match.
        // Old-format package (manifest includes host, runtime inside the package): use the directory copy directly if it matches (old packages can also be zero-copy);
        // if the package runs but the directory copy is missing or mismatched → copy it via promotion; if the package cannot run (interface mismatch, host missing) → rebuild in place.
        if (ported.hostDeclared) {
            if (ported.runnable && !forceRebuild) {
                if (runtimeStorage.complete(dir) && runtimeStorage.matches(ported, runtimeStorage.readMarker(dir))) {
                    return PrepareOutcome(ok = true, hostPath = runtimeStorage.hostOf(dir).absolutePath)
                }
                try {
                    prepareStep = locale.str(R.string.runtime_promoting)
                    withContext(Dispatchers.IO) {
                        RuntimeLibraries.copyForLaunch(ported, dir)
                    }
                    // After copying, the app writes the build marker (otherwise the next launch cannot determine the version). The old package's manifest does not record lsfg,
                    // so that field remains excluded from comparison in a promoted runtime's marker.
                    runtimeStorage.writeMarker(dir, RuntimeBuildMarker(
                        playerApiRevision = ported.playerApiRevision, profileH = ported.profileH, noLsfg = null))
                } catch (e: Exception) {
                    return PrepareOutcome(reason = e.message.orEmpty().ifBlank { e.javaClass.simpleName })
                }
                if (!runtimeStorage.complete(dir)) {
                    return PrepareOutcome(reason = locale.str(R.string.main_cannot_run_no_host, pack.name))
                }
                return PrepareOutcome(ok = true, hostPath = runtimeStorage.hostOf(dir).absolutePath)
            }
            rebuild(pack)?.let { return it }
        } else {
            // New format: the runtime in the shared directory is the canonical copy; with a marker and a matching fingerprint, load it with zero copying; on mismatch (an app upgrade changed
            // the interface version, the marker is gone, or the profile changed), rebuild in place—the rebuild writes the runtime back to the directory, and launch checks read only the directory side.
            if (!forceRebuild && runtimeStorage.complete(dir) && runtimeStorage.matches(ported, runtimeStorage.readMarker(dir))) {
                return PrepareOutcome(ok = true, hostPath = runtimeStorage.hostOf(dir).absolutePath)
            }
            rebuild(pack)?.let { return it }
        }
        // After rebuilding (or using the copy already in the directory): both the manifest and marker have been checked; only trust the directory here.
        val fresh = LibraryFileScanner.portFromPack(pack) ?: ported
        val freshMarker = runtimeStorage.readMarker(ported.titleId)
        if (!runtimeStorage.complete(dir) || !runtimeStorage.matches(fresh, freshMarker)) {
            return PrepareOutcome(reason = locale.str(R.string.game_needs_report))
        }
        return PrepareOutcome(ok = true, hostPath = runtimeStorage.hostOf(dir).absolutePath)
    }

    /**
     * Rebuild in place (porter child process; its stdout becomes Loading progress); returns null on success or a failure reason.
     *
     * This step's output goes into the game's own folder (rebuild.log, overwritten on each rebuild): rebuilding happens only at startup,
     * belongs to this game, and is included in the game-details drawer's log bundle.
     */
    private suspend fun rebuild(pack: File): PrepareOutcome? {
        val writer = try {
            val log = File(pack, GameLog.REBUILD_FILE)
            log.writeText("")
            log.writer()
        } catch (e: Exception) {
            null
        }
        val result = compiler.rebuild(pack.absolutePath) { line ->
            prepareStep = line
            try {
                writer?.write(line + "\n")
                writer?.flush()
            } catch (e: Exception) {
            }
        }
        try { writer?.close() } catch (e: Exception) {}
        // Rebuilding belongs to this game session: record it in that session's archive (so the player can check why a rebuild happened).
        Gamespec.appendEvent(
            paths.nxHome,
            packTitleId.orEmpty(),
            Gamespec.REBUILD,
            if (result.success) "runtime rebuild done" else "runtime rebuild failed: ${result.reason}",
        )
        if (!result.success) return PrepareOutcome(reason = result.reason)
        return null
    }

    // ---- launch warm-up: an opaque layer over the game until recorded pipelines are checked ----

    private fun showPrewarmOverlay() {
        val frame = gameFrame ?: return
        hidePrewarmOverlay()
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@GameActivity)
            setViewTreeViewModelStoreOwner(this@GameActivity)
            setViewTreeSavedStateRegistryOwner(this@GameActivity)
            setContent { NxTheme { ProvideAppLocale(locale) { PrewarmOverlay() } } }
        }
        frame.addView(view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        prewarmOverlay = view
    }

    private fun hidePrewarmOverlay() {
        prewarmOverlay?.let { view -> (view.parent as? FrameLayout)?.removeView(view) }
        prewarmOverlay = null
    }

    private fun beginPrewarmWait() {
        prewarmDone = 0; prewarmTotal = 0
        prewarmJob?.cancel()
        prewarmJob = prewarmScope.launch {
            val deadline = SystemClock.elapsedRealtime() + 300_000L   // never hold the game hostage to a wedged driver
            while (true) {
                // -2: replay has not loaded the main module yet. Missing JNI (an old runtime) becomes -1.
                val s = runCatching { Native.prewarmStatus() }.getOrDefault(-1L)
                if (s == -2L) {
                    if (SystemClock.elapsedRealtime() >= deadline) break
                    delay(100)
                    continue
                }
                if (s < 0L) break
                val done = (s ushr 32).toInt(); val total = (s and 0xffffffffL).toInt()
                withContext(Dispatchers.Main) { prewarmDone = done; prewarmTotal = total }
                if (done >= total || SystemClock.elapsedRealtime() >= deadline) break
                delay(100)
            }
            withContext(Dispatchers.Main) { currentInstance.get()?.hidePrewarmOverlay() }
        }
    }

    // ---- Start: load host → add game to view tree → Native.start (all on the main thread, with SurfaceView added last) ----

    private fun startGame(host: String) {
        preparePhase = PreparePhase.IDLE
        try {
            System.load(host)
        } catch (t: Throwable) {
            preparePhase = PreparePhase.FAILED
            prepareReason = locale.str(R.string.game_cannot_load_host, t.message)
            showLoading()
            Gamespec.appendEvent(
                paths.nxHome,
                packTitleId.orEmpty(),
                Gamespec.LAUNCH_FAILED,
                prepareReason,
            )
            return
        }
        installGameUi()
        showPrewarmOverlay()   // opaque until recorded pipelines are checked (no-op on runtimes without it)
        val pack = packPath ?: return endProcess()
        val titleId = packTitleId
        // the title id keeps this game's saves, temp and log apart from the others' (host_start_common)
        // Drawer preferences are written to the game page's own file (nx2a.game); the main process writes nx2a—see the PrefsStore.game comment.
        val gamePrefs = PrefsStore.game(this)
        fgSettings = titleId?.let { FrameGenSettings(gamePrefs, it) }
        rateSettings = titleId?.let { RateSettings(gamePrefs, it) }
        motionSettings = titleId?.let { MotionSettings(gamePrefs, it) }
        cheatSettings = titleId?.let { CheatSettings(gamePrefs, it) }
        padPlayers = PadPlayers(this, PadPlayers.GLOBAL)   // Player assignments are global (the gamepad hub and this page read and write the same data).
        // Enumerate gamepads first: the session archive must resolve current profile keys using the device IDs the game process currently sees.
        GamepadScan.start(this)
        loadPadProfiles()
        // the default driver: a game whose driver was never picked runs on the app's built-in one (the row goes
        // into the pack's env.txt, which the host reads). A driver the player picked is left alone.
        // A named driver that is not in this build silently falls back to the device's driver (gfx_vk_core.c).
        // Say so now: the opt-in HUD device line is easy to miss, and the log is too late to prevent surprise.
        val namedDriver = runCatching { PackEnvStore.current(File(pack)).second }.getOrNull()
        // The app's default driver: a game that never picked one of its own runs on it. The row goes into the
        // launcher's env (setenv'd before the host starts, and so before env.txt is read); a game with a row of
        // its own, the device's own (empty) included, has env.txt override it.
        val defaultDriver = if (namedDriver == null) {
            PrefsStore(this).str(PrefsStore.DEFAULT_DRIVER).takeIf { it.isNotBlank() && File(it).isFile }
        } else null
        if (!(namedDriver ?: defaultDriver).isNullOrBlank() && !loaderPresent(applicationInfo.nativeLibraryDir)) {
            toast(locale.str(R.string.driver_not_loaded))
        }
        // the performance HUD's own preferences: the two lines, the fields, the temperature's unit
        val prefs = PrefsStore(this)
        hudStats = gamePrefs.bool(PrefsStore.HUD_STATS, false)
        hudDevice = gamePrefs.bool(PrefsStore.HUD_DEVICE, false)
        hudFields = HudField.of(gamePrefs.str(PrefsStore.HUD_FIELDS, "").split(",").filter { it.isNotBlank() })
            .ifEmpty { HudField.DEFAULT }
        hudFahrenheit = gamePrefs.bool(PrefsStore.HUD_TEMP_F, false)
        // The assistant's in-game entry point: visible on the image by default, but players can hide it in settings.
        agentBadge = agentSetup.ready && agentGate.enabled && prefs.bool(PrefsStore.AGENT_BADGE, true)
        // The chosen save root: the host's setenv(..., 0) lets this row replace its internal default.
        // When no root is chosen, no row is sent and today's internal folder is used exactly.
        val saveRootPref = prefs.saveRoot
        val saveEnv = if (saveRootPref.isBlank() || titleId == null) {
            emptyArray()
        } else {
            val live = SaveRoot.external(File(saveRootPref)).live(titleId.uppercase())
            if (!live.isDirectory && !live.mkdirs()) {
                toast(locale.str(R.string.save_root_invalid))
                endProcess()
                return
            }
            arrayOf("DM_SAVE=${live.path}")
        }
        // Motion-control settings also go to the host: enabled (defaults to whether the device has a gyroscope) and preserve flick direction (stored per game).
        val env = (fgSettings?.load()?.envLines(LosslessDll.ensure(this)?.absolutePath) ?: emptyArray()) +
            (motionSettings?.load(hasGyroscope(this))?.envLines() ?: emptyArray()) +
            (cheatSettings?.envLine(cheatsDir()) ?: emptyArray()) + saveEnv +
            (defaultDriver?.let { arrayOf("DM_VK_DRIVER=$it") } ?: emptyArray())
        if (!Native.start(pack, filesDir.path, titleId, resources.displayMetrics.densityDpi, env, this)) {
            endProcess()   // the save import asked to end: it happens at the next start
            return
        }
        hostRunning = true
        beginPrewarmWait()   // keep the opaque layer up until recorded pipelines are checked
        // Gamepad visibility and opacity: app preferences are the sole source of truth; the host keeps only a runtime copy (these two items are no longer written to settings.txt).
        runCatching { Native.padPrefs(padView.shown, padView.opacity) }
        // Gamepad mappings: push each gamepad's profile to the host (older packages lack that entry point, so skip the push).
        pushPadMapping()
        // External display: can the host drive a second window? (Older packages lack that capability flag, so the mode is meaningless for them.)
        setupExternalDisplay()
        // The player's performance preferences: sent only after start—the package's env.txt is read when the host starts, and the later setenv is retained,
        // so the player's choice overrides the profile's DM_FPS_PIN / DM_GPU_TURBO. If no choice was made, nothing is sent and the profile defaults continue to apply.
        rateSettings?.load()?.let { pin -> runCatching { Native.perfPinSet(pin.fps) } }
        rateSettings?.loadTurbo()?.let { mode -> runCatching { Native.gpuTurboSet(mode) } }
        rateSettings?.loadDlssMode()?.let { mode -> runCatching { Native.dlssModeSet(mode) } }
        rateSettings?.loadDlssSharp()?.let { pct -> runCatching { Native.dlssSharpSet(pct) } }
        // Cheats-page state: the build ID is unknown until the host starts (whether downloaded files exist, and their source).
        refreshCheatStatus()
        awaitCheatBuild()
        watchControllers()
    }

    /** The game's view tree: SurfaceView + external-display overlay + gamepad layer + drawer (created only after preparation completes—see the class comment). */
    private fun installGameUi() {
        val frame = FrameLayout(this)
        gameFrame = frame
        val surface = SurfaceView(this)
        surface.holder.addCallback(this)
        frame.addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // Cover the old phone display when the external display takes over (the host no longer draws to it, leaving the previous frame there).
        screenBlank = View(this).apply { setBackgroundColor(android.graphics.Color.BLACK); visibility = View.GONE }
        frame.addView(screenBlank, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // Virtual gamepad drawing layer (android-virtual-pad): above the game image and below the drawer; it does not consume touch events—hit testing and routing happen in the host.
        padView = PadView(this, PrefsStore(this), packPath?.let { File(it) }, packTitleId)
        padView.onMenuTapped = { runOnUiThread { if (drawerOpen) drawerOpen = false else openDrawer() } }   // ☰ button: opens the app's own drawer.
        frame.addView(padView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // the drawer's layer: a ComposeView over the game's surface (the composition needs the activity's owners on the view)
        val compose = ComposeView(this)
        compose.setViewTreeLifecycleOwner(this)
        compose.setViewTreeViewModelStoreOwner(this)
        compose.setViewTreeSavedStateRegistryOwner(this)
        compose.setContent { NxTheme { ProvideAppLocale(locale) { DrawerRoot() } } }
        frame.addView(compose, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        immersive()
        gameUiReady = true
    }

    // ---- External display: the game on the big screen, phone as gamepad ----

    /**
     * External-display container: whether this host can drive a second window, plus the switch and that display's presentation.
     * The capability can only be queried after the host starts (older runtimes lack that entry point); page recreation also comes through here,
     * so external-display mode continues with the new page (the game returns to the phone when the old page is removed, and the new page sends it back out).
     */
    private fun setupExternalDisplay() {
        if (externalDisplay != null) return
        externalSupported = runCatching { Native.frontCaps() }.getOrDefault(0) and Native.FRONT_CAPS_EXTERNAL != 0
        externalDisplay = ExternalDisplay(this, object : ExternalDisplay.Listener {
            override fun surfaceChanged(surface: Surface, width: Int, height: Int) {
                runCatching { Native.externalSurface(surface) }   // Draw the game onto that display.
                setScreenBlank(true)                            // Cover the old phone display.
            }
            override fun surfaceLost() {
                runCatching { Native.externalSurface(null) }      // Display disconnected: return the game to the phone.
                setScreenBlank(false)
            }
        })
        // Has the player enabled this mode? (App preferences are the sole source of truth; only the game page writes this switch, so it lives in the game page's file.)
        externalOn = PrefsStore.game(this).bool(PrefsStore.EXTERNAL_DISPLAY, false)
        if (externalOn && externalSupported) startExternal()
    }

    /** Start looking for an external display: once found, hand its surface to the host (the game moves to the big screen, leaving only the gamepad on the phone). */
    private fun startExternal() {
        externalDisplay?.start()
    }

    /** Stop looking for an external display: the host returns the game to the phone's own display. */
    private fun stopExternal() {
        externalDisplay?.stop()
    }

    /** Is an external display currently connected? (Ask the system in real time so both connection and disconnection are visible.) */
    private fun externalScreenAttached(): Boolean = externalDisplay?.available() == true

    /**
     * The external display has taken over the game: the phone display is stale (the host no longer draws to it), so cover it—
     * only the gamepad remains on the phone, and the player will not think the game is still running there.
     */
    private fun setScreenBlank(on: Boolean) {
        if (::screenBlank.isInitialized) screenBlank.visibility = if (on) View.VISIBLE else View.GONE
    }

    /** Drawer switch: external-display mode (takes effect immediately: switch when a display is connected, and switch back when disconnected). */
    private fun setExternal(on: Boolean) {
        externalOn = on
        PrefsStore.game(this).put(PrefsStore.EXTERNAL_DISPLAY, on)
        if (on) startExternal() else stopExternal()
    }

    // ---- Cheats (run on the host; the app only sends on/off commands) ----

    /** The app's own cheats directory (downloaded files live here: repackaging does not touch it). */
    private fun cheatsDir(): String? {
        val tid = packTitleId ?: return null
        val dir = CheatRepo.dir(filesDir, tid)
        return if (dir.isDirectory) dir.absolutePath else null
    }

    /**
     * Cheats master switch: when on, let the host load this build's cheats file (individual cheats can still be toggled at runtime);
     * when off, the host loads and executes nothing. The switch itself is remembered per game (and applies on the next launch).
     */
    private fun setCheatsMaster(on: Boolean) {
        val s = cheatSettings ?: return
        s.setMaster(on)
        val dir = cheatsDir()
        if (on && dir != null) runCatching { Native.cheatsOpen(dir) } else runCatching { Native.cheatsClose() }
    }

    /** Toggle one cheat: the host changes and records its state (it knows this build's ID and the entry name). */
    private fun setCheat(index: Int, on: Boolean) {
        AppLog.line("cheats: cheat $index -> ${if (on) "on" else "off"}")
        runCatching { Native.cheatsSet(index, on) }
    }

    /**
     * Whether this game's cheats file is on the phone (whether it has been downloaded): the host looks it up by build ID,
     * so look it up here by the same ID.
     */
    private fun cheatFile(): File? {
        val tid = packTitleId ?: return null
        val build = cheatBuild() ?: return null
        return CheatRepo.file(CheatRepo.dir(filesDir, tid), build)
    }

    /**
     * This build's ID (used to name the cheats file): the host knows its build once it has loaded its modules;
     * before that finishes, read the rewriter table in the data package instead (the same BUILD_ID, no need to wait).
     */
    private fun cheatBuild(): String? {
        val fromHost = runCatching { Native.cheatsBuild() }.getOrNull()?.takeIf { it.length >= 16 }
        return fromHost ?: packBuildId()
    }

    /**
     * The main build ID recorded by the data package's rewriter (the first row of the fixups table, the same value the host reads):
     * before the host finishes loading its modules, the app uses this to identify the game's version.
     */
    private fun packBuildId(): String? {
        val pack = packPath ?: return null
        return CheatRepo.buildIdOf(File(pack))
    }

    /**
     * Clear this build's individual cheat switches (stored beside the downloaded file and read by the host at startup):
     * individual switches do not persist across game sessions—each cheat starts disabled whenever the player enters a game.
     *
     * Do this during preparation (before the host starts, when the ID is read from the data package's table).
     */
    private fun clearCheatToggles() {
        val tid = packTitleId ?: return
        val build = packBuildId() ?: return
        val dir = CheatRepo.dir(filesDir, tid)
        if (!dir.isDirectory) return
        if (CheatRepo.clearToggles(dir, build)) {
            AppLog.line("cheats: this session starts with all cheats off ($build)")
        }
    }

    /**
     * The host loads modules on its own thread: it learns its build ID later (the cheats file is named after it).
     * The data package's table already provides the answer (no need to wait); this step merely waits for the host to learn it too, keeping both values aligned.
     */
    private fun awaitCheatBuild() {
        lifecycleScope.launch {
            for (i in 0 until 60) {
                refreshCheatStatus()
                if (runCatching { Native.cheatsBuild() }.getOrNull()?.length?.let { it >= 16 } == true) return@launch
                // Older hosts lack the cheats entry point (calling it throws): no need to keep waiting.
                if (runCatching { Native.cheatsList() }.isFailure) return@launch
                delay(500)
            }
        }
    }

    /** Drawer opened: the host should know its build ID by now (the cheats page needs it to select a file from the library). */
    private fun openDrawer() {
        // Do not stack the two drawers: the assistant drawer gives way (the game keeps running).
        if (agentDrawerOpen) closeAgentDrawer()
        AppLog.line("cheats: the drawer opened")
        drawerOpen = true
        refreshCheatStatus()
    }

    /** Assistant drawer opened: the game keeps running—the assistant needs to watch it, capture frames, and inspect logs; if it stops, there is nothing to see. */
    private fun openAgentDrawer() {
        agentDrawerOpen = true
        drawerOpen = false        // Settings drawer gives way: do not stack the two drawers.
    }

    /** Assistant drawer closed: the game was already running, so this only dismisses the drawer. */
    private fun closeAgentDrawer() {
        agentDrawerOpen = false
    }

    /** Cheats-page state: whether files exist and where they came from (read on game entry, then reread after downloads finish). */
    private fun refreshCheatStatus() {
        var downloaded = false
        var credit = ""
        val file = cheatFile()
        if (file != null) {
            downloaded = file.isFile
            val note = CheatRepo.creditFile(file.parentFile, file.name.removeSuffix(".txt"))
            if (note.isFile) credit = runCatching { note.readText() }.getOrDefault("").trim()
        }
        // Whether downloading is possible: requires the game's title ID (used in the library URL) and this build's ID (used to select the section).
        val canDownload = packTitleId != null && cheatBuild() != null
        cheatStatus = cheatStatus.copy(downloaded = downloaded, credit = credit, canDownload = canDownload)
    }

    /**
     * Download this build's cheats from the community library (requires a network connection): the file goes into the app's own directory,
     * and once downloaded, the host loads the new file (and runs it only if the master switch is on).
     */
    private fun downloadCheats() {
        val tid = packTitleId ?: return
        val build = cheatBuild()
        if (build == null) { cheatStatus = cheatStatus.copy(download = CheatDownload.NO_BUILD); return }
        if (cheatStatus.download == CheatDownload.DOWNLOADING) return
        cheatStatus = cheatStatus.copy(download = CheatDownload.DOWNLOADING)
        AppLog.line("cheats: fetching the library's file of $build for $tid")
        lifecycleScope.launch {
            val dir = CheatRepo.dir(filesDir, tid)
            val result = withContext(Dispatchers.IO) { CheatRepo.download(tid, build, dir) }
            result.fold(
                onSuccess = {
                    val credit = runCatching { CheatRepo.creditFile(dir, build).readText() }.getOrDefault("")
                    AppLog.line("cheats: $build downloaded (${it.length()} bytes) from $credit")
                },
                onFailure = { AppLog.line("[RED] cheats: the download failed: ${it.message}") },
            )
            if (result.isSuccess && cheatSettings?.master() == true) {
                runCatching { Native.cheatsOpen(dir.absolutePath) }
            }
            refreshCheatStatus()
            val state = if (result.isSuccess) CheatDownload.DONE
            else when (result.exceptionOrNull()) {
                is CheatRepo.NoSuchBuild -> CheatDownload.NO_BUILD
                is CheatRepo.NothingUsable -> CheatDownload.NO_USABLE
                else -> CheatDownload.FAILED
            }
            cheatStatus = cheatStatus.copy(download = state)
        }
    }

    // ---- Performance HUD switches and fields (app preferences, the sole source of truth) ----

    private fun saveHudStats(on: Boolean) { hudStats = on; PrefsStore.game(this).put(PrefsStore.HUD_STATS, on) }
    private fun saveHudDevice(on: Boolean) { hudDevice = on; PrefsStore.game(this).put(PrefsStore.HUD_DEVICE, on) }
    private fun saveHudFields(fields: Set<HudField>) {
        hudFields = fields
        PrefsStore.game(this).put(PrefsStore.HUD_FIELDS, HudField.keys(fields))
    }
    private fun saveHudFahrenheit(on: Boolean) { hudFahrenheit = on; PrefsStore.game(this).put(PrefsStore.HUD_TEMP_F, on) }

    /**
     * Frame-rate mode: app preferences are the sole source of truth (stored per game), while the host's copy is runtime-only—
     * pin a rate (60/40/30) or let it adapt freely (0), effective immediately (perf_android.c's fps_pin is reread every 30 frames).
     */
    private fun saveRatePin(pin: RatePin) {
        rateSettings?.save(pin)
        runCatching { Native.perfPinSet(pin.fps) }
    }

    /** GPU clock: app preferences are stored per game, and the running copy takes effect immediately (the host rereads it every 60 presents). */
    private fun saveGpuTurbo(mode: String) {
        rateSettings?.saveTurbo(mode)
        runCatching { Native.gpuTurboSet(mode) }
    }

    /** DLSS upscaler mode: stored per game, applied immediately to the running host. */
    private fun saveDlssMode(mode: String) {
        rateSettings?.saveDlssMode(mode)
        runCatching { Native.dlssModeSet(mode) }
    }

    /** DLSS sharpness (0..100): stored per game, applied immediately to the running host. */
    private fun saveDlssSharp(pct: Int) {
        rateSettings?.saveDlssSharp(pct)
        runCatching { Native.dlssSharpSet(pct) }
    }

    /** The host's current motion-control switches (bit 1 = motion controls on, bit 2 = preserve flick direction): the host is the sole source of truth. */
    private fun motionState(): Int =
        runCatching { Native.motionGet() }.getOrDefault(0)

    /** Drawer controls page: the two motion-aiming switches (sent immediately, saved along the way, and retained for the next launch). */
    private fun saveMotion(on: Boolean, raw: Boolean) {
        motionSettings?.save(MotionKnobs(on, raw))
        runCatching { Native.motionSet(on, raw) }
    }

    /**
     * Upstream notifications from the host (front_player.c's dm_app_notice): the host knows nothing about the drawer; it only reports what happened.
     * 1 = the player tapped ☰ (a tap, not a drag) → toggle the drawer; 2 = the host opened its own panel (text entry/layout editor/save picker)
     * → close the drawer so the panel is drawn over the game image without being covered; 3 = the game requests text → the app asks the player using the system IME.
     * Notifications may come from any host thread (touch on the main thread, text entry on the game thread); state is changed only on the main thread.
     */
    fun onHostNotice(what: Int) {
        runOnUiThread {
            when (what) {
                1 -> if (drawerOpen) drawerOpen = false else openDrawer()
                2 -> drawerOpen = false
                3 -> textReq = readTextRequest()
            }
        }
    }

    /** What the game wants to ask (pending on the host, waiting for the app's answer). */
    private fun readTextRequest(): TextReq? = runCatching {
        val o = JSONObject(Native.textRequest())
        TextReq(o.optString("title"), o.optString("text"), o.optInt("max", 0))
    }.getOrNull()

    /** The player's answer: text goes back to the host, and the game thread continues. */
    private fun submitText(ok: Boolean, text: String) {
        textReq = null
        runCatching { Native.textResult(ok, text) }
    }

    // ---- Layout editor (the app's own panel): the game waits, and the editor owns touch input ----

    private fun openEditor() {
        drawerOpen = false
        editorOpen = true
        padView.openEditor()
        runCatching { Native.hold(true) }   // The game waits first (the clock stops and audio goes quiet).
    }

    /** Close the editor: changes have already been saved (on drag release, or when the size dialog is confirmed); this is just cleanup. */
    private fun closeEditor() {
        editorOpen = false
        padView.closeEditor()
        runCatching { Native.hold(false) }
    }

    /** Restore the default layout: controls return to the positions and sizes defined by the layout (saved in the data package's settings.txt). */
    private fun resetPadLayout() {
        padView.resetControls()
    }

    /** the drawer's tree: the HUD, the panel, and the paused overlay (the surface keeps presenting through it) */
    @Composable
    private fun DrawerRoot() {
        // Gamepads: connected devices and their current input (for the hub panel).
        val padDevices by GamepadScan.devices.collectAsState()
        Box(Modifier.fillMaxSize()) {
            if (paused) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null) { paused = false; Native.lifecycle(1) },
                    contentAlignment = Alignment.Center,
                ) { Text(locale.str(R.string.drawer_paused_overlay), color = Color.White,
                    style = MaterialTheme.typography.titleLarge) }
            }
            // Performance HUD: drawn above the game image (the app draws it itself; the host no longer draws into the image); top center, avoiding the notch and cutout.
            // It is ordered before the drawer: the drawer is the foreground panel, and the HUD belongs below it—otherwise the readings would appear on top of the drawer.
            HudOverlay(
                enabled = hudStats,
                deviceLine = hudDevice,
                fields = hudFields,
                fahrenheit = hudFahrenheit,
                engineLabel = { fgSettings?.load()?.takeIf { it.on }?.let { "LSFG ${it.mult}x" } },
                chargingText = locale.str(R.string.hud_charging),
                packPath = packPath,
                modifier = Modifier.align(Alignment.TopCenter).displayCutoutPadding().padding(top = 8.dp),
            )
            // Assistant badge: a small vertical handle centered on the right edge; tapping it slides out the assistant drawer.
            // It is ordered before the settings drawer—when that drawer is open, its scrim covers the badge.
            // Players can hide it in settings (the handle is an overlay on the image, which should show only the game).
            if (agentBadge && !agentDrawerOpen) {
                AgentEdgeBadge(
                    onClick = { openAgentDrawer() },
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
            GameDrawer(
                paused = paused,
                open = drawerOpen,
                onOpenChange = { if (it) openDrawer() else drawerOpen = false },
                settings = fgSettings,
                onRatePin = { saveRatePin(it) },
                onGpuTurbo = { saveGpuTurbo(it) },
                onDlssMode = { saveDlssMode(it) },
                onDlssSharp = { saveDlssSharp(it) },
                motion = { motionState() },
                motionHasGyro = hasGyroscope(this@GameActivity),
                onMotion = { on, raw -> saveMotion(on, raw) },
                padShown = { padView.shown },
                onPadShown = { padView.shown = it },
                padOpacity = { padView.opacity },
                onPadOpacity = { padView.opacity = it },
                padStyle = { padView.style },
                onPadStyle = { padView.style = it },
                hudStats = { hudStats },
                onHudStats = { saveHudStats(it) },
                hudDevice = { hudDevice },
                onHudDevice = { saveHudDevice(it) },
                hudFields = { hudFields },
                onHudFields = { saveHudFields(it) },
                hudFahrenheit = { hudFahrenheit },
                onHudFahrenheit = { saveHudFahrenheit(it) },
                // The driver this game runs with: its env.txt row names an installed one; no row is the device's own
                driver = {
                    val named = packPath?.let { p ->
                        runCatching { PackEnvStore.current(File(p)).second }.getOrNull()
                    }
                    val appDefault = if (named == null) {
                        PrefsStore(this@GameActivity).str(PrefsStore.DEFAULT_DRIVER)
                            .takeIf { it.isNotBlank() && File(it).isFile }
                    } else null
                    val effective = named ?: appDefault
                    if (effective.isNullOrBlank()) locale.str(R.string.driver_system_default)
                    else runCatching { Drivers.list(this@GameActivity) }.getOrDefault(emptyList())
                        .firstOrNull { it.library.absolutePath == effective }?.label ?: File(effective).name
                },
                // Player assignments: which gamepad is which player in this game (stores gamepad fingerprints).
                pads = { GamepadScan.devices.value },
                players = { padPlayers?.load() ?: PadAssignment() },
                onPlayers = { assignment ->
                    padPlayers?.save(assignment)
                    pushPadMapping()   // Push the new table to the host immediately: changing players immediately changes who the game sees.
                    updatePadVisibility()   // Player 1 is free, so the virtual buttons return (they are player 1's gamepad).
                },
                onLayoutEditor = { openEditor() },
                onResetPadLayout = { resetPadLayout() },
                // External display: the game on the big screen, phone as gamepad.
                externalSupported = { externalSupported },
                externalOn = { externalOn },
                externalAvailable = { externalScreenAttached() },
                onExternal = { setExternal(it) },
                // Cheats: master switch and individual switches (loaded, run, and recorded on the host).
                cheatsMaster = { cheatSettings?.master() == true },
                onCheatsMaster = { setCheatsMaster(it) },
                onCheatToggle = { i, on -> setCheat(i, on) },
                // Cheats files: downloaded from the community library (that row) or imported by the player; this page only shows status.
                cheatStatus = { cheatStatus },
                onCheatsDownload = { downloadCheats() },
                // Pause/resume: stop/start the game in place without closing the drawer—players can adjust settings while paused.
                onPauseGame = {
                    paused = true
                    Native.lifecycle(0)
                },
                onResumeGame = {
                    paused = false
                    Native.lifecycle(1)
                },
                onExit = {
                    drawerOpen = false
                    endProcess()
                },
            )
            // Assistant side drawer: slides in from the right (the same one as on the home screen); the game keeps running while it is open.
            // Do not compose it before its first opening: it enters the composition only after the badge is tapped, then remains there.
            LaunchedEffect(agentDrawerOpen) { if (agentDrawerOpen) agentEverOpened = true }
            if (agentEverOpened && agentGate.enabled) {
                AgentDrawerHost(
                    open = agentDrawerOpen,
                    conversation = agentConversation,
                    chips = listOf(
                        R.string.agent_chip_game_crash,
                        R.string.agent_chip_game_fps,
                        R.string.agent_chip_game_build,
                    ),
                    haze = null,   // The game image is a SurfaceView, so frosted glass cannot blur it: use the glass effect's fallback background color.
                    onCollapse = { closeAgentDrawer() },
                    onExpand = {},
                    onOpenSettings = {},
                    onExportGamespec = { packTitleId?.let { exportGamespec(it) } },
                )
            }
            // Layout editor: the app's own panel, drawn over the game image (the game waits first).
            if (editorOpen) {
                PadEditor(
                    controls = { padView.controls() },
                    onDrag = { c, cx, cy -> padView.moveControl(c, cx, cy) },
                    onDrop = { c, cx, cy -> padView.dropControl(c, cx, cy) },
                    onSizePreview = { c, s -> padView.previewSize(c, s) },
                    onSizeCommit = { c, s -> padView.commitSize(c, s) },
                    onSizeCancel = { c -> padView.cancelPreview(c) },
                    onLongPress = { c -> padView.hideControl(c) },   // Long press: hide it.
                    onShow = { c -> padView.showControl(c) },        // Tap the ghost: bring it back.
                    onDone = { closeEditor() },
                )
            }
            // Game text input: the system IME (the host suspends the game while waiting).
            textReq?.let { req ->
                key(req.title + req.text) {
                    TextPrompt(req.title, req.text, req.max,
                        onOk = { submitText(true, it) },
                        onCancel = { submitText(false, "") })
                }
            }
        }
    }

    // ---- the surface: the window passes over owned, and dropping it destroys the swapchain before it returns ----
    override fun surfaceCreated(h: SurfaceHolder) { Native.setSurface(h.surface); padView.fetchLayout() }
    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) { Native.setSurface(h.surface); padView.fetchLayout() }
    override fun surfaceDestroyed(h: SurfaceHolder) = Native.setSurface(null)

    // ---- input: the touches are the app's now (it works out what they hit); the keys go to the host ----
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!gameUiReady) return true   // During Loading: no gamepad yet, so consume touch events locally.
        if (editorOpen) return true   // Editor open: touch input belongs to the editor.
        padView.onTouch(e)
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (!gameUiReady) return super.onGenericMotionEvent(e)   // During Loading: the host has not loaded yet, so do not touch it.
        noteController(e.source, e.deviceId)   // Gamepad moved: it counts as "in use" (the virtual gamepad gives way when player 1 is occupied).
        Native.motion(e.source, e.deviceId, e.action, IntArray(0), FloatArray(0), FloatArray(0), axes(e))
        return true
    }

    private fun axes(e: MotionEvent): FloatArray = PadAxes.read(e)

    /**
     * everything is consumed here (as the NativeActivity's queue did) — except the volume keys, which belong to
     * Android (the game's audio is in the media volume group, so the system's volume bar is the game's volume).
     * Back goes to the frontmost thing:
     * the drawer closes it, the host's own panel (text entry, layout editor, save picker) steps back in it
     * (dm_menu_state: -1 closed, else a panel is up), and with nothing up Back opens the drawer.
     * The same is true while the game is paused: the pause overlay consumes all touch input (the menu button cannot be tapped), so Back is the only way to open the drawer then.
     */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (!gameUiReady) {   // During Loading: Back is intercepted (no navigation back), and the other keys have nowhere to go (the host has not loaded yet).
            return forwardsKeyToGame(e.keyCode)
        }
        if (!forwardsKeyToGame(e.keyCode)) return false   // Volume keys: handled by the system; neither the game nor the host is involved.
        // While the assistant drawer is open, keys belong to the text field: the Chinese IME's Delete key arrives as a key event,
        // and diverting it here prevents deletion (the English IME uses deleteSurroundingText, so it is unaffected).
        // Keys do not reach the game either—the player is typing, not playing.
        if (agentDrawerOpen) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_DOWN) {
                closeAgentDrawer()
            }
            return super.dispatchKeyEvent(e)   // Send to the focused text field.
        }
        // While the game's text field is open, editing keys (Delete, cursor movement) also belong to the text field—
        // the Chinese IME's Delete key arrives as a key event and cannot delete if forwarded to the host.
        // Back still goes to the host: it created that dialog and manages it itself.
        if (textReq != null && e.keyCode != KeyEvent.KEYCODE_BACK) {
            return super.dispatchKeyEvent(e)
        }
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_DOWN) {
                val hostPanel = !drawerOpen && hostPanelUp()   // When the drawer is in front, Back belongs to it.
                when {
                    editorOpen -> closeEditor()   // Editor: Back closes it (changes were saved long ago).
                    drawerOpen -> drawerOpen = false
                    hostPanel -> Native.key(e.deviceId, e.source, e.keyCode, e.action, e.metaState, e.repeatCount)   // Step the host's panel back one level.
                    else -> openDrawer()
                }
            }
            return true   // Send Back to the host only while its panel is open.
        }
        if (e.action == KeyEvent.ACTION_DOWN || e.action == KeyEvent.ACTION_UP) {
            noteController(e.source, e.deviceId)   // Gamepad button pressed: it counts as "in use" (the virtual gamepad gives way when player 1 is occupied).
            // If the host supports scan codes (the newer runtime), use that entry point; older runtimes only have the old one.
            // Scan codes indicate position (the default mapping table uses them); without them, all face buttons would fall back to Android's names — so
            // use "actually cannot send" as the criterion here, not the flag above: even if the flag is missing, try the scan-code entry point first.
            if (scanSupported) {
                try {
                    Native.keyScan(e.deviceId, e.source, e.keyCode, e.scanCode, e.action, e.metaState, e.repeatCount)
                } catch (t: Throwable) {
                    scanSupported = false   // Older runtime: that entry point is unavailable.
                    Native.key(e.deviceId, e.source, e.keyCode, e.action, e.metaState, e.repeatCount)
                }
            } else {
                Native.key(e.deviceId, e.source, e.keyCode, e.action, e.metaState, e.repeatCount)
            }
        }
        return true
    }

    /** Is the host's own panel open? (text entry, layout editor, save picker; dm_menu_state: -1 means closed). */
    private fun hostPanelUp(): Boolean =
        runCatching { Native.menuState().substringBefore(' ').toIntOrNull() ?: -1 }.getOrDefault(-1) != -1

    // ---- lifecycle: the same dance as the NativeActivity's callbacks ----
    override fun onResume() {
        super.onResume()
        // Page state visible to the assistant: the game page has the final say while in the foreground (which session this is and which parameters it runs with).
        pageState.setGame(gamePageState())
        if (!gameUiReady) return   // During Loading: neither the host nor gamepads are ready.
        Native.lifecycle(1)
        padView.fetchLayout()
        // The player may have just edited gamepad profiles on the home screen: reload them, then push them to the host.
        if (::padController.isInitialized) {
            padController.reload()
            pushPadMapping()
        }
        pushGameMode()
    }

    /**
     * Android game mode: push the system-provided mode (performance / standard) to the host, which adjusts its pacing strategy accordingly
     * (in performance mode, the game's own timing takes precedence). Query on every resume — the player can change the mode in system settings while on the game page
     * (upstream #294: the mode may change while the game is in the background).
     */
    private fun pushGameMode() {
        val mode = GameMode.forward(systemGameMode(), packGraphics())
        runCatching { Native.perfGameMode(mode) }
    }

    /** The system's current mode (2 = performance, 1 = standard, -1 = unsupported; 0 if the service is unavailable). */
    private fun systemGameMode(): Int {
        if (Build.VERSION.SDK_INT < 31) return 0   // GameManager is Android 12 and later
        val gm = getSystemService(GameManager::class.java) ?: return 0
        return runCatching { gm.gameMode }.getOrDefault(0)
    }

    /** This game's graphics API (the package manifest's graphics field): only what the host draws itself is governed by the host's pacing strategy. */
    private fun packGraphics(): String {
        val pack = packPath ?: return ""
        return runCatching {
            LibraryFileScanner.portFromPack(File(pack))?.graphics ?: ""
        }.getOrDefault("")
    }

    /**
     * Export this session's playthrough archive: run the packager in the environment, put the zip in the downloads directory, then send the player to the issue-reporting page.
     *
     * Players use this package when reporting issues (attaching it themselves in the form). The archive itself is untouched—an export is a snapshot, and logging can continue afterward.
     */
    private fun exportGamespec(titleId: String) {
        lifecycleScope.launch {
            val result = exporter.export(this@GameActivity, titleId)
            result.onSuccess { target ->
                toast(locale.str(R.string.agent_gamespec_exported, target.name))
                openGamespecIssue(this@GameActivity)
            }.onFailure {
                toast(locale.str(R.string.agent_gamespec_export_failed, it.message.orEmpty()))
            }
        }
    }

    /** The phone's language changed (configChanges holds it): the app's words are read again */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        locale.configurationChanged()
    }    override fun onPause() { super.onPause(); if (gameUiReady) Native.lifecycle(0) }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
        if (gameUiReady) Native.lifecycle(if (hasFocus) 2 else 3)
    }

    override fun onDestroy() {
        // This game session is gone: the page state seen by the assistant returns to the main screen.
        pageState.setGame(null)
        ctrlListener?.let { runCatching { inputManager.unregisterInputDeviceListener(it) } }
        ctrlListener = null
        externalDisplay?.stop()   // External display: dismiss it and return the host to the phone as well.
        super.onDestroy()
    }


    /**
     * This page is gone, and the process goes with it: the host can run only once per process (see the class comment).
     * The process must also end when the game fails to start—ending only the page would leave a "process without a game" ghost,
     * and the library would think the game is still running (tapping "Run" would try to return to a page that no longer exists).
     */
    private fun endProcess() {
        finish()
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 300)
    }
}
