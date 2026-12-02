package com.nx.android.feature.gamedetail

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.outlined.VideogameAsset
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nx.android.R
import com.nx.android.app.GameShortcuts
import com.nx.android.appstate.LibraryState
import com.nx.android.appstate.PortState
import com.nx.android.domain.drivers.Driver
import com.nx.android.data.GameIcon
import com.nx.android.data.GameLog
import com.nx.android.data.LogBundle
import com.nx.android.data.SaveShare
import com.nx.android.data.StorageVolumes
import com.nx.android.domain.GameIdentity
import com.nx.android.domain.GAME_FILE_EXTENSIONS
import com.nx.android.domain.GameCleanup
import com.nx.android.domain.GameEntry
import com.nx.android.domain.GameStatus
import com.nx.android.domain.LibraryLogic
import com.nx.android.domain.PackMover
import com.nx.android.domain.PortablePack
import com.nx.android.domain.Ported
import com.nx.android.domain.saves.SaveRepository
import com.nx.android.domain.saves.SaveSource
import com.nx.android.domain.saves.SaveTarget
import com.nx.android.data.saves.SaveIo
import com.nx.android.domain.playback.RunOptionsSnapshot
import com.nx.android.app.AppActions
import com.nx.android.core.ui.LocalAppLocale
import com.nx.android.core.ui.components.CapsuleButton
import com.nx.android.core.ui.components.Hint
import com.nx.android.feature.filepicker.PickerMode
import com.nx.android.feature.filepicker.PickerRequest
import com.nx.android.core.ui.components.PickRow
import com.nx.android.core.ui.components.QuietButton
import com.nx.android.core.ui.components.StatusDot
import com.nx.android.core.ui.components.rememberGameIcon
import com.nx.android.core.ui.components.sizeText
import com.nx.android.core.ui.nav.NavKey
import com.nx.android.core.ui.nav.OnNavKey
import com.nx.android.core.ui.failureText
import com.nx.android.core.ui.theme.NxPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File


@Composable
private fun statusLabel(s: GameStatus): String = when (s) {
    GameStatus.NOT_PORTED -> stringResource(R.string.common_not_ported)
    GameStatus.PORTING -> stringResource(R.string.common_porting)
    GameStatus.DONE -> stringResource(R.string.common_done)
}

@Composable
private fun experimentalTag(ported: Ported?): String? =
    if (ported?.status == "experimental") stringResource(R.string.lib_experimental) else null

private fun versionTag(ported: Ported?): String? =
    ported?.display?.trim()?.takeIf { it.isNotEmpty() }

private enum class Removal { CACHE, DELETE, FORGET }

/** Request for a destructive action: what to do, what will be deleted, and what is inaccessible (when the card is absent). */
private data class RemovalRequest(val kind: Removal, val plan: GameCleanup.Plan,
                                  val unreachable: List<File> = emptyList())

/**
 * Port configuration panel: file path, status, and options specific to this game; porting and installation also start here.
 * Drawn at the topmost level of the page root (MainScreen) so its overlay covers the top bar.
 */
@Composable
fun GameDetailRoute(lib: LibraryState, port: PortState,
                    e: GameEntry, installedDrivers: List<Driver>, actions: AppActions, onGoBuilds: () -> Unit,
                    onRequest: (PickerRequest) -> Unit, onClose: () -> Unit, navActive: Boolean = false,
                    onOpenAgent: () -> Unit = {}, agentVisible: Boolean = true) {
    val viewModel: GameDetailViewModel = hiltViewModel(key = "game-detail-${e.key}")
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(e.titleId, e.pack?.pack) { viewModel.open(e.titleId, e.pack?.pack) }
    DisposableEffect(viewModel, e.titleId) {
        onDispose { viewModel.close(e.titleId) }
    }
    GameDetailScreen(lib, port, e, installedDrivers, viewModel.saveRepository, viewModel.saveIo,
        uiState, viewModel::selectLanguage, viewModel::selectDriver, viewModel::acknowledgeDriverReset,
        viewModel::acknowledgeDriverProbeFailed,
        actions, onGoBuilds, onRequest, onClose,
        navActive = navActive, onOpenAgent = onOpenAgent, agentVisible = agentVisible)
}

@Composable
private fun GameDetailScreen(lib: LibraryState, port: PortState,
                        e: GameEntry, installedDrivers: List<Driver>, saveRepository: SaveRepository,
                        saveIo: SaveIo, detailState: GameDetailUiState,
                        onSelectLanguage: (String?) -> Unit, onSelectDriver: (String?) -> Unit,
                        onDriverResetConsumed: () -> Unit,
                        onDriverProbeFailedConsumed: () -> Unit,
                        actions: AppActions, onGoBuilds: () -> Unit,
                        onRequest: (PickerRequest) -> Unit, onClose: () -> Unit,
                        navActive: Boolean = false, onOpenAgent: () -> Unit = {},
                        agentVisible: Boolean = true) {
    val locale = LocalAppLocale.current
    val status = lib.statusOf(e)
    // Title ID: the game's identity (absent until it has been built).
    val titleId = detailState.titleId ?: e.titleId
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    var removal by remember { mutableStateOf<RemovalRequest?>(null) }
    // Delete saves: wait for player confirmation (this deletes the game's own progress and cannot be undone).
    var pendingDelete by remember { mutableStateOf(false) }
    // The App's own port directory on removable storage (SD card): present only while the card is inserted.
    val cardDirs = remember { StorageVolumes.removablePortsDirs(context) }
    // Move: destination directory awaiting player confirmation (null = nothing to move).
    var moveTarget by remember { mutableStateOf<File?>(null) }
    var choosingVolume by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    // Move progress: writes to the card are slow, and the player needs to see that things are still moving.
    var moveProgress by remember { mutableStateOf<PackMover.Progress?>(null) }
    // Delete/clear cache in progress (blocked by an overlay to prevent accidental taps).
    var removing by remember { mutableStateOf(false) }
    // Export: turn this port into a folder (writes to the card are slow, and the player needs to see that things are still moving).
    var exporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableStateOf<PortablePack.Progress?>(null) }
    // While moving/deleting: Back does nothing (do not interrupt an in-progress action or close the panel).
    BackHandler(enabled = moving || removing || exporting) { }
    BackHandler(enabled = !(moving || removing || exporting)) { onClose() }
    // Controller Back button: follows the same path as system Back (also does nothing while moving/deleting).
    OnNavKey(enabled = navActive && !moving && !removing && !exporting) { key ->
        if (key == NavKey.Back) onClose()
    }

    /**
     * Start a build: pass the source file through if it still exists; if not (the player moved it to free space), ask the player to select it again.
     */
    fun build() {
        val src = e.source
        if (src != null) {
            lib.buildsTarget = src
            onClose()
            onGoBuilds()
        } else {
            onRequest(PickerRequest(PickerMode.FILE, GAME_FILE_EXTENSIONS, File("/storage"),
                locale.str(R.string.builds_choose_game_file),
                onPicked = { f ->
                    if (LibraryLogic.sourceMatchesTitle(f.name, e.titleId)) {
                        lib.buildsTarget = f; onClose(); onGoBuilds()
                    } else {
                        actions.onToast(locale.str(R.string.lib_source_mismatch))
                    }
                }))
        }
    }
    // Completed port: the data package contains the host's runtime log (log.txt).
    val ported = e.pack
    // Where this game's package is now: private storage or the card.
    val packOnCard = ported?.pack?.parentFile?.let { p ->
        cardDirs.firstOrNull { it.second.absolutePath == p.absolutePath }
    }
    // Saves in the data package (packs' saves/): they disappear when the package is deleted.
    val packHasSaves = ported?.let {
        val s = File(it.pack, "saves")
        s.isDirectory && s.listFiles()?.isNotEmpty() == true
    } == true
    // The data package reads RomFS from the workspace: the workspace is part of the game, and clearing the build cache would prevent it from running—such cards do not show this button.
    val cacheLocked = e.romfsSharedWithWorkspace

    /**
     * Destructive actions: if a build or the game is running, explain why the action cannot proceed; otherwise calculate what will be deleted for the confirmation dialog.
     * Clearing the cache leaves the data package intact, while deleting the game removes both the data package and saves—each action's confirmation dialog states its own impact.
     */
    fun askRemoval(kind: Removal) {
        val blocked = lib.removalBlocked(e)
        if (blocked != null) {
            actions.onToast(locale.str(removeBlockedText(blocked)))
            return
        }
        scope.launch {
            val p = withContext(Dispatchers.IO) {
                when (kind) {
                    Removal.CACHE -> lib.planCache(e)
                    // Remove an imported package: delete nothing (the folder contains the player's files); only remove it from the library.
                    Removal.FORGET -> GameCleanup.Plan(emptyList(), workspaceKnown = true)
                    else -> lib.planRemoval(e)
                }
            }
            // Packages inaccessible because the card is absent: say so first (otherwise the player may think everything was deleted).
            val unreachable = withContext(Dispatchers.IO) { lib.unreachablePacks(e) }
            removal = RemovalRequest(kind, p, unreachable)
        }
    }

    /** Perform the action after confirmation. */
    fun doRemoval() {
        val req = removal ?: return
        removal = null
        removing = true
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                when (req.kind) {
                    Removal.CACHE -> lib.clearCache(e)
                    Removal.FORGET -> {
                        // Forget only the path; files in the folder remain in place.
                        if (lib.forgetImported(e)) GameCleanup.Result(GameCleanup.Outcome.DONE)
                        else GameCleanup.Result(GameCleanup.Outcome.FAILED)
                    }
                    else -> lib.remove(e)
                }
            }
            removing = false
            // When the game is deleted from the library, its desktop icon is greyed out and no longer launches the game (clearing the build cache does not affect the desktop icon).
            if (r.outcome == GameCleanup.Outcome.DONE && (req.kind == Removal.DELETE || req.kind == Removal.FORGET)) {
                GameShortcuts.disable(context, e.titleId, locale.str(R.string.shortcut_disabled))
            }
            actions.onToast(
                when (r.outcome) {
                    GameCleanup.Outcome.DONE -> {
                        // With the game gone, this drawer has no purpose.
                        if (req.kind == Removal.DELETE || req.kind == Removal.FORGET) onClose()
                        val done = when (req.kind) {
                            Removal.CACHE -> locale.str(R.string.lib_remove_cache_done)
                            Removal.FORGET -> locale.str(R.string.lib_forget_done)
                            else -> locale.str(R.string.lib_remove_done)
                        }
                        if (r.workspaceKnown) done else locale.str(
                            if (req.kind == Removal.CACHE) R.string.lib_remove_cache_workspace_unknown
                            else R.string.lib_remove_workspace_unknown)
                    }
                    GameCleanup.Outcome.FAILED -> {
                        // The copy on the card is inaccessible: explain that the card copy could not be deleted (do not just say "Delete failed").
                        val onCard = r.failed.filter { it.absolutePath.startsWith("/storage/") &&
                                                       !it.absolutePath.startsWith("/storage/emulated") }
                        if (onCard.isNotEmpty())
                            locale.str(R.string.lib_remove_failed_card, onCard.joinToString { it.absolutePath })
                        else
                            locale.str(R.string.lib_remove_failed_files, r.failed.joinToString { it.name })
                    }
                    GameCleanup.Outcome.BUSY_PORTING -> locale.str(R.string.lib_remove_busy_porting)
                    GameCleanup.Outcome.BUSY_RUNNING -> locale.str(R.string.lib_remove_busy_running)
                    GameCleanup.Outcome.BUSY_MOVING -> locale.str(R.string.lib_pack_busy_moving)
                    GameCleanup.Outcome.WORKSPACE_IN_USE -> locale.str(R.string.lib_remove_cache_workspace_in_use)
                }
            )
        }
    }

    /**
     * Move the data package to removable storage or back to internal storage.
     *
     * Moving is not allowed while building, running, or already moving (explain why); without a card, the action is unavailable.
     * Confirm before moving: writes to the card are slow, and removing the card will corrupt the move.
     */
    fun askMove() {
        val blocked = lib.moveBlocked(e)
        if (blocked != null) {
            actions.onToast(locale.str(removeBlockedText(blocked)))
            return
        }
        when {
            packOnCard != null -> moveTarget = lib.internalPortsDir()          // Move back to internal storage.
            cardDirs.isEmpty() -> actions.onToast(locale.str(R.string.lib_pack_no_card))
            cardDirs.size == 1 -> moveTarget = cardDirs[0].second
            else -> choosingVolume = true                                       // Multiple cards: ask which one first.
        }
    }

    /** Actually move after confirmation (on a background thread; writes to the card are slow). */
    fun doMove(target: File) {
        moveTarget = null
        moving = true
        moveProgress = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { lib.movePack(e, target) { moveProgress = it } }
            moving = false
            moveProgress = null
            actions.onToast(
                if (r.ok) locale.str(R.string.lib_pack_moved)
                else locale.str(R.string.lib_pack_move_failed, r.failure ?: "")
            )
        }
    }

    /** Actually delete saves after confirmation: delete both active saves and device saves (deletion is handled by the save-data side). */
    fun doDeleteSave() {
        // Saves are separated by the title id in the data package manifest (export and import use the same one).
        val id = ported?.titleId ?: titleId
        scope.launch {
            val r = saveRepository.erase(id)
            r.onSuccess { removed ->
                actions.onToast(
                    if (removed) locale.str(R.string.lib_deleted) else locale.str(R.string.lib_no_saves))
            }.onFailure {
                actions.onToast(locale.str(R.string.lib_delete_failed, failureText(locale, it)))
            }
        }
    }

    /** Actually export (on a background thread: writes to the card are slow). */
    fun doExport(target: File) {
        exporting = true
        exportProgress = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { lib.exportPack(e, target) { exportProgress = it } }
            exporting = false
            exportProgress = null
            actions.onToast(
                if (r.ok) locale.str(R.string.lib_pack_export_done, r.folder)
                else locale.str(R.string.lib_pack_export_failed, r.failure ?: "")
            )
        }
    }

    /**
     * Export: the player chooses a destination, and the App writes this port as a folder (data package + loose game files).
     *
     * Export changes nothing inside the App: the game remains playable as usual.
     */
    fun askExport() {
        onRequest(PickerRequest(PickerMode.DIR, emptySet(), File("/storage"),
            locale.str(R.string.lib_pack_export_pick),
            onPicked = { target -> doExport(target) }))
    }

    /** Game runtime log: the host writes it into the data package (the previous run's log is in log.prev.txt); package it as a log archive before sending. */
    fun shareGameLog(target: Ported) {
        if (!actions.storageOk()) { actions.onToast(locale.str(R.string.lib_log_needs_storage)); return }
        val game = e.label
        val facts = GameLog.facts(game, target.titleId, target.display, target.status, target.playerApiRevision)
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    GameLog.bundle(LogBundle.deviceText(context), game, facts, target.pack, SaveShare.packagesDir(context))
                }
            }
            r.onSuccess { bundle ->
                if (bundle == null) {
                    actions.onToast(locale.str(R.string.lib_no_runtime_log))
                } else {
                    runCatching {
                        context.startActivity(
                            Intent.createChooser(SaveShare.intent(context, bundle), locale.str(R.string.main_share_log)))
                    }.onFailure { e ->
                        actions.onToast(if (e is ActivityNotFoundException) locale.str(R.string.lib_no_receiver)
                        else locale.str(R.string.lib_share_failed, failureText(locale, e)))
                    }
                }
            }.onFailure {
                actions.onToast(locale.str(R.string.lib_log_export_failed, failureText(locale, it)))
            }
        }
    }

    Box(
        Modifier.fillMaxSize()
            // Overlay: leave the game's own view visible on the left, fading gradually to the right to meet the panel (not a solid black block).
            .background(
                Brush.horizontalGradient(
                    0f to Color.Transparent,
                    0.28f to Color(0x8C0E0E0F),
                    0.44f to Color(0xD90E0E0F),
                    1f to Color(0xF20E0E0F),
                )
            )
            .clickable { onClose() },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(
            Modifier
                .width(460.dp)
                .fillMaxHeight()
                .background(NxPalette.Surface),
        ) {
        Column(
            Modifier
                .fillMaxSize()
                .clickable(enabled = false) {}
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        e.label,
                        style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        (listOfNotNull(titleId, versionTag(ported), statusLabel(status), experimentalTag(ported)) +
                            com.nx.android.feature.library.needsTags(lib.profileOf(titleId), ported)).joinToString("  ·  "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // Only completed games have manageable output.
                if (status == GameStatus.DONE) {
                    Box {
                        QuietButton(locale.str(R.string.lib_manage), onClick = { menuOpen = !menuOpen },
                            modifier = Modifier.width(112.dp),
                            trailing = { Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp)) })
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(locale.str(R.string.main_share_log)) },
                                leadingIcon = { Icon(Icons.Filled.Description, null, Modifier.size(18.dp)) },
                                onClick = {
                                    menuOpen = false
                                    val p = ported
                                    if (p == null) actions.onToast(locale.str(R.string.lib_artifact_missing))
                                    else shareGameLog(p)
                                },
                            )
                            // Send to desktop: a desktop shortcut (pin shortcut); tapping it enters through the same path as the library card (completed games only).
                            DropdownMenuItem(
                                text = { Text(locale.str(R.string.lib_pin_shortcut)) },
                                leadingIcon = { Icon(Icons.Filled.Home, null, Modifier.size(18.dp)) },
                                onClick = {
                                    menuOpen = false
                                    actions.onSendToDesktop(e)
                                },
                            )
                            // The imported package is already in the player's chosen directory: moving it serves no purpose.
                            // Moving requires a destination: either the package is on a card (move it back to the phone), or a card is inserted (move it there).
                            if (!e.isImported && (packOnCard != null || cardDirs.isNotEmpty())) {
                                DropdownMenuItem(
                                    text = { Text(locale.str(if (packOnCard != null) R.string.lib_pack_move_back else R.string.lib_pack_move_to_card)) },
                                    leadingIcon = { Icon(Icons.Filled.SdCard, null, Modifier.size(18.dp)) },
                                    onClick = { menuOpen = false; askMove() },
                                )
                            }
                            // Export: turn this port into a folder (data package + loose game files).
                            // The imported package is already that folder (and still the player's files): exporting it again merely copies it unchanged.
                            if (e.exportable) {
                                DropdownMenuItem(
                                    text = { Text(locale.str(R.string.lib_pack_export_action)) },
                                    leadingIcon = { Icon(Icons.Filled.FolderOpen, null, Modifier.size(18.dp)) },
                                    onClick = { menuOpen = false; askExport() },
                                )
                            }
                            if (!cacheLocked && !e.isImported) {
                                DropdownMenuItem(
                                    text = { Text(locale.str(R.string.lib_remove_cache_action)) },
                                    leadingIcon = { Icon(Icons.Filled.CleaningServices, null, Modifier.size(18.dp)) },
                                    onClick = { menuOpen = false; askRemoval(Removal.CACHE) },
                                )
                            }
                            // Delete saves: remove only the game's own progress; leave the data package and game files untouched.
                            DropdownMenuItem(
                                text = { Text(locale.str(R.string.lib_delete_saves), color = NxPalette.Danger) },
                                leadingIcon = { Icon(Icons.Filled.DeleteForever, null, Modifier.size(18.dp), tint = NxPalette.Danger) },
                                onClick = { menuOpen = false; pendingDelete = true },
                            )
                            if (e.isImported) {
                                // Remove: forget only the path; files in the folder remain in place (they are the player's files).
                                DropdownMenuItem(
                                    text = { Text(locale.str(R.string.lib_forget_action), color = NxPalette.Danger) },
                                    leadingIcon = { Icon(Icons.Filled.Delete, null, Modifier.size(18.dp), tint = NxPalette.Danger) },
                                    onClick = { menuOpen = false; askRemoval(Removal.FORGET) },
                                )
                            } else {
                                DropdownMenuItem(
                                    text = { Text(locale.str(R.string.lib_remove_action), color = NxPalette.Danger) },
                                    leadingIcon = { Icon(Icons.Filled.Delete, null, Modifier.size(18.dp), tint = NxPalette.Danger) },
                                    onClick = { menuOpen = false; askRemoval(Removal.DELETE) },
                                )
                            }
                        }
                    }
                }
            }
            // The assistant's entry point is inside the page, not floating in the bottom-right: the panel covers the top bar, so it scrolls with the content.
            if (agentVisible) {
                TextButton(onClick = onOpenAgent) {
                    Icon(Icons.Filled.SmartToy, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(locale.str(R.string.agent_ask_game), style = MaterialTheme.typography.labelLarge)
                }
            }
            // Tell the player where the source file is when it exists; when it does not (they moved it to free space), say that it is gone.
            e.sourcePath?.let {
                Hint(it, size = 11.sp)
                if (e.source == null) Hint(locale.str(R.string.lib_source_missing), size = 11.sp)
            }

            // Lay out content from top to bottom: do not use a flexible spacer to push it to the bottom (that would leave a large gap between the path and "Output:");
            // the column itself scrolls, so the saves remain reachable even when there are many.

            when {
                status == GameStatus.PORTING -> {
                    Hint(locale.str(R.string.lib_porting_see_builds))
                    Spacer(Modifier.height(6.dp))
                    CapsuleButton(locale.str(R.string.lib_view_builds), {
                        // No source-file memory exists before the first build: use the source file from the build currently running.
                        lib.buildsTarget = e.source ?: port.gameFile.takeIf { port.running }?.let { File(it) }
                        onClose()
                        onGoBuilds()
                    }, modifier = Modifier.fillMaxWidth())
                }
                status == GameStatus.DONE -> {
                    // Imported package: the files are in the player's chosen directory; the App does not own them.
                    if (e.isImported) {
                        Hint(locale.str(R.string.lib_pack_imported_hint), size = 11.sp)
                    }
                    if (ported == null) {
                        Hint(locale.str(R.string.lib_artifact_missing_state))
                    } else {
                        Hint(locale.str(R.string.builds_artifact_path, ported.pack.absolutePath), size = 11.sp)
                        Spacer(Modifier.height(8.dp))
                        RunOptions(installedDrivers, detailState.runOptions,
                            detailState.runOptionsFailure, onSelectLanguage, onSelectDriver,
                            detailState.driverResetNotice, onDriverResetConsumed,
                            detailState.driverProbeFailed, onDriverProbeFailedConsumed, actions.onToast)
                        Spacer(Modifier.height(10.dp))
                        SaveRows(ported, e.label, saveRepository, saveIo, actions.onToast)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            // One "Run": tap it even if the runtime is outdated/missing—once the gate allows entry, the game page's Loading screen rebuilds it.
                            // Do not block on occupancy here: tapping "Run" is decided centrally by the gate (bring back an already running game; reject others with an explanation).
                            CapsuleButton(locale.str(R.string.builds_run_action), {
                                actions.onRun(ported.pack, e.label)
                            }, modifier = Modifier.weight(1f))
                            CapsuleButton(locale.str(R.string.lib_build_action), {
                                build()
                            }, modifier = Modifier.weight(1f))
                        }
                    }
                }
                else -> {
                    if (ported != null) {
                        // Package present but runtime incomplete (outdated/missing): same "Run" action; the game page's Loading screen fills in the gaps.
                        CapsuleButton(locale.str(R.string.builds_run_action), {
                            actions.onRun(ported.pack, e.label)
                        }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                    }
                    // The imported package is inaccessible (card absent?): explain this so it does not look like an unported game.
                    if (e.isImported && ported == null) {
                        Hint(locale.str(R.string.lib_pack_imported_unreachable), size = 11.sp)
                    } else {
                        Hint(if (e.work != null && e.pack == null) locale.str(R.string.lib_residual_hint)
                             else locale.str(R.string.lib_needs_build_hint))
                    }
                    Spacer(Modifier.height(8.dp))
                    CapsuleButton(locale.str(R.string.lib_build_action), {
                        build()
                    }, modifier = Modifier.fillMaxWidth())
                    // The imported game is inaccessible: it cannot be played, but the player must still be able to remove it from the library.
                    if (e.isImported) {
                        Spacer(Modifier.height(8.dp))
                        QuietButton(locale.str(R.string.lib_forget_action),
                            onClick = { askRemoval(Removal.FORGET) },
                            modifier = Modifier.fillMaxWidth())
                    }
                    // Imported game: it has no build cache to clear and no data package to delete—only "Remove".
                    if (!e.isImported) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            // Clear build cache: the game remains playable; only regenerable data is removed.
                            // (Not possible when the data package reads RomFS from the workspace: such cards only offer "Delete game".)
                            if (!cacheLocked) {
                                QuietButton(locale.str(R.string.lib_remove_cache_action),
                                    { askRemoval(Removal.CACHE) }, modifier = Modifier.weight(1f))
                            }
                            QuietButton(locale.str(R.string.lib_remove_action),
                                { askRemoval(Removal.DELETE) }, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        }
    }

    // Save-deletion confirmation: state the consequences (irreversible) and point to the export option.
    if (pendingDelete) {
        AlertDialog(
            onDismissRequest = { pendingDelete = false },
            title = { Text(locale.str(R.string.lib_delete_confirm)) },
            text = { Text(locale.str(R.string.lib_delete_confirm_body), style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = { pendingDelete = false; doDeleteSave() }) {
                    Text(locale.str(R.string.lib_delete_saves), color = NxPalette.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = false }) { Text(locale.str(R.string.common_cancel)) }
            },
        )
    }

    // Move confirmation: state the consequences (unplayable after removing the card; also deleted on uninstall).
    moveTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { moveTarget = null },
            title = { Text(locale.str(if (packOnCard != null) R.string.lib_pack_move_back_title else R.string.lib_pack_move_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        locale.str(if (packOnCard != null) R.string.lib_pack_move_back_text else R.string.lib_pack_move_text),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("· ${target.absolutePath}", style = MaterialTheme.typography.bodySmall,
                         color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(onClick = { doMove(target) }) {
                    Text(locale.str(R.string.lib_pack_move_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { moveTarget = null }) {
                    Text(locale.str(R.string.common_cancel))
                }
            },
        )
    }

    // Multiple cards: ask which one to move to.
    if (choosingVolume) {
        AlertDialog(
            onDismissRequest = { choosingVolume = false },
            title = { Text(locale.str(R.string.lib_pack_choose_volume_title)) },
            text = {
                Column {
                    cardDirs.forEach { (name, dir) ->
                        TextButton(
                            onClick = { choosingVolume = false; moveTarget = dir },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(name) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { choosingVolume = false }) {
                    Text(locale.str(R.string.common_cancel))
                }
            },
        )
    }

    removal?.let { req ->
        // Items to delete, one per line: data package (including saves), workspace, and incomplete package.
        val items = req.plan.targets.map { t ->
            when (t.kind) {
                GameCleanup.Kind.PACK ->
                    if (packHasSaves) locale.str(R.string.lib_remove_item_pack_saves)
                    else locale.str(R.string.lib_remove_item_pack)
                GameCleanup.Kind.WORKSPACE -> locale.str(R.string.lib_remove_item_workspace)
                GameCleanup.Kind.PARTIAL -> locale.str(R.string.lib_remove_item_partial)
                GameCleanup.Kind.RUNTIME -> locale.str(R.string.lib_remove_item_runtime)
            }
        }
        AlertDialog(
            onDismissRequest = { removal = null },
            title = {
                Text(locale.str(when (req.kind) {
                    Removal.CACHE -> R.string.lib_remove_cache_confirm_title
                    Removal.FORGET -> R.string.lib_forget_confirm_title
                    else -> R.string.lib_remove_confirm_title
                }))
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        when {
                            req.kind == Removal.FORGET -> locale.str(R.string.lib_forget_what)
                            req.kind == Removal.CACHE && req.plan.workspaceInUse -> locale.str(R.string.lib_remove_cache_workspace_in_use)
                            req.kind == Removal.CACHE && items.isEmpty() -> locale.str(R.string.lib_remove_cache_nothing)
                            req.kind == Removal.CACHE && status == GameStatus.DONE -> locale.str(R.string.lib_remove_cache_what_done)
                            req.kind == Removal.CACHE -> locale.str(R.string.lib_remove_cache_what_failed)
                            items.isEmpty() -> locale.str(R.string.lib_remove_what_empty)
                            status == GameStatus.DONE -> locale.str(R.string.lib_remove_what_done)
                            else -> locale.str(R.string.lib_remove_what_failed)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    items.forEach {
                        Text("· $it", style = MaterialTheme.typography.bodySmall,
                             color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Remove an imported package: state where the folder is (files remain in place).
                    if (req.kind == Removal.FORGET) {
                        e.imported?.let {
                            Text(locale.str(R.string.lib_forget_path, it.path),
                                 style = MaterialTheme.typography.bodySmall,
                                 color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    // Card absent: the copy on the card cannot be deleted this time; say so first.
                    if (req.unreachable.isNotEmpty()) {
                        Text(locale.str(R.string.lib_remove_unreachable_card),
                             style = MaterialTheme.typography.bodySmall,
                             color = MaterialTheme.colorScheme.onSurfaceVariant)
                        req.unreachable.forEach {
                            Text("· ${it.absolutePath}", style = MaterialTheme.typography.bodySmall,
                                 color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { doRemoval() }) {
                    Text(locale.str(when (req.kind) {
                        Removal.CACHE -> R.string.common_clear
                        Removal.FORGET -> R.string.lib_forget_confirm_action
                        else -> R.string.common_delete
                    }),
                         color = NxPalette.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { removal = null }) {
                    Text(locale.str(R.string.common_cancel))
                }
            },
        )
    }

    // Full-screen overlay: block the entire screen while moving/deleting/exporting—these actions take about a minute, and accidental taps must be prevented.
    if (moving || removing || exporting) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xCC0E0E0F))
                .clickable(enabled = false) {},   // Consume all clicks: none of the buttons below can be tapped.
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (exporting) {
                    val p = exportProgress
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { p.fraction },
                            modifier = Modifier.width(220.dp),
                        )
                    } else {
                        CircularProgressIndicator()
                    }
                    Text(locale.str(R.string.lib_pack_export_working),
                         style = MaterialTheme.typography.bodyMedium)
                    p?.let {
                        Text(locale.str(R.string.lib_pack_export_progress,
                                        sizeText(it.bytes), sizeText(it.totalBytes)),
                             style = MaterialTheme.typography.bodySmall,
                             color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (moving) {
                    val p = moveProgress
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { p.fraction },
                            modifier = Modifier.width(220.dp),
                        )
                    } else {
                        CircularProgressIndicator()
                    }
                    Text(locale.str(R.string.lib_pack_moving),
                         style = MaterialTheme.typography.bodyMedium)
                    // Amount moved / total amount.
                    p?.let {
                        Text(locale.str(R.string.lib_pack_move_progress,
                                        sizeText(it.bytes), sizeText(it.totalBytes)),
                             style = MaterialTheme.typography.bodySmall,
                             color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    CircularProgressIndicator()
                    Text(locale.str(R.string.lib_cleanup_working),
                         style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** Explain why deletion failed. */
private fun removeBlockedText(outcome: GameCleanup.Outcome): Int = when (outcome) {
    GameCleanup.Outcome.BUSY_PORTING -> R.string.lib_remove_busy_porting
    GameCleanup.Outcome.BUSY_RUNNING -> R.string.lib_remove_busy_running
    GameCleanup.Outcome.BUSY_MOVING -> R.string.lib_pack_busy_moving
    else -> R.string.lib_remove_failed
}

/**
 * Runtime configuration (data package env.txt, effective on the next run): game language and Vulkan driver, with options from the package's manifest.
 * Drivers come from two sources: one bundled with the data package (listed in drivers.txt, which the host looks up alongside it) and one the player installs in the App
 * (stored in the App's private directory and written to env.txt as an absolute path). The app ships no driver, so a game with no row runs on the device's own one and says so.
 */
@Composable
private fun RunOptions(
    installed: List<Driver>,
    options: RunOptionsSnapshot?,
    failure: Throwable?,
    onSelectLanguage: (String?) -> Unit,
    onSelectDriver: (String?) -> Unit,
    driverResetNotice: Boolean = false,
    onDriverResetConsumed: () -> Unit = {},
    driverProbeFailed: Boolean = false,
    onDriverProbeFailedConsumed: () -> Unit = {},
    onToast: (String) -> Unit = {},
) {
    val systemDriver = stringResource(R.string.driver_system_default)
    val resetMessage = stringResource(R.string.driver_reset_to_system)
    val probeFailedMessage = stringResource(R.string.driver_probe_failed)
    LaunchedEffect(driverResetNotice) {
        if (driverResetNotice) {
            onToast(resetMessage)
            onDriverResetConsumed()
        }
    }
    LaunchedEffect(driverProbeFailed) {
        if (driverProbeFailed) {
            onToast(probeFailedMessage)
            onDriverProbeFailedConsumed()
        }
    }
    if (options != null) {
        PickRow(stringResource(R.string.lib_section_language), options.languages, options.language,
            onSelect = onSelectLanguage, fallback = systemDriver)
        // What the game will actually run on: its own row, or the app's default when it has none. A default
        // driver that was deleted is no driver at all, so it is treated as the device's own.
        val effectiveDriver = options.driver
            ?: options.defaultDriver?.takeIf { path -> installed.any { it.library.absolutePath == path } }
        PickRow(stringResource(R.string.driver_section),
            options.driverChoices(installed.map { it.library.absolutePath to it.label })
                .map { (value, name) -> value to (name ?: systemDriver) }, effectiveDriver,
            // the device's own driver is an empty value, not the absence of the row: the app keeps that choice
            onSelect = { value -> onSelectDriver(value) }, fallback = systemDriver)
        // The device's own driver is in use: say it here, where the game is launched, not only in Settings
        if (effectiveDriver.isNullOrEmpty()) {
            Hint(stringResource(R.string.driver_system_in_use), size = 11.sp,
                color = MaterialTheme.colorScheme.error)
        }
    } else {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
    }
    failure?.let { Hint(failureText(LocalAppLocale.current, it), size = 11.sp) }
}

    /**
     * Saves (library side): export as a zip for the system file manager to choose a destination; import by selecting a zip in the system file manager to replace the current saves.
     *
     * Active saves are the app's own files (the host mounts them at filesDir/save/<titleId>), so this modifies them directly: no request file is written,
     * and there is no need to wait for the next game launch. By the time the player returns to the library, the game has exited and no longer writes to the saves.
     */
    @Composable
    private fun SaveRows(ported: Ported, gameName: String, repository: SaveRepository, io: SaveIo,
                         onToast: (String) -> Unit) {
        val locale = LocalAppLocale.current
        val scope = rememberCoroutineScope()
        val titleId = ported.titleId

        var busy by remember { mutableStateOf(false) }
        var note by remember { mutableStateOf("") }          // The result of the last action (kept in the panel, not just shown in a toast).
        var pendingImport by remember { mutableStateOf<SaveSource?>(null) }

        fun doExport(target: SaveTarget) {
            busy = true
            scope.launch {
                val r = repository.export(titleId, gameName, target)
                busy = false
                r.onSuccess {
                    note = locale.str(R.string.lib_exported)
                    onToast(note)
                }.onFailure {
                    note = locale.str(R.string.lib_export_failed, failureText(locale, it))
                    onToast(note)
                }
            }
        }

        fun doImport(source: SaveSource) {
            busy = true
            scope.launch {
                val r = repository.import(titleId, source)
                busy = false
                r.onSuccess {
                    note = locale.str(R.string.lib_imported)
                    onToast(note)
                }.onFailure {
                    note = locale.str(R.string.lib_pack_import_failed, failureText(locale, it))
                    onToast(note)
                }
            }
        }

        // Export: the system file manager ("Save as") lets the player choose a destination and writes the package directly there, with no intermediate package staging area.
        val exportLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) doExport(io.target(uri))
        }

        // Import: the system file manager lets the player choose a package (from any source).
        val importLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val source = io.source(uri)
            val other = repository.titleIdInPackage(source.name)
            if (other != null && !other.equals(titleId, ignoreCase = true)) {
                onToast(locale.str(R.string.lib_other_games_save, other))
            } else {
                pendingImport = source
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Text(locale.str(R.string.lib_section_saves), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            QuietButton(locale.str(R.string.lib_export_saves), onClick = {
                exportLauncher.launch(repository.suggestedPackageName(titleId, gameName))
            }, modifier = Modifier.weight(1f), enabled = !busy)
            QuietButton(locale.str(R.string.lib_import_saves), onClick = {
                importLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
            }, modifier = Modifier.weight(1f), enabled = !busy)
        }
        if (note.isNotEmpty()) Hint(note, size = 11.sp)

        // Replacing the saves replaces current progress: there is no backup to restore, so ask first.
        pendingImport?.let { source ->
            AlertDialog(
                onDismissRequest = { pendingImport = null },
                title = { Text(locale.str(R.string.lib_import_confirm)) },
                text = { Text(locale.str(R.string.lib_import_confirm_body, source.name)) },
                confirmButton = {
                    TextButton(onClick = {
                        pendingImport = null
                        doImport(source)
                    }) { Text(locale.str(R.string.common_import), color = NxPalette.Building) }
                },
                dismissButton = { TextButton(onClick = { pendingImport = null }) { Text(locale.str(R.string.common_cancel)) } },
            )
        }
    }
