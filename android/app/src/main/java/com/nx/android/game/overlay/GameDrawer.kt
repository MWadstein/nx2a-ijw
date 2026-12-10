package com.nx.android.game.overlay

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Opacity
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.QueryStats
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import com.nx.android.R
import com.nx.android.data.AppLog
import com.nx.android.data.FrameGenKnobs
import com.nx.android.data.FrameGenSettings
import com.nx.android.data.LosslessDll
import com.nx.android.data.RatePin
import com.nx.android.game.hud.HudField
import com.nx.android.game.Cheat
import com.nx.android.game.CheatDownload
import com.nx.android.game.CheatStatus
import com.nx.android.game.Native
import com.nx.android.game.parseCheats
import com.nx.android.game.input.PadStyle
import com.nx.android.input.GamepadScan
import com.nx.android.input.PadAssignment
import com.nx.android.core.ui.components.CapsuleButton
import com.nx.android.core.ui.components.Hint
import com.nx.android.core.ui.components.QuietButton
import com.nx.android.core.ui.theme.GlassSheet
import com.nx.android.core.ui.theme.NxPalette
import kotlinx.coroutines.delay

/** Drawer tabs (save export and import are in the library page's drawer, not here) */
enum class DrawerTab(@StringRes val label: Int, val icon: ImageVector) {
    PERF(R.string.drawer_tab_perf, Icons.Filled.Speed),
    QUALITY(R.string.drawer_tab_quality, Icons.Filled.HighQuality),
    HUD(R.string.drawer_tab_hud, Icons.Filled.QueryStats),
    FRAMEGEN(R.string.drawer_tab_framegen, Icons.Filled.Bolt),
    CONTROLS(R.string.drawer_tab_controls, Icons.Filled.SportsEsports),
    AUDIO(R.string.drawer_tab_audio, Icons.AutoMirrored.Filled.VolumeUp),
    PLAYERS(R.string.drawer_tab_players, Icons.Filled.Groups),
    CHEATS(R.string.drawer_tab_cheats, Icons.Filled.Extension),
}

/**
 * In-game drawer (UI belonging to the :play process): opened by the virtual controller's menu button, a physical controller's menu button, or the system back gesture,
 * with glass-card styling consistent with the app, five tabs (Performance / HUD / Frame Generation / Controls / Audio) + a bottom action row.
 *
 * Frame-rate tiers and frame generation take effect immediately (JNI); controller visibility and opacity are app preferences (the single source of truth), while the rest are the host's own settings
 * (vibration, dock mode; changes take effect immediately and are saved to the package's settings.txt). The host no longer draws any panels: no pause menu,
 * no layout editor, no save selector, no soft keyboard—the game's text input uses the system input method (the app shows its own dialog).
 *
 * The action row has only two: the primary button closes the drawer (and resumes the game if it was paused); the exit button is red. Pausing the game itself is in the top
 * action row; tapping it pauses immediately and closes the drawer—the player sees the pause overlay on screen.
 *
 * Saves are not here—export and import are in the drawer after selecting a game on the library page (they take effect the next time the game starts).
 * Back does not go through here (GameActivity routes it).
 */
@Composable
fun GameDrawer(
    paused: Boolean,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    settings: FrameGenSettings?,
    onRatePin: (RatePin) -> Unit,
    onGpuTurbo: (String) -> Unit,
    onDlssMode: (String) -> Unit,
    onDlssSharp: (Int) -> Unit,
    motion: () -> Int,
    motionHasGyro: Boolean,
    onMotion: (Boolean, Boolean) -> Unit,
    padShown: () -> Boolean,
    onPadShown: (Boolean) -> Unit,
    padOpacity: () -> Int,
    onPadOpacity: (Int) -> Unit,
    padStyle: () -> PadStyle,
    onPadStyle: (PadStyle) -> Unit,
    hudStats: () -> Boolean,
    onHudStats: (Boolean) -> Unit,
    hudDevice: () -> Boolean,
    onHudDevice: (Boolean) -> Unit,
    hudFields: () -> Set<HudField>,
    onHudFields: (Set<HudField>) -> Unit,
    hudFahrenheit: () -> Boolean,
    onHudFahrenheit: (Boolean) -> Unit,
    driver: () -> String,
    pads: () -> List<GamepadScan.Info>,
    players: () -> PadAssignment,
    onPlayers: (PadAssignment) -> Unit,
    onLayoutEditor: () -> Unit,
    onResetPadLayout: () -> Unit,
    externalSupported: () -> Boolean,
    externalOn: () -> Boolean,
    externalAvailable: () -> Boolean,
    onExternal: (Boolean) -> Unit,
    cheatsMaster: () -> Boolean,
    onCheatsMaster: (Boolean) -> Unit,
    onCheatToggle: (Int, Boolean) -> Unit,
    cheatStatus: () -> CheatStatus,
    onCheatsDownload: () -> Unit,
    onPauseGame: () -> Unit,
    onResumeGame: () -> Unit,
    onExit: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = open,
            enter = slideInHorizontally { -it } + fadeIn(),
            exit = slideOutHorizontally { -it } + fadeOut(),
        ) {
            Box(
                Modifier.fillMaxSize()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onOpenChange(false) },
            ) {
                var status by remember { mutableStateOf("-1 not tried") }
                var ratePin by remember { mutableStateOf(0) }
                // Whether the host has a frame-rate tier entry point: old hosts in old packages do not, and calling it throws UnsatisfiedLinkError—
                // Then hide it entirely (the player should not tap a switch that does nothing)
                val rateSupported = remember { runCatching { Native.perfPinGet() }.isSuccess }
                // Motion controls (device rotation drives the six-axis sensor): old hosts also lack this entry point, so hide the entire group
                val motionSupported = remember { runCatching { Native.motionGet() }.isSuccess }
                var motionState by remember { mutableIntStateOf(if (motionSupported) motion() else 0) }
                // Audio output and GPU overclocking: old hosts also lack both entry points (calling them throws UnsatisfiedLinkError)—hide the entire row
                val audioGet = remember { runCatching { Native.audioGet() } }
                val audioSupported = audioGet.isSuccess
                var audioId by remember { mutableIntStateOf(if (audioSupported) audioGet.getOrDefault(0) else 0) }
                val turboGet = remember { runCatching { Native.gpuTurboGet() } }
                val turboSupported = turboGet.isSuccess
                var turboMode by remember { mutableStateOf(if (turboSupported) GpuTurbo.normalize(turboGet.getOrNull()) else GpuTurbo.OFF) }
                val dlssGet = remember { runCatching { Native.dlssModeGet() } }
                val dlssSupported = dlssGet.isSuccess
                var dlssActive by remember { mutableStateOf(if (dlssSupported) runCatching { Native.dlssActive() }.getOrDefault(false) else false) }
                var dlssMode by remember { mutableStateOf(if (dlssSupported) DlssQuality.normalizeMode(dlssGet.getOrNull()) else DlssQuality.SGSR2) }
                var dlssSharp by remember { mutableIntStateOf(if (dlssSupported) DlssQuality.normalizeSharp(runCatching { Native.dlssSharpGet() }.getOrDefault(DlssQuality.DEFAULT_SHARP)) else DlssQuality.DEFAULT_SHARP) }
                // Output devices currently available to the system: plugging in headphones adds one, so read the list while the drawer is open
                val context = LocalContext.current
                var audioDevices by remember { mutableStateOf(emptyList<AudioOutput>()) }
                // Controllers: show connections and disconnections (the player page uses them for assignment)
                var pads by remember { mutableStateOf(emptyList<GamepadScan.Info>()) }
                // External displays: show connections and disconnections too (if this mode is enabled but no display is connected, tell the player)
                var extAvailable by remember { mutableStateOf(externalAvailable()) }
                // Cheats: old hosts lack this entry point (calling it immediately throws UnsatisfiedLinkError)—show an explanatory message on that page instead of leaving an empty page
                val cheatsGet = remember { runCatching { Native.cheatsList() } }
                val cheatsSupported = cheatsGet.isSuccess
                // Remember the master switch's appearance ourselves: after the host-side switch changes, this page may not redraw (the cheat list is unchanged when there are no cheat entries),
                // so the player would tap the switch but see no visible change
                var cheatsMasterOn by remember { mutableStateOf(cheatsMaster()) }
                // The host may disable an entry itself (for example, it needs to modify the game's code and disables it after one run), so read every entry on each poll while the drawer is open
                var cheatList by remember { mutableStateOf(if (cheatsSupported) parseCheats(cheatsGet.getOrDefault("")) else emptyList()) }
                var tick by remember { mutableIntStateOf(0) }
                LaunchedEffect(open) {   // Poll the host's status string and frame-rate tier at 2 Hz while the drawer is open
                    while (open) {
                        runCatching { status = Native.frameGenStatus() }
                        if (rateSupported) runCatching { ratePin = Native.perfPinGet() }
                        if (motionSupported) runCatching { motionState = motion() }
                        if (audioSupported) runCatching { audioId = Native.audioGet() }
                        if (turboSupported) runCatching { turboMode = GpuTurbo.normalize(Native.gpuTurboGet()) }
                        if (dlssSupported) {
                            runCatching { dlssActive = Native.dlssActive() }
                            runCatching { dlssMode = DlssQuality.normalizeMode(Native.dlssModeGet()) }
                            runCatching { dlssSharp = DlssQuality.normalizeSharp(Native.dlssSharpGet()) }
                        }
                        // Device list: read every two seconds (headphone connections and disconnections must be visible)
                        if (audioSupported && tick % 4 == 0) runCatching { audioDevices = audioOutputDevices(context) }
                        // Controller list: read every time (a newly connected controller must be visible immediately)
                        runCatching { pads = pads() }
                        // External displays: read every time (a newly connected monitor must be visible immediately)
                        if (externalSupported()) runCatching { extAvailable = externalAvailable() }
                        // Cheats: read every time (the host may have disabled an entry)
                        if (cheatsSupported) {
                            runCatching { cheatList = parseCheats(Native.cheatsList()) }
                            cheatsMasterOn = cheatsMaster()
                        }
                        tick++
                        delay(500)
                    }
                }
                Column(
                    // The drawer is full-screen height: the panel runs from the top to the bottom of the screen, with square corners on the left edge and rounded corners on the right
                    Modifier.align(Alignment.CenterStart).width(420.dp).fillMaxHeight()
                        // The panel consumes clicks itself: taps between rows (or on plain text) do not bubble to the scrim and close the drawer
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                ) {
                    GlassSheet(
                        modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                        shape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp),
                    ) {
                        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp)) {
                            var tab by remember { mutableIntStateOf(0) }
                            // Top tab row: icon above text, with a sliding short bar below the selected item
                            DrawerTabBar(tab) { tab = it; AppLog.line("drawer: the tab -> ${DrawerTab.entries[it].name}") }
                            Spacer(Modifier.height(10.dp))
                            // Content page: scrollable, occupying all space above the action row (the action row stays at the bottom of the column and cannot be pushed off-screen)
                            Column(
                                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                when (DrawerTab.entries[tab]) {
                                    // Performance page: maximum performance, frame-rate tier, GPU overclocking, and dock mode (all performance trade-offs, unrelated to frame generation)
                                    DrawerTab.PERF -> PerfRows(ratePin, { pin -> ratePin = pin.fps; onRatePin(pin) }, rateSupported,
                                        turboSupported, turboMode, { mode -> turboMode = mode; onGpuTurbo(mode) })
                                    DrawerTab.QUALITY -> QualityRows(dlssSupported, dlssActive, dlssMode,
                                        onMode = { mode -> dlssMode = mode; onDlssMode(mode) },
                                        dlssSharp = dlssSharp,
                                        onSharp = { pct -> dlssSharp = pct; onDlssSharp(pct) })
                                    DrawerTab.HUD -> HudRows(hudStats, onHudStats, hudDevice, onHudDevice,
                                        hudFields, onHudFields, hudFahrenheit, onHudFahrenheit, driver)
                                    DrawerTab.FRAMEGEN -> if (settings == null) HintRow(stringResource(R.string.drawer_no_framegen))
                                        else FrameGenRows(settings, status)
                                    DrawerTab.CONTROLS -> ControlRows(padShown, onPadShown, padOpacity, onPadOpacity,
                                        padStyle, onPadStyle, onLayoutEditor, onResetPadLayout,
                                        motionSupported, { motionState }, motionHasGyro,
                                        onMotion = { on, raw ->
                                            onMotion(on, raw)
                                            // Immediate feedback: do not wait for the next poll to update a switch's display (the host's env has already changed)
                                            motionState = (if (on) 1 else 0) or (if (raw) 2 else 0)
                                        },
                                        externalSupported = { externalSupported() },
                                        externalOn = { externalOn() },
                                        externalAvailable = { extAvailable },
                                        onExternal = onExternal,
                                        )
                                    // Audio page: which device the game's sound goes to (the host changes the stream, and the sound switches immediately)
                                    DrawerTab.AUDIO -> AudioRows(audioSupported, audioId, audioDevices,
                                        onPick = { id -> audioId = id; Native.audioSet(id) })
                                    // Player page: who is playing (which controller is player N in this game)
                                    DrawerTab.PLAYERS -> PlayerRows(pads, players, onPlayers)
                                    // Cheats page: this game's cheats and their switches (they run on the host; the app only displays them and sends changes)
                                    DrawerTab.CHEATS -> CheatRows(cheatList, cheatsMasterOn, cheatsSupported,
                                        cheatStatus(), { on -> cheatsMasterOn = on; onCheatsMaster(on) },
                                        onCheatToggle, onCheatsDownload)
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            // Action row: pause/resume (the same button, with its label flipping based on state) and exit.
                            // The drawer has no close button of its own—close it by tapping the scrim or using the system back gesture;
                            // Pausing does not close the drawer either: the player can adjust settings while the game is paused.
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CapsuleButton(
                                    if (paused) stringResource(R.string.drawer_resume_game) else stringResource(R.string.drawer_pause_game),
                                    onClick = if (paused) onResumeGame else onPauseGame,
                                    modifier = Modifier.weight(1f))
                                ExitButton(stringResource(R.string.drawer_exit), onClick = onExit, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Tab row at the top of the drawer: icon above text, with a sliding short bar below the selected tab.
 *
 * Tiles have a transparent background and spring slightly when pressed; the short bar (a 2dp rounded capsule) animates beneath the selected tile.
 * If the tabs do not fit on one line, scroll horizontally—the bar is drawn inside the scrolling content and scrolls with it, with no separate offset calculation.
 */
@Composable
private fun DrawerTabBar(selected: Int, onSelect: (Int) -> Unit) {
    val density = LocalDensity.current
    // Position and width of each tile in the scrolling row: the short bar follows the selected tile
    val bounds = remember { mutableStateMapOf<Int, Rect>() }
    val selectedBounds = bounds[selected]
    val indicatorX by animateDpAsState(
        targetValue = with(density) { selectedBounds?.left?.toDp() ?: 0.dp },
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "tabIndicatorX",
    )
    val indicatorWidth by animateDpAsState(
        targetValue = with(density) { selectedBounds?.width?.toDp() ?: 0.dp },
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "tabIndicatorWidth",
    )
    // Do not draw the short bar before its position has been measured for the first time (otherwise it slides in from 0)
    val indicatorAlpha by animateFloatAsState(
        targetValue = if (selectedBounds != null) 1f else 0f,
        animationSpec = tween(160),
        label = "tabIndicatorAlpha",
    )
    Box(Modifier.horizontalScroll(rememberScrollState())) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((i, t) in DrawerTab.entries.withIndex()) {
                DrawerTabTile(t, selected == i, onClick = { onSelect(i) }, onBounds = { bounds[i] = it })
            }
        }
        // Short bar: flush with the bottom edge of the tab row
        Box(
            Modifier.align(Alignment.BottomStart)
                .offset(x = indicatorX)
                .width(indicatorWidth)
                .height(2.dp)
                .graphicsLayer { alpha = indicatorAlpha }
                .clip(RoundedCornerShape(1.dp))
                .background(NxPalette.Brand),
        )
    }
}

/** A tab tile: icon above, text below; springs smaller when pressed */
@Composable
private fun DrawerTabTile(
    tab: DrawerTab,
    selected: Boolean,
    onClick: () -> Unit,
    onBounds: (Rect) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "tabTileScale",
    )
    val tint by animateColorAsState(
        targetValue = if (selected) NxPalette.Brand else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(160),
        label = "tabTileTint",
    )
    Column(
        Modifier
            .onGloballyPositioned { onBounds(it.boundsInParent()) }
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(12.dp))
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(tab.icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(2.dp))
        Text(stringResource(tab.label), fontSize = 11.sp, maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = tint)
    }
}

/** Exit: red outline, clearly distinct from the primary button (accidental taps have asymmetric consequences) */
@Composable
private fun ExitButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = NxPalette.Danger),
        border = BorderStroke(1.dp, NxPalette.Danger.copy(alpha = 0.6f)),
        modifier = modifier.height(46.dp),
    ) { Text(text, fontSize = 14.sp) }
}

@Composable
internal fun HintRow(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Small heading for a group: page content is organized by group for easy scanning */
@Composable
internal fun GroupLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
         fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
}

/** A row: icon + title + small hint text + control */
@Composable
internal fun DrawerRow(
    icon: ImageVector,
    title: String,
    hint: String? = null,
    control: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(10.dp))
        control()
    }
}

/** A row: icon + title + small hint text + pill switch (the app's own style). When enabled=false, the switch is gray and disabled */
@Composable
internal fun ToggleRow(
    icon: ImageVector, title: String, hint: String? = null,
    checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    DrawerRow(icon, title, hint) {
        Box(
            Modifier.clip(RoundedCornerShape(50))
                .background(if (!enabled) Color.White.copy(alpha = 0.08f)
                           else if (checked) NxPalette.Ready.copy(alpha = 0.25f) else NxPalette.Unbuilt.copy(alpha = 0.25f))
                .clickable(enabled = enabled) { onChange(!checked) }.padding(horizontal = 14.dp, vertical = 5.dp),
        ) { Text(when {
                !enabled -> stringResource(R.string.common_unavailable)
                checked -> stringResource(R.string.common_on)
                else -> stringResource(R.string.common_off)
            }, fontSize = 12.sp,
                color = when {
                    !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    checked -> NxPalette.Ready
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }, fontWeight = FontWeight.Bold) }
    }
}

/** A row: icon + title + small hint text + expansion arrow (tapping goes somewhere). When enabled=false, it is gray and disabled */
@Composable
internal fun ActionRow(
    icon: ImageVector, title: String, hint: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onClick() }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else tint)
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = tint)
            }
        }
        Icon(Icons.Filled.ChevronRight, null, tint = tint, modifier = Modifier.size(18.dp))
    }
}

/** A row: icon + title + a read-only value (stacked so long values like GPU driver names never crush the title or wrap awkwardly). */
@Composable
private fun ValueRow(icon: ImageVector, title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                value,
                style = MaterialTheme.typography.bodySmall,
                color = NxPalette.Cream,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** HUD page: on-screen information (performance HUD and device information line) */
@Composable
private fun HudRows(
    hudStats: () -> Boolean, onHudStats: (Boolean) -> Unit,
    hudDevice: () -> Boolean, onHudDevice: (Boolean) -> Unit,
    hudFields: () -> Set<HudField>, onHudFields: (Set<HudField>) -> Unit,
    hudFahrenheit: () -> Boolean, onHudFahrenheit: (Boolean) -> Unit,
    driver: () -> String,
) {
    GroupLabel(stringResource(R.string.drawer_group_info))
    var stats by remember { mutableStateOf(hudStats()) }
    var device by remember { mutableStateOf(hudDevice()) }
    var fields by remember { mutableStateOf(hudFields()) }
    var fahrenheit by remember { mutableStateOf(hudFahrenheit()) }

    ToggleRow(Icons.Filled.QueryStats, stringResource(R.string.hud_stats), stringResource(R.string.drawer_hud_stats_hint), stats) {
        stats = it; onHudStats(it)
    }
    ToggleRow(Icons.Filled.Info, stringResource(R.string.hud_device), stringResource(R.string.drawer_hud_device_hint), device) {
        device = it; onHudDevice(it)
    }
    // Which Vulkan driver the game runs with: the device's own, or a custom one the player picked
    ValueRow(Icons.Filled.Memory, stringResource(R.string.drawer_driver), driver())
    if (stats) {
        Text(stringResource(R.string.hud_fields), style = MaterialTheme.typography.bodyMedium)
        // Fields: chips (checked fields are displayed; unchecked fields are not sampled)
        for (row in HUD_FIELD_ROWS) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                for ((f, label) in row) {
                    val on = f in fields
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(if (on) NxPalette.Ready.copy(alpha = 0.25f) else NxPalette.Unbuilt.copy(alpha = 0.25f))
                            .clickable {
                                fields = if (on) fields - f else fields + f
                                onHudFields(fields)
                            }.padding(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text(stringResource(label), fontSize = 12.sp, color = if (on) NxPalette.Ready else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold) }
                }
            }
        }
        if (HudField.TEMP in fields) {
            OptionRow(Icons.Filled.Thermostat, stringResource(R.string.hud_temp_unit), listOf("°C", "°F"), if (fahrenheit) "°F" else "°C") {
                fahrenheit = it == "°F"; onHudFahrenheit(fahrenheit)
            }
        }
    }
}

/**
 * Performance page: frame-rate tier (pins the tier used for presentation), GPU overclocking, and dock mode (clearer visuals, higher power consumption).
 * The host rereads the tier every 30 frames and overclocking every 60 presents, so changes take effect immediately; dock mode is the host's own setting and also takes effect immediately.
 */
@Composable
private fun PerfRows(pin: Int, onPick: (RatePin) -> Unit, rateSupported: Boolean,
                      turboSupported: Boolean, turboMode: String, onTurbo: (String) -> Unit) {
    if (rateSupported) {
        GroupLabel(stringResource(R.string.drawer_group_rate))
        // Resolve option labels in advance: they cannot be resolved inside the callback
        val labels = rateLabels()
        OptionRow(Icons.Filled.Speed, stringResource(R.string.drawer_rate_row), labels, rateLabel(pin)) { name ->
            val i = labels.indexOf(name)
            onPick(RatePin(if (i >= 0) RatePin.PINS[i] else 0))
        }
        Hint(stringResource(R.string.drawer_rate_hint))
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }
    // GPU overclocking: old hosts lack this entry point, so hide the entire group
    if (turboSupported) {
        GroupLabel(stringResource(R.string.drawer_group_clock))
        val labels = turboLabels()
        OptionRow(Icons.Filled.Bolt, stringResource(R.string.drawer_gpu_turbo), labels, turboLabel(turboMode, labels)) { name ->
            val i = labels.indexOf(name)
            onTurbo(GpuTurbo.MODES.getOrNull(i) ?: GpuTurbo.OFF)
        }
        Hint(stringResource(R.string.drawer_gpu_turbo_hint))
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }
    GroupLabel(stringResource(R.string.drawer_group_picture))
    var docked by remember { mutableStateOf(Native.menuGet(4) != 0) }
    ToggleRow(Icons.Filled.Tv, stringResource(R.string.drawer_docked), stringResource(R.string.drawer_docked_hint), docked) {
        docked = it; Native.menuSet(4, if (it) 1.0 else 0.0)
    }
}

/**
 * Quality page: Switch 2 (NVN2) DLSS upscaler mode (SGSR 2.0 / SGSR 1.0 / Bilinear) and sharpness presets.
 * Changes apply immediately via JNI and are persisted per game.
 */
@Composable
private fun QualityRows(
    supported: Boolean,
    active: Boolean,
    mode: String,
    onMode: (String) -> Unit,
    dlssSharp: Int,
    onSharp: (Int) -> Unit,
) {
    GroupLabel(stringResource(R.string.drawer_group_upscaling))
    if (!supported) {
        HintRow(stringResource(R.string.drawer_quality_unsupported))
        return
    }
    if (!active) {
        Text(
            stringResource(R.string.drawer_dlss_not_supported_game),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        return
    }
    val modeLabels = listOf(
        stringResource(R.string.drawer_dlss_sgsr2),
        stringResource(R.string.drawer_dlss_sgsr1),
        stringResource(R.string.drawer_dlss_bilinear),
    )
    val currentModeLabel = modeLabels.getOrNull(DlssQuality.MODES.indexOf(DlssQuality.normalizeMode(mode))) ?: modeLabels[0]
    OptionRow(Icons.Filled.HighQuality, stringResource(R.string.drawer_dlss_mode), modeLabels, currentModeLabel) { picked ->
        val i = modeLabels.indexOf(picked)
        onMode(DlssQuality.MODES.getOrNull(i) ?: DlssQuality.SGSR2)
    }
    Hint(stringResource(R.string.drawer_dlss_mode_hint))
    if (mode != DlssQuality.BILINEAR) {
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        val sharpLabels = DlssQuality.SHARP_PRESETS.map { "$it%" }
        val currentSharpLabel = "${DlssQuality.normalizeSharp(dlssSharp)}%"
        OptionRow(Icons.Filled.Tune, stringResource(R.string.drawer_dlss_sharp), sharpLabels, currentSharpLabel) { picked ->
            val i = sharpLabels.indexOf(picked)
            onSharp(DlssQuality.SHARP_PRESETS.getOrNull(i) ?: DlssQuality.DEFAULT_SHARP)
        }
        Hint(stringResource(R.string.drawer_dlss_sharp_hint))
    }
}

/** Labels for the three overclocking tiers (order matches GpuTurbo.MODES) */
@Composable
private fun turboLabels() = listOf(
    stringResource(R.string.drawer_gpu_turbo_off),
    stringResource(R.string.drawer_gpu_turbo_on),
    stringResource(R.string.drawer_gpu_turbo_auto),
)

/** Label for the current overclocking tier (an unrecognized value from the host means off) */
@Composable
private fun turboLabel(mode: String, labels: List<String>) =
    labels.getOrNull(GpuTurbo.MODES.indexOf(GpuTurbo.normalize(mode))) ?: labels[0]

/** Tier options: game-following first, then the host's three tiers (order matches RatePin.PINS) */
@Composable
private fun rateLabels() = listOf(stringResource(R.string.drawer_follow_game), "60", "40", "30")

/** Label for the current tier (an unrecognized value from the host means unrestricted adaptive mode) */
@Composable
private fun rateLabel(pin: Int) =
    rateLabels().getOrNull(RatePin.indexOf(pin)) ?: stringResource(R.string.drawer_follow_game)

/** Controls page: controller (visibility, opacity, layout) and host vibration */
@Composable
private fun ControlRows(
    padShown: () -> Boolean, onPadShown: (Boolean) -> Unit,
    padOpacity: () -> Int, onPadOpacity: (Int) -> Unit,
    padStyle: () -> PadStyle, onPadStyle: (PadStyle) -> Unit,
    onLayoutEditor: () -> Unit,
    onResetPadLayout: () -> Unit,
    motionSupported: Boolean,
    motion: () -> Int,
    motionHasGyro: Boolean,
    onMotion: (Boolean, Boolean) -> Unit,
    externalSupported: () -> Boolean,
    externalOn: () -> Boolean,
    externalAvailable: () -> Boolean,
    onExternal: (Boolean) -> Unit,
) {
    var shown by remember { mutableStateOf(padShown()) }
    var opacity by remember { mutableStateOf(padOpacity()) }
    var style by remember { mutableStateOf(padStyle()) }
    var rumble by remember { mutableStateOf(Native.menuGet(2) != 0) }
    // Labels for the two options (Bundled / Default): these are what the dropdown displays
    val packLabel = stringResource(R.string.drawer_pad_style_pack)
    val defaultLabel = stringResource(R.string.drawer_pad_style_default)

    GroupLabel(stringResource(R.string.drawer_group_pad))
    ToggleRow(Icons.Filled.SportsEsports, stringResource(R.string.drawer_virtual_pad), null, shown) { shown = it; onPadShown(it) }
    OpacityRow(opacity) { opacity = it; onPadOpacity(it) }
    // Button style: Bundled (the data package's theme texture) or Default (the app's default theme package). Skin only; layout and hit detection stay unchanged
    OptionRow(Icons.Filled.Palette, stringResource(R.string.drawer_pad_style), listOf(packLabel, defaultLabel),
        if (style == PadStyle.DEFAULT) defaultLabel else packLabel) { name ->
        val picked = if (name == defaultLabel) PadStyle.DEFAULT else PadStyle.PACK
        style = picked
        onPadStyle(picked)
    }
    ActionRow(Icons.Filled.Tune, stringResource(R.string.drawer_layout_editor), onClick = onLayoutEditor)
    ActionRow(Icons.Filled.RestartAlt, stringResource(R.string.drawer_pad_reset_layout), onClick = onResetPadLayout)
    Spacer(Modifier.height(4.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ToggleRow(Icons.Filled.Vibration, stringResource(R.string.drawer_rumble), null, rumble) { rumble = it; Native.menuSet(2, if (it) 1.0 else 0.0) }
    // Motion controls: device rotation drives the game's six-axis sensor (the bow in The Legend of Zelda: Tears of the Kingdom). The host is the sole source of truth (the profile's env.txt may also set it),
    // and changes are sent immediately; old hosts lack this entry point, so hide the entire group.
    if (motionSupported) {
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        GroupLabel(stringResource(R.string.drawer_group_motion))
        val state = motion()
        val on = state and 1 != 0
        val raw = state and 2 != 0
        ToggleRow(Icons.Filled.ScreenRotation, stringResource(R.string.motion_on),
            if (motionHasGyro) null else stringResource(R.string.motion_no_gyro), on, enabled = motionHasGyro) {
            onMotion(!on, raw)
        }
        ToggleRow(Icons.Filled.TouchApp, stringResource(R.string.motion_raw), stringResource(R.string.motion_raw_note), raw) {
            onMotion(on, !raw)
        }
    }
    // External display: the game goes on a big screen and the phone acts as the controller. Old runtimes lack this capability (the host cannot attach a second window), so hide the entire group
    if (externalSupported()) {
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        GroupLabel(stringResource(R.string.drawer_group_display))
        var ext by remember { mutableStateOf(externalOn()) }
        // If no monitor is connected, say so clearly: the switch may be on, but there is no screen to send output to
        val hint = if (externalAvailable()) stringResource(R.string.drawer_external_hint)
                   else stringResource(R.string.drawer_external_no_display)
        ToggleRow(Icons.Filled.Cast, stringResource(R.string.drawer_external_display), hint, ext) {
            ext = !ext
            onExternal(ext)
        }
    }
}

/**
 * Player page: player assignments (which controller is player N in this game).
 *
 * Player 1 is always the phone: the touchscreen virtual buttons and phone motion controls belong to it, and it can also have a controller. The default is "Auto"—
 * **all controllers not assigned elsewhere count as player 1** (as today: both controllers work in a single-player game when two are plugged in); alternatively, lock to one specific controller,
 * leaving the others idle (button presses ignored). Players 2–4 each have one controller, or none.
 * A controller can belong to only one player: assigning it to someone moves it away from its previous owner.
 */
@Composable
private fun PlayerRows(
    pads: List<GamepadScan.Info>,
    players: () -> PadAssignment,
    onAssign: (PadAssignment) -> Unit,
) {
    // Update the assignment in the drawer first (immediate on-screen feedback), then save and send it
    var assignment by remember { mutableStateOf(players()) }
    GroupLabel(stringResource(R.string.drawer_group_players))
    val auto = stringResource(R.string.drawer_player_auto)
    val none = stringResource(R.string.drawer_player_none)
    // Two controllers of the same model are hard to distinguish: append the device number to the name (same as Controller Center)
    val repeats = pads.groupingBy { it.name }.eachCount()
    val labels = pads.map { if ((repeats[it.name] ?: 0) > 1) "${it.name} · ${it.id}" else it.name }
    for (player in 0..3) {
        val key = assignment.padOf(player)
        val options = listOf(if (player == 0) auto else none) + labels
        val index = pads.indexOfFirst { it.profileKey == key }
        val current = when {
            key.isEmpty() && player == 0 -> auto
            key.isEmpty() -> none
            index < 0 -> key   // That controller is currently disconnected: still remember it (when it is reconnected, it belongs to the same player)
            else -> labels[index]
        }
        OptionRow(Icons.Filled.SportsEsports, stringResource(R.string.drawer_player_n, player + 1),
            options, current, width = 170.dp) { picked ->
            val i = options.indexOf(picked)
            val next = assignment.assign(player, if (i <= 0) "" else pads[i - 1].profileKey)
            assignment = next
            onAssign(next)
        }
    }
    HintRow(stringResource(R.string.drawer_players_note))
}

/**
 * Cheats page: master switch, this game's cheats, and the row for obtaining them.
 *
 * When the master switch is off, the host neither loads nor executes any cheats (this page lists no entries); when it is on, each entry has a switch.
 * An entry that cannot run (it requires modifying the game's code) has a disabled switch with the reason in small text.
 *
 * Cheat files are not in the app; both routes are available: download from the community library in the drawer (that row), or have the player import a zip in settings
 * (Settings → Environment → Cheats). Either route works, and the hint is always visible (whether the master switch is on or off).
 */
@Composable
private fun CheatRows(
    cheats: List<Cheat>,
    master: Boolean,
    supported: Boolean,
    status: CheatStatus,
    onMaster: (Boolean) -> Unit,
    onToggle: (Int, Boolean) -> Unit,
    onDownload: () -> Unit,
) {
    if (!supported) {
        HintRow(stringResource(R.string.drawer_cheats_unsupported))
        return
    }
    GroupLabel(stringResource(R.string.drawer_group_cheats))
    ToggleRow(Icons.Filled.Extension, stringResource(R.string.drawer_cheats_master),
        stringResource(R.string.drawer_cheats_master_hint), master, onChange = onMaster)
    // How to obtain cheats: always shown (even with the master switch off, the player needs to know where to import them)
    HintRow(stringResource(R.string.drawer_cheats_get_hint))
    if (!master) {
        HintRow(stringResource(R.string.drawer_cheats_off_hint))
        return
    }
    if (!status.canDownload) {
        // This game's ID is unknown: it cannot be downloaded (this page only explains that there are no cheats)
        HintRow(stringResource(R.string.drawer_cheats_none))
        return
    }
    // Download row: the community library stores files by build ID (one per build)
    val downloading = status.download == CheatDownload.DOWNLOADING
    val title = when {
        downloading -> stringResource(R.string.drawer_cheats_downloading)
        status.download == CheatDownload.NO_BUILD -> stringResource(R.string.drawer_cheats_no_build)
        status.download == CheatDownload.NO_USABLE -> stringResource(R.string.drawer_cheats_no_usable)
        status.download == CheatDownload.FAILED -> stringResource(R.string.drawer_cheats_retry)
        status.downloaded -> stringResource(R.string.drawer_cheats_redownload)
        else -> stringResource(R.string.drawer_cheats_download)
    }
    val hint = when {
        status.download == CheatDownload.NO_BUILD -> stringResource(R.string.drawer_cheats_no_build_hint)
        status.download == CheatDownload.NO_USABLE -> stringResource(R.string.drawer_cheats_no_usable_hint)
        status.download == CheatDownload.FAILED -> stringResource(R.string.drawer_cheats_failed_hint)
        else -> stringResource(R.string.drawer_cheats_download_hint)
    }
    ActionRow(Icons.Filled.Download, title, hint, enabled = !downloading) { onDownload() }
    if (cheats.isEmpty()) {
        // The file is present but has no entries (or has not been downloaded yet): there is nothing to list until the download finishes
        if (status.downloaded) HintRow(stringResource(R.string.drawer_cheats_none))
        return
    }
    for ((i, c) in cheats.withIndex()) {
        ToggleRow(Icons.Filled.Tune, c.name, if (c.broken) c.why else null, c.on, enabled = !c.broken) {
            onToggle(i, it)
        }
    }
    if (status.credit.isNotEmpty()) {
        HintRow(stringResource(R.string.drawer_cheats_credit, status.credit))
    }
}

/**
 * Audio page: which device the game's sound goes to (Bluetooth headphones, USB audio interfaces, ...).
 * The host switch takes effect immediately (the shared audio backend stops the active stream and restarts it on the new device), with no game restart.
 * Old hosts lack this entry point (old packages); show an explanation on this page rather than leaving it empty.
 */
@Composable
private fun AudioRows(supported: Boolean, current: Int, devices: List<AudioOutput>, onPick: (Int) -> Unit) {
    if (!supported) {
        HintRow(stringResource(R.string.drawer_audio_unsupported))
        return
    }
    GroupLabel(stringResource(R.string.drawer_group_audio))
    AudioRow(current, devices, onPick)
}

/**
 * Sound output row: first is "Follow system," followed by the devices currently available to the system (Bluetooth uses its product name).
 * The dropdown is wider than other rows: device names vary in length (Bluetooth headset names are supplied by the system).
 */
@Composable
private fun AudioRow(current: Int, devices: List<AudioOutput>, onPick: (Int) -> Unit) {
    val labels = audioLabels(devices)
    val ids = listOf(AUDIO_FOLLOW_SYSTEM) + devices.map { it.id }
    val index = ids.indexOf(current).let { if (it < 0) 0 else it }
    OptionRow(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.drawer_audio_output), labels, labels[index], width = 220.dp) { name ->
        val i = labels.indexOf(name)
        if (i >= 0) onPick(ids[i])
    }
}

/** Device labels: Follow system + a label for each device (external devices use their own names) */
@Composable
private fun audioLabels(devices: List<AudioOutput>): List<String> {
    val follow = stringResource(R.string.drawer_audio_follow)
    val speaker = stringResource(R.string.drawer_audio_speaker)
    val wired = stringResource(R.string.drawer_audio_wired)
    val bluetooth = stringResource(R.string.drawer_audio_bluetooth)
    val external = stringResource(R.string.drawer_audio_external)
    return listOf(follow) + devices.map { d ->
        when (d.kind) {
            AudioOutputKind.SPEAKER -> speaker
            AudioOutputKind.WIRED -> wired
            AudioOutputKind.BLUETOOTH -> d.productName ?: bluetooth
            AudioOutputKind.EXTERNAL -> d.productName?.let { "$external · $it" } ?: external
        }
    }
}

/** Controller opacity: the title row shows the current value, and the slider occupies a full row (starting at the text column, like the rows above) */
@Composable
private fun OpacityRow(opacity: Int, onChange: (Int) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Opacity, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.drawer_pad_opacity), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text("$opacity%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = opacity.toFloat(), valueRange = 10f..100f,
               onValueChange = { onChange(it.toInt()) },
               modifier = Modifier.padding(start = 30.dp))
    }
}

private fun pushGen(settings: FrameGenSettings, knobs: FrameGenKnobs) {
    settings.save(knobs)
    // Both ways go down to the host: the off has to reach it too, or the generation keeps running and the HUD
    // keeps counting the generated frames
    Native.frameGenSet(knobs.on, knobs.mult, knobs.target, knobs.flow)
}

/** Frame generation group: switch, status, multiplier, target frame rate, and optical flow quality (changes take effect immediately) */
@Composable
private fun FrameGenRows(settings: FrameGenSettings, status: String) {
    var knobs by remember { mutableStateOf(settings.load()) }
    val state = status.substringBefore(' ').toIntOrNull() ?: -1
    val reason = status.substringAfter(' ', "")
    val ctx = LocalContext.current
    // Without Lossless.dll nothing can run: do not leave the player staring at an unusable switch and a set of irrelevant options
    val dllReady = remember { LosslessDll.ensure(ctx) != null }

    GroupLabel(stringResource(R.string.drawer_tab_framegen))
    ToggleRow(Icons.Filled.Bolt, stringResource(R.string.drawer_tab_framegen), null, knobs.on, enabled = dllReady) {
        knobs = knobs.copy(on = it); pushGen(settings, knobs)
    }
    if (!dllReady) {
        Text(stringResource(R.string.drawer_no_dll), style = MaterialTheme.typography.bodySmall, color = NxPalette.Danger)
        return
    }
    // Status row: the host's determination is the sole source of truth (device capabilities, DLLs, and display timing all come from it)
    Text(
        when (state) {
            1 -> stringResource(R.string.drawer_generating)
            2 -> reason.ifEmpty { stringResource(R.string.drawer_waiting_stable) }
            0 -> stringResource(R.string.drawer_off)
            -1 -> reason.ifEmpty { stringResource(R.string.drawer_device_unsupported) }
            else -> stringResource(R.string.drawer_build_without_fg)
        } + if (state == -1 && reason.contains("Lossless.dll")) stringResource(R.string.drawer_choose_dll_hint) else "",
        style = MaterialTheme.typography.bodySmall,
        color = when (state) { 1 -> NxPalette.Ready; 2 -> NxPalette.Building; -1 -> NxPalette.Danger; else -> MaterialTheme.colorScheme.onSurfaceVariant },
    )
    if (state >= 0) {
        // Resolve option labels in advance: they cannot be resolved inside the callback
        val targets = targetLabels()
        val auto = stringResource(R.string.drawer_auto)
        OptionRow(Icons.Filled.Layers, stringResource(R.string.drawer_multiplier), listOf("2x", "3x", "4x"), "${knobs.mult}x") { name ->
            knobs = knobs.copy(mult = name.removeSuffix("x").toIntOrNull() ?: 2); pushGen(settings, knobs)
        }
        OptionRow(Icons.Filled.Speed, stringResource(R.string.drawer_target_fps), targets, targetLabel(knobs.target)) { name ->
            knobs = knobs.copy(target = targets.indexOf(name).let { if (it >= 0) FrameGenKnobs.TARGETS[it] else 0 }); pushGen(settings, knobs)
        }
        OptionRow(Icons.Filled.Waves, stringResource(R.string.drawer_flow_quality), listOf(auto, "25%", "50%", "75%", "100%"), flowLabel(knobs.flow)) { name ->
            knobs = knobs.copy(flow = if (name == auto) 0 else name.removeSuffix("%").toIntOrNull() ?: 0); pushGen(settings, knobs)
        }
        Hint(stringResource(R.string.drawer_fg_hint))
    }
}

/** Performance HUD fields: two rows of chips (four per row) */
private val HUD_FIELD_ROWS = listOf(
    listOf(
        HudField.FPS to R.string.hud_field_fps,
        HudField.FRAME_TIME to R.string.hud_field_ft,
        HudField.CPU to R.string.hud_field_cpu,
        HudField.GPU to R.string.hud_field_gpu,
    ),
    listOf(
        HudField.APP_RAM to R.string.hud_field_ram,
        HudField.SYS_RAM to R.string.hud_field_mem,
        HudField.TEMP to R.string.hud_field_temp,
        HudField.POWER to R.string.hud_field_power,
    ),
)

@Composable
private fun targetLabels() = listOf(stringResource(R.string.drawer_follow_game)) + TARGET_LABELS

@Composable
private fun targetLabel(t: Int) =
    targetLabels().getOrNull(FrameGenKnobs.TARGETS.indexOf(t)) ?: stringResource(R.string.drawer_follow_game)

@Composable
private fun flowLabel(f: Int) = if (f == 0) stringResource(R.string.drawer_auto) else "$f%"

@Composable
internal fun OptionRow(icon: ImageVector, label: String, options: List<String>, current: String,
                      width: Dp = 140.dp, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    DrawerRow(icon, label) {
        Box {
            // Same approach as the library page's fields: fixed-width buttons, arrows pinned to the right, with the arrows forming a column across rows
            QuietButton(current, onClick = { open = !open },
                modifier = Modifier.width(width),
                trailing = { Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp)) })
            // Non-focusable popup: a focusable PopupWindow steals window focus from GameActivity,
            // firing onWindowFocusChanged(false) -> oe focus state 2 and pausing the game mid-frame.
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                modifier = Modifier.width(width),
                properties = PopupProperties(focusable = false),
            ) {
                for (o in options.distinct()) {
                    DropdownMenuItem(
                        text = { Text(o, fontWeight = if (o == current) FontWeight.Bold else FontWeight.Normal) },
                        onClick = { open = false; onPick(o) },
                    )
                }
            }
        }
    }
}

private val TARGET_LABELS = listOf("60", "90", "120")
