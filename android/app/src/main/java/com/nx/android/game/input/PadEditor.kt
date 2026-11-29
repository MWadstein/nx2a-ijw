package com.nx.android.game.input

import com.nx.android.game.input.PadView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.R
import kotlin.math.roundToInt

/**
 * Layout editor (built into the App): drawn over the game view, following Lemon emulator's approach—
 *
 * - Drag a control = move it; saving to the data package's settings.txt happens on release (no "Save" button)
 * - Tap a control (without dragging) = open its size dialog: name, current size, slider (0.5–2.0, step 0.05),
 *   [Reset][Cancel][OK]. The view updates as the slider moves; OK saves, and Cancel restores
 * - Long-press a control (hold still) = hide it: it does not appear during play, and that touch area belongs to the game.
 *   Hidden controls appear as translucent ghosts in the editor (dashed outline + name); tap one to restore it
 * - No toolbar, no -/+, no grid, no pinch, no "Discard these changes?"
 * - A floating "Done" button in the top-right exits editing
 *
 * The Menu button cannot be hidden (it opens the drawer).
 *
 * All modified data lives in PadView (which draws and saves it); this only handles gestures and dialogs.
 */
@Composable
fun PadEditor(
    controls: () -> List<PadControl>,   // Current control table (changes when the editor modifies it).
    onDrag: (Int, Float, Float) -> Unit,   // Dragging: control index and new center (in units of window height).
    onDrop: (Int, Float, Float) -> Unit,   // Release: save.
    onSizePreview: (Int, Float) -> Unit,   // Size dialog: preview while dragging the slider.
    onSizeCommit: (Int, Float) -> Unit,    // Size dialog: OK, save.
    onSizeCancel: (Int) -> Unit,           // Size dialog: Cancel, restore.
    onLongPress: (Int) -> Unit,            // Long-press a control: hide it.
    onShow: (Int) -> Unit,                 // Tap a translucent ghost: restore it.
    onDone: () -> Unit,                    // Exit editing.
) {
    var dialogCtl by remember { mutableIntStateOf(-1) }
    Box(Modifier.fillMaxSize()) {
        // Touch: drag to move, tap to resize, long-press to hide.
        Box(
            Modifier.fillMaxSize().pointerInput(dialogCtl) {
                if (dialogCtl >= 0) return@pointerInput   // While the size dialog is open, do not intercept its touches.
                awaitEachGesture {
                    val list = controls()
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val H = size.height.toFloat()
                    val W = size.width.toFloat()
                    val c = PadHit.at(list, down.position.x, down.position.y, H)
                    if (c < 0) return@awaitEachGesture
                    val ctl = list[c]
                    val offX = ctl.cx * H - down.position.x   // Where the finger is pressed on the control: it moves with the finger during a drag.
                    val offY = ctl.cy * H - down.position.y
                    val aspect = if (H > 0f) W / H else 1f
                    val slop = H * DRAG_SLOP
                    val longPressMs = viewConfiguration.longPressTimeoutMillis
                    var moved = false
                    var longPressed = false
                    var cx = ctl.cx
                    var cy = ctl.cy
                    var last = down.uptimeMillis
                    while (true) {
                        // Finger has not moved: hide the control when the long-press timeout expires (movement means a drag, so do not hide it).
                        val ev = if (moved || longPressed) awaitPointerEvent()
                                 else withTimeoutOrNull((longPressMs - (last - down.uptimeMillis)).coerceAtLeast(1L)) { awaitPointerEvent() }
                        if (ev == null) {
                            longPressed = true
                            onLongPress(c)
                            continue
                        }
                        val p = ev.changes.firstOrNull { it.pressed } ?: break   // All fingers have been lifted.
                        last = ev.changes.first().uptimeMillis
                        val dx = p.position.x - down.position.x
                        val dy = p.position.y - down.position.y
                        if (!moved && (dx * dx + dy * dy) > slop * slop) moved = true
                        if (moved && !longPressed) {
                            cx = padDragPos((p.position.x + offX) / H, ctl.hw, aspect)
                            cy = padDragPos((p.position.y + offY) / H, ctl.hh, 1f)
                            onDrag(c, cx, cy)
                            ev.changes.forEach { it.consume() }
                        }
                    }
                    when {
                        longPressed -> Unit          // This gesture was consumed by a long press (the control was hidden).
                        moved -> onDrop(c, cx, cy)
                        ctl.hidden -> onShow(c)      // Tap a ghost: restore it.
                        else -> dialogCtl = c        // Tap: resize.
                    }
                }
            }
        )

        // Top right: Done (exit editing).
        Box(
            Modifier.align(Alignment.TopEnd).padding(14.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable { onDone() }
                .padding(horizontal = 18.dp, vertical = 9.dp),
        ) {
            Text(stringResource(R.string.editor_done), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }

        // Top left: a one-line hint (drag to move, tap to resize).
        Text(
            stringResource(R.string.editor_hint),
            Modifier.align(Alignment.TopStart).padding(start = 14.dp, top = 16.dp),
            color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp,
        )

        // Size dialog: name, current size, slider, [Reset][Cancel][OK].
        if (dialogCtl >= 0) {
            val c = controls().getOrNull(dialogCtl)
            if (c != null) {
                var v by remember(dialogCtl) { mutableFloatStateOf(c.s) }
                AlertDialog(
                    onDismissRequest = { onSizeCancel(dialogCtl); dialogCtl = -1 },
                    title = { Text(padControlName(c)) },
                    text = {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(formatScale(v), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Slider(
                                value = v,
                                onValueChange = { v = it; onSizePreview(dialogCtl, it) },
                                valueRange = PAD_SIZE_MIN..PAD_SIZE_MAX,
                                steps = SCALE_STEPS,
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { onSizeCommit(dialogCtl, v); dialogCtl = -1 }) {
                            Text(stringResource(R.string.common_ok))
                        }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = { v = 1f; onSizePreview(dialogCtl, 1f) }) {
                                Text(stringResource(R.string.editor_reset_layout))
                            }
                            TextButton(onClick = { onSizeCancel(dialogCtl); dialogCtl = -1 }) {
                                Text(stringResource(R.string.common_cancel))
                            }
                        }
                    },
                )
            }
        }
    }
}

/** If a finger moves this far after pressing a control (as a fraction of window height), it is a drag rather than a tap. */
private const val DRAG_SLOP = 0.02f

/** Slider step: 0.5–2.0 in increments of 0.05 (steps is the number of intervals minus one). */
private const val SCALE_STEPS = 29

/** Size label: 1.0x (or 1.05x when between two steps). */
private fun formatScale(v: Float): String {
    val steps = (v * 20f).roundToInt()
    return (if (steps % 2 == 0) String.format("%.1f", v) else String.format("%.2f", v)) + "x"
}

/** Control name (used as the dialog title): joystick, D-pad, Menu button; for others, use its label. */
@Composable
fun padControlName(c: PadControl): String = padControlLabel(c, LocalContext.current)
