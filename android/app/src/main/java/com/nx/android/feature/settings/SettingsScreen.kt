package com.nx.android.feature.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.R
import com.nx.android.appstate.EnvBuildState
import com.nx.android.appstate.OnboardingState
import com.nx.android.feature.storage.StorageViewModel
import com.nx.android.feature.storage.StorageSection
import com.nx.android.agent.ui.AgentSettingsSection
import com.nx.android.feature.updates.UpdateViewModel
import com.nx.android.data.AppLocale
import com.nx.android.data.PrefsStore
import com.nx.android.domain.drivers.Driver
import com.nx.android.domain.drivers.DriverRepository
import com.nx.android.data.LosslessDll
import com.nx.android.app.AppActions
import com.nx.android.core.ui.LocalAppLocale
import com.nx.android.game.hud.loaderPresent
import com.nx.android.core.ui.components.ActionRow
import com.nx.android.core.ui.components.ChoiceRow
import com.nx.android.core.ui.components.CheatsHint
import com.nx.android.core.ui.components.CheatsRow
import com.nx.android.core.ui.components.CloseIcon
import com.nx.android.core.ui.components.FirmwareHint
import com.nx.android.core.ui.components.FirmwareRow
import com.nx.android.core.ui.components.Hint
import com.nx.android.core.ui.components.InfoRow
import com.nx.android.core.ui.components.NoteRow
import com.nx.android.core.ui.components.PageScrim
import com.nx.android.feature.filepicker.PickerMode
import com.nx.android.feature.filepicker.PickerRequest
import com.nx.android.core.ui.components.QuietButton
import com.nx.android.core.ui.components.StatusDot
import com.nx.android.core.ui.components.SubtitleRow
import com.nx.android.core.ui.components.SwitchRow
import com.nx.android.core.ui.components.rememberPageScroll
import com.nx.android.core.ui.components.step
import com.nx.android.core.ui.failureText
import com.nx.android.core.ui.nav.NavKey
import com.nx.android.core.ui.nav.OnNavKey
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.feature.updates.UpdateCheckRow
import com.nx.android.feature.updates.openRepo
import kotlinx.coroutines.launch
import java.io.File

/**
 * Settings page: sections in the left column, content in the right.
 *
 * It is a whole page that covers the top bar and the page below (entered from the settings icon in the top bar;
 * closing it returns to that page). There are always five sections (see [SettingsSection]), in a fixed order, with
 * content supplied per section. The section selected on the left expands on the right, and the right side scrolls
 * on its own; switching sections sends the right side's scroll position back to the top.
 *
 * The settings themselves are the same as before: environment status and prepare/reset, the prod.keys path, Vulkan
 * drivers (install/delete/download/import), frame generation's Lossless.dll, version and check for updates,
 * interface language, rerun onboarding. Each item takes one row (the rows in `ui/components/SettingsRows.kt`). Logs
 * are not here: a build's are in the detail of that task on the build page, and a game's are under "Share log" in
 * the game detail drawer. Storage usage is the fifth section (see `ui/settings/StorageSection.kt`): it only reports
 * numbers.
 *
 * Sections are state supplied from outside ([section] and [onSelectSection]): close the page and open it again and
 * the section the player last viewed is still there; entering from elsewhere with a section given also works.
 *
 * The driver download page covers the whole screen and is composed further up (App.kt), so this page only asks for it.
 */
enum class SettingsSection(@StringRes val title: Int) {
    ENVIRONMENT(R.string.env_section),
    STORAGE(R.string.set_section_storage),
    DRIVERS(R.string.driver_section),
    DISPLAY(R.string.set_section_display),
    AGENT(R.string.set_section_agent),
    ABOUT(R.string.set_section_about),
}

@Composable
fun SettingsScreen(ob: OnboardingState, build: EnvBuildState, drivers: List<Driver>, driverRepository: DriverRepository, update: UpdateViewModel,
                   storageViewModel: StorageViewModel,
                   actions: AppActions, onRequest: (PickerRequest) -> Unit,
                   onDrivers: () -> Unit,
                   section: SettingsSection, onSelectSection: (SettingsSection) -> Unit,
                   onClose: () -> Unit, onFaq: () -> Unit = {}, navActive: Boolean = false) {
    val scroll = rememberPageScroll()
    LaunchedEffect(section) { scroll.scrollTo(0) }
    BackHandler { onClose() }
    // The gamepad's back key: same route as the system back key (this page only does "can be closed")
    OnNavKey(enabled = navActive) { key ->
        if (key == NavKey.Back) onClose()
    }

    // It is a page, not something floating above: it covers everything, keeping not even rounded corners
    Box(Modifier.fillMaxSize().background(NxPalette.Surface)) {
        // A tap that misses the page's own controls stops here, not on the library's Run button.
        PageScrim()
        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Page header: this page's own name and the way out
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.app_tab_settings),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                CloseIcon(onClose)
            }
            Row(Modifier.fillMaxSize()) {
                // Left column: section entries (10dp corners; selected is a cream fill + dark text, the same set as the app's selection pills)
                Column(
                    Modifier.width(150.dp).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SettingsSection.entries.forEach { s ->
                        RailItem(stringResource(s.title), s == section) { onSelectSection(s) }
                    }
                }
                Spacer(Modifier.width(16.dp))
                Column(
                    Modifier.weight(1f).fillMaxHeight().verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    when (section) {
                        SettingsSection.ENVIRONMENT -> EnvironmentSection(ob, build, actions, onRequest)
                        SettingsSection.STORAGE -> StorageSection(storageViewModel, actions, onRequest)
                        SettingsSection.DRIVERS -> DriversSection(drivers, driverRepository, actions, onRequest, onDrivers)
                        SettingsSection.DISPLAY -> DisplaySection(actions, onRequest)
                        // the assistant's page owns its view model: before the player opens it, nothing of it is read
                        SettingsSection.AGENT -> AgentSettingsSection(hiltViewModel())
                        SettingsSection.ABOUT -> AboutSection(ob, update, actions, onFaq)
                    }
                }
            }
        }
    }
}

/** One section entry in the left column */
@Composable
private fun RailItem(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.titleMedium,
        color = if (selected) NxPalette.Background else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) NxPalette.Cream else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

/**
 * Environment: the porting environment's status, prepare and reset, and the prod.keys path.
 *
 * The entry point for the environment check is the capsule in the top bar (there is another place too); this row is
 * where the path is changed in settings.
 */
@Composable
private fun EnvironmentSection(ob: OnboardingState, build: EnvBuildState, actions: AppActions, onRequest: (PickerRequest) -> Unit) {
    val locale = LocalAppLocale.current

    InfoRow(
        title = stringResource(R.string.env_check_env),
        note = when {
            build.running -> stringResource(R.string.onb_building, build.progress)
            ob.envReady -> if (ob.lastCheck.isEmpty()) stringResource(R.string.env_ready)
                           else stringResource(R.string.env_ready_detail, ob.lastCheck)
            else -> stringResource(R.string.env_not_ready)
        },
        leading = {
            if (build.running) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = NxPalette.Cream)
            } else {
                StatusDot(if (ob.envReady) NxPalette.Ready else NxPalette.Danger)
            }
        },
    )
    ActionRow(
        title = stringResource(R.string.onb_prepare_env),
        label = stringResource(R.string.common_prepare),
        enabled = !build.running,
    ) { ob.unpack() }
    KeysRow(actions, onRequest)
    // Firmware: one copy for the whole device (optional). An imported zip is extracted into the app's private directory and passed to the porter as a whole during porting
    FirmwareRow(
        imported = actions.firmware(),
        onImport = {
            onRequest(PickerRequest(PickerMode.FILE, setOf("zip"), null, locale.str(R.string.fw_pick),
                onPicked = { f -> actions.onImportFirmware(f) }))
        },
        onClear = { actions.onClearFirmware() },
    )
    FirmwareHint()
    // Cheats: one copy imported by the player (the app ships no cheats: Atmosphère files from the community are imported by the player)
    CheatsRow(
        games = actions.cheatGames(),
        files = actions.cheatFiles(),
        onImport = {
            onRequest(PickerRequest(PickerMode.FILE, setOf("zip"), null, locale.str(R.string.cheats_pick),
                onPicked = { f -> actions.onImportCheats(f) }))
        },
        onClear = { actions.onClearCheats() },
    )
    CheatsHint()
}

/** The prod.keys path row: status dot + path + change */
@Composable
private fun KeysRow(actions: AppActions, onRequest: (PickerRequest) -> Unit) {
    val locale = LocalAppLocale.current
    val keys = actions.keys()
    InfoRow(
        title = "prod.keys",
        value = keys.ifEmpty { stringResource(R.string.set_keys_not_set) },
        leading = { StatusDot(if (keys.isNotBlank() && File(keys).isFile()) NxPalette.Ready else NxPalette.Danger, 8.dp) },
        trailing = {
            QuietButton(stringResource(R.string.common_modify), onClick = {
                onRequest(PickerRequest(PickerMode.FILE, emptySet(), null, locale.str(R.string.onb_choose_prod_keys),
                    onPicked = { f -> actions.onSetKeys(f.path) }))
            })
        },
    )
}

/** The default driver's choices: the device's own, then every installed driver. */
@Composable
private fun DefaultDriverPicker(
    current: String,
    drivers: List<Driver>,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val systemDriver = stringResource(R.string.driver_system_default)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.driver_default)) },
        text = {
            // The list is longer than the dialog on a player with several drivers: it scrolls, the title stays
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                TextButton(onClick = { onPick(null) }) {
                    Text(if (current.isBlank()) "✓ $systemDriver" else systemDriver)
                }
                for (d in drivers) {
                    TextButton(onClick = { onPick(d.library.absolutePath) }) {
                        Text(if (d.library.absolutePath == current) "✓ ${d.label}" else d.label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
    )
}

/**
 * Vulkan drivers: device-level drivers are installed, deleted and downloaded here. Which driver a game uses is up
 * to each game, chosen in the library drawer (written into the pack's env.txt).
 */
@Composable
private fun DriversSection(drivers: List<Driver>, repository: DriverRepository, actions: AppActions, onRequest: (PickerRequest) -> Unit,
                           onDrivers: () -> Unit) {
    val locale = LocalAppLocale.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // The default driver: every game that has not picked one of its own runs on it. A path whose driver was
    // deleted is no default at all, so the row falls back to the device's own and the stale path is cleared.
    val prefs = remember { PrefsStore(context) }
    var preset by remember { mutableStateOf(prefs.str(PrefsStore.DEFAULT_DRIVER)) }
    LaunchedEffect(drivers) {
        if (preset.isNotBlank() && drivers.none { it.library.absolutePath == preset }) {
            prefs.put(PrefsStore.DEFAULT_DRIVER, "")
            preset = ""
        }
    }
    var pickingDefault by remember { mutableStateOf(false) }
    ActionRow(
        title = stringResource(R.string.driver_default),
        label = stringResource(R.string.driver_default_set),
        note = drivers.firstOrNull { it.library.absolutePath == preset }?.label
            ?: stringResource(R.string.driver_system_default),
    ) { pickingDefault = true }
    if (pickingDefault) {
        DefaultDriverPicker(preset, drivers,
            onPick = { path -> prefs.put(PrefsStore.DEFAULT_DRIVER, path.orEmpty()); preset = path.orEmpty(); pickingDefault = false },
            onDismiss = { pickingDefault = false })
    }

    // Installed drivers
    for (d in drivers) {
        InfoRow(
            title = d.label,
            note = listOfNotNull(d.vendor.takeIf { it.isNotEmpty() }, d.library.name).joinToString(" · "),
            trailing = {
                QuietButton(stringResource(R.string.common_delete), {
                    scope.launch {
                        if (repository.remove(d.id)) actions.onToast(locale.str(R.string.driver_deleted, d.name))
                        else actions.onToast(locale.str(R.string.driver_delete_failed))
                    }
                })
            },
        )
    }
    ActionRow(title = stringResource(R.string.driver_download_action), label = stringResource(R.string.common_download)) {
        onDrivers()
    }
    ActionRow(title = stringResource(R.string.driver_import_from_file), label = stringResource(R.string.common_import)) {
        onRequest(PickerRequest(PickerMode.FILE, setOf("zip", "so"), null, locale.str(R.string.driver_choose), onPicked = { f ->
            scope.launch {
                val r = repository.install(f)
                r.fold(
                    onSuccess = {
                        actions.onToast(locale.str(R.string.driver_installed, it.label))
                        // A valid driver is still useless without the loader in this APK. Say so at the
                        // point of import as well as at launch; the game would otherwise fall back silently.
                        if (!loaderPresent(context.applicationInfo.nativeLibraryDir))
                            actions.onToast(locale.str(R.string.driver_not_loaded))
                    },
                    onFailure = { actions.onToast(locale.str(R.string.lib_import_failed, failureText(locale, it))) },
                )
            }
        }))
    }
    NoteRow(stringResource(R.string.driver_installed_hint))
}

/**
 * Display: frame generation (Lossless.dll). A one-off device-level setting; the state follows the private copy,
 * and a selection is verified and copied (nothing bundled, nothing downloaded).
 */
@Composable
private fun DisplaySection(actions: AppActions, onRequest: (PickerRequest) -> Unit) {
    val locale = LocalAppLocale.current
    val context = LocalContext.current
    var model by remember { mutableStateOf(LosslessDll.ensure(context)?.absolutePath) }

    SubtitleRow(stringResource(R.string.fg_section))
    // One row: state + one action (pick one to install, or swap it). There is no "rediscover" button:
    // the private copy refreshes itself before every game launch and on every entry into this section.
    InfoRow(
        title = "Lossless.dll",
        note = if (model != null) stringResource(R.string.fg_ready, model!!) else stringResource(R.string.fg_not_found),
        trailing = {
            QuietButton(stringResource(if (model != null) R.string.common_change else R.string.common_choose), onClick = {
                onRequest(PickerRequest(PickerMode.FILE, emptySet(), null, locale.str(R.string.fg_choose), onPicked = { f ->
                    if (LosslessDll.install(context, f)) {
                        model = LosslessDll.ensure(context)?.absolutePath
                        actions.onToast(locale.str(R.string.fg_ready_short))
                    } else actions.onToast(locale.str(R.string.fg_not_a_dll))
                }))
            })
        },
    )
    NoteRow(stringResource(R.string.fg_hint))
}

/**
 * About: version number (tap to open the GitHub repo), check for updates, interface language, rerun onboarding.
 *
 * The language here is the app's own, a different thing from each game's language: a game's language is in the
 * library drawer, one per game.
 */
@Composable
private fun AboutSection(ob: OnboardingState, update: UpdateViewModel, actions: AppActions, onFaq: () -> Unit) {
    val ctx = LocalContext.current
    val locale = LocalAppLocale.current
    // Whether a file manager can see the app's private directory (runtimes, saves, logs). This one follows the setting.
    var fileProviderOn by remember { mutableStateOf(actions.fileProvider()) }

    // Tap the version number to open the GitHub repo
    InfoRow(title = stringResource(R.string.set_version), value = actions.version(), onClick = { openRepo(ctx) })
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    // Whether there is a new version: the player checks once and the result is shown right there
    UpdateCheckRow(update)
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    // FAQ: used to be in the top bar, now collected into settings; the top bar is given over to the assistant and environment status
    ActionRow(
        title = stringResource(R.string.app_faq),
        label = stringResource(R.string.set_open),
    ) { onFaq() }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    // Interface language: the player's choice, or follow the system when unset. Changing it takes effect immediately (the whole tree re-reads its resources)
    val modes = AppLocale.Mode.entries.toList()
    ChoiceRow(
        title = stringResource(R.string.set_language_title),
        value = languageLabel(locale.mode),
        note = stringResource(R.string.set_language_note),
        onPrev = { locale.pick(step(modes, locale.mode, -1)) },
        onNext = { locale.pick(step(modes, locale.mode, +1)) },
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    // Hand the private directory to file managers: the system documents provider mounts the app's directory as a root, so in a file manager the player can
    // see the runtimes, saves and logs, and edit them. Turn it off and that root disappears.
    SwitchRow(
        title = stringResource(R.string.set_file_provider_title),
        checked = fileProviderOn,
        note = stringResource(R.string.set_file_provider_note),
        onChange = { on ->
            actions.onSetFileProvider(on)
            fileProviderOn = on
        },
    )
    ActionRow(
        title = stringResource(R.string.set_rerun_onboarding),
        label = stringResource(R.string.set_run_onboarding),
        note = stringResource(R.string.set_rerun_onboarding_hint),
    ) { ob.open() }
}

/** The value in the middle of the language row: which option is current */
@Composable
private fun languageLabel(mode: AppLocale.Mode): String = when (mode) {
    AppLocale.Mode.SYSTEM -> stringResource(R.string.set_language_system)
    AppLocale.Mode.ZH -> stringResource(R.string.set_language_zh)
    AppLocale.Mode.EN -> stringResource(R.string.set_language_en)
}
