package com.nx.android.feature.builds

import androidx.compose.material3.Checkbox
import com.nx.android.domain.porting.PortPhase

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.R
import com.nx.android.appstate.LibraryState
import com.nx.android.appstate.PortState
import com.nx.android.domain.ALIAS_AUTO
import com.nx.android.domain.GameFile
import com.nx.android.domain.GameIdentity
import com.nx.android.domain.GameInfo
import com.nx.android.domain.GameProfileStatus
import com.nx.android.domain.GAME_FILE_EXTENSIONS
import com.nx.android.domain.GameStatus
import com.nx.android.domain.LibraryLogic
import com.nx.android.domain.Ported
import com.nx.android.app.AppActions
import com.nx.android.core.ui.LocalAppLocale
import com.nx.android.core.ui.components.CapsuleButton
import com.nx.android.core.ui.components.Hint
import com.nx.android.feature.filepicker.PickerMode
import com.nx.android.feature.filepicker.PickerRequest
import com.nx.android.core.ui.components.PickRow
import com.nx.android.core.ui.components.QuietButton
import com.nx.android.core.ui.components.Section
import com.nx.android.core.ui.components.StatusDot
import com.nx.android.core.ui.components.rememberPageScroll
import com.nx.android.core.ui.elapsedSecs
import com.nx.android.core.ui.theme.GlassPanel
import com.nx.android.core.ui.theme.NxPalette
import java.io.File

/** A filename that includes a title ID must agree with the card being rebuilt. Renamed files are allowed. */
private fun sourceMatchesTarget(target: File, candidate: File): Boolean {
    val expected = GameIdentity.titleIdIn(target.name) ?: return true
    return LibraryLogic.sourceMatchesTitle(candidate.name, expected)
}

/**
 * Build page: a workbench for starting and tracking ports, with cards ordered by porting step—target (game and its parameters), progress and cancellation, output, logs, history.
 * Tapping "▶ Build" in the game library brings the game here (buildsTarget); the start button is here, as are the prerequisite checks and explanations.
 *
 * The game-profile handling dialog (online update or local import) is not drawn here: it must cover the entire screen, but drawing it inside the page only covers the gap between the top bar and content
 * (the page is a scrolling column, so the overlay scrolls with it). This only reports an intent; the outer layer uses it to draw the dialog over the entire screen.
 */
@Composable
fun BuildsRoute(viewModel: BuildsViewModel, keys: String, envReady: Boolean,
                actions: AppActions, onRequest: (PickerRequest) -> Unit, onLog: (String) -> Unit,
                onOpenProfiles: () -> Unit, onOpenGameList: () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val locale = LocalAppLocale.current
    LaunchedEffect(uiState.running) { if (uiState.running) viewModel.buildStarted() }
    // Game profile: the player may have just imported one, so read the import result once when entering the page.
    LaunchedEffect(Unit) { viewModel.refreshProfiles() }
    // What the page itself needs to say (a game without a profile was selected for an experimental port): the screen reads it aloud.
    LaunchedEffect(viewModel.noticeSeq) {
        when (viewModel.notice) {
            BuildsNotice.EXPERIMENTAL_AUTO -> {
                viewModel.clearNotice()
                actions.onToast(locale.str(R.string.builds_experimental_auto))
            }
            null -> Unit
        }
    }
    BuildsScreen(viewModel.library, viewModel, uiState, keys, envReady, actions, onRequest, onLog,
        onImportProfiles = onOpenProfiles, onOpenGameList = onOpenGameList)
}

@Composable
private fun BuildsScreen(lib: LibraryState, viewModel: BuildsViewModel, uiState: BuildsUiState,
                         keys: String, envReady: Boolean, actions: AppActions,
                         onRequest: (PickerRequest) -> Unit, onLog: (String) -> Unit,
                         onImportProfiles: () -> Unit, onOpenGameList: () -> Unit) {
    val locale = LocalAppLocale.current
    val running = uiState.running
    val target = uiState.target?.let(::File) ?: uiState.gameFile.takeIf { running }?.let { File(it) }
    val selected = uiState.history.firstOrNull { it.id == viewModel.selectedBuildId }
    val current = uiState.history.firstOrNull { it.id == viewModel.port.buildId }

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberPageScroll()).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            selected != null -> TaskDetail(
                lib, selected, viewModel, actions, onLog,
                active = selected.id == viewModel.port.buildId && running,
                onBack = { viewModel.closeBuild() },
            )
            target != null && viewModel.preparing && !running ->
                TargetCard(lib, uiState, viewModel, keys, envReady, target, actions, onRequest)
            current != null -> TaskDetail(
                lib, current, viewModel, actions, onLog,
                active = running,
                onBack = { viewModel.closeBuild() },
            )
            running -> ProgressCard(uiState, actions)
            else -> {
                Section(stringResource(R.string.builds_start_title)) {
                    Text(stringResource(R.string.builds_start_hint), style = MaterialTheme.typography.bodyMedium)
                    // Game profile: the App does not ship one; the player imports it. Without a profile, porting can only guess blindly.
                    val profiles = viewModel.profilesCount
                    val ported = viewModel.profilesPorted
                    if (profiles > 0) {
                        Hint(
                            if (ported > 0) stringResource(R.string.builds_profiles_ready_ported, profiles, ported)
                            else stringResource(R.string.builds_profiles_ready, profiles),
                            size = 11.sp,
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.builds_profiles_missing), style = MaterialTheme.typography.bodySmall,
                                color = NxPalette.Building)
                            TextButton(
                                onClick = onImportProfiles,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.heightIn(min = 30.dp),
                            ) {
                                Text(stringResource(R.string.builds_profiles_import),
                                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    // The main action and the secondary one: picking the file is what this page is for, the list is there to be read
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CapsuleButton(stringResource(R.string.builds_choose_game_file), onClick = {
                            onRequest(PickerRequest(PickerMode.FILE, GAME_FILE_EXTENSIONS, File("/storage"),
                                locale.str(R.string.builds_choose_game_file), onPicked = { viewModel.setTarget(it) }))
                        }, modifier = Modifier.weight(1f))
                        QuietButton(stringResource(R.string.builds_game_list), onClick = onOpenGameList)
                    }
                }
                if (uiState.history.isNotEmpty()) History(uiState, viewModel)
            }
        }
        Spacer(Modifier.height(12.dp))
    }
    }
}

@Composable
private fun TaskDetail(lib: LibraryState, record: PortState.Record, viewModel: BuildsViewModel,
                       actions: AppActions, onLog: (String) -> Unit, active: Boolean,
                       onBack: () -> Unit) {
    val lines = viewModel.logTail(record.id)
    // Cancelling a port requires confirmation: it kills the running build, and an accidental tap means it is gone.
    var confirmCancel by remember { mutableStateOf(false) }
    // The current run: the stopwatch starts at its beginning (record.seconds is only written when it ends and is always 0 while running).
    val secs = if (active) elapsedSecs(record.startedAt) else record.seconds
    Section(stringResource(R.string.builds_result)) {
        Text(File(record.game).name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        // Status and elapsed time on the same line: directly below the name is "what happened, how long".
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PhaseChip(if (active) PortPhase.RUNNING else record.phase)
            Text(
                stringResource(R.string.builds_history_seconds, (secs / 60).toString(), (secs % 60).toString()),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (active) {
            // The stage name and progress bar must wait for the porter to report a stage; the cancel button cannot—the opening phase must also be abortable.
            if (viewModel.port.stageName.isNotEmpty()) {
                Text(viewModel.port.stageTitle, style = MaterialTheme.typography.bodySmall)
                viewModel.port.stageCount?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = NxPalette.Building)
                }
                LinearProgressIndicator(progress = { viewModel.port.progress }, modifier = Modifier.fillMaxWidth().height(6.dp))
            }
            QuietButton(stringResource(R.string.builds_cancel_port), { confirmCancel = true }, modifier = Modifier.fillMaxWidth())
        }
        record.config?.let { config ->
            val options = listOfNotNull(
                stringResource(R.string.builds_touch_game).takeIf { config.touch },
                stringResource(R.string.builds_60fps).takeIf { config.fps60 },
                stringResource(R.string.builds_experimental).takeIf { config.experimental },
                stringResource(R.string.builds_allow_damaged).takeIf { config.allowDamaged },
                if (config.aliasHeadroom >= 0) stringResource(R.string.builds_alias_short, config.aliasHeadroom) else null,
                config.sharedFont.takeIf { it.isNotBlank() }?.let { stringResource(R.string.builds_shared_font_short, File(it).name) },
                stringResource(R.string.builds_mt_replay).takeIf { config.mtReplay },
            ).ifEmpty { listOf(stringResource(R.string.builds_default_options)) }
            Hint(stringResource(R.string.builds_used_options, options.joinToString(" · ")))
        }
        if (record.legacy) Text(stringResource(R.string.builds_log_legacy), style = MaterialTheme.typography.bodySmall)
        else if (!record.logAvailable) Text(stringResource(R.string.builds_log_unavailable), style = MaterialTheme.typography.bodySmall,
            color = NxPalette.Danger)
        LogTail(lines)
        if (record.phase == PortPhase.FAILED && lines.any { it.contains("NSP is damaged", ignoreCase = true) })
            Hint(stringResource(R.string.builds_damaged_failure_hint))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onLog(record.id) }) { Text(stringResource(R.string.builds_log_view)) }
            if (record.logAvailable && lines.isNotEmpty()) TextButton(onClick = { actions.onShareBuildLog(record.id) }) {
                Text(stringResource(R.string.builds_log_share))
            }
        }
        // No "Run" here: the output may have been deleted and must be rechecked before launch. The game library is where games are run.
        if (record.phase != PortPhase.DONE && lib.portOf(File(record.game)) != null)
            Hint(stringResource(R.string.builds_old_pack_still_usable))
        // Bottom row: rebuild and back side by side, equal width. No Back while running—this page has only one job.
        if (!active) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            QuietButton(stringResource(R.string.builds_build_again), {
                viewModel.setTarget(File(record.game), record.config, savedConfigMissing = record.config == null)
            }, modifier = Modifier.weight(1f))
            QuietButton(stringResource(R.string.common_back), onBack, modifier = Modifier.weight(1f))
        }
    }
    if (confirmCancel) CancelConfirmDialog(onCancel = actions.onCancelPort, onDismiss = { confirmCancel = false })
}

/**
 * Confirmation dialog for cancelling a port: the result card and progress card perform the same action, so they use the same wording.
 * The confirmation for cancelling a port: the result card and the progress card ask the same way.
 */
@Composable
private fun CancelConfirmDialog(onCancel: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.builds_cancel_confirm_title)) },
        text = { Text(stringResource(R.string.builds_cancel_confirm_text)) },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onCancel() }) {
                Text(stringResource(R.string.builds_cancel_port), color = NxPalette.Danger)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

// ---- Target card (when not running): game and parameters, start button ------------------------------------------------------------------

@Composable
private fun TargetCard(lib: LibraryState, port: BuildsUiState, viewModel: BuildsViewModel, keys: String, envReady: Boolean,
                       f: File, actions: AppActions, onRequest: (PickerRequest) -> Unit) {
    val locale = LocalAppLocale.current
    val status = lib.statusOf(f)
    var cfg by remember(f.absolutePath, viewModel.preparedConfig) {
        mutableStateOf(viewModel.preparedConfig ?: lib.configOf(f))
    }
    // Configuration is expanded by default so the player sees the current options as soon as a game is selected.
    var configOpen by remember(f.absolutePath) { mutableStateOf(true) }
    val storageOk = actions.storageOk()
    val info = viewModel.gameInfo.info
    val failure = viewModel.gameInfo.failure
    // a file the porter cannot read, or one it found cut short, is refused here rather than in the build log
    val unreadable = failure.isNotEmpty()
    val broken = info?.broken.orEmpty()
    // --allow-damaged is the player's override: a dump cut short extracts what it holds, so it may start the port
    val blocked = unreadable || (broken.isNotEmpty() && !cfg.allowDamaged)
    val canStart = f.isFile && f.canRead() && envReady && storageOk && !port.running && keys.isNotBlank() &&
        status != GameStatus.PORTING && !blocked

    // Three cards, one per concern: target (which game, where its files are) · detected files · build options.
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section(stringResource(R.string.builds_target)) {
            // Identity block: status badge, game name, title ID, and library status.
            TargetIdentity(f, info, status, lib.portOf(f))

            // Source row: where the file is (full path with intermediate directories omitted; tap to see all of it) + change / clear.
            // When the name is the file name (no profile), show only the folder in the path—the file name is already displayed above.
            val source = if (info?.name?.isNotEmpty() == true) f.absolutePath else (f.parentFile?.path ?: f.absolutePath)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.builds_source, shortPath(source)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).clickable { actions.onToast(f.absolutePath) },
                )
                QuietButton(stringResource(R.string.builds_change), onClick = {
                    onRequest(PickerRequest(PickerMode.FILE, GAME_FILE_EXTENSIONS,
                        File("/storage"), locale.str(R.string.builds_choose_game_file),
                        onPicked = { nf ->
                            if (sourceMatchesTarget(f, nf)) viewModel.setTarget(nf)
                            else actions.onToast(locale.str(R.string.lib_source_mismatch))
                        }))
                })
                QuietButton(stringResource(R.string.builds_clear), onClick = { viewModel.setTarget(null) })
            }
            if (viewModel.preparedConfigWasMissing) Hint(stringResource(R.string.builds_config_missing_saved))
        }

        // Detected files: what the porter recognized, where it recognized it from, which version will be packaged this run, and how the files should be arranged.
        if (info != null || failure.isNotEmpty() || viewModel.gameInfo.reading) {
            Section(stringResource(R.string.builds_files_title)) {
                if (info == null && failure.isEmpty()) {
                    Hint(stringResource(R.string.builds_files_reading))
                } else if (info == null) {
                    // the porter could not read the file at all: its own words are what the player needs
                    Text(failure, style = MaterialTheme.typography.bodySmall, fontSize = 11.sp, color = NxPalette.Danger)
                } else {
                    if (info.base.isNotEmpty()) {
                        FileLine(stringResource(R.string.builds_files_base), info.base,
                            onClick = { actions.onToast(info.base) })
                    }
                    FileList(stringResource(R.string.builds_files_update), info.updates, actions)
                    FileList(stringResource(R.string.builds_files_dlc), info.dlc, actions)
                    if (info.packVersion.isNotEmpty()) {
                        Text(stringResource(R.string.builds_info_pack, info.packVersion),
                            style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp)
                    }
                    // a dump cut short: the porter names the file and what is missing, and the port is refused
                    info.broken.forEach {
                        Text(it, style = MaterialTheme.typography.bodySmall, fontSize = 11.sp, color = NxPalette.Danger)
                    }
                    Hint(stringResource(R.string.builds_files_hint), size = 11.sp)
                    // Profile pack: included in this version but missing from the player's copy (prompt them to import it; do not block the build).
                    if (viewModel.packStale) Text(
                        stringResource(R.string.builds_profiles_pack_stale),
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp, color = NxPalette.Building,
                    )
                }
            }
        }

        // Build options: options (collapsible) and the start button.
        OptionsCard(open = configOpen, onToggle = { configOpen = !configOpen }) {
            if (configOpen) {
                ConfigRow(stringResource(R.string.builds_touch_game), cfg.touch) { cfg = cfg.copy(touch = it); lib.setConfig(f, cfg) }
                ConfigRow(stringResource(R.string.builds_60fps), cfg.fps60) { cfg = cfg.copy(fps60 = it); lib.setConfig(f, cfg) }
                ConfigRow(stringResource(R.string.builds_experimental), cfg.experimental) { cfg = cfg.copy(experimental = it); lib.setConfig(f, cfg) }
                ConfigRow(stringResource(R.string.builds_allow_damaged), cfg.allowDamaged) { cfg = cfg.copy(allowDamaged = it); lib.setConfig(f, cfg) }
                Hint(stringResource(R.string.builds_allow_damaged_hint), size = 11.sp)
                AliasRow(cfg.aliasHeadroom) { cfg = cfg.copy(aliasHeadroom = it); lib.setConfig(f, cfg) }
                Hint(stringResource(R.string.builds_alias_hint), size = 11.sp)
                // The player's own overrides: system font, firmware dump, and multithreaded replay.
                PathOptionRow(
                    label = stringResource(R.string.builds_shared_font),
                    value = cfg.sharedFont,
                    empty = stringResource(R.string.builds_shared_font_default),
                    onPick = {
                        onRequest(PickerRequest(PickerMode.FILE, setOf("ttf"), null,
                            locale.str(R.string.builds_shared_font_pick), onPicked = { file ->
                                cfg = cfg.copy(sharedFont = file.absolutePath); lib.setConfig(f, cfg)
                            }))
                    },
                    onClear = { cfg = cfg.copy(sharedFont = ""); lib.setConfig(f, cfg) },
                )
                Hint(stringResource(R.string.builds_shared_font_hint), size = 11.sp)
                // Firmware is one device-wide copy managed in Settings; this screen only handles the current game.
                ConfigRow(stringResource(R.string.builds_mt_replay), cfg.mtReplay) { cfg = cfg.copy(mtReplay = it); lib.setConfig(f, cfg) }
                Hint(stringResource(R.string.builds_mt_replay_hint), size = 11.sp)
                // On memory-constrained devices: run fewer shader-translation processes; slower, but not killed by the system.
                ConfigRow(stringResource(R.string.builds_low_mem), cfg.lowMem) { cfg = cfg.copy(lowMem = it); lib.setConfig(f, cfg) }
                Hint(stringResource(R.string.builds_low_mem_hint), size = 11.sp)
            }

            if (!canStart) {
                Text(
                    when {
                        !envReady -> stringResource(R.string.builds_need_env)
                        !storageOk -> stringResource(R.string.builds_need_storage)
                        !f.isFile -> stringResource(R.string.builds_source_missing)
                        !f.canRead() -> stringResource(R.string.builds_needs_storage)
                        blocked -> stringResource(R.string.builds_dump_broken)
                        keys.isBlank() -> stringResource(R.string.builds_need_keys)
                        port.running -> stringResource(R.string.builds_one_at_a_time, File(port.gameFile).name)
                        else -> ""
                    },
                    color = NxPalette.Building, style = MaterialTheme.typography.bodySmall,
                )
            }
            if (status != GameStatus.PORTING) {
                CapsuleButton(stringResource(R.string.builds_start_action), {
                    actions.onStartPort(f, cfg)
                }, enabled = canStart, modifier = Modifier.fillMaxWidth())
            } else {
                Hint(stringResource(R.string.builds_porting))
            }
        }
    }
}

/** Build options card: tap the title row to collapse/expand the options; the build button is always below. */
@Composable
private fun OptionsCard(open: Boolean, onToggle: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = 16.dp) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable { onToggle() },
        ) {
            Text(stringResource(R.string.builds_options_title),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(4.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

/** One row for a detected file: category label + file name (+ its subfolder). */
@Composable
private fun FileLine(label: String, name: String, folder: String = "", onClick: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().let { if (onClick == null) it else it.clickable { onClick() } },
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp, modifier = Modifier.width(32.dp))
        Text(name, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (folder.isNotEmpty()) {
            Text(stringResource(R.string.builds_files_folder, folder),
                style = MaterialTheme.typography.bodySmall, color = NxPalette.Brand, fontSize = 11.sp)
        }
    }
}

/** A category of files: updates or DLC alongside the main package. If there are many, list only the first few and state how many more remain (tap to list all). */
@Composable
private fun FileList(label: String, files: List<GameFile>, actions: AppActions) {
    if (files.isEmpty()) return
    val shown = files.take(2)
    for (f in shown) {
        FileLine(label, f.name, f.folder, onClick = { actions.onToast(f.detail()) })
    }
    if (files.size > shown.size) {
        Text(stringResource(R.string.builds_files_more, files.size - shown.size),
            style = MaterialTheme.typography.bodySmall, color = NxPalette.Brand, fontSize = 11.sp,
            modifier = Modifier
                .padding(start = 40.dp)
                .clickable { actions.onToast(files.joinToString("\n") { it.detail() }) })
    }
}

/** All details for one file: name, version, and its subfolder. */
private fun GameFile.detail(): String =
    listOf(name, version.takeIf { it.isNotEmpty() }?.let { "($it)" }, folder.takeIf { it.isNotEmpty() }?.let { "$it/" })
        .filterNotNull().joinToString("  ")

/**
 * Identity block for the target card: which game this is (status badge + name), its title ID, which version will be packaged this run,
 * and how many updates and DLC are in the same folder.
 *
 * The name and title ID each appear only here; the source file path is on a separate line.
 * Do not display guesses before the porter's readings arrive: the badge, counts, and packaged version all wait for them.
 */
@Composable
private fun TargetIdentity(f: File, info: GameInfo?, status: GameStatus, ported: Ported?) {
    // Name: use the profile's name once the readings arrive (fall back to the file name if there is none).
    val name = info?.name?.takeIf { it.isNotEmpty() } ?: GameIdentity.labelFor(f, ported)
    val titleId = info?.titleId?.takeIf { it.isNotEmpty() } ?: GameIdentity.titleIdIn(f.name)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (info != null) ProfileChip(info.status)
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        if (titleId != null || status != GameStatus.NOT_PORTED) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (titleId != null) {
                    Text(titleId, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                }
                // Library status: shown only when non-default ("Unported" is the default and takes no space).
                if (status != GameStatus.NOT_PORTED) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        StatusDot(statusColor(status), 8.dp)
                        Text(statusLabel(status), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

/** Profile status: one color per status, matching the card in the game library. */
@Composable
private fun ProfileChip(status: GameProfileStatus) {
    val (label, color) = when (status) {
        GameProfileStatus.PLAYABLE -> stringResource(R.string.builds_info_playable) to NxPalette.Ready
        GameProfileStatus.WIP -> stringResource(R.string.builds_info_wip) to NxPalette.Building
        GameProfileStatus.BOOTS -> stringResource(R.string.builds_info_boots) to NxPalette.Building
        GameProfileStatus.EXPERIMENTAL -> stringResource(R.string.builds_info_experimental) to NxPalette.Unbuilt
        GameProfileStatus.IOS_ONLY -> stringResource(R.string.builds_info_ios_only) to NxPalette.Unbuilt
        GameProfileStatus.UNSUPPORTED -> stringResource(R.string.builds_info_unsupported) to NxPalette.Brand
    }
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.18f)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusDot(color, 8.dp)
            Text(label, fontSize = 12.sp, color = color, fontWeight = FontWeight.Bold)
        }
    }
}

/** Omit the middle of a path: keep the first segment and last two, replacing the middle with an ellipsis (enough to see where the file is; tap to see the full path). */
internal fun shortPath(path: String): String {
    val parts = path.split('/').filter { it.isNotEmpty() }
    if (parts.size <= 4) return path
    return "/" + parts[0] + "/…/" + parts.takeLast(2).joinToString("/")
}

// ---- Progress card (while running) -------------------------------------------------------------------------------------------

@Composable
private fun ProgressCard(port: BuildsUiState, actions: AppActions) {
    val secs = elapsedSecs(port.startedAt)
    // Cancellation also requires confirmation: this immediately kills the running build.
    var confirmCancel by remember { mutableStateOf(false) }
    Section(stringResource(R.string.builds_port_action)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PhaseChip(port.phase)
            Text(
                File(port.gameFile).name,
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f), maxLines = 2,
            )
            if (port.startedAt > 0) {
                Text(stringResource(R.string.builds_minutes_seconds, secs / 60, secs % 60),
                     style = MaterialTheme.typography.bodySmall,
                     color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (port.progress > 0f || port.stageName.isNotEmpty()) {
            LinearProgressIndicator(
                progress = { port.progress },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = NxPalette.Building,
            )
            if (port.stageName.isNotEmpty()) {
                val stage = if (port.stageTitle != port.stageName) port.stageTitle
                            else port.stageName + (if (port.stageStep.isEmpty()) "" else " · ${port.stageStep}")
                Text(
                    stringResource(R.string.port_stage_of, port.stageOf, port.stages, stage),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (port.stageCount.isNotEmpty()) {
                    Text(
                        port.stageCount,
                        style = MaterialTheme.typography.bodySmall,
                        color = NxPalette.Building,
                    )
                }
            }
        }
        if (port.phase == PortPhase.RUNNING) {
            QuietButton(stringResource(R.string.builds_cancel_port), { confirmCancel = true }, modifier = Modifier.fillMaxWidth())
        }
    }
    if (confirmCancel) CancelConfirmDialog(onCancel = actions.onCancelPort, onDismiss = { confirmCancel = false })
}

/** The log's last lines (mono, the failures red) */
@Composable
fun LogTail(log: List<String>, height: Dp = 160.dp, lines: Int = 30) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color.Black.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        val scroll = rememberScrollState()
        LaunchedEffect(log.size) { scroll.scrollTo(log.size * 1000) }
        Box(
            Modifier.fillMaxWidth().heightIn(min = 60.dp, max = height)
                .verticalScroll(scroll).padding(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val shown = log.takeLast(lines)
                if (shown.isEmpty()) {
                    Text(stringResource(R.string.builds_no_output), style = MaterialTheme.typography.bodySmall,
                         color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    for (line in shown) {
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = if (line.startsWith("[RED]")) NxPalette.Danger else MaterialTheme.colorScheme.onSurface,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

/** One color per outcome, the same the library's cards and the settings wear */
@Composable
fun PhaseChip(p: PortPhase) {
    val color = phaseColor(p)
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.18f)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusDot(color, 8.dp)
            Text(phaseLabel(p), fontSize = 12.sp, color = color, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * One color and one word per outcome: the status card and history rows share this map; defining it twice risks inconsistency.
 * One color and one word per outcome: the status card and the history rows share this map.
 *
 * Failure is red (the build itself failed), interruption is orange (the process was killed, not the build's fault), and cancellation is grey (the player stopped it).
 * Failed is red, interrupted is orange (the process died, not the build), cancelled is grey (the player stopped it).
 */
private fun phaseColor(p: PortPhase) = when (p) {
    PortPhase.RUNNING -> NxPalette.Building
    PortPhase.DONE -> NxPalette.Ready
    PortPhase.FAILED -> NxPalette.Danger
    PortPhase.INTERRUPTED -> NxPalette.Brand
    PortPhase.CANCELLED, PortPhase.IDLE -> NxPalette.Unbuilt
}

@Composable
private fun phaseLabel(p: PortPhase) = when (p) {
    PortPhase.RUNNING -> stringResource(R.string.common_porting)
    PortPhase.DONE -> stringResource(R.string.common_done)
    PortPhase.FAILED -> stringResource(R.string.common_failed)
    PortPhase.CANCELLED -> stringResource(R.string.common_cancelled)
    PortPhase.INTERRUPTED -> stringResource(R.string.common_interrupted)
    PortPhase.IDLE -> stringResource(R.string.common_idle)
}

private fun statusColor(s: GameStatus) = when (s) {
    GameStatus.NOT_PORTED -> NxPalette.Unbuilt
    GameStatus.PORTING -> NxPalette.Building
    GameStatus.DONE -> NxPalette.Ready
}

@Composable
private fun statusLabel(s: GameStatus): String = when (s) {
    GameStatus.NOT_PORTED -> stringResource(R.string.common_not_ported)
    GameStatus.PORTING -> stringResource(R.string.common_porting)
    GameStatus.DONE -> stringResource(R.string.common_done)
}

@Composable
private fun ConfigRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * One row for a "player override": label + current value (default when empty) + select / clear.
 * Fonts are files and firmware is a folder; clearing returns to the default (the bundled font / no firmware).
 */
@Composable
private fun PathOptionRow(label: String, value: String, empty: String, onPick: () -> Unit, onClear: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(
            if (value.isBlank()) empty else shortPath(value),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        QuietButton(stringResource(R.string.builds_change), onClick = onPick)
        if (value.isNotBlank()) QuietButton(stringResource(R.string.builds_clear), onClick = onClear)
    }
}

/**
 * Extra address space (alias region): Auto or a player-specified number of GB. Auto carries no value; the porter decides
 * (no addition for versions tuned with the profile, 8 GB for untuned versions); it is compiled into the host's memory layout, so changing it requires a rebuild.
 */
private val ALIAS_CHOICES = listOf(ALIAS_AUTO, 0, 8, 16, 24, 32, 48)

@Composable
private fun AliasRow(headroom: Int, onChange: (Int) -> Unit) {
    val auto = stringResource(R.string.builds_alias_auto)
    PickRow(
        label = stringResource(R.string.builds_alias_headroom),
        options = ALIAS_CHOICES.map { it.toString() to (if (it < 0) auto else "$it GB") },
        current = headroom.toString(),
        onSelect = { onChange(it.toIntOrNull() ?: ALIAS_AUTO) },
        fallback = auto,
    )
}

/** Recent attempts: one row opens the result and log belonging to that attempt. */
@Composable
private fun History(port: BuildsUiState, viewModel: BuildsViewModel) {
    Section(stringResource(R.string.builds_history)) {
        for (r in port.history) {
            Column(Modifier.fillMaxWidth().clickable { viewModel.openBuild(r.id) }.padding(vertical = 8.dp)) {
                Text(File(r.game).name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, fontWeight = FontWeight.Bold)
                // Elapsed time and status: the status has its own color, making successful runs easy to spot at a glance.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.builds_history_seconds, r.seconds / 60, r.seconds % 60),
                        style = MaterialTheme.typography.bodySmall, fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("·", style = MaterialTheme.typography.bodySmall, fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    StatusDot(phaseColor(r.phase), 6.dp)
                    Text(
                        phaseLabel(r.phase),
                        style = MaterialTheme.typography.bodySmall, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                        color = phaseColor(r.phase),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        }
        Hint(stringResource(R.string.builds_history_retention))
    }
}
