package com.nx.android.agent.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nx.android.R
import com.nx.android.agent.AgentMessage
import com.nx.android.agent.AgentPresets
import com.nx.android.agent.AgentRole
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The drawer's frosted glass: the page behind is blurred at 28dp and washed with the warm
 * white at 84% — the hero art bleeds through just enough to feel like glass, while ink text keeps a
 * ~12:1 contrast. Devices without backdrop blur (API < 31) get the solid ground instead.
 */
private val DrawerGlass = HazeBlurStyle {
    blurRadius(28.dp)
    backgroundColor(AgentPalette.Ground)
    colorEffects(listOf(HazeColorEffect.tint(AgentPalette.Ground.copy(alpha = 0.84f))))
    fallbackColorEffect(HazeColorEffect.tint(AgentPalette.Ground))
}

/** The drawer's width: the sheet is this wide, and it slides out of the right edge. */
private val DrawerWidth = 700.dp

/**
 * The drawer's host: the sheet itself stays in the tree and slides out of the screen when it
 * closes. Nothing is torn down — the scroll position, the laid-out markdown and the half-typed
 * words are all still there when it comes back.
 *
 * The scrim belongs to the host, not to the sheet: it dims the page behind and swallows the tap
 * that closes the drawer. It is only in the tree while the drawer is (or is on its way) open, so
 * a closed drawer never eats the page's touches.
 */
@Composable
fun AgentDrawerHost(
    open: Boolean,
    conversation: AgentConversationState,
    chips: List<Int>,
    haze: HazeState?,
    onCollapse: () -> Unit,
    onExpand: () -> Unit,
    onOpenSettings: () -> Unit = {},
    /** Export this game's case history (an action available only from the game page). */
    onExportGamespec: (() -> Unit)? = null,
    /** "Try it now" after a fix: hand that game to the game page by title ID. */
    onRunGame: (String) -> Unit = {},
) {
    // 0 = drawer in its original position, 1 = drawer slid entirely off the right edge of the screen.
    val slide = remember { Animatable(1f) }
    var scrimUp by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (open) {
            scrimUp = true
            slide.animateTo(0f, tween(260, easing = FastOutSlowInEasing))
        } else {
            slide.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            scrimUp = false
        }
    }
    val widthPx = with(LocalDensity.current) { DrawerWidth.toPx() }
    Box(Modifier.fillMaxSize()) {
        if (scrimUp) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 1f - slide.value }
                    .background(
                        Brush.horizontalGradient(
                            0f to Color.Transparent,
                            0.34f to Color(0x75141416),
                            1f to Color(0xF5141416),
                        ),
                    )
                    .clickable { onCollapse() }
            )
        }
        // the sheet: it sits on the right edge and slides out of the screen when it closes
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            AgentPanel(
                conversation = conversation,
                chips = chips,
                haze = haze,
                open = open,
                onCollapse = onCollapse,
                onExpand = onExpand,
                onOpenSettings = onOpenSettings,
                onExportGamespec = onExportGamespec,
                onRunGame = onRunGame,
                modifier = Modifier.offset { IntOffset((slide.value * widthPx).roundToInt(), 0) },
            )
        }
    }
}

/**
 * The assistant's side drawer, phone-landscape (ADR-009, the mobile draft) — the app's own glass
 * language: two columns (conversation 460dp, tools 240dp) over a frosted ground, the dimmed
 * home hero showing through on the left. The conversation has no header; the tool column carries
 * the head (title + context occupancy), the model chip, quick asks, the composer, and the session
 * switcher beside the send button at the very bottom. The tool-call overlay covers the tool column.
 */
@Composable
fun AgentPanel(
    conversation: AgentConversationState,
    chips: List<Int>,
    haze: HazeState?,
    open: Boolean,
    onCollapse: () -> Unit,
    onExpand: () -> Unit,
    onOpenSettings: () -> Unit = {},
    /** Export this game's case history (an action available only from the game page). */
    onExportGamespec: (() -> Unit)? = null,
    /** "Try it now" after a fix: hand that game to the game page by title ID. */
    onRunGame: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by conversation.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var toolsOverlay by remember { mutableStateOf<AgentMessage?>(null) }
    // the sub-agents overlay: the list of this chat's runs, and the one that is open
    var agentsOpen by remember { mutableStateOf(false) }
    // Second confirmation for "Contribute upstream": ask before exporting—the player intends to report an issue upstream with this package.
    var exportConfirm by remember { mutableStateOf(false) }
    // Usage for this game: appears only when the player taps the usage number in the header.
    var usageOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val copiedWord = stringResource(R.string.agent_copied)
    val copyLabel = stringResource(R.string.agent_title)
    val clipboard = remember(context) {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    }

    val last = state.messages.lastOrNull()
    // Current session name: prefer the name reported by the engine; otherwise use the title of that entry in the list.
    val activeTitle = state.activeTitle.ifBlank {
        state.sessions.firstOrNull { it.path == state.activePath }?.title
            ?: stringResource(R.string.agent_action_new_session)
    }
    // the first open lands at the conversation's true bottom; every open after it keeps the place
    // the player left (the drawer is never rebuilt, so there is nothing to restore)
    var opened by remember { mutableStateOf(false) }
    var followBottom by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        // the models are read again: the settings page may have changed them while this was closed
        conversation.refreshModels()
        // Load history on first open: the loading state covers the few tenths of a second while the engine starts its process.
        conversation.ensureHistory()
    }
    // First open lands at the true bottom. This switch gets only one chance, so do not consume it before messages arrive:
    // once they arrive (even if the drawer is currently open), perform that scroll as well.
    LaunchedEffect(open, state.messages) {
        if (!shouldFollowToBottom(open, opened, state.messages.size)) return@LaunchedEffect
        opened = true
        followBottom = true
    }
    // While the case panel is open, the checklist updates with it: subagents that are still running expand on their own.
    LaunchedEffect(agentsOpen) {
        if (!agentsOpen) return@LaunchedEffect
        while (agentsOpen) {
            conversation.refreshSubagents()
            delay(1200)
        }
    }
    // Parse Markdown in the background ahead of time: the height is correct as soon as an item appears, and scrolling no longer waits for parsing.
    val mdStates by conversation.markdownCache.ready.collectAsStateWithLifecycle()
    // Follow the bottom: Markdown is laid out item by item, and its height is not final at the moment of the jump,
    // so snap to the bottom again after every layout change until it settles (or the player takes over).
    // No longer wait for "the last item to finish laying out" before following: if layout is slow, follow for a few more rounds; if layout fails, still land at the bottom as usual—
    // once that gate gets stuck (an answer that cannot be parsed), first open would never reach the bottom.
    FollowBottom(listState, follow = followBottom, onStop = { followBottom = false })
    // while it streams: stick to the bottom, but only while the player hasn't scrolled up to read
    val pinned = rememberPinnedToBottom(listState)
    // Subagent status changes also bring the view to the bottom: when one finishes or starts running again, a player at the bottom should see the change.
    val subagentMark = state.subagents.joinToString(",") { "${it.runId}:${it.status}" }
    LaunchedEffect(state.messages.size, last?.text?.length, last?.tools?.size, state.running, subagentMark) {
        if (state.messages.isEmpty()) return@LaunchedEffect
        if (!pinned.value) return@LaunchedEffect   // The player scrolled up: do not fight them for control.
        listState.scrollToBottom()
    }
    // Markdown parsing completion changes the height: snap to the bottom again if still at the bottom (leave it alone if the player scrolled up).
    LaunchedEffect(mdStates) {
        if (!pinned.value) return@LaunchedEffect
        listState.scrollToBottom()
    }

    // Copy: put this answer's raw Markdown on the clipboard (including fences and indentation).
    val onCopy: (AgentMessage) -> Unit = { message ->
        clipboard?.setPrimaryClip(ClipData.newPlainText(copyLabel, copyPayloadOf(message)))
        Toast.makeText(context, copiedWord, Toast.LENGTH_SHORT).show()
    }

    // the light sheet: everything inside resolves ink-on-white, whatever the app's dark theme says
    MaterialTheme(colorScheme = AgentLightScheme, typography = AgentTypography) {
    Box(
        modifier
            .fillMaxHeight()
            .width(DrawerWidth)
            .then(
                // the frosted sheet where there is something to frost (the page behind);
                // a solid ground where there is not (the game's surface)
                if (haze != null) Modifier.hazeBlur(input = HazeInput.Sources(haze), style = DrawerGlass)
                else Modifier.background(AgentPalette.Ground)
            )
            .statusBarsPadding()
            .imePadding()
            // consume taps: the drawer is not the scrim (a tap in the flow used to close it)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { },
    ) {
    Row(Modifier.fillMaxSize()) {
            // ---- the conversation: no header, the whole height -------------------------------------------
            Column(
                Modifier.weight(1f).fillMaxHeight(),
            ) {
                state.error?.let { reason -> ErrorStrip(reason) { conversation.dismissError() } }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.messages.isEmpty()) {
                        item {
                            Column(
                                Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                HistoryStatus(state.loading, state.engineMissing, onOpenSettings)
                                if (!state.loading && !state.engineMissing) {
                                    Text(
                                        stringResource(R.string.agent_empty_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = AgentPalette.Ink2,
                                        modifier = Modifier.padding(top = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    items(state.messages, key = { it.id }) { message ->
                        MessageRow(
                            message,
                            streaming = message.id == state.streamingId,
                            markdownState = mdStates[message.id],
                            onToolsClick = { toolsOverlay = it },
                            onCopy = onCopy,
                            subagents = state.subagents,
                            subagentRuns = state.subagentRuns,
                            caseProgress = state.caseProgress,
                            onRunGame = onRunGame,
                        )
                    }
                }
                if (state.running) {
                    Row(
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // The dot keeps pulsing: the assistant is still busy in the environment.
                        val pulse by rememberInfiniteTransition(label = "agent-pulse").animateFloat(
                            initialValue = 0.35f,
                            targetValue = 1f,
                            animationSpec = infiniteRepeatable(
                                tween(700, easing = FastOutSlowInEasing),
                                RepeatMode.Reverse,
                            ),
                            label = "alpha",
                        )
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(AgentPalette.Working.copy(alpha = pulse)),
                        )
                        Text(
                            stringResource(R.string.agent_state_working),
                            style = MaterialTheme.typography.labelSmall,
                            color = AgentPalette.Ink2,
                        )
                        WorkingDots(AgentPalette.Working)
                    }
                }
            }
            // ---- the tool column, covered by the tool-call overlay when open -------------------------------
            Box(Modifier.width(240.dp).fillMaxHeight()) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(start = 0.dp, end = 20.dp, top = 12.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // the head: the session's title (truncated) and its context occupancy (opencode style)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            activeTitle,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = AgentPalette.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ContextRing(
                            state.usageTokens,
                            state.usageWindow,
                            ringSize = 14.dp,
                            strokeWidth = 2.5.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            // Do not show fake numbers before the engine is ready: use an ellipsis while the window is still unknown.
                            if (state.usageWindow > 0) {
                                formatTokens(state.usageTokens) + usagePct(state.usageTokens, state.usageWindow)
                            } else {
                                "…"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            // It is clickable: both the color and underline tell the player so (tap to view usage for this game).
                            color = AgentPalette.Accent,
                            textDecoration = TextDecoration.Underline,
                            modifier = Modifier
                                .clickable {
                                    usageOpen = true
                                    conversation.refreshUsage()
                                }
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                    // the model chip: what answers now; the menu lists the models the player configured
                    var modelMenu by remember { mutableStateOf(false) }
                    // the menu hangs under the chip: the popup's parent is this box, so it opens
                    // where the chip is and not at the top of the column
                    Box(Modifier.fillMaxWidth()) {
                        GlassChip(
                            modifier = Modifier.fillMaxWidth().height(32.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            onClick = { modelMenu = !modelMenu },
                        ) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (state.configured) AgentPalette.Ready else AgentPalette.Idle),
                            )
                            Text(
                                state.profiles.firstOrNull { it.id == state.activeProfileId }?.modelName
                                    .orEmpty()
                                    .ifBlank { stringResource(R.string.agent_model_unset) },
                                style = MaterialTheme.typography.labelMedium,
                                color = AgentPalette.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                null,
                                // the arrow turns when the menu is open
                                Modifier.size(13.dp).rotate(if (modelMenu) 180f else 0f),
                                tint = AgentPalette.Ink2,
                            )
                        }
                        GlassMenu(
                            expanded = modelMenu,
                            onDismiss = { modelMenu = false },
                            // a Popup has no parent width: the chip's own width, so the menu's right
                            // edge lines up with the chip's
                            modifier = Modifier.width(220.dp),
                            alignment = Alignment.TopStart,
                            // below the chip, with a finger's gap
                            offset = IntOffset(0, with(LocalDensity.current) { 36.dp.roundToPx() }),
                        ) {
                            if (state.profiles.isEmpty()) {
                                GlassMenuRow(
                                    stringResource(R.string.agent_model_unset),
                                    ink = AgentPalette.Ink2,
                                    onClick = { modelMenu = false },
                                )
                            }
                            state.profiles.forEach { profile ->
                                GlassMenuRow(
                                    // one name per row: the player's own name first, the model name
                                    // when they gave none. A long name is cut, not squeezed.
                                    profile.label.ifBlank { profile.modelName },
                                    onClick = {
                                        modelMenu = false
                                        conversation.selectProfile(profile.id)
                                    },
                                )
                            }
                            HorizontalDivider(color = AgentPalette.Hairline)
                            GlassMenuRow(
                                stringResource(R.string.agent_menu_settings),
                                icon = Icons.Filled.Settings,
                                ink = AgentPalette.Ink2,
                                onClick = {
                                    modelMenu = false
                                    onOpenSettings()
                                },
                            )
                        }
                    }
                    // the sub-agents entry: this chat's runs, and the ones still going
                    GlassChip(
                        modifier = Modifier.fillMaxWidth().height(32.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        onClick = { agentsOpen = true },
                    ) {
                        Icon(
                            Icons.Filled.AccountTree,
                            null,
                            Modifier.size(13.dp),
                            tint = AgentPalette.Ink2,
                        )
                        Text(
                            stringResource(R.string.agent_subagents_entry),
                            style = MaterialTheme.typography.labelMedium,
                            color = AgentPalette.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.subagents.isNotEmpty()) {
                            Text(
                                state.subagents.size.toString(),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = AgentPalette.Ink2,
                            )
                        }
                        // Work is running: the light is on.
                        if (state.subagents.any { it.running }) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(AgentPalette.Working),
                            )
                        }
                    }
                    // Contribute upstream: zip this game's case history and hand it to the system share sheet so the player can report an issue upstream.
                    if (onExportGamespec != null) {
                        GlassChip(
                            modifier = Modifier.fillMaxWidth().height(32.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            onClick = { exportConfirm = true },
                        ) {
                            Icon(
                                Icons.Filled.IosShare,
                                null,
                                Modifier.size(13.dp),
                                tint = AgentPalette.Ink2,
                            )
                            Text(
                                stringResource(R.string.agent_gamespec_export),
                                style = MaterialTheme.typography.labelMedium,
                                color = AgentPalette.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    // quick asks: they follow the page context and stay while the agent works.
                    // Show these only for new sessions that have not started a conversation; once chatting has begun, do not interrupt.
                    // Also hide them when no model is configured: tapping them would only produce an error; let the player configure a model first.
                    if (state.messages.isEmpty() && state.configured) {
                        Column(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                stringResource(R.string.agent_label_quick_ops),
                                style = MaterialTheme.typography.labelSmall,
                                color = AgentPalette.Ink2,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                            chips.forEach { res ->
                                val words = stringResource(res)
                                QuickCard(words) { conversation.send(words) }
                            }
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    // the composer: the input alone, then the session switcher beside the send
                    OutlinedTextField(
                        state.draft,
                        conversation::updateDraft,
                        Modifier.fillMaxWidth().height(60.dp),
                        maxLines = 2,
                        placeholder = { Text(stringResource(R.string.agent_input_hint), style = MaterialTheme.typography.bodyMedium) },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = AgentPalette.Ink),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AgentPalette.Hairline,
                            unfocusedBorderColor = AgentPalette.Hairline,
                            focusedContainerColor = AgentPalette.Panel,
                            unfocusedContainerColor = AgentPalette.Panel,
                            focusedTextColor = AgentPalette.Ink,
                            unfocusedTextColor = AgentPalette.Ink,
                            cursorColor = AgentPalette.Orange,
                            focusedPlaceholderColor = AgentPalette.Idle,
                            unfocusedPlaceholderColor = AgentPalette.Idle,
                        ),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        var sessionMenu by remember { mutableStateOf(false) }
                        Box(Modifier.weight(1f)) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .background(AgentPalette.Panel, RoundedCornerShape(12.dp))
                                    .border(1.dp, AgentPalette.Hairline, RoundedCornerShape(12.dp))
                                    .clickable { sessionMenu = true }
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Icon(
                                    Icons.Filled.AddComment,
                                    null,
                                    Modifier.size(14.dp),
                                    tint = AgentPalette.Ink2,
                                )
                                Text(
                                    activeTitle,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = AgentPalette.Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    Icons.Filled.KeyboardArrowDown,
                                    null,
                                    Modifier.size(14.dp),
                                    tint = AgentPalette.Ink2,
                                )
                            }
                            GlassMenu(
                                expanded = sessionMenu,
                                onDismiss = { sessionMenu = false },
                                alignment = Alignment.BottomEnd,
                                offset = IntOffset(0, with(LocalDensity.current) { -(52.dp.roundToPx()) }),
                                modifier = Modifier.width(292.dp),
                            ) {
                                state.sessions.take(6).forEach { meta ->
                                    GlassMenuRow(
                                        meta.title,
                                        ink = if (meta.path == state.activePath) AgentPalette.Quick else AgentPalette.Ink,
                                        onClick = {
                                            sessionMenu = false
                                            conversation.requestSwitch(meta.path)
                                        },
                                    )
                                }
                                HorizontalDivider(color = AgentPalette.Hairline)
                                GlassMenuRow(
                                    stringResource(R.string.agent_action_new_session),
                                    bold = true,
                                    onClick = {
                                        sessionMenu = false
                                        conversation.requestSwitch(null)
                                    },
                                )
                            }
                        }
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (state.running || state.draft.isNotBlank()) AgentPalette.Orange else AgentPalette.Panel,
                                )
                                .clickable(enabled = state.running || state.draft.isNotBlank()) {
                                    if (state.running) conversation.stop() else conversation.send(state.draft)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (state.running) Icons.Filled.Stop else Icons.AutoMirrored.Filled.Send,
                                stringResource(if (state.running) R.string.agent_stop else R.string.agent_send),
                                Modifier.size(20.dp),
                                tint = if (state.running || state.draft.isNotBlank()) Color.White else AgentPalette.Idle,
                            )
                        }
                    }
                }
                // the tool-call overlay: covers the tool column edge-to-edge, closes with the X
                toolsOverlay?.let { msg ->
                    ToolOverlay(
                        message = msg,
                        onDismiss = { toolsOverlay = null },
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
        // the sub-agents overlay: the list of this chat's runs, and the one that is open
        if (agentsOpen) {
            AgentsOverlay(
                subagents = state.subagents,
                running = state.subagents.count { it.running },
                loadConversation = { subagent -> conversation.subagentConversation(subagent) },
                onDismiss = { agentsOpen = false },
                modifier = Modifier.matchParentSize(),
            )
        }
        // Usage for this game: context occupancy, main-session total, and subagent total.
        if (usageOpen) {
            AgentUsageDialog(
                contextTokens = state.usageTokens,
                contextWindow = state.usageWindow,
                session = state.sessionUsage,
                subagents = state.subagentUsage,
                subagentRuns = state.subagents.size,
                onDismiss = { usageOpen = false },
            )
        }
        // Second confirmation before switching sessions: when subagents are running, let the player check the cost first.
        AgentSwitchConfirmDialog(
            ask = state.switchAsk,
            onConfirm = { conversation.confirmSwitch() },
            onDismiss = { conversation.dismissSwitch() },
        )
        // Second confirmation for "Contribute upstream": the package contains this game's case history, and the player intends to report an issue upstream with it.
        if (exportConfirm) {
            AlertDialog(
                onDismissRequest = { exportConfirm = false },
                title = {
                    Text(
                        stringResource(R.string.agent_gamespec_export),
                        fontWeight = FontWeight.Bold,
                    )
                },
                text = {
                    Text(
                        stringResource(R.string.agent_gamespec_confirm_text),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        exportConfirm = false
                        onExportGamespec?.invoke()
                    }) {
                        Text(stringResource(R.string.common_export))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { exportConfirm = false }) {
                        Text(stringResource(R.string.common_cancel))
                    }
                },
            )
        }
    }
    } // MaterialTheme(agent light)
}
/** The tool-call overlay: the tool column's whole face — title, close, the records below. */
@Composable
private fun ToolOverlay(message: AgentMessage, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    // consume taps: the overlay covers the tool column, so a tap on its blank face must not
    // reach the chips underneath (the model chip answered the player through it)
    Column(
        modifier
            .background(AgentPalette.DrawerBg)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.agent_tool_overlay_title),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = AgentPalette.Ink,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.Filled.Close,
                stringResource(R.string.agent_close),
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss)
                    .padding(4.dp),
                tint = AgentPalette.Ink2,
            )
        }
        HorizontalDivider(color = AgentPalette.Hairline)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            message.tools.reversed().forEach { card ->   // The most recently invoked one is at the top: the one currently running.
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        card.name.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 0.5.sp,
                        ),
                        color = AgentPalette.Ink2,
                    )
                    if (card.argsSummary.isNotBlank()) {
                        Text(
                            card.argsSummary,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = AgentPalette.Cmd,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    card.resultSummary?.let { result ->
                        Text(
                            "→ $result",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = AgentPalette.Ink2,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
            if (message.tools.isEmpty()) {
                Text(
                    stringResource(R.string.agent_tool_overlay_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = AgentPalette.Ink2,
                )
            }
        }
    }
}

/** A glass chip: the base card at pill size with the white cap and the hairline. */
@Composable
private fun GlassChip(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    onClick: () -> Unit = {},
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        modifier
            .background(AgentPalette.Panel, RoundedCornerShape(50))
            .border(1.dp, AgentPalette.Hairline, RoundedCornerShape(50))
            .padding(contentPadding)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        content = content,
    )
}

/** The context ring: the session's occupancy of the model's window. Tiny in the head, big standalone. */
@Composable
private fun ContextRing(
    context: Long,
    window: Long,
    modifier: Modifier = Modifier,
    ringSize: androidx.compose.ui.unit.Dp = 120.dp,
    strokeWidth: androidx.compose.ui.unit.Dp = 10.dp,
) {
    val pct = if (window > 0) (context * 100.0 / window).coerceIn(0.0, 100.0) else 0.0
    val color = when {
        pct >= 85 -> AgentPalette.Danger
        pct >= 50 -> AgentPalette.Working
        else -> AgentPalette.Ready
    }
    Box(modifier.size(ringSize), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = strokeWidth.toPx()
            drawArc(
                AgentPalette.Hairline.copy(alpha = 0.6f),
                -90f, 360f, false,
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
            if (pct > 0) {
                drawArc(
                    color,
                    -90f, (pct * 3.6).toFloat(), false,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        if (ringSize >= 64.dp) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    formatTokens(context),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = AgentPalette.Ink,
                )
                Text(
                    "${pct.roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = AgentPalette.Ink2,
                )
            }
        }
    }
}

/**
 * A glass dropdown: the M3 menu's shape is square-ish and its surface can't take the white cap —
 * this popup carries the full glass recipe at a 20dp radius. [alignment]/[offset] pick where it
 * opens (the session menu rises from the bottom row; the model menu drops from its chip).
 */
@Composable
private fun GlassMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.TopStart,
    offset: IntOffset = IntOffset.Zero,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!expanded) return
    Popup(
        alignment = alignment,
        offset = offset,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Column(
            modifier
                .widthIn(max = 320.dp)
                .heightIn(max = 380.dp)
                .verticalScroll(rememberScrollState())
                .background(AgentPalette.Panel, RoundedCornerShape(16.dp))
                .border(1.dp, AgentPalette.Hairline, RoundedCornerShape(16.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = content,
        )
    }
}

/**
 * A row in the glass menu: a name, an optional icon, and a tap that answers.
 *
 * The Material dropdown row is not used here: it brings its own height and padding, and in a
 * glass popup it reads like a different app. This one fills the menu's width, keeps the name on
 * one line (cut, not squeezed) and takes the popup's own radius.
 */
@Composable
private fun GlassMenuRow(
    text: String,
    icon: ImageVector? = null,
    ink: Color = AgentPalette.Ink,
    bold: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(14.dp), tint = AgentPalette.Ink2)
        }
        Text(
            text,
            style = MaterialTheme.typography.labelLarge.let {
                if (bold) it.copy(fontWeight = FontWeight.SemiBold) else it
            },
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Three looping dots: while the assistant is busy in the environment, they travel along—like someone typing.
 */
@Composable
private fun WorkingDots(color: Color) {
    val phase by rememberInfiniteTransition(label = "agent-dots").animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
        label = "phase",
    )
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            // The dot furthest along is brightest.
            val near = 1f - kotlin.math.abs(phase - (i + 1)).coerceIn(0f, 2f)
            Box(
                Modifier
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.25f + 0.75f * near)),
            )
        }
    }
}

/** A quick ask: a glass card, the words coming from the page context. */
@Composable
private fun QuickCard(label: String, onClick: () -> Unit) {    Text(
        label,
        style = MaterialTheme.typography.bodyMedium,
        color = AgentPalette.Quick,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .background(AgentPalette.Panel, RoundedCornerShape(12.dp))
            .border(1.dp, AgentPalette.Hairline, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    )
}

/** opencode style: 642.2k above a thousand gets one decimal and a k. */
internal fun formatTokens(tokens: Long): String =
    if (tokens < 1_000) "$tokens"
    else "%.1fk".format(tokens / 1_000.0)

/** The occupancy percent — empty when the window is unknown. */
internal fun usagePct(context: Long, window: Long): String =
    if (window > 0 && context > 0) "(${(context * 100 / window).coerceAtMost(999)}%)" else ""

/**
 * The true bottom: snap to the last item, then keep going until the list cannot scroll any more.
 *
 * The last item's own height is not the end of the content — the bottom padding (the whitespace below the
 * last message) is, and that is where the copy button lives. Stopping at the item's edge cuts it
 * off, so we scroll the rest of the way.
 */
internal suspend fun LazyListState.scrollToBottom() {
    val n = layoutInfo.totalItemsCount
    if (n == 0) return
    scrollToItem(n - 1)
    // Scroll until no further scrolling is possible: scrollBy clamps itself to the valid range.
    repeat(4) {
        if (!canScrollForward) return@repeat
        scrollBy(100_000f)
    }
}

/**
 * Follow-bottom toggle: as the body grows, keep the player pinned to the bottom—but stop if they drag upward, and resume only when they drag back to the bottom.
 *
 * The criterion is "where the player stops when a scroll ends": continue following if at the bottom, and let go if they scroll up.
 */
@Composable
internal fun rememberPinnedToBottom(listState: LazyListState): MutableState<Boolean> {
    val pinned = remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        var scrolling = false
        snapshotFlow { listState.isScrollInProgress }.collect { now ->
            if (scrolling && !now) pinned.value = !listState.canScrollForward
            scrolling = now
        }
    }
    return pinned
}

/**
 * Should first open follow all the way to the bottom? Follow only when all three conditions are met: the drawer is open, following has not happened yet, and messages exist.
 *
 * This is separate because the check gets only one chance: consuming it too early (marking "already followed" before messages arrive)
 * means first open can never reach the bottom, even though that is when the player first sees the conversation.
 */
internal fun shouldFollowToBottom(open: Boolean, followed: Boolean, messageCount: Int): Boolean =
    open && !followed && messageCount > 0

/**
 * Follow the bottom: Markdown is laid out item by item, and the last item's height is not final when the jump happens—
 * a single scroll can land in the middle of a message. Snap to the bottom again after every layout change until it settles (or the player takes over).
 */
@Composable
internal fun FollowBottom(
    listState: LazyListState,
    follow: Boolean,
    onStop: () -> Unit,
) {
    LaunchedEffect(listState, follow) {
        if (!follow) return@LaunchedEffect
        // Stop as soon as the player drags: give control of the reading position back to them.
        val player = launch {
            listState.interactionSource.interactions
                .filterIsInstance<DragInteraction.Start>()
                .collect { onStop() }
        }
        try {
            var last = -1
            var stable = 0
            var rounds = 0
            // Follow for at most three seconds: even slow layout should not take longer than that.
            while (rounds < 25 && stable < 1) {
                rounds++
                listState.scrollToBottom()
                delay(120)
                val size = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.size ?: -1
                // Settled only means "at the bottom" and the height has stopped changing: keep following while content is still growing below.
                val atEnd = !listState.canScrollForward
                stable = if (size == last && atEnd) stable + 1 else 0
                last = size
            }
        } finally {
            player.cancel()
            onStop()
        }
    }
}
