package com.nx.android.feature.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nx.android.R
import com.nx.android.app.AppActions
import com.nx.android.appstate.LibraryState
import com.nx.android.appstate.PortState
import com.nx.android.core.ui.LocalAppLocale
import com.nx.android.core.ui.PreviewSurface
import com.nx.android.core.ui.nav.NavHint
import com.nx.android.core.ui.nav.NavHintBar
import com.nx.android.core.ui.nav.NavKey
import com.nx.android.core.ui.nav.OnNavKey
import com.nx.android.data.library.GameProfile
import com.nx.android.domain.GAME_FILE_EXTENSIONS
import com.nx.android.domain.GameEntry
import com.nx.android.domain.GameStatus
import com.nx.android.domain.LibraryLogic
import com.nx.android.feature.filepicker.PickerMode
import com.nx.android.feature.filepicker.PickerRequest
import com.nx.android.input.GamepadScan
import kotlinx.coroutines.delay
import java.io.File

/**
 * Game library: console-style row view—horizontal tiles (88/128dp), the selected one enlarged, with
 * the selected game filling the background and a detail panel at the lower left (large title,
 * status, ▶ Build, and round Configure and Install buttons). Port configuration slides in from the
 * right at full height.
 *
 * This layer is stateful (it reads the library, ports, and the game being played); the drawing lives
 * in [LibraryContent], which is stateless so it can be previewed on its own.
 */
@Composable
fun LibraryScreen(lib: LibraryState, port: PortState, actions: AppActions,
                  onGoBuilds: () -> Unit, onRequest: (PickerRequest) -> Unit, uiState: LibraryUiState? = null,
                  viewModel: LibraryViewModel? = null, navActive: Boolean = false) {

    // a port ends: the cards' statuses are re-read
    LaunchedEffect(port.phase) { viewModel?.refresh() ?: lib.rescan() }

    // Building: the workspace exists only after the build starts, so check again later for the "Building" card to appear.
    LaunchedEffect(port.running) {
        while (port.running) {
            viewModel?.refresh() ?: lib.rescan()
            delay(3000)
        }
    }

    val visible = uiState?.games ?: lib.visible()
    val heroIndex = uiState?.heroIndex ?: lib.heroIndex
    LaunchedEffect(visible.size) { viewModel?.selectHero(heroIndex, visible.size) ?: lib.selectHero(heroIndex, visible.size) }

    val locale = LocalAppLocale.current

    // Controller connected? Show key hints at the bottom only when connected (fade in on connection, fade out on disconnection).
    val padDevices by GamepadScan.devices.collectAsStateWithLifecycle()
    val padConnected = padDevices.isNotEmpty()

    /**
     * Start a build: pass the source file directly if it still exists; if not (the player moved it
     * to free space), ask them to select another one.
     */
    fun build(e: GameEntry) {
        val src = e.source
        if (src != null) {
            viewModel?.setBuildTarget(src) ?: run { lib.buildsTarget = src }
            onGoBuilds()
        } else {
            onRequest(PickerRequest(PickerMode.FILE, GAME_FILE_EXTENSIONS, File("/storage"),
                locale.str(R.string.builds_choose_game_file),
                onPicked = { f ->
                    if (LibraryLogic.sourceMatchesTitle(f.name, e.titleId)) {
                        viewModel?.setBuildTarget(f) ?: run { lib.buildsTarget = f }; onGoBuilds()
                    } else {
                        actions.onToast(locale.str(R.string.lib_source_mismatch))
                    }
                }))
        }
    }

    val libraryActions = LibraryActions(
        onSelect = { i ->
            if (i == heroIndex) viewModel?.selectGame(visible.getOrNull(i)) ?: run { lib.selected = visible.getOrNull(i) }
            else viewModel?.selectHero(i, visible.size) ?: lib.selectHero(i, visible.size)
        },
        onBuild = { e -> build(e) },
        onRun = { e -> e.pack?.let { actions.onRun(it.pack, e.label) } },
        onViewBuild = { e ->
            // Building: open the build page to see progress (the first build has no remembered source file, so bring the active one).
            val target = e.source ?: port.gameFile.takeIf { port.running }?.let { File(it) }
            viewModel?.setBuildTarget(target) ?: run { lib.buildsTarget = target }
            onGoBuilds()
        },
        onConfigure = { e -> viewModel?.selectGame(e) ?: run { lib.selected = e } },
    )

    /**
     * Move the selected game: do nothing when the library is empty (no out-of-bounds access and no crash).
     */
    fun moveHero(delta: Int) {
        if (visible.isEmpty()) return
        val next = (heroIndex + delta).coerceIn(0, visible.size - 1)
        viewModel?.selectHero(next, visible.size) ?: lib.selectHero(next, visible.size)
    }

    /** This game's status. */
    fun statusOf(e: GameEntry): GameStatus = lib.statusOf(e)

    /**
     * Primary action: launch the selected game / start a build / view build progress.
     *
     * Uses the same path as the primary button at the lower left (`mainActionOf`). Occupancy is not
     * checked here: the gate rejects the action and explains why.
     */
    fun runMainAction() {
        val entry = visible.getOrNull(heroIndex) ?: return
        when (mainActionOf(statusOf(entry))) {
            MainAction.VIEW_BUILD -> libraryActions.onViewBuild(entry)
            MainAction.RUN -> libraryActions.onRun(entry)
            MainAction.BUILD -> libraryActions.onBuild(entry)
        }
    }

    /**
     * Controller navigation: move the selected game left or right; Confirm opens its configuration panel.
     *
     * This uses the library's existing path: moving changes heroIndex (the tile row's scrolling and
     * zoom follow it), Confirm triggers the primary button action, and Start is "tap the selected
     * tile"—controller and touch input follow the same path.
     */
    OnNavKey(enabled = navActive) { key ->
        when (key) {
            NavKey.Left -> moveHero(-1)
            NavKey.Right -> moveHero(+1)
            NavKey.Confirm -> runMainAction()
            NavKey.Menu -> libraryActions.onSelect(heroIndex)
            else -> {}
        }
    }

    LibraryContent(
        entries = visible,
        heroIndex = heroIndex,
        statusOf = { statusOf(it) },
        profileOf = { lib.profileOf(it) },
        portProgress = port.progress,
        actions = libraryActions,
        navActive = navActive,
        padConnected = padConnected,
    )

    // The configuration panel is not drawn here: it must cover the top bar, so the page root (MainScreen) draws it on the top layer (see ui/App.kt).
}

@Composable
fun LibraryRoute(viewModel: LibraryViewModel, port: PortState,
                 actions: AppActions,
                 onGoBuilds: () -> Unit, onRequest: (PickerRequest) -> Unit,
                 navActive: Boolean = false) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LibraryScreen(viewModel.library, port, actions, onGoBuilds, onRequest, uiState, viewModel,
        navActive = navActive)
}

/** Page actions: select a game, build, run, view the active build, and open configuration. */
internal data class LibraryActions(
    val onSelect: (Int) -> Unit,
    val onBuild: (GameEntry) -> Unit,
    val onRun: (GameEntry) -> Unit,
    val onViewBuild: (GameEntry) -> Unit,
    val onConfigure: (GameEntry) -> Unit,
)

/**
 * The library page's drawing layer: empty state, tile row, and lower-left details.
 *
 * Stateless—only the list, selection, state, and actions; where the state comes from (the library or
 * an active build) and what the actions do (open the build page, launch) are supplied from outside.
 * Previews can therefore show it with fake data.
 */
@Composable
internal fun LibraryContent(
    entries: List<GameEntry>,
    heroIndex: Int,
    statusOf: (GameEntry) -> GameStatus,
    profileOf: (String) -> GameProfile? = { null },
    portProgress: Float,
    actions: LibraryActions,
    navActive: Boolean = false,
    padConnected: Boolean = false,
) {
    val sel = entries.getOrNull(heroIndex)
    // The Confirm item's hint text is exactly the same as the lower-left primary button (the same mainActionOf).
    val mainLabel = sel?.let { e -> mainActionLabel(mainActionOf(statusOf(e))) }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        if (entries.isEmpty()) {
            // Empty state: a few empty shelf slots, a message, and supported formats. No button—the only way to add a game is through the build page.
            // Illustration on the left, text on the right (this app is landscape-only). In portrait, the small block would float in a large black area,
            // with empty space on both sides; side by side, the content fills half the screen and the shelf stays visible.
            // When the window is too narrow for side-by-side layout (split-screen), fall back to centered portrait layout.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth > maxHeight * 1.25f
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                    if (wide) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            EmptyShelf()
                            Spacer(Modifier.width(36.dp))
                            EmptyCopy(Alignment.Start, TextAlign.Start)
                        }
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            EmptyShelf()
                            Spacer(Modifier.height(26.dp))
                            EmptyCopy(Alignment.CenterHorizontally, TextAlign.Center)
                        }
                    }
                }
            }
            return@Column
        }
        Spacer(Modifier.height(10.dp))
        HeroRow(entries, heroIndex, statusOf, portProgress) { i -> actions.onSelect(i) }
        Spacer(Modifier.weight(1f))
        sel?.let { entry ->
            HeroDetails(
                entry = entry,
                profile = profileOf(entry.titleId),
                status = statusOf(entry),
                portProgress = portProgress,
                onBuild = { actions.onBuild(entry) },
                onRun = { actions.onRun(entry) },
                onViewBuild = { actions.onViewBuild(entry) },
                onConfigure = { actions.onConfigure(entry) },
            )
        }
        Spacer(Modifier.height(18.dp))
    }
    // Key hints: appear only with a controller connected, at the bottom right (no layout shift: connecting a controller does not move anything else).
    // This corner contains only the hints: the assistant entry is in the top bar, so the hints sit at the very bottom without colliding with the game title on the left.
    AnimatedVisibility(
        visible = navActive && padConnected && entries.isNotEmpty(),
        modifier = Modifier.align(Alignment.BottomEnd).padding(24.dp),
        enter = fadeIn(), exit = fadeOut(),
    ) {
        NavHintBar(
            listOfNotNull(
                NavHint("←→", stringResource(R.string.ui_nav_move)),
                // The Confirm item reads the same as the primary button: run / build / view build / update runtime.
                mainLabel?.let { NavHint("A", it) },
                NavHint("Start", stringResource(R.string.ui_nav_details)),
                NavHint("L/R", stringResource(R.string.ui_nav_tabs)),
            )
        )
    }
    }
}

/** Preview: a non-empty library (the second game, which is building, is selected). */
@Preview(name = "Library with games", widthDp = 1280, heightDp = 800, showBackground = true)
@Composable
private fun LibraryContentPreview() {
    PreviewSurface {
        LibraryContent(
            entries = previewGames.map { it.entry },
            heroIndex = 1,
            statusOf = previewStatus,
            portProgress = 0.42f,
            actions = previewActions(),
        )
    }
}

/** Preview: an empty library (a few empty shelf slots)—tablet in landscape, side by side. */
@Preview(name = "Library empty", widthDp = 1280, heightDp = 800, showBackground = true)
@Composable
private fun LibraryEmptyPreview() {
    PreviewSurface {
        LibraryContent(
            entries = emptyList(),
            heroIndex = 0,
            statusOf = previewStatus,
            portProgress = 0f,
            actions = previewActions(),
        )
    }
}

/** Preview: an empty library on a phone in portrait—stacked layout. */
@Preview(name = "Library empty portrait", widthDp = 420, heightDp = 860, showBackground = true)
@Composable
private fun LibraryEmptyPortraitPreview() {
    PreviewSurface {
        LibraryContent(
            entries = emptyList(),
            heroIndex = 0,
            statusOf = previewStatus,
            portProgress = 0f,
            actions = previewActions(),
        )
    }
}

/** Preview: an empty library on a phone in landscape—side by side, with illustration and text on screen. */
@Preview(name = "Library empty landscape", widthDp = 780, heightDp = 360, showBackground = true)
@Composable
private fun LibraryEmptyLandscapePreview() {
    PreviewSurface {
        LibraryContent(
            entries = emptyList(),
            heroIndex = 0,
            statusOf = previewStatus,
            portProgress = 0f,
            actions = previewActions(),
        )
    }
}
