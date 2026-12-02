package com.nx.android.app

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nx.android.R
import com.nx.android.appstate.LibraryState
import com.nx.android.appstate.EnvBuildState
import com.nx.android.appstate.OnboardingState
import com.nx.android.appstate.PageFacts
import com.nx.android.appstate.PageState
import com.nx.android.appstate.PageStateStore
import com.nx.android.appstate.PlayerState
import com.nx.android.appstate.PortState
import com.nx.android.appstate.lastBuildOf
import com.nx.android.core.ui.ProvideAppLocale
import com.nx.android.core.ui.components.CapsuleButton
import com.nx.android.core.ui.components.QuietButton
import com.nx.android.core.ui.elapsedSecs
import com.nx.android.core.ui.nav.NavKey
import com.nx.android.core.ui.nav.OnNavKey
import com.nx.android.core.ui.theme.GlassSheet
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.core.ui.theme.NxTheme
import com.nx.android.core.storage.AppPaths
import com.nx.android.data.AppLocale
import com.nx.android.data.PadPlayers
import com.nx.android.data.PrefsStore
import com.nx.android.data.StorageVolumes
import com.nx.android.domain.EnvCheck
import com.nx.android.domain.GAME_FILE_EXTENSIONS
import com.nx.android.domain.GameConfig
import com.nx.android.domain.GameEntry
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import com.nx.android.domain.GameIdentity
import com.nx.android.domain.drivers.DriverRepository
import com.nx.android.domain.environment.EnvironmentSetup
import com.nx.android.agent.ui.AgentScreen
import com.nx.android.feature.builds.BuildsRoute
import com.nx.android.feature.builds.SupportedGamesOverlay
import com.nx.android.feature.builds.BuildsViewModel
import com.nx.android.feature.drivers.DriverRoute
import com.nx.android.feature.environment.EnvBuildDialog
import com.nx.android.feature.environment.EnvBuildViewModel
import com.nx.android.feature.environment.EnvChecklistDialog
import com.nx.android.feature.environment.EnvChip
import com.nx.android.feature.environment.EnvironmentCheckViewModel
import com.nx.android.feature.environment.GameProfilesDialog
import com.nx.android.feature.filepicker.FilePickerScreen
import com.nx.android.feature.filepicker.PickerMode
import com.nx.android.domain.UpdatePhase
import com.nx.android.feature.filepicker.PickerRequest
import com.nx.android.agent.ui.AgentDrawerHost
import com.nx.android.agent.ui.AgentConversationState
import com.nx.android.feature.faq.FaqScreen
import com.nx.android.feature.gamedetail.GameDetailRoute
import com.nx.android.feature.library.HeroBackground
import com.nx.android.feature.library.LibraryRoute
import com.nx.android.feature.library.LibraryViewModel
import com.nx.android.feature.logs.LogOverlay
import com.nx.android.feature.onboarding.OnboardingScreen
import com.nx.android.feature.onboarding.OnboardingViewModel
import com.nx.android.agent.runtime.AgentGate
import com.nx.android.agent.runtime.AgentSetup
import com.nx.android.agent.ui.AgentIntroDialog
import com.nx.android.agent.ui.AgentSettingsSection
import com.nx.android.feature.settings.SettingsScreen
import com.nx.android.feature.settings.SettingsSection
import com.nx.android.feature.storage.StorageViewModel
import com.nx.android.feature.updates.UpdatePopup
import com.nx.android.feature.updates.UpdateViewModel
import com.nx.android.feature.updates.openIssues
import com.nx.android.feature.updates.openRepo
import com.nx.android.input.GamepadScan
import com.nx.android.input.PadAssignment
import com.nx.android.input.ui.PadCenterController
import com.nx.android.input.ui.PadCenterScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The main screen's pages */
enum class Tab(@StringRes val label: Int, val icon: ImageVector) {
    LIBRARY(R.string.app_tab_library, Icons.Filled.SportsEsports),
    BUILDS(R.string.app_tab_builds, Icons.Filled.Inventory2),
}

/**
 * Who gamepad navigation belongs to now: whoever is on top takes the pad.
 *
 * The decision is made in exactly one place (the page root); pages only handle "what do I do when I get this action" —
 * that way two pages never respond at once, and changing one never means remembering the other.
 */
private enum class NavHost { NONE, LIBRARY, PANEL, SETTINGS, FAQ, AGENT }

/** The screens' way back to the activity's own privileges: what they may ask for, nothing else */
data class AppActions(
    val onAskStorage: () -> Unit,
    val onAskBattery: () -> Unit,
    val storageOk: () -> Boolean,
    val onSetKeys: (String) -> Unit,
    val onStartPort: (file: File, cfg: GameConfig) -> Unit,
    val onCancelPort: () -> Unit,
    val onRun: (pack: File, name: String) -> Unit,
    // "Go run it" after a fix: hand that title over to the game page by title ID (the gate still applies)
    val onRunByTitleId: (String) -> Unit = {},
    // "Rebuild" after a crash: rebuild the runtime and enter the game once more
    val onRunRebuild: (pack: File, name: String) -> Unit = { _, _ -> },
    // Desktop shortcut: "Send to home screen" in the manage dropdown (only shown for finished games)
    val onSendToDesktop: (GameEntry) -> Unit = { },
    val onToast: (String) -> Unit,
    val version: () -> String,
    val keys: () -> String,
    val onShareBuildLog: (String) -> Unit,
    val readBuildLog: (String, Long, Int) -> String,
    val buildLogLength: (String) -> Long,
    val isBuildActive: (String) -> Boolean,
    val emptyBuildLogMessage: (String) -> String,
    val titleBuildLog: (String) -> String,
    // the firmware: one for the machine (imported from a zip into the app's own folder, optional)
    val firmware: () -> String = { "" },
    val onImportFirmware: (File) -> Unit = {},
    val onClearFirmware: () -> Unit = {},
    // the cheats: the community's files, imported from a zip into the app's own folder (the app carries none)
    val cheatGames: () -> Int = { 0 },
    val cheatFiles: () -> Int = { 0 },
    val onImportCheats: (File) -> Unit = {},
    val onClearCheats: () -> Unit = {},
    // the game profiles: the app does not carry them, the player imports a package into their own folder
    val onImportProfiles: (File) -> Unit = {},
    // the file provider: the app's own folders are visible to the file managers (on by default)
    val fileProvider: () -> Boolean = { true },
    val onSetFileProvider: (Boolean) -> Unit = {},
    // the one save root: blank means the app's own files/save
    val saveRoot: () -> String = { "" },
    val onSetSaveRoot: (String) -> Unit = {},
    val onResetSaveRoot: () -> Unit = {},
)

/** The app's root: the guided setup until it is done, the main shell after */
/**
 * The app's root: the guided setup until it is done, the main shell after.
 *
 * The pages that cover the whole screen (the file picker, the driver page) are composed here, above
 * the pages themselves: a page's own content sits in a scrolling column, and a cover inside one never fills
 * the screen — it is laid out in the column's flow instead.
 */
@Composable
fun AppRoot(
    prefs: PrefsStore,
    locale: AppLocale,
    port: PortState,
    library: LibraryState,
    onboarding: OnboardingState,
    drivers: DriverRepository,
    environmentSetup: EnvironmentSetup,
    actions: AppActions,
    startTab: Int,
    launchBuildId: String,
    padController: PadCenterController,
    agentSetup: AgentSetup,
    agentState: AgentConversationState,
    pageState: PageStateStore,
    agentGate: AgentGate,
    padCenterOpen: Boolean,
    onPadCenter: (Boolean) -> Unit,
    /** Ask the four-point layout question again from the gamepad centre (null: the centre offers no such action). */
    onLayoutAgain: ((GamepadScan.Info) -> Unit)? = null,
    // the assistant's full chat page: the portrait room (the activity turns the screen portrait for it);
    // the quick surface — the top bar's icon and the side panel — lives inside MainScreen and needs no orientation
    agentFullOpen: Boolean = false,
    onAgentFull: (Boolean) -> Unit = {},
    /** Starts the assistant engine's download from the introduction; the settings page shows its progress. */
    onInstallAgent: () -> Unit = {},
    crash: CrashReport? = null,
    onCrashHandled: () -> Unit = {},
    /** The last game ran on the device driver, not the one its pack names: warn on the Library, not just in the log */
    driverFallback: String? = null,
    onDriverFallbackHandled: () -> Unit = {},
    /** Export one title's port archive (the one selected on the library page) */
    onExportGamespec: ((String) -> Unit)? = null,
    /** Ask for the driver page from outside this tree (the first-launch notice, drawn by the activity) */
    openDriverPage: Boolean = false,
    onDriverPageOpened: () -> Unit = {},
) {
    NxTheme {
        // UI language: the whole tree reads the same resources; when the player changes language in settings this follows
        ProvideAppLocale(locale) {
            var pickerReq by remember { mutableStateOf<PickerRequest?>(null) }
            var driversOpen by remember { mutableStateOf(false) }
            var buildLogId by remember { mutableStateOf("") }
            var envCheckOpen by remember { mutableStateOf(false) }
            var ossNotice by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(openDriverPage) {
                if (openDriverPage) {
                    driversOpen = true
                    onDriverPageOpened()
                }
            }
            val ctx = LocalContext.current
            val onboardingViewModel: OnboardingViewModel = hiltViewModel()
            val onboardingUiState by onboardingViewModel.uiState.collectAsStateWithLifecycle()
            val environmentCheckViewModel: EnvironmentCheckViewModel = hiltViewModel()
            val envBuildViewModel: EnvBuildViewModel = hiltViewModel()
            // Open-source notice: shown once when onboarding finishes, and on the first launch after an upgrade for existing users (onboarding long done); recorded in prefs, once only
            LaunchedEffect(onboardingUiState.active) {
                if (!onboardingUiState.active
                    && prefs.bool(PrefsStore.OB_COMPLETED)
                    && !prefs.bool(PrefsStore.OSS_NOTICE_SHOWN)
                ) ossNotice = true
            }
            Box(Modifier
                .fillMaxSize()
                .background(NxPalette.Background)) {
                if (onboardingUiState.active) {
                    OnboardingScreen(onboardingViewModel, actions) { pickerReq = it }
                } else {
                    // Is anything covering this layer (file picker, driver page, checklist, open-source notice):
                    // While covered, pad keys do not reach the pages inside
                    val outerOverlayOpen = pickerReq != null || driversOpen ||
                            buildLogId.isNotEmpty() || envCheckOpen || ossNotice
                    MainScreen(
                        prefs,
                        locale,
                        port,
                        library,
                        onboarding,
                        envBuildViewModel.build,
                        drivers,
                        environmentSetup,
                        actions,
                        startTab,
                        launchBuildId,
                        padController = padController,
                        agentSetup = agentSetup,
                        agentState = agentState,
                        pageState = pageState,
                        agentGate = agentGate,
                        padCenterOpen = padCenterOpen,
                        onPadCenter = onPadCenter,
                        onLayoutAgain = onLayoutAgain,
                        agentFullOpen = agentFullOpen,
                        onAgentFull = onAgentFull,
                        onInstallAgent = onInstallAgent,
                        outerOverlayOpen = outerOverlayOpen,
                        onRequest = { pickerReq = it },
                        onDrivers = { driversOpen = true },
                        onLog = { id -> buildLogId = id },
                                onEnvCheck = { envCheckOpen = true },
                        crash = crash,
                        onCrashHandled = onCrashHandled,
                        driverFallback = driverFallback,
                        onDriverFallbackHandled = onDriverFallbackHandled,
                        onExportGamespec = onExportGamespec,
                    )
                }
            val volumes = remember(ctx, locale.mode) { StorageVolumes.list(ctx, locale) }
            pickerReq?.let { req ->
                Box(Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.6f))) {
                    if (!actions.storageOk()) {
                        // The built-in file manager cannot list the storage without all-files access: a card explains it and
                        // offers the setting. The card, not floating text: on the bare scrim the words landed over the page's own
                        // buttons, and a tap beside them reached the page underneath.
                        Box(Modifier.fillMaxSize().clickable { pickerReq = null },
                            contentAlignment = Alignment.Center) {
                            Column(
                                Modifier
                                    .widthIn(max = 480.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(NxPalette.Surface.copy(alpha = 0.95f))
                                    .clickable(enabled = false) {}
                                    .padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    stringResource(R.string.app_storage_permission_needed),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    stringResource(R.string.app_storage_permission_picker),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    Modifier.align(Alignment.End),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    QuietButton(
                                        stringResource(R.string.common_cancel),
                                        onClick = { pickerReq = null })
                                    CapsuleButton(
                                        stringResource(R.string.app_grant_permission),
                                        onClick = {
                                            pickerReq = null
                                            actions.onAskStorage()
                                        })
                                }
                            }
                        }
                    } else {
                        FilePickerScreen(
                            req = req,
                            volumes = volumes,
                            onPicked = { f ->
                                pickerReq = null
                                req.onPicked(f)
                            },
                            onCancel = { pickerReq = null },
                        )
                    }
                }
            }
                // Driver page: covers the whole screen, outside the pages
                if (driversOpen) {
                    DriverRoute(onClose = { driversOpen = false })
                }
                // Environment rebuild: a dialog you cannot skip, covering every page (nothing is usable until the environment is good)
                val envBuild = envBuildViewModel.build
                if (envBuild.running || envBuild.error.isNotEmpty()) {
                    EnvBuildDialog(
                        progress = envBuild.progress,
                        error = envBuild.error,
                        onRetry = { envBuild.retry() },
                    )
                }
                // Environment checklist: opened from the top-bar pill, covers the whole screen
                if (envCheckOpen) {
                    BackHandler { envCheckOpen = false }
                    EnvChecklistDialog(
                        viewModel = environmentCheckViewModel,
                        onboarding = onboardingViewModel,
                        portRunning = port.running,
                        onPrepareEnv = { onboardingViewModel.unpack() },
                        onPickKeys = {
                            envCheckOpen = false
                            pickerReq = PickerRequest(
                                PickerMode.FILE, emptySet(), null,
                                locale.str(R.string.onb_choose_prod_keys),
                                onPicked = { f -> actions.onSetKeys(f.path) })
                        },
                        firmware = actions.firmware(),
                        onImportFirmware = {
                            envCheckOpen = false
                            pickerReq = PickerRequest(
                                PickerMode.FILE, setOf("zip"), null,
                                locale.str(R.string.fw_pick),
                                onPicked = { f -> actions.onImportFirmware(f) })
                        },
                        onImportProfiles = {
                            envCheckOpen = false
                            pickerReq = PickerRequest(
                                PickerMode.FILE, setOf("zip"), null,
                                locale.str(R.string.profiles_pick),
                                onPicked = { f -> actions.onImportProfiles(f) })
                        },
                        // The online update import finished: the archive row updates itself, this is just to say so
                        onProfilesUpdated = { ok ->
                            if (ok) actions.onToast(
                                locale.str(
                                    R.string.profiles_imported_toast,
                                    environmentCheckViewModel.checks.profilesCount
                                )
                            )
                        },
                        onRunOnboarding = {
                            // the checklist first: it is drawn over the setup and would hide it
                            envCheckOpen = false
                            onboarding.open()
                        },
                        onDismiss = { envCheckOpen = false },
                    )
                }
                if (buildLogId.isNotEmpty()) {
                    BackHandler { buildLogId = "" }
                    data class InitialBuildLog(val text: String, val offset: Long, val length: Long)

                    val page by produceState(initialValue = InitialBuildLog("", 0, 0), buildLogId) {
                        val length =
                            withContext(Dispatchers.IO) { actions.buildLogLength(buildLogId) }
                        val offset = (length - 64 * 1024).coerceAtLeast(0)
                        val text = withContext(Dispatchers.IO) {
                            actions.readBuildLog(
                                buildLogId,
                                offset,
                                64 * 1024
                            )
                        }
                        value = InitialBuildLog(text, offset, length)
                    }
                    LogOverlay(
                        onClose = { buildLogId = "" }, text = page.text,
                        title = actions.titleBuildLog(buildLogId), buildId = buildLogId,
                        initialOffset = page.offset, initialLength = page.length,
                        active = actions.isBuildActive(buildLogId),
                        emptyText = actions.emptyBuildLogMessage(buildLogId),
                        readRange = { offset, length ->
                            actions.readBuildLog(
                                buildLogId,
                                offset,
                                length
                            )
                        },
                        latestLength = { actions.buildLogLength(buildLogId) },
                    )
                }
                // Open-source notice: drawn last, so the player sees it first
                if (ossNotice) {
                    OpenSourceNoticeDialog(
                        onClose = {
                            ossNotice = false
                            prefs.put(PrefsStore.OSS_NOTICE_SHOWN, true)
                        },
                        onRepo = {
                            openRepo(ctx)
                            ossNotice = false
                            prefs.put(PrefsStore.OSS_NOTICE_SHOWN, true)
                        },
                    )
                }
            }
        }
    }
}

/**
 * Open-source notice: this software is free software (GPL-3.0-or-later) and the source is on GitHub; if you paid for it, contact the seller for a refund.
 *
 * It appears once: recorded in prefs, and never again after it is dismissed.
 */
@Composable
private fun OpenSourceNoticeDialog(onClose: () -> Unit, onRepo: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.oss_notice_title), fontWeight = FontWeight.Bold) },
        text = { Text(stringResource(R.string.oss_notice_body)) },
        confirmButton = {
            TextButton(onClick = onClose) {
                Text(
                    stringResource(R.string.oss_notice_ok),
                    color = NxPalette.Building
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onRepo) { Text(stringResource(R.string.oss_notice_repo)) }
        },
    )
}

@Composable
fun MainScreen(
    prefs: PrefsStore, locale: AppLocale, port: PortState, library: LibraryState,
    onboarding: OnboardingState, envBuild: EnvBuildState, drivers: DriverRepository,
    environmentSetup: EnvironmentSetup, actions: AppActions, startTab: Int,
    launchBuildId: String,
    padController: PadCenterController,
    agentSetup: AgentSetup,
    agentState: AgentConversationState,
    pageState: PageStateStore,
    agentGate: AgentGate,
    padCenterOpen: Boolean,
    onPadCenter: (Boolean) -> Unit,
    /** Ask the four-point layout question again from the gamepad centre (null: the centre offers no such action). */
    onLayoutAgain: ((GamepadScan.Info) -> Unit)? = null,
    agentFullOpen: Boolean = false,
    onAgentFull: (Boolean) -> Unit = {},
    onInstallAgent: () -> Unit = {},
    outerOverlayOpen: Boolean = false,
    onRequest: (PickerRequest) -> Unit,
    onDrivers: () -> Unit,
    onLog: (String) -> Unit,
    onEnvCheck: () -> Unit,
    crash: CrashReport? = null,
    onCrashHandled: () -> Unit = {},
    driverFallback: String? = null,
    onDriverFallbackHandled: () -> Unit = {},
    /** Export one title's port archive (the one selected on the library page) */
    onExportGamespec: ((String) -> Unit)? = null,
) {
    var tab by rememberSaveable { mutableIntStateOf(startTab) }
    // Settings is a whole page, covering the top bar and the pages below: entered from the settings icon in the top bar, and closing it returns to the page underneath
    var settingsOpen by remember { mutableStateOf(false) }
    var settingsSection by remember { mutableStateOf(SettingsSection.ENVIRONMENT) }
    // Import a data pack exported by someone else: the plus in the top bar opens this explainer first, and its button then picks the folder
    var importPackHelp by remember { mutableStateOf(false) }
    // The import has to read that folder: do not do it on the main thread
    val scope = rememberCoroutineScope()
    // FAQ: also a whole page, entered from the icon next to settings in the top bar
    var faqOpen by remember { mutableStateOf(false) }
    // Assistant side panel: entered from the assistant icon in the top bar, covering the right edge of the page content.
    // The panel is landscape-native: it does not rotate to portrait; only "expand to full chat" inside the panel opens the portrait full-screen page
    var agentPanelOpen by remember { mutableStateOf(false) }
    // Once the drawer has been opened the first time it stays in the composition (scroll position and layout cache live there); on cold start it is not composed at first —
    // there is no position in the composition to preserve (there was none on the first open anyway), and what is saved is the real, substantial startup cost
    var agentEverOpened by rememberSaveable { mutableStateOf(false) }
    // Archive handling dialog: online update or local import. "Go import" on the build page wakes it.
    // It covers the whole screen, so it is drawn at this layer (a scrim drawn inside a page only covers the strip below the top bar)
    var profilesOpen by remember { mutableStateOf(false) }
    // The list of the games the porter knows: a full cover too (the top bar is under it), and the
    // builds page only reports the intent — a cover drawn in the page covers the strip under the top bar
    var gameListOpen by remember { mutableStateOf(false) }
    // Gamepad centre: entered from the gamepad button in the top bar, covers the whole screen (like the settings page). Whether it is open lives in the activity
    // (the dispatch layer needs to know too: whether pad keys go to the centre or to the page)
    val padDevices by GamepadScan.devices.collectAsStateWithLifecycle()
    val padCtx = LocalContext.current
    val lib = library
    // Who gamepad navigation belongs to: whoever is on top takes the pad.
    // While the gamepad centre is open, pad keys go to the centre (the activity layer does not dispatch them), and the same while something else is still covering.
    val navHost = when {
        outerOverlayOpen || padCenterOpen || profilesOpen || gameListOpen -> NavHost.NONE
        agentFullOpen -> NavHost.AGENT
        // the FAQ can open over the settings page, and it is the one on top then
        faqOpen -> NavHost.FAQ
        settingsOpen -> NavHost.SETTINGS
        lib.selected != null -> NavHost.PANEL
        else -> NavHost.LIBRARY
    }

    // Shoulder buttons switch tabs: tab state lives at this layer, so tab switching happens here too (not while an overlay is open).
    OnNavKey(enabled = navHost == NavHost.LIBRARY) { key ->
        when (key) {
            NavKey.TabLeft -> tab = Tab.LIBRARY.ordinal
            NavKey.TabRight -> tab = Tab.BUILDS.ordinal
            else -> {}
        }
    }
    val libraryViewModel: LibraryViewModel = hiltViewModel()
    val buildsViewModel: BuildsViewModel = hiltViewModel()
    LaunchedEffect(launchBuildId) {
        if (launchBuildId.isNotBlank()) {
            tab = Tab.BUILDS.ordinal
            buildsViewModel.openBuild(launchBuildId)
        }
    }
    val storageViewModel: StorageViewModel = hiltViewModel()
    val updateViewModel: UpdateViewModel = hiltViewModel()
    val environmentCheckViewModel: EnvironmentCheckViewModel = hiltViewModel()
    val environmentCheckUiState by environmentCheckViewModel.uiState.collectAsStateWithLifecycle()
    val installedDrivers by drivers.drivers.collectAsStateWithLifecycle()
    // The entry exists only once the assistant is ready: the engine is there and the master switch is on
    val agentReady = agentSetup.ready
    val agentOn = agentGate.enabled
    val agentVisible = agentReady && agentOn && agentGate.appVisible
    // The moment it closes: both the drawer and the full page fold away; the drawer is not composed afterwards, saving the state it kept
    LaunchedEffect(agentOn) {
        if (!agentOn) {
            agentPanelOpen = false
            if (agentFullOpen) onAgentFull(false)
        }
    }
    // Re-read once after the environment changed (overwrite install): the engine install lives in the assistant's own directory, and an environment rebuild does not touch it,
    // but install/uninstall also goes through this state, so reading it once more does no harm
    LaunchedEffect(environmentCheckViewModel.checks.preparing) {
        if (!environmentCheckViewModel.checks.preparing) agentSetup.refresh()
    }

    // The selected game's background fills the whole screen: the top bar is drawn transparently over it, and the three tabs share this background
    // Blur for the agent drawer: these two page layers are captured by the drawer as the blur backdrop (hazeSource → hazeBlur)
    val agentHaze = rememberHazeState()
    Box(Modifier.fillMaxSize()) {
        HeroBackground(lib.visible().getOrNull(lib.heroIndex), Modifier.hazeSource(agentHaze))
        Column(Modifier.fillMaxSize().hazeSource(agentHaze)) {
            TopBar(
                selected = tab,
                prefs = prefs,
                onSelect = { tab = it.ordinal },
                onRefresh = { lib.rescan() },
                onImportPack = { importPackHelp = true },
                onSettings = { settingsOpen = true },
                onOpenAgent = { agentPanelOpen = true },
                agentVisible = agentVisible,
                padCount = padDevices.size,
                onOpenPadCenter = { onPadCenter(true) },
                chip = environmentCheckUiState.chip,
                onChip = onEnvCheck,
            )
            // Dialog when a new version exists: appears only if a new version was found on cold start
            UpdatePopup(updateViewModel)
            // Assistant onboarding dialog: queued after the update dialog (the two never stack), asked once per version while the assistant is not configured
            val updateState by updateViewModel.uiState.collectAsStateWithLifecycle()
            val updateShowing = updateState.phase == UpdatePhase.AVAILABLE && !updateState.later
            if (!updateShowing && agentSetup.shouldIntroduce && prefs.bool(PrefsStore.OB_COMPLETED)) {
                AgentIntroDialog(
                    onInstall = {
                        agentSetup.markIntroduced()
                        onInstallAgent()
                        settingsSection = SettingsSection.AGENT
                        settingsOpen = true
                    },
                    onDismiss = { agentSetup.markIntroduced() },
                )
            }
            Box(Modifier.weight(1f)) {
                when (Tab.entries[tab]) {
                    Tab.LIBRARY -> LibraryRoute(
                        libraryViewModel, port, actions,
                        onGoBuilds = {
                            buildsViewModel.setTarget(lib.buildsTarget); tab = Tab.BUILDS.ordinal
                        }, onRequest = onRequest,
                        navActive = navHost == NavHost.LIBRARY
                    )

                    Tab.BUILDS -> BuildsRoute(
                        buildsViewModel,
                        prefs.keys,
                        environmentSetup.ready,
                        actions,
                        onRequest,
                        onLog,
                        // The archive dialog covers the whole screen, so it is drawn at this layer: pages only report intent
                        onOpenProfiles = { profilesOpen = true },
                        // The list of the games covers the whole screen too: it is drawn here, not in the page
                        onOpenGameList = { gameListOpen = true },
                    )
                }
            }
            if (port.running || buildsViewModel.gameInfo.reading) {
                ActivityBar(
                    port,
                    reading = buildsViewModel.gameInfo.reading,
                    openBuilds = { tab = Tab.BUILDS.ordinal })
            }
        }
        // The config panel is drawn on top: its scrim must cover the top bar and the whole page
        val panelFile = remember { mutableStateOf<GameEntry?>(null) }
        LaunchedEffect(lib.selected) { if (lib.selected != null) panelFile.value = lib.selected }
        AnimatedVisibility(
            visible = lib.selected != null,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
        ) {
            panelFile.value?.let { f ->
                GameDetailRoute(
                    lib, port, f, installedDrivers, actions,
                    onGoBuilds = {
                        buildsViewModel.setTarget(lib.buildsTarget); tab = Tab.BUILDS.ordinal
                    }, onRequest = onRequest,
                    // The panel covers the top bar, so the entry is carried by the panel itself (inline in the page, not floating)
                    onOpenAgent = { agentPanelOpen = true },
                    agentVisible = agentVisible,
                    onClose = { lib.selected = null },
                    navActive = navHost == NavHost.PANEL
                )
            }
        }
        // Archive handling dialog: covers the whole screen (the top bar is underneath too); closing it returns to the page below.
        // "Go import" on the build page wakes it; a local import then opens the file picker (that layer covers even higher)
        if (profilesOpen) {
            BackHandler { profilesOpen = false; environmentCheckViewModel.cancelPackageUpdate() }
            GameProfilesDialog(
                viewModel = environmentCheckViewModel,
                onLocalImport = {
                    profilesOpen = false
                    onRequest(PickerRequest(PickerMode.FILE, setOf("zip"), null, locale.str(R.string.profiles_pick),
                        onPicked = { f -> actions.onImportProfiles(f) }))
                },
                onUpdated = { ok ->
                    if (ok) actions.onToast(
                        locale.str(R.string.profiles_imported_toast, environmentCheckViewModel.checks.profilesCount)
                    )
                },
                onDismiss = { profilesOpen = false; environmentCheckViewModel.cancelPackageUpdate() },
            )
        }
        // Gamepad centre: covers the whole screen (the top bar is underneath too); closing it returns to the page below
        if (padCenterOpen) {
            PadCenterScreen(
                controller = padController,
                onClose = { onPadCenter(false) },
                onLayoutAgain = onLayoutAgain,
                // Who plays as whom: one global config (shared by all games; when the library page is visible there is no game running anyway)
                assignment = remember { PadPlayers(padCtx, PadPlayers.GLOBAL).load() },
            )
        }
        // Settings page: covers the whole screen (the top bar is underneath too); closing it returns to the page below
        if (settingsOpen) {
            SettingsScreen(
                onboarding, envBuild, installedDrivers, drivers, updateViewModel,
                storageViewModel, actions,
                onRequest, onDrivers,
                section = settingsSection, onSelectSection = { settingsSection = it },
                        onClose = { settingsOpen = false },
                onFaq = { faqOpen = true },
                navActive = navHost == NavHost.SETTINGS
            )
        }
        // FAQ page: also covers the whole screen (the top bar is underneath too); closing it returns to the page below
        if (faqOpen) {
            FaqScreen(
                onClose = { faqOpen = false },
                navActive = navHost == NavHost.FAQ
            )
        }
        // The assistant's chat page: also a full cover, and portrait while it is open (the activity turns
        // the screen for it). It is the assistant's "read and type" room — the quick surface is the side
        // panel, opened from the top bar's assistant icon and drawn further down
        if (agentFullOpen) {
            AgentScreen(
                conversation = agentState,
                onClose = { onAgentFull(false) },
                onOpenSettings = {
                    onAgentFull(false)
                    settingsSection = SettingsSection.AGENT
                    settingsOpen = true
                },
                navActive = navHost == NavHost.AGENT,
                // "Go run it" after a fix: back to the game page by title ID
                onRunGame = { titleId -> actions.onRunByTitleId(titleId) },
            )
        }
        // The assistant's side panel: it docks on the right edge over the page's own content and takes
        // taps — the page beneath keeps its gamepad keys. The top bar's assistant icon opens it, and a
        // game page also has its own "Ask about this game" button inside the page. The rail's quick
        // questions follow the page the player is on (the light version of the context-aware chips —
        // the assistant reads the page state snapshot itself, so the chips need nothing extra)
        val agentChips = when (Tab.entries[tab]) {
            Tab.LIBRARY -> listOf(R.string.agent_chip_crash, R.string.agent_chip_no_build, R.string.agent_chip_playable)
            Tab.BUILDS -> listOf(R.string.agent_chip_build_fail, R.string.agent_chip_build_log, R.string.agent_chip_build_why)
            else -> listOf(R.string.agent_chip_save_backup, R.string.agent_chip_env)
        }
        // Page state the assistant can see: written to a snapshot file that it reads itself (not smuggled inside the player's words).
        // The latest build and build phase are global facts: "build failed/cannot build" can be asked from any page.
        val hero = lib.visible().getOrNull(lib.heroIndex)
        val buildGame = buildsViewModel.gameInfo.info
        val lastRecord = port.history.firstOrNull()
        LaunchedEffect(
            tab, hero?.titleId, buildGame?.titleId,
            port.phase, port.stageOf, port.stages, port.stageName,
            lastRecord?.id, lastRecord?.phase,
        ) {
            val facts = PageFacts.builds(
                stage = if (port.running) "${port.stageOf}/${port.stages} ${port.stageName}".trim() else null,
                last = lastBuildOf(port, lastRecord, lib, AppPaths(padCtx).nxHome),
            )
            val state = when (Tab.entries[tab]) {
                Tab.LIBRARY -> PageState("library", hero?.titleId.orEmpty(), hero?.label.orEmpty(), facts)
                Tab.BUILDS -> PageState("builds", buildGame?.titleId.orEmpty(), buildGame?.name.orEmpty(), facts)
            }
            pageState.setMain(state)
        }
        // The drawer stays in the tree and slides out of the screen when it closes: the scroll
        // position, the laid-out markdown and the half-typed words are still there when it comes back.
        // Before the first open there is nothing to keep, so it is not composed at all — the cold
        // start does not pay for a 700dp sheet nobody has opened yet.
        LaunchedEffect(agentPanelOpen) { if (agentPanelOpen) agentEverOpened = true }
        if (agentEverOpened && agentOn) {
            AgentDrawerHost(
                open = agentPanelOpen && !agentFullOpen,
                conversation = agentState,
                chips = agentChips,
                haze = agentHaze,
                onCollapse = { agentPanelOpen = false },
                onExpand = {
                    agentPanelOpen = false
                    onAgentFull(true)
                },
                onOpenSettings = {
                    agentPanelOpen = false
                    settingsSection = SettingsSection.AGENT
                    settingsOpen = true
                },
                // Export the archive of the selected title: the title is the one written in the page state
                onExportGamespec = onExportGamespec?.let { export ->
                    { val tid = pageState.current().titleId; if (tid.isNotBlank()) export(tid) }
                },
                // "Go run it" after a fix: back to the game page by title ID
                onRunGame = { titleId -> actions.onRunByTitleId(titleId) },
            )
        }
        // The list of the games the porter knows: a full cover, drawn above the page and the top bar
        // (the builds page reports the intent, a cover drawn in the page reaches only the strip under
        // the top bar). Closed with the system back key, the pad's back key, or the close button.
        if (gameListOpen) {
            SupportedGamesOverlay(onClose = { gameListOpen = false })
        }
        // Import explainer: the plus in the top bar opens this first, and its button then picks the folder
        if (importPackHelp) {
            AlertDialog(
                onDismissRequest = { importPackHelp = false },
                title = { Text(locale.str(R.string.lib_pack_import_title)) },
                text = { Text(locale.str(R.string.lib_pack_import_text)) },
                confirmButton = {
                    TextButton(onClick = {
                        importPackHelp = false
                        onRequest(PickerRequest(PickerMode.DIR, emptySet(), File("/storage"),
                            locale.str(R.string.lib_pack_import_pick),
                            onPicked = { dir ->
                                // Registration has to read that folder (and point the pack's own row at where it is now): do not do it on the main thread
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) { lib.importPack(dir) }
                                    actions.onToast(
                                        if (result.ok) locale.str(R.string.lib_pack_import_done, result.name.ifEmpty { result.titleId })
                                        else locale.str(importFailureText(result.failure))
                                    )
                                }
                            }))
                    }) { Text(locale.str(R.string.lib_pack_import_pick)) }
                },
                dismissButton = {
                    TextButton(onClick = { importPackHelp = false }) { Text(locale.str(R.string.common_cancel)) }
                },
            )
        }
        // Crash dialog: drawn on top. Three paths, from light to heavy — rebuild, re-port, feedback.
        crash?.let { report ->
            val entry = lib.games.firstOrNull { it.titleId.equals(report.titleId, ignoreCase = true) }
            val pack = entry?.pack
            CrashDialog(
                crash = report,
                canRebuild = pack != null,
                onRebuild = {
                    val p = pack ?: return@CrashDialog
                    onCrashHandled()
                    actions.onRunRebuild(p.pack, report.name)
                },
                onPortAgain = {
                    onCrashHandled()
                    val src = entry?.source
                    if (src != null) {
                        buildsViewModel.setTarget(src)
                        tab = Tab.BUILDS.ordinal
                    } else {
                        // The source file is gone: ask the player to pick one again (same as "Build" in the details drawer)
                        onRequest(PickerRequest(PickerMode.FILE, GAME_FILE_EXTENSIONS, File("/storage"),
                            locale.str(R.string.builds_choose_game_file),
                            onPicked = { f ->
                                buildsViewModel.setTarget(f)
                                tab = Tab.BUILDS.ordinal
                            }))
                    }
                },
                onReport = {
                    onCrashHandled()
                    openIssues(padCtx)
                },
                onClose = onCrashHandled,
            )
        }
        // A named driver that could not load falls back to the device's driver with only a log line. Tell
        // the player on the Library: they should not discover changed rendering by surprise in the game.
        if (driverFallback != null) {
            AlertDialog(
                onDismissRequest = onDriverFallbackHandled,
                modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 520.dp).fillMaxWidth(),
                title = { Text(locale.str(R.string.driver_fallback_title), fontWeight = FontWeight.Bold) },
                text = {
                    Text(locale.str(R.string.driver_fallback_text, driverFallback.orEmpty()),
                        style = MaterialTheme.typography.bodyMedium)
                },
                confirmButton = {
                    TextButton(onClick = onDriverFallbackHandled) { Text(locale.str(R.string.common_ok)) }
                },
            )
        }
    }
}

/** Why the import failed: the data layer gives a code, and this turns it into a sentence */
private fun importFailureText(code: String?): Int = when (code) {
    "not_a_folder" -> R.string.lib_pack_import_not_folder
    "no_manifest" -> R.string.lib_pack_import_no_manifest
    "bad_title_id" -> R.string.lib_pack_import_bad_id
    "no_romfs" -> R.string.lib_pack_import_no_romfs
    "already_imported" -> R.string.lib_pack_import_already
    else -> R.string.lib_pack_import_failed
}

@Composable
private fun TopBar(
    selected: Int, prefs: PrefsStore, onSelect: (Tab) -> Unit, onRefresh: () -> Unit,
    onImportPack: () -> Unit,
    onSettings: () -> Unit,
    onOpenAgent: () -> Unit, agentVisible: Boolean,
    padCount: Int, onOpenPadCenter: () -> Unit,
    chip: EnvCheck.Chip, onChip: () -> Unit
) {
    var hour24 by remember { mutableStateOf(prefs.bool(PrefsStore.TIME_24_HOUR, true)) }
    val now by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(10_000)
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val time = remember(now, hour24, locale) { TopBarTime.format(now, hour24, locale) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 14.dp),
    ) {
        Image(painterResource(R.drawable.ic_launcher_mark), null, Modifier.size(32.dp))
        // Branding: the name lives only in app_name; the trailing mark (X) uses the brand colour on its own
        val brand = stringResource(R.string.app_name)
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onBackground)) {
                    append(
                        brand.dropLast(
                            1
                        )
                    )
                }
                withStyle(SpanStyle(color = NxPalette.Brand)) { append(brand.takeLast(1)) }
            },
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(start = 8.dp, end = 30.dp),
        )
        Tab.entries.forEachIndexed { i, t ->
            Text(
                stringResource(t.label),
                style = MaterialTheme.typography.titleLarge,
                color = if (i == selected) MaterialTheme.colorScheme.onBackground else NxPalette.Unbuilt,
                modifier = Modifier
                    .clickable { onSelect(t) }
                    .padding(end = 26.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        // So no extra spacing is inserted here, otherwise the icons get stretched apart
        // Import a data pack exported by someone else: read an explainer first, then pick the folder
        TopIcon(Icons.Filled.Add, stringResource(R.string.lib_pack_import_action), onImportPack)
        // Rescan the library
        TopIcon(Icons.Filled.Refresh, stringResource(R.string.app_refresh_library), onRefresh)
        // Gamepad centre: the top-bar entry (one dot lights per connected pad)
        PadIcon(padCount, onOpenPadCenter)
        // Settings: it is a whole page, entered from this icon
        TopIcon(Icons.Filled.Settings, stringResource(R.string.app_tab_settings), onSettings)
        // The assistant: the icon opens its side panel; the panel's "open the chat" takes the portrait room
        if (agentVisible) {
            TopIcon(Icons.Filled.SmartToy, stringResource(R.string.agent_entry), onOpenAgent)
        }
        // The button cluster ends here: the environment status pill is a status, not a button, but it keeps the same rhythm as the icons:
        // 10dp on each side of an icon; within the pill's 42dp target the 18dp dot has 12dp on each side, so no extra gap is added
        EnvChip(chip, onChip)
        val clockAction = stringResource(R.string.clock_toggle_format)
        val clockState = stringResource(
            if (hour24) R.string.clock_format_24 else R.string.clock_format_12,
        )
        val toggleClock = {
            hour24 = !hour24
            prefs.put(PrefsStore.TIME_24_HOUR, hour24)
        }
        Text(
            time,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(start = 6.dp)
                .pointerInput(Unit) { detectTapGestures { toggleClock() } }
                .semantics {
                    contentDescription = clockAction
                    stateDescription = clockState
                    role = Role.Button
                    onClick(label = clockAction) {
                        toggleClock()
                        true
                    }
                },
        )
    }
}

/** The gamepad entry: the icon is lit while pads are connected, and the small number at the bottom right is how many. */
@Composable
private fun PadIcon(padCount: Int, onClick: () -> Unit) {
    val description = stringResource(R.string.app_pad_center_connected, padCount)
    Box(
        Modifier
            // 42dp: as wide as TopIcon (22dp icon + 10dp padding on each side), so the centre lands on the same rhythm
            .size(42.dp)
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = description
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.SportsEsports,
            null,
            Modifier.size(22.dp),
            tint = if (padCount > 0) MaterialTheme.colorScheme.onBackground else NxPalette.Unbuilt,
        )
        if (padCount > 0) {
            // The number is stacked on the icon's bottom right rather than placed beside it: that way the icon always sits in the exact centre of its cell,
            // and the whole row of icons does not shift when a pad connects
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = (-3).dp, y = (-3).dp)
                    .size(14.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (padCount > 9) "9+" else "$padCount",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 9.sp,
                    lineHeight = 9.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    // The number is already in the button's description, so it need not be read again
                    modifier = Modifier.clearAndSetSemantics { },
                )
            }
        }
    }
}

@Composable
private fun TopIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onBackground)
    }
}

/** The port's progress, always in sight at the bottom while it runs; tapping opens the builds page */
@Composable
private fun ActivityBar(port: PortState, reading: Boolean, openBuilds: () -> Unit) {
    val secs = elapsedSecs(port.startedAt)
    GlassSheet(modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 8.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable { openBuilds() }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = NxPalette.Building,
                )
                if (port.running) {
                    Text(
                        GameIdentity.displayName(File(port.gameFile)),
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f), maxLines = 1,
                    )
                    Text(
                        stringResource(
                            R.string.app_stage_and_time,
                            port.stageOf, port.stages, secs / 60, secs % 60
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    // Reading the selected game (the porter is looking at what it is): one line, so the player knows it is still busy
                    Text(
                        stringResource(R.string.builds_info_reading),
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f), maxLines = 1,
                    )
                }
            }
            if (port.running) {
                val detail = listOfNotNull(
                    port.stageTitle.takeIf { it.isNotEmpty() },
                    port.stageCount,
                    port.stageStep.takeIf { port.stageTitle == port.stageName && it.isNotEmpty() },
                ).joinToString(" · ")
                if (detail.isNotEmpty()) {
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    )
                }
            }
            if (port.running) {
                LinearProgressIndicator(
                    progress = { port.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp),
                    color = NxPalette.Building,
                )
            }
        }
    }
}
