package com.nx.android.input.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nx.android.R
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.input.GamepadScan
import com.nx.android.input.PadMapping
import com.nx.android.input.PadTestInput

internal enum class PadLayoutHold { PLAY, CANCEL }

/** The ring around the button the question asks for, at 3× the hairline it had before. */
private val PROMPT_RING = 6.dp

private val PROMPT_POSITIONS = intArrayOf(
    PadMapping.Face.TOP,
    PadMapping.Face.RIGHT,
    PadMapping.Face.BOTTOM,
    PadMapping.Face.LEFT,
)

/**
 * One controller: teach the Switch face-button positions, show the live result, then save before play.
 *
 * This is an in-activity overlay rather than a dialog window so MainActivity.dispatchKeyEvent can consume
 * controller input. The touch buttons are only a fallback: the complete flow also works without a screen.
 */
@Composable
internal fun PadLayoutPrompt(
    device: GamepadScan.Info,
    step: Int,
    isLast: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    // Asked from the gamepad centre: there is no game behind the question, so the last step says "Done" (and the
    // centre comes back) instead of "Play".
    fromCenter: Boolean = false,
) {
    val states by PadTestInput.states.collectAsState()
    val state = states[device.id]
    val ready = step >= PROMPT_POSITIONS.size
    val completed = if (ready) {
        emptySet()
    } else {
        PROMPT_POSITIONS.take(step.coerceIn(0, PROMPT_POSITIONS.size)).toSet()
    }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val layoutNote = stringResource(R.string.pad_layout_prompt_layout_note)
    val holdHelp = stringResource(
        if (isLast) {
            if (fromCenter) R.string.pad_layout_prompt_hold_help_done else R.string.pad_layout_prompt_hold_help
        } else {
            R.string.pad_layout_prompt_hold_help_next
        },
    )
    val noteStyle = MaterialTheme.typography.bodySmall.copy(
        fontSize = MaterialTheme.typography.bodySmall.fontSize * 1.5f,
        fontWeight = FontWeight.Bold,
    )
    val helpStyle = MaterialTheme.typography.bodySmall
    val readyTextWidth = maxOf(
        textMeasurer.measure(layoutNote, noteStyle).size.width,
        textMeasurer.measure(holdHelp, helpStyle).size.width,
    )
    val promptCardWidth = with(density) { readyTextWidth.toDp() + 48.dp }
    BackHandler(onBack = onCancel)
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(NxPalette.Background.copy(alpha = 0.97f))
            .safeDrawingPadding()
            .pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center,
    ) {
        val maxCardWidth = (maxWidth - 24.dp).coerceAtLeast(1.dp)
        Column(
            Modifier.fillMaxHeight()
                .width(minOf(promptCardWidth, maxCardWidth))
                .clip(RoundedCornerShape(12.dp)).background(NxPalette.Surface).padding(16.dp),
        ) {
            Text(
                stringResource(R.string.pad_layout_prompt_title),
                style = MaterialTheme.typography.titleLarge,
                color = NxPalette.Brand,
            )
            Text(
                device.name,
                style = MaterialTheme.typography.bodyMedium,
                color = NxPalette.Unbuilt,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(Modifier.height(10.dp))
            BoxWithConstraints(
                Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                val dense = maxHeight < 280.dp
                val headerHeight = if (dense) 48.dp else 56.dp
                val availableHeight = (maxHeight - headerHeight - 12.dp).coerceAtLeast(1.dp)
                val scale = minOf(
                    1f,
                    fitScale(maxWidth, faceButtonSize() * 3),
                    fitScale(availableHeight, faceButtonSize() * 3),
                )
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(headerHeight),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (ready) {
                                Text(
                                    stringResource(R.string.pad_layout_prompt_ready_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = NxPalette.Cream,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    stringResource(R.string.pad_layout_prompt_ready_text),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = NxPalette.Cream,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center,
                                )
                            } else {
                                val expected = PROMPT_POSITIONS[step.coerceAtMost(PROMPT_POSITIONS.lastIndex)]
                                val position = stringResource(
                                    when (expected) {
                                        PadMapping.Face.TOP -> R.string.pad_layout_prompt_position_top
                                        PadMapping.Face.RIGHT -> R.string.pad_layout_prompt_position_right
                                        PadMapping.Face.BOTTOM -> R.string.pad_layout_prompt_position_bottom
                                        else -> R.string.pad_layout_prompt_position_left
                                    },
                                )
                                Text(
                                    stringResource(R.string.pad_layout_prompt_step, step + 1, PROMPT_POSITIONS.size),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = NxPalette.Cream,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    stringResource(R.string.pad_layout_prompt_step_instruction, position),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = NxPalette.Cream,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    LayoutFaceButtons(
                        pressed = state?.pressed.orEmpty(),
                        completed = completed,
                        scale = scale,
                        showLabels = ready,
                        expected = if (ready) 0 else PROMPT_POSITIONS[step.coerceAtMost(PROMPT_POSITIONS.lastIndex)],
                    )
                }
            }
            Box(
                Modifier.fillMaxWidth().height(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (ready) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            layoutNote,
                            style = noteStyle,
                            color = NxPalette.Cream,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            holdHelp,
                            style = helpStyle,
                            color = NxPalette.Unbuilt,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onConfirm, enabled = ready) {
                    Text(
                        stringResource(
                            if (isLast) {
                                if (fromCenter) R.string.common_done else R.string.pad_layout_prompt_play
                            } else {
                                R.string.pad_layout_prompt_next
                            },
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun LayoutFaceButtons(
    pressed: Set<String>,
    completed: Set<Int>,
    scale: Float,
    showLabels: Boolean,
    expected: Int,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        LayoutFaceButton(PadMapping.Face.TOP, pressed, completed, scale, showLabels, expected)
        Row {
            LayoutFaceButton(PadMapping.Face.LEFT, pressed, completed, scale, showLabels, expected)
            Spacer(Modifier.width(faceButtonSize() * scale))
            LayoutFaceButton(PadMapping.Face.RIGHT, pressed, completed, scale, showLabels, expected)
        }
        LayoutFaceButton(PadMapping.Face.BOTTOM, pressed, completed, scale, showLabels, expected)
    }
}

@Composable
private fun LayoutFaceButton(
    position: Int,
    pressed: Set<String>,
    completed: Set<Int>,
    scale: Float,
    showLabels: Boolean,
    expected: Int,
) {
    val target = PadMapping.Face.targetForPosition(position)
    val description = stringResource(
        when (position) {
            PadMapping.Face.TOP -> R.string.pad_layout_prompt_position_top
            PadMapping.Face.RIGHT -> R.string.pad_layout_prompt_position_right
            PadMapping.Face.BOTTOM -> R.string.pad_layout_prompt_position_bottom
            else -> R.string.pad_layout_prompt_position_left
        },
    )
    TestButton(
        label = if (showLabels) target?.uppercase().orEmpty() else "",
        pressed = position in completed || (target != null && target in pressed),
        scale = scale,
        description = description,
        idleColor = NxPalette.Background,
        // A thick ring marks the button to press, so the point is obvious without reading the line above it.
        ring = if (position == expected) PROMPT_RING else 0.dp,
    )
}
