package com.nx.android

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.nx.android.app.GameShortcuts
import com.nx.android.appstate.LibraryOperationCoordinator
import com.nx.android.appstate.UpdateState
import com.nx.android.appstate.porting.PortCompletionCoordinator
import com.nx.android.data.firmware.FirmwareRepository
import com.nx.android.agent.runtime.GamespecExporter
import com.nx.android.agent.runtime.openGamespecIssue
import com.nx.android.domain.drivers.DriverRepository
import com.nx.android.domain.environment.EnvironmentSetup
import com.nx.android.game.GameActivity
import dagger.hilt.android.AndroidEntryPoint
import com.nx.android.domain.porting.PortPhase
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import androidx.activity.compose.setContent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.nx.android.R
import com.nx.android.agent.runtime.AgentEngineStore
import com.nx.android.agent.runtime.AgentGate
import com.nx.android.agent.runtime.AgentInstaller
import com.nx.android.agent.runtime.AgentSetup
import com.nx.android.agent.ui.AgentConversationState
import com.nx.android.appstate.LibraryState
import com.nx.android.appstate.EnvBuildState
import com.nx.android.appstate.EnvCheckState
import com.nx.android.appstate.OnboardingState
import com.nx.android.appstate.PageStateStore
import com.nx.android.appstate.PlayerState
import com.nx.android.appstate.PortState
import com.nx.android.data.AppLocale
import com.nx.android.data.AppLog
import com.nx.android.data.AppVersion
import com.nx.android.data.CheatRepo
import com.nx.android.data.GameLog
import com.nx.android.data.Gamespec
import com.nx.android.data.LogBundle
import com.nx.android.data.Player
import com.nx.android.data.PrefsStore
import com.nx.android.data.porting.BuildSessionRepository
import com.nx.android.core.storage.AppPaths
import androidx.core.content.FileProvider
import com.nx.android.data.library.LibraryFileScanner
import com.nx.android.domain.GameIdentity
import com.nx.android.domain.LaunchDecision
import com.nx.android.domain.LibraryLogic
import com.nx.android.domain.Ported
import androidx.compose.runtime.snapshotFlow
import com.nx.android.app.AppActions
import com.nx.android.app.AppRoot
import com.nx.android.app.CrashReport
import com.nx.android.input.GamepadScan
import com.nx.android.input.PadCalibration
import com.nx.android.input.PadMapping
import com.nx.android.input.PadTestInput
import com.nx.android.input.ui.PadCenterController
import com.nx.android.input.ui.PadLayoutHold
import com.nx.android.input.ui.PadLayoutPrompt
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.core.ui.ProvideAppLocale
import com.nx.android.core.ui.nav.NavEdge
import com.nx.android.core.ui.nav.NavKey
import com.nx.android.core.ui.nav.NavKeys
import com.nx.android.core.ui.nav.UiInput
import com.nx.android.core.ui.theme.NxTheme
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The shell: it owns what only an activity can own — the storage permission, the system pickers — and puts
 * the screen up. Hilt supplies long-lived dependencies; screens receive state holders
 * and action lambdas, never this activity.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var portCompletionCoordinator: PortCompletionCoordinator

    companion object {
        const val EXTRA_TAB = "tab"   // the notification's tap lands on the builds page
        const val EXTRA_BUILD_ID = "buildId"

        /** A D-pad direction counts only when the hat is fully deflected (the hat is -1/0/1, so its threshold is lower than the joystick's). */
        const val HAT_THRESHOLD = 0.5f

        private val LAYOUT_PROMPT_STEPS = intArrayOf(
            PadMapping.Face.TOP,
            PadMapping.Face.RIGHT,
            PadMapping.Face.BOTTOM,
            PadMapping.Face.LEFT,
        )
        private const val LAYOUT_PROMPT_HOLD_MS = 1_000L

        /** SIGKILL: the game process killed by the App itself during shutdown (a normal exit, not a crash). */
        private const val SIGNALED_KILL = 9
        /** SIGTERM: a polite termination request (the host exits cleanly with 0 on its own, not as a crash). */
        private const val SIGNALED_TERM = 15
        /** Exit code reserved by the host for the game's own fatal Break (hle_svc.c): an error is shown on screen, and the player needs to know. */
        private const val EXIT_GAME_FATAL = 42
    }

    @Inject lateinit var locale: AppLocale
    @Inject lateinit var prefs: PrefsStore
    @Inject lateinit var library: LibraryState
    @Inject lateinit var player: PlayerState
    @Inject lateinit var operations: LibraryOperationCoordinator
    @Inject lateinit var port: PortState
    @Inject lateinit var buildSessions: BuildSessionRepository
    @Inject lateinit var paths: AppPaths
    @Inject lateinit var onboarding: OnboardingState
    @Inject lateinit var environmentSetup: EnvironmentSetup
    @Inject lateinit var drivers: DriverRepository
    @Inject lateinit var firmwareRepo: FirmwareRepository
    @Inject lateinit var envCheck: EnvCheckState
    @Inject lateinit var envBuild: EnvBuildState
    @Inject lateinit var update: UpdateState
    @Inject lateinit var agentEngine: AgentEngineStore
    @Inject lateinit var agentSetup: AgentSetup
    @Inject lateinit var agentGate: AgentGate
    @Inject lateinit var agentInstaller: AgentInstaller
    /** Export a case history: the packager runs in the environment. */
    @Inject lateinit var exporter: GamespecExporter
    /** Assistant session: one for the entire App—the home drawer, portrait chat page, and in-game drawer all view it. */
    @Inject lateinit var agentConversation: AgentConversationState
    /** Page state snapshot: the assistant reads this to find out which game the player is currently playing. */
    @Inject lateinit var pageState: PageStateStore

    /** UI language: the source of toast text and the sharing panel title. */
    /** Which tab the screen opens on (the notification's tap says the builds page) */
    var launchTab = 0
    private var launchBuildId by mutableStateOf("")

    /** Controller center (entry in the home top bar): profiles are shared with the game in the same file. */
    private val padController by lazy { PadCenterController.forContext(this) }

    /** Cheats imported or cleared: when this count changes, the row in Settings is redrawn. */
    private var cheatsChanged by mutableStateOf(0)

    /** Is the controller center open on the home screen? (While open, controller buttons go only to the oscilloscope and key capture, not to the library page.)
     *  This is the **only** copy: both the dispatch layer (dispatchKeyEvent) and the page read it. */
    var padCenterOpen by mutableStateOf(false)

    private data class PendingLaunch(val ported: Ported, val name: String, val rebuild: Boolean)
    private var pendingLaunch by mutableStateOf<PendingLaunch?>(null)
    private var layoutPromptDevice by mutableStateOf<GamepadScan.Info?>(null)
    private var layoutPromptStep by mutableStateOf(0)
    /** The four codes the question has been given, in its order (top, right, bottom, left); 0 until that point is pressed. */
    private var layoutPromptScans = IntArray(4)
    private var layoutPromptKeys = IntArray(4)
    private var layoutPromptHoldAction: PadLayoutHold? = null
    private var layoutPromptHoldJob: Job? = null
    private var layoutPromptDismissDeviceId = -1
    private var layoutPromptDismissKeyCode = 0
    private var layoutPromptDismissScanCode = 0
    // The question was asked from the gamepad centre: there is no launch behind it, and answering returns there.
    private var layoutPromptFromCenter = false

    /** The assistant's full chat page is open (the portrait one)? The one copy: AppRoot's entry writes it,
     *  the orientation collector in onCreate reads it. The side panel does not count — it is landscape. */
    private var agentFullOpen by mutableStateOf(false)

    /** The first-launch Vulkan driver notice: the launch it holds waits while the player reads it. */
    private var driverNoticeLaunch by mutableStateOf<PendingLaunch?>(null)
    /** A request for AppRoot to open the driver page (the notice's own button). */
    private var driverPageRequest by mutableStateOf(false)

    /** Edge states for the joystick and D-pad hat: emit once when fully deflected, and reset only when centered. */
    private val hatEdge = NavEdge(HAT_THRESHOLD)
    private val stickEdge = NavEdge()

    /** The last game crashed: the dialog offers three options (Rebuild / Port again / Feedback). */
    private var crash by mutableStateOf<CrashReport?>(null)

    /** The last game ran on the device driver instead of the one its pack names: tell the player, not just the log */
    private var driverFallback by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Full-screen immersive mode: content fills the entire screen and the system bars are hidden (pull down to reveal them temporarily).
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        onboarding.storageOk = storageGranted()
        onboarding.batteryOk = batteryUnrestricted()
        GamepadScan.start(this)   // The controller entry in the top bar needs to know how many controllers are connected.
        launchTab = intent?.getIntExtra(EXTRA_TAB, 0) ?: 0
        launchBuildId = intent?.getStringExtra(EXTRA_BUILD_ID).orEmpty()
        if (!prefs.bool(PrefsStore.OB_COMPLETED)) onboarding.open()
        AppLog.init(this)
        port.attach()   // a port the system killed shows up as interrupted
        port.history.filter { !it.legacy && it.phase in setOf(PortPhase.DONE, PortPhase.FAILED, PortPhase.CANCELLED, PortPhase.INTERRUPTED) }
            .forEach(portCompletionCoordinator::complete)
        if (port.phase == PortPhase.INTERRUPTED)
            port.history.firstOrNull { it.phase == PortPhase.INTERRUPTED }?.let(portCompletionCoordinator::complete)
        // A game is running: its page is above the library page in this task—bring it to the front before drawing the library page (which is drawn below it,
        // invisible to the player but already there when the game ends). On cold start, check the process once: if `:play` is alive, bring the game page back to the front.
        if (isLauncherEntry(intent) && player.processAlive(this)) GameActivity.resume(this)
        // Desktop shortcut click (the cold-start case): uses the same entry point as a library card.
        if (intent?.action == GameShortcuts.ACTION) {
            intent.getStringExtra(GameShortcuts.EXTRA_TITLE_ID)?.let { onShortcut(it) }
        }
        setContent {
            AppRoot(prefs, locale, port, library, onboarding, drivers, environmentSetup, actions,
                launchTab, launchBuildId, padController, agentSetup, agentConversation, pageState,
                agentGate = agentGate,
        onInstallAgent = { agentInstaller.install() },
                padCenterOpen = padCenterOpen, onPadCenter = { padCenterOpen = it },
                onLayoutAgain = { replaceLayoutPrompt(it) },
                agentFullOpen = agentFullOpen, onAgentFull = { agentFullOpen = it },
                crash = crash, onCrashHandled = { crash = null },
                driverFallback = driverFallback, onDriverFallbackHandled = { driverFallback = null },
                onExportGamespec = { titleId -> exportGamespec(titleId) },
                openDriverPage = driverPageRequest,
                onDriverPageOpened = { driverPageRequest = false })
            driverNoticeLaunch?.let { launch ->
                NxTheme {
                    ProvideAppLocale(locale) {
                        AlertDialog(
                            onDismissRequest = { answerDriverNotice(launch, openDriverPage = false) },
                            title = { Text(stringResource(R.string.driver_notice_title), fontWeight = FontWeight.Bold) },
                            text = { Text(stringResource(R.string.driver_notice_body)) },
                            confirmButton = {
                                TextButton(onClick = { answerDriverNotice(launch, openDriverPage = false) }) {
                                    Text(stringResource(R.string.driver_notice_ok), color = NxPalette.Building)
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { answerDriverNotice(launch, openDriverPage = true) }) {
                                    Text(stringResource(R.string.driver_notice_open))
                                }
                            },
                        )
                    }
                }
            }
            layoutPromptDevice?.let { device ->
                NxTheme {
                    ProvideAppLocale(locale) {
                        PadLayoutPrompt(
                            device = device,
                            step = layoutPromptStep,
                            isLast = GamepadScan.devices.value.none {
                                it.id != device.id && padController.needsLayoutConfirmation(it)
                            },
                            onConfirm = { confirmPadLayout(device) },
                            onCancel = ::cancelLayoutPrompt,
                            fromCenter = layoutPromptFromCenter,
                        )
                    }
                }
            }
        }
        // The chat page is portrait: while it is open the screen turns; closed, the sensor landscape lock
        // returns. orientation sits in the manifest's configChanges, so this only re-lays the tree out —
        // no page is rebuilt, nothing restarts.
        lifecycleScope.launch {
            snapshotFlow { agentFullOpen }.collect { open ->
                requestedOrientation =
                    if (open) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
        // the assistant's own facts (the engine that is installed, the models that are configured)
        Thread {
            agentSetup.refresh()
        }.start()
        // The app brought another environment: it is built again, with a progress the player can see.
        // It happens here, at the app's start, before any port: a port that is running is never interrupted.
        envBuild.startIfNeeded()
        lifecycleScope.launch { drivers.refresh() }
        // Is there a new version? Check once on cold start and skip quietly if unavailable (skip the first launch until onboarding is complete).
        // It starts its own thread (coroutine), so it does not compete with the tool refresh above: a problem there (an uncaught exception will
        // kill the entire process) must not take this check down with it.
        if (prefs.bool(PrefsStore.OB_COMPLETED)) update.checkQuietly()
    }

    /** The screens' way back to the activity's own privileges: the actions they may ask for, nothing else */
    private val actions = AppActions(
        onAskStorage = { askStorage() },
        onAskBattery = { askBattery() },
        storageOk = { onboarding.storageOk },
        onSetKeys = { prefs.writeKeys(it); envCheck.refresh() },
        onStartPort = { file, cfg ->
            // Without the "All files access" permission, game files cannot be read (this permission is lost after reinstalling the App). Porting would fail halfway through the Python stack, so make this clear up front.
            if (port.running) {
                toast(locale.str(R.string.runtime_busy))
            } else if (file.canRead()) {
                // The install location follows this game's data package: if it is on a removable card, the new package is created there (the copy in internal storage stays put).
                val packDir = library.packDirOf(file)?.absolutePath
                PortService.start(this, file.absolutePath, prefs.keys,
                                  cfg.touch, cfg.fps60, cfg.experimental, cfg.aliasHeadroom,
                                  cfg.sharedFont, firmwareRepo.folder ?: "", cfg.mtReplay, packDir, cfg.lowMem,
                                  cfg.allowDamaged)
            } else {
                toast(locale.str(R.string.builds_needs_storage)); askStorage()
            }
        },
        onCancelPort = { PortService.cancel(this) },
        onRun = { pack, name -> runGate(pack, name) },
        // "Try it now" after a case is fixed: find that game by title ID and use the same entry point.
        onRunByTitleId = { titleId ->
            val ported = library.games.firstOrNull { it.titleId.equals(titleId, ignoreCase = true) }?.pack
            if (ported == null) toast(locale.str(R.string.lib_artifact_missing))
            else runGate(ported.pack, ported.name)
        },
        // "Rebuild" after a crash: rebuild the runtime and launch the game again (through the same door).
        onRunRebuild = { pack, name -> runGate(pack, name, rebuild = true) },
        onSendToDesktop = { e ->
            val ported = e.pack
            if (ported == null) toast(locale.str(R.string.lib_artifact_missing))
            else if (GameShortcuts.request(this, ported, e.label)) {
                toast(locale.str(R.string.shortcut_added))
            } else toast(locale.str(R.string.shortcut_unsupported))
        },
        onToast = { toast(it) },
        version = { versionName() },
        keys = { prefs.keys },
        // Firmware: one device-wide copy, imported from a zip and extracted to the App's private directory (optional).
        // The name comes from the envCheck state: this row changes immediately after an import or clear (an ordinary prefs read does not refresh the UI).
        firmware = { envCheck.firmwareName },
        onImportFirmware = { zip -> importFirmware(zip) },
        // Cheats: community Atmosphère files imported by the player as a zip (not bundled with the App).
        cheatGames = { cheatGames() },
        cheatFiles = { cheatFiles() },
        onImportCheats = { zip -> importCheats(zip) },
        onClearCheats = { clearCheats() },
        // Game profiles: profile packages imported by the player (the App does not bundle profiles); the imported copy is in the App's private directory.
        onImportProfiles = { zip -> importProfiles(zip) },
        onClearFirmware = {
            firmwareRepo.clear()
            envCheck.refresh()   // the chip's colour follows it at once
            toast(locale.str(R.string.fw_cleared))
        },
        // Whether the file manager can see the App's private directory (runtime files, saves, logs). The document provider reads this setting itself.
        fileProvider = { prefs.bool(PrefsStore.FILE_PROVIDER, true) },
        onSetFileProvider = { on -> prefs.put(PrefsStore.FILE_PROVIDER, on) },
        // The save root is the one folder the guest and the library panel use; no copy, no fallback.
        saveRoot = { prefs.saveRoot },
        onSetSaveRoot = { path ->
            val folder = java.io.File(path)
            if (folder.isDirectory && folder.canWrite()) {
                prefs.writeSaveRoot(folder.path)
                toast(locale.str(R.string.save_root_set))
            } else {
                toast(locale.str(R.string.save_root_invalid))
            }
        },
        onResetSaveRoot = {
            prefs.clearSaveRoot()
            toast(locale.str(R.string.save_root_reset))
        },
        onShareBuildLog = { id ->
            lifecycleScope.launch {
                val session = port.history.firstOrNull { it.id == id }
                when {
                    session == null || !session.logAvailable -> toast(locale.str(R.string.builds_log_unavailable))
                    buildSessions.logLength(id) == 0L -> toast(locale.str(R.string.builds_log_empty))
                    else -> {
                        val safeName = BuildSessionRepository.safeName(session.game)
                        val log = buildSessions.logFile(id)
                        val zip = withContext(Dispatchers.IO) {
                            LogBundle.build(this@MainActivity, paths.work,
                                listOfNotNull(log?.let { "$safeName-${id.take(8)}.log" to it }),
                                bundleDir(), "$safeName-${id.take(8)}")
                        }
                        shareBundle(zip, R.string.builds_log_share, R.string.builds_log_empty)
                    }
                }
            }
        },
        readBuildLog = { id, offset, length -> buildSessions.readLog(id, offset, length) },
        buildLogLength = { id -> buildSessions.logLength(id) },
        isBuildActive = { id -> port.history.firstOrNull { it.id == id }?.phase == PortPhase.RUNNING },
        emptyBuildLogMessage = { id ->
            val session = port.history.firstOrNull { it.id == id }
            locale.str(when {
                session == null || !session.logAvailable -> R.string.builds_log_unavailable
                session.phase == PortPhase.RUNNING -> R.string.builds_log_waiting
                session.legacy -> R.string.builds_log_legacy
                else -> R.string.builds_log_empty
            })
        },
        titleBuildLog = { id -> port.history.firstOrNull { it.id == id }?.let {
            "${File(it.game).name} · ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(it.startedAt))}"
        } ?: locale.str(R.string.common_log) },
    )

    /**
     * Import a firmware package: extract it to the App's private directory (on a background thread; a 340 MB package takes tens of seconds).
     * This is an emulator-style firmware package (a zip with many .nca files at its root); the extracted copy is the "system content folder" required by the porter.
     */
    private fun importFirmware(zip: File) {
        if (!zip.isFile) { toast(locale.str(R.string.fw_import_failed, zip.name)); return }
        lifecycleScope.launch {
            val n = withContext(Dispatchers.IO) {
                runCatching { firmwareRepo.unpack(zip) }
            }
            n.onSuccess { toast(locale.str(R.string.fw_imported, zip.name, it)); envCheck.refresh() }   // the chip's colour follows it at once
                .onFailure { toast(locale.str(R.string.fw_import_failed, zip.name)) }
        }
    }

    /**
     * Import a cheat pack: community Atmosphère files (not bundled with the App; players get a zip from a community repository or forum).
     * Extract it to the App's own directory (files/cheats/<title ID>/<build ID>.txt), and that game will have cheats in its drawer.
     * Skip resolution-related entries (the App has its own rendering scale); do not write a file containing only resolution changes.
     */
    private fun importCheats(zip: File) {
        if (!zip.isFile) { toast(locale.str(R.string.cheats_import_failed, zip.name)); return }
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { CheatRepo.importZip(zip, filesDir) }
            }
            r.onSuccess { s ->
                AppLog.line("cheats: imported ${s.files} file(s) for ${s.gameCount} game(s) from ${zip.name}")
                toast(locale.str(R.string.cheats_imported_toast, s.gameCount, s.files))
                cheatsChanged++
            }.onFailure { e ->
                AppLog.line("[RED] cheats: the import failed: ${e.message}")
                toast(locale.str(R.string.cheats_import_failed, e.message ?: zip.name))
            }
        }
    }

    /** Forget imported cheats: delete the copy in the App's private directory (the in-game cheats will also be gone). */
    private fun clearCheats() {
        CheatRepo.root(filesDir).deleteRecursively()
        AppLog.line("cheats: the imported cheats were removed")
        toast(locale.str(R.string.cheats_cleared))
        cheatsChanged++
    }

    /** Imported cheats: number of games and files (the row in Settings). */
    private fun cheatGames(): Int {
        cheatsChanged            // Redraw this row after an import or clear.
        return CheatRepo.root(filesDir).listFiles()?.count { it.isDirectory } ?: 0
    }

    private fun cheatFiles(): Int {
        cheatsChanged
        return CheatRepo.root(filesDir).listFiles()?.sumOf { dir ->
            dir.listFiles()?.count { it.name.endsWith(".txt") } ?: 0
        } ?: 0
    }

    /**
     * Import a game profile package: the App does not bundle profiles (hundreds of MB of shader tables); the player imports one, and the porter finds the profiles in its own directory.
     * The import is performed by the porter (which knows the package format); the App only places the package in its own directory (the client process cannot see the phone's storage).
     */    private fun importProfiles(zip: File) {
        if (!zip.isFile) { toast(locale.str(R.string.profiles_import_failed, zip.name)); return }
        envCheck.importProfiles(zip) { ok, message ->
            if (ok) toast(locale.str(R.string.profiles_imported_toast, envCheck.profilesCount))
            else toast(locale.str(R.string.profiles_import_failed, message.ifBlank { zip.name }))
            envCheck.refresh()
        }
    }

    /**
     * Gate: parse → busy → START / RESUME / REFUSE. Cards, the details panel, and desktop shortcuts all take this path,
     * so the result is the same regardless of how the same game is opened.
     *
     * @param rebuild Rebuild the runtime and launch again ("Rebuild" after a crash): the same door, with one extra task for the game page
     */
    private fun runGate(pack: File, name: String, rebuild: Boolean = false) {
        LibraryFileScanner.portFromPack(pack)?.let { ported ->
            when (LibraryLogic.launchDecision(player.processAlive(this), player.currentTitleId(), ported.titleId)) {
                // This is the running game: bring it to the foreground without restarting it.
                LaunchDecision.RESUME -> GameActivity.resume(this)
                // A different game is running: bring that one to the foreground and explain; do not launch the one that was tapped.
                LaunchDecision.REFUSE -> {
                    GameActivity.resume(this)
                    toast(if (player.currentName().isBlank()) locale.str(R.string.runtime_busy)
                          else locale.str(R.string.lib_game_still_running, player.currentName()))
                }
                // Nothing is running: confirm each connected pad before the host gets its first mapping table.
                LaunchDecision.START -> requestLaunch(ported, name, rebuild)
            }
        } ?: toast(locale.str(R.string.main_cannot_run_not_a_pack, pack.name))
    }

    /**
     * Desktop shortcut click (onCreate on cold start, onNewIntent on hot start): uses the same entry point as a library card.
     * Resolution first validates the remembered package path (the library's memory)—a hit is just one file check, not a full scan; on a miss, wait for
     * the library's initial scan to finish (mirroring launchTab's wait). If it is still absent after the scan, the game is gone (the path for a dimmed icon).
     */
    private fun onShortcut(titleId: String) {
        if (resolveShortcutByMemory(titleId)) { if (!isTaskRoot) finish(); return }
        lifecycleScope.launch {
            val games = snapshotFlow { library.scanning to library.games }
                .filter { (scanning, games) -> scanning || games.isNotEmpty() }   // A scan is in progress, or the card already exists.
                .map { (scanning, games) -> if (scanning) null else games }        // Publish the result after the scan finishes.
                .filterNotNull()
                .first()
            val hit = games.firstOrNull { it.titleId.equals(titleId, ignoreCase = true) }?.pack
            if (hit != null) runGate(hit.pack, hit.name)
            else toast(locale.str(R.string.shortcut_disabled))
            if (!isTaskRoot) finish()   // Remove the redundant instance stacked above the game page: the task remains Game page > Library page.
        }
    }

    /** Validate once using the remembered package path (without waiting for a library scan): a hit passes the gate. */
    private fun resolveShortcutByMemory(titleId: String): Boolean {
        val path = try { prefs.json(PrefsStore.LIB_PACKS).optString(titleId.uppercase()) } catch (_: Exception) { "" }
        if (path.isEmpty()) return false
        val ported = LibraryFileScanner.portFromPack(File(path)) ?: return false
        if (!ported.titleId.equals(titleId, ignoreCase = true)) return false
        runGate(ported.pack, ported.name)
        return true
    }

    /** Every connected controller answers once before the first host mapping is pushed. */
    private fun requestLaunch(ported: Ported, name: String, rebuild: Boolean) {
        if (port.running) {
            toast(locale.str(R.string.runtime_busy))
            return
        }
        GamepadScan.refreshNow(this)
        padController.reload()
        val unconfirmed = GamepadScan.devices.value.filter { padController.needsLayoutConfirmation(it) }
        if (unconfirmed.isEmpty()) {
            launchStart(ported, name, rebuild)
        } else {
            pendingLaunch = PendingLaunch(ported, name, rebuild)
            PadTestInput.start()
            layoutPromptFromCenter = false
            showLayoutPrompt(unconfirmed.first())
        }
    }

    private fun showLayoutPrompt(device: GamepadScan.Info) {
        layoutPromptDevice = device
        layoutPromptStep = 0
        layoutPromptScans = IntArray(4)
        layoutPromptKeys = IntArray(4)
        cancelLayoutPromptHold()
        padController.select(device.id)
        PadTestInput.clearPressed()
    }

    /**
     * The question belongs to the controller that presses it, not to the one chosen when it opened.
     *
     * A pad that was re-enumerated (a mode switch on the pad itself, a reconnect, waking from standby) has a new
     * device id, so the question it opened for no longer matches and every press would be dropped. The first press
     * from another controller makes that controller the one being taught; the press itself only adopts it, and the
     * four points start again from the top.
     */
    private fun adoptLayoutPromptDevice(deviceId: Int) {
        var device = GamepadScan.devices.value.firstOrNull { it.id == deviceId }
        if (device == null) {
            GamepadScan.refreshNow(this)
            device = GamepadScan.devices.value.firstOrNull { it.id == deviceId }
        }
        if (device == null) {
            AppLog.line("pad: first-play ignored device=$deviceId (not a controller in the scan)")
            return
        }
        val previous = layoutPromptDevice?.id
        showLayoutPrompt(device)
        AppLog.line("pad: first-play now follows device=${device.id} name=\"${device.name}\" (was $previous)")
    }

    /** Ask a controller's four-point question again, from the gamepad centre (the answer it saves replaces the old one). */
    private fun replaceLayoutPrompt(device: GamepadScan.Info) {
        layoutPromptFromCenter = true
        padCenterOpen = false
        GamepadScan.refreshNow(this)
        // The centre stops the oscilloscope when it leaves the composition: start it again after that, or the question sees no press.
        lifecycleScope.launch {
            delay(150)
            PadTestInput.start()
            showLayoutPrompt(device)
        }
    }

    private fun advanceLayoutPromptStep(event: KeyEvent) {
        layoutPromptStep += 1
        if (layoutPromptStep == LAYOUT_PROMPT_STEPS.size) {
            PadTestInput.clearPressed()
            // Keep the final calibration press out of the live preview until it is released.
            layoutPromptDismissDeviceId = event.deviceId
            layoutPromptDismissKeyCode = event.keyCode
            layoutPromptDismissScanCode = event.scanCode
        }
    }

    private fun confirmPadLayout(device: GamepadScan.Info) {
        if (layoutPromptStep != LAYOUT_PROMPT_STEPS.size) return
        // The four presses are the answer: the code each position sent, in the question's order.
        val face = LAYOUT_PROMPT_STEPS.map { layoutPromptScans[PadMapping.Face.ORDER.indexOf(it)] }
        val faceKeys = LAYOUT_PROMPT_STEPS.map { layoutPromptKeys[PadMapping.Face.ORDER.indexOf(it)] }
        if (!padController.confirmLayout(device, face, faceKeys)) {
            toast(locale.str(R.string.pad_layout_save_failed))
            cancelLayoutPromptHold()
            return
        }
        val next = GamepadScan.devices.value.firstOrNull {
            it.id != device.id && padController.needsLayoutConfirmation(it)
        }
        if (next == null) {
            val launch = pendingLaunch
            pendingLaunch = null
            clearLayoutPrompt()
            if (launch != null) launchStart(launch.ported, launch.name, launch.rebuild)
        } else {
            showLayoutPrompt(next)
        }
    }

    /** The notice is answered: remember it, then start the game or open the driver page instead. */
    private fun answerDriverNotice(launch: PendingLaunch, openDriverPage: Boolean) {
        prefs.put(PrefsStore.DRIVER_NOTICE_SHOWN, true)
        driverNoticeLaunch = null
        if (openDriverPage) driverPageRequest = true
        else launchStart(launch.ported, launch.name, launch.rebuild)
    }

    private fun cancelLayoutPrompt() {
        pendingLaunch = null
        clearLayoutPrompt()
    }

    private fun clearLayoutPrompt() {
        cancelLayoutPromptHold()
        layoutPromptDevice = null
        layoutPromptStep = 0
        layoutPromptScans = IntArray(4)
        layoutPromptKeys = IntArray(4)
        PadTestInput.stop()
        // Asked from the centre, answered: back to the centre, where the new answer is already shown.
        if (layoutPromptFromCenter) {
            layoutPromptFromCenter = false
            padCenterOpen = true
        }
    }

    private fun beginLayoutPromptHold(action: PadLayoutHold, event: KeyEvent) {
        if (layoutPromptHoldAction == action) return
        if (action == PadLayoutHold.PLAY && layoutPromptStep != LAYOUT_PROMPT_STEPS.size) return
        cancelLayoutPromptHold()
        layoutPromptHoldAction = action
        val deviceId = event.deviceId
        val keyCode = event.keyCode
        val scanCode = event.scanCode
        layoutPromptHoldJob = lifecycleScope.launch {
            delay(LAYOUT_PROMPT_HOLD_MS)
            if (layoutPromptHoldAction == action) {
                layoutPromptDismissDeviceId = deviceId
                layoutPromptDismissKeyCode = keyCode
                layoutPromptDismissScanCode = scanCode
                if (action == PadLayoutHold.PLAY) {
                    layoutPromptDevice?.let(::confirmPadLayout)
                } else {
                    cancelLayoutPrompt()
                }
            }
        }
    }

    private fun cancelLayoutPromptHold() {
        layoutPromptHoldJob?.cancel()
        layoutPromptHoldJob = null
        layoutPromptHoldAction = null
    }

    /**
     * START approved by the gate: busy check (the build occupies the pipeline) → ledger mark (the fail-safe assertion goes here) → hand the package to
     * the game page. The host's fingerprint check and runtime rebuild both happen in the game page's own prepare (the legacy host rebuilt in place there).
     */
    private fun launchStart(ported: Ported, name: String, rebuild: Boolean = false) {
        if (port.running) {
            toast(locale.str(R.string.runtime_busy))
            return
        }
        // The first game a player starts: say what driver it will run on, once. The launch waits behind the notice.
        if (!prefs.bool(PrefsStore.DRIVER_NOTICE_SHOWN)) {
            driverNoticeLaunch = PendingLaunch(ported, name, rebuild)
            return
        }
        prefs.put(PrefsStore.PLAYER_LAST_START, System.currentTimeMillis().toString())
        player.markLaunched(ported.titleId, name)   // Identity loaded on cold start (it is the answer while the process is alive).
        Player.run(this, ported, name, rebuild, sessionPads = padController.sessionProfiles()) { ok ->
            if (!ok) toast(locale.str(R.string.main_cannot_run_no_host, ported.pack.name) + "\n" + locale.str(R.string.runtime_play_failed))
        }
    }

    override fun onDestroy() {
        if (layoutPromptDevice != null) PadTestInput.stop()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        onboarding.storageOk = storageGranted()   // the permission may have been given in the background
        onboarding.batteryOk = batteryUnrestricted()   // so may the battery exemption
        // Returning to the foreground: reread the two facts in the top-bar pill (the player may have changed files in the background).
        envCheck.refresh()
        // Returning to the library page: rescan the cards (the game page's prepare upgrades packages behind the scenes).
        library.rescan()
        if (Build.VERSION.SDK_INT >= 30) {
            val started = prefs.str(PrefsStore.PLAYER_LAST_START).toLongOrNull() ?: 0L
            // Crash detection also consults the ledger: processAlive() is the ledger's synchronous interface for the entire app (there is no second process check outside the ledger).
            if (started > 0 && !player.processAlive(this)) {
                val manager = getSystemService(ActivityManager::class.java)
                val exits = runCatching {
                    manager.getHistoricalProcessExitReasons(packageName, 0, 16).filter {
                        it.processName.endsWith(Player.PROCESS_SUFFIX) && it.timestamp >= started &&
                            isCrash(it.reason, it.status)
                    }
                }.getOrDefault(emptyList())
                val packDir = library.games.firstOrNull {
                    it.titleId.equals(player.currentTitleId(), ignoreCase = true)
                }?.pack?.pack
                if (exits.isNotEmpty()) {
                    prefs.put(PrefsStore.PLAYER_LAST_START, null)
                    // A crash cannot be explained by a toast: show a dialog with three options—Rebuild, Port again, Feedback.
                    // The host's own crash/fallback line goes in too: the full backtrace stays in the log.
                    crash = CrashReport(player.currentTitleId(), player.currentName(),
                        packDir?.let(GameLog::reasonsInPack).orEmpty())
                    // Record this in the case history: when something goes wrong, only the App is present, and the player's "it crashed again" needs somewhere to go.
                    Gamespec.appendEvent(
                        paths.nxHome,
                        player.currentTitleId(),
                        Gamespec.EXIT,
                        "process exited abnormally (${exits.first().reason})",
                    )
                } else if (packDir?.let(GameLog::driverFellBack) == true) {
                    // The host falls back to the device driver without an on-screen error; its log line is the
                    // only trace. Tell the player now rather than let them find broken rendering by surprise.
                    prefs.put(PrefsStore.PLAYER_LAST_START, null)
                    driverFallback = player.currentName()
                } else {
                    // A normal exit: the marker has done its job for this launch.
                    prefs.put(PrefsStore.PLAYER_LAST_START, null)
                }
            }
        }
    }

    /**
     * Is this a crash? Android's recorded exit reason is decisive.
     *
     * After the host catches a signal itself, it calls _exit(128+sig) (dm/host/crash.c), so the system sees only "exited itself"—an exit code >= 128
     * is also a crash (this is what is observed on real devices: EXIT_SELF + 139 = 128+SIGSEGV).
     * When a game hits a fatal SDK Break, the host exits with 42 (hle_svc.c): that is the game's own error, and a message should appear on screen—
     * it is counted as a crash here so the player sees the three options "Rebuild / Port again / Feedback".
     *
     * Not crashes: the SIGKILL (9) issued by the App itself during shutdown; SIGTERM (15) is a polite termination (the host installs its own
     * graceful exit, producing EXIT_SELF 0), and excluding it only covers the window before that handler is installed; a system low-memory kill
     * is recorded as REASON_LOW_MEMORY and never reaches this code. A background kill (LOW_MEMORY) and an ANR kill after a freeze likewise do not count:
     * "Rebuild" cannot fix memory exhaustion or a hang.
     */
    private fun isCrash(reason: Int, status: Int): Boolean = when (reason) {
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> true
        ApplicationExitInfo.REASON_EXIT_SELF -> status >= 128 || status == EXIT_GAME_FATAL
        ApplicationExitInfo.REASON_SIGNALED -> status != SIGNALED_KILL && status != SIGNALED_TERM
        else -> false
    }

    /**
     * Controller center open: controller buttons go only to the oscilloscope, not to the library page (they must not activate library buttons).
     * Back is not handled here: the panel handles it itself (Compose's BackHandler).
     */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (layoutPromptDismissDeviceId >= 0 &&
            e.deviceId == layoutPromptDismissDeviceId && e.keyCode == layoutPromptDismissKeyCode &&
            (layoutPromptDismissScanCode == 0 || e.scanCode == layoutPromptDismissScanCode)
        ) {
            if (e.action == KeyEvent.ACTION_UP) {
                layoutPromptDismissDeviceId = -1
                layoutPromptDismissKeyCode = 0
                layoutPromptDismissScanCode = 0
            }
            return true
        }
        // The first-play prompt owns the pad: teach X/A/B/Y by position, then use holds to confirm.
        if (layoutPromptDevice != null &&
            (isGamepad(e.deviceId) || (BuildConfig.DEBUG && isVirtualDevice(e.deviceId)))
        ) {
            val prompt = layoutPromptDevice
            if (prompt != null && e.deviceId != prompt.id &&
                !(BuildConfig.DEBUG && isVirtualDevice(e.deviceId)) &&
                e.action == KeyEvent.ACTION_DOWN
            ) {
                adoptLayoutPromptDevice(e.deviceId)
                return true
            }
            if (prompt != null &&
                (e.deviceId == prompt.id || (BuildConfig.DEBUG && isVirtualDevice(e.deviceId)))
            ) {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                    AppLog.line(
                        "pad: first-play input device=${e.deviceId} scan=${e.scanCode} key=${e.keyCode} step=$layoutPromptStep",
                    )
                    if (layoutPromptStep < LAYOUT_PROMPT_STEPS.size) {
                        when {
                            // The point's press: any of the four, recorded as this controller sends it. A code the pass
                            // already gave is not a new answer — holding it cancels the question.
                            isPromptFacePress(e) && !promptTaught(e) -> {
                                layoutPromptScans[layoutPromptStep] = e.scanCode
                                layoutPromptKeys[layoutPromptStep] = e.keyCode
                                cancelLayoutPromptHold()
                                advanceLayoutPromptStep(e)
                            }
                            layoutPromptHoldAction == null && isPromptFacePress(e) && promptTaught(e) ->
                                beginLayoutPromptHold(PadLayoutHold.CANCEL, e)
                        }
                    } else {
                        when {
                            matchesHeldFace(e, PadMapping.Face.RIGHT) ->
                                beginLayoutPromptHold(PadLayoutHold.PLAY, e)
                            matchesHeldFace(e, PadMapping.Face.BOTTOM) ->
                                beginLayoutPromptHold(PadLayoutHold.CANCEL, e)
                        }
                    }
                } else if (e.action == KeyEvent.ACTION_UP && layoutPromptHoldAction != null) {
                    val action = layoutPromptHoldAction
                    val held = if (action == PadLayoutHold.PLAY) PadMapping.Face.RIGHT else PadMapping.Face.BOTTOM
                    if (matchesHeldFace(e, held)) cancelLayoutPromptHold()
                }
                if (layoutPromptDismissDeviceId >= 0 &&
                    e.deviceId == layoutPromptDismissDeviceId && e.keyCode == layoutPromptDismissKeyCode &&
                    (layoutPromptDismissScanCode == 0 || e.scanCode == layoutPromptDismissScanCode)
                ) return true
                PadTestInput.onKey(e) { _, scan, key ->
                    // Before the answer is saved, the preview reads the codes this pass has already given.
                    PadMapping.resolveButton(
                        scan,
                        key,
                        face = LAYOUT_PROMPT_STEPS.map { layoutPromptScans[PadMapping.Face.ORDER.indexOf(it)] },
                        faceKeys = LAYOUT_PROMPT_STEPS.map { layoutPromptKeys[PadMapping.Face.ORDER.indexOf(it)] },
                    )
                }
            }
            return true
        }
        // Controller center open: keys from controller devices go only to the oscilloscope, not to the library page.
        // The criterion is "this event came from a controller device," not "is keyCode a controller button": some ROMs
        // also emit BACK when the controller's B button is pressed (Xiaomi does this); letting it through would close the center.
        // Back from the navigation bar or gestures is not from a controller device: it continues as usual (BackHandler closes the center).
        if (padCenterOpen && isGamepad(e.deviceId)) {
            if (GamepadScan.devices.value.none { it.id == e.deviceId }) GamepadScan.refreshNow(this)
            PadTestInput.onKey(e) { deviceId, scan, key -> padController.resolveTarget(deviceId, scan, key) }
            return true
        }
        // Controller buttons → UI navigation: the library page can therefore be used with a controller to select games and open or close the configuration panel.
        val nav = navKeyOf(e)
        if (nav != null) {
            val down = e.action == KeyEvent.ACTION_DOWN
            // When held down, repeat at a steady rate (the first press is immediate); do not skip several steps at once.
            if (down && NavKeys.repeatAllowed(e.repeatCount)) UiInput.emit(nav)
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    /** Joystick and triggers: only sent to the oscilloscope while the center is open; while it is closed, the joystick acts as a D-pad. */
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (layoutPromptDevice != null && isGamepad(e.deviceId)) {
            if (e.deviceId == layoutPromptDevice?.id) {
                val info = GamepadScan.devices.value.firstOrNull { it.id == e.deviceId }
                val calibration = info?.let { padController.calibrationOf(it) } ?: PadCalibration()
                PadTestInput.onMotion(e, calibration)
            }
            return true
        }
        if (padCenterOpen) {
            val info = GamepadScan.devices.value.firstOrNull { it.id == e.deviceId }
            val calibration = info?.let { padController.calibrationOf(it) } ?: PadCalibration()
            PadTestInput.onMotion(e, calibration)
            return true
        }
        // Joystick as a D-pad: D-pad hat takes priority, with the left stick as a fallback. Edge-triggered—emit once when fully deflected, and return to center before moving another step,
        // otherwise pushing the stick would run all the way to the end. Triggers and shoulder buttons do not participate in navigation.
        if (isGamepad(e.deviceId)) {
            // Each side tracks its own edge: the hat's direction and the joystick's direction are separate things.
            val hat = hatEdge.onAxis(
                e.getAxisValue(MotionEvent.AXIS_HAT_X), e.getAxisValue(MotionEvent.AXIS_HAT_Y))
            val stick = stickEdge.onAxis(
                e.getAxisValue(MotionEvent.AXIS_X), e.getAxisValue(MotionEvent.AXIS_Y))
            val dir = hat ?: stick
            if (dir != null) UiInput.emit(dir)
            return true
        }
        return super.onGenericMotionEvent(e)
    }

    /**
     * Is this key a UI navigation action?
     *
     * Physical controllers: face buttons are identified by **position** (scan code: the bottom one = confirm, the right one = back)—
     * the system keyCode is based on the labels printed on each controller, which vary by manufacturer. D-pad buttons use keyCode (`DPAD_*` is the same everywhere).
     * A system Back reported by the controller itself is also treated as Back: ROMs such as Xiaomi's report an additional BACK for a face-button Back,
     * so consuming both avoids "closing the overlay and also exiting the App." Back from the navigation bar or gestures is not from a controller device and still goes through the system.
     *
     * Debug builds: also recognize D-pad and face-button events injected by virtual devices (`adb shell input keyevent`)—
     * this lets the path be tested on a real device without a controller. Only this small set of keys is recognized; soft-keyboard keys are untouched.
     */
    private fun navKeyOf(e: KeyEvent): NavKey? {
        if (isGamepad(e.deviceId)) return NavKeys.fromKeyEvent(e.scanCode, e.keyCode)
        if (BuildConfig.DEBUG && isVirtualDevice(e.deviceId)) return NavKeys.fromInjectedKeyCode(e.keyCode)
        return null
    }

    /** The code a point of the question sent, as this pass recorded it (0 until it is pressed). */
    private fun promptCode(position: Int, key: Boolean): Int {
        val i = PadMapping.Face.ORDER.indexOf(position)
        if (i < 0) return 0
        return if (key) layoutPromptKeys[i] else layoutPromptScans[i]
    }

    /** Whether this press is one of the four face buttons (the only presses the question takes as an answer). */
    private fun isPromptFacePress(event: KeyEvent): Boolean =
        PadMapping.Face.isFace(event.scanCode) || PadMapping.Face.isFaceKey(event.keyCode)

    /** Whether an earlier point already took this code (the four answers must be four different buttons). */
    private fun promptTaught(event: KeyEvent): Boolean =
        (0 until layoutPromptStep).any { i ->
            if (layoutPromptScans[i] != 0) layoutPromptScans[i] == event.scanCode
            else layoutPromptKeys[i] == event.keyCode
        }

    /**
     * A face button by its **position** for the question's holds: the code this pass gave for that point (the
     * right-hand button plays, the bottom one cancels).
     */
    private fun matchesHeldFace(event: KeyEvent, position: Int): Boolean {
        val scan = promptCode(position, key = false)
        val key = promptCode(position, key = true)
        return (scan != 0 && event.scanCode == scan) || (scan == 0 && key != 0 && event.keyCode == key)
    }

    /** Is this device virtual? (All keys injected by `adb shell input` count.) */
    private fun isVirtualDevice(deviceId: Int): Boolean =
        deviceId < 0 || InputDevice.getDevice(deviceId)?.isVirtual == true

    /** Is this device a controller? (Virtual devices do not count: Xiaomi keeps a uinput-xiaomi device that claims to be a controller but never sends input.) */
    private fun isGamepad(deviceId: Int): Boolean {
        val manager = getSystemService(InputManager::class.java) ?: return false
        val device = manager.getInputDevice(deviceId) ?: return false
        return GamepadScan.isGamepad(device)
    }


    /**
     * The desktop icon intent is delivered to the **existing** library-page instance at the task root (the stack order does not change, and the game page remains on top).
     * Some ROMs bring the task root to the foreground, causing the library page to cover the game—so bring the game page back to the front here.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getStringExtra(EXTRA_BUILD_ID).orEmpty().isNotEmpty()) {
            launchTab = intent.getIntExtra(EXTRA_TAB, 0)
            launchBuildId = intent.getStringExtra(EXTRA_BUILD_ID).orEmpty()
        }
        if (isLauncherEntry(intent) && player.processAlive(this)) GameActivity.resume(this)
        // Desktop shortcut click (the hot-start case).
        if (intent.action == GameShortcuts.ACTION) {
            intent.getStringExtra(GameShortcuts.EXTRA_TITLE_ID)?.let { onShortcut(it) }
        }
    }

    /**
     * The "Open App" entry: the desktop icon intent (MAIN/LAUNCHER).
     * Other entries are not—tapping a notification is meant to open the build page, where the player explicitly wanted to go; the game must not steal focus.
     */
    private fun isLauncherEntry(i: Intent?): Boolean =
        i?.action == Intent.ACTION_MAIN && i.hasCategory(Intent.CATEGORY_LAUNCHER)

    /** The phone's language changed (configChanges holds it): the app's words are read again */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        locale.configurationChanged()
    }

    // ---- the storage (the activity's own privilege) ----------------------------------------------------------

    /** The shared storage: the game files and the ports the tool makes. From Android 11 the old permissions are
     * not enough: the app needs the all-files access, which the user gives once */
    private fun storageGranted(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager()
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    fun askStorage() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE,
                                          Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
            }
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (e2: Exception) {
                toast(locale.str(R.string.main_no_permission_settings))
            }
        }
    }

    // ---- the battery (the system's own privilege) ------------------------------------------------------------

    /**
     * Whether the app is exempt from the power saving. The unpack and a port are long background jobs:
     * the power saving stops them halfway without it.
     *
     * Some ROMs never report the exemption (the setting lives in their own power manager), and a phone
     * that cannot answer must not look broken: a failure counts as exempt. The check is a hint, not a
     * gate, so nothing depends on the answer being right.
     */
    private fun batteryUnrestricted(): Boolean = try {
        val pm = getSystemService(PowerManager::class.java)
        pm == null || pm.isIgnoringBatteryOptimizations(packageName)
    } catch (e: Exception) {
        true
    }

    /**
     * Android's own prompt: the player allows the app to run in the background there. The list of the
     * exempt apps is the fallback for the ROMs that have no prompt of their own.
     */
    fun askBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                 Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: Exception) {
                toast(locale.str(R.string.main_no_battery_settings))
            }
        }
    }

    // ---- after the port (the activity's own privilege) -----------------------------------------------------------

    fun versionName(): String = AppVersion.of(this).ifEmpty { "?" }

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    /**
     * Export a game's case history: the packager runs in the environment, the zip goes into the Downloads directory, and the player is then taken to the issue-reporting page.
     *
     * The history itself is not modified—an export is a snapshot, and recording can continue after it finishes.
     */
    private fun exportGamespec(titleId: String) {
        lifecycleScope.launch {
            exporter.export(this@MainActivity, titleId)
                .onSuccess { target ->
                    toast(locale.str(R.string.agent_gamespec_exported, target.name))
                    openGamespecIssue(this@MainActivity)
                }
                .onFailure {
                    toast(locale.str(R.string.agent_gamespec_export_failed, it.message.orEmpty()))
                }
        }
    }

    /**
     * The log bundle's folder in the cache: the FileProvider serves it (res/xml/file_paths.xml), and the
     * bundles older than a week are deleted when a new one is packed.
     */
    private fun bundleDir() = File(cacheDir, "shared-logs")

    /** Sends the log bundle (a zip) out; nothing when there was nothing to pack */
    private fun shareBundle(zip: File?, titleRes: Int, emptyRes: Int) {
        if (zip == null) {
            toast(locale.str(emptyRes))
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", zip)
            val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, locale.str(titleRes)))
        } catch (e: Exception) {
            AppLog.line("[RED] the log bundle could not be shared: ${e.message}")
            toast(locale.str(R.string.main_log_bundle_failed))
        }
    }

    // ---- Activity-owned state holders injected by Hilt ------------------------------------------------------------

}
