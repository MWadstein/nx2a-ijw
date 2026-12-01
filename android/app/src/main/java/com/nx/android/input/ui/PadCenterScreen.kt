package com.nx.android.input.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.R
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.input.GamepadScan
import com.nx.android.input.PadCalibration
import com.nx.android.input.PadMapping
import com.nx.android.input.PadAssignment
import com.nx.android.input.PadTestInput
import com.nx.android.input.PadTestState
import kotlinx.coroutines.launch
import kotlin.math.min

/**
 * Gamepad centre: physical pads connected to the phone, visible and touchable.
 *
 * Layout: the pad list on the left, what it looks like right now on the right (buttons, sticks, triggers),
 * the face-button layout and the calibration under it.
 *
 * While it is open the game keeps running, but pad input is muted (it does not reach the game) — and the panel shows exactly those muted inputs.
 * The panel is the app's own Compose overlay, not the host's pause menu.
 */
@Composable
fun PadCenterScreen(
    controller: PadCenterController,
    onClose: () -> Unit,
    onVibrate: ((GamepadScan.Info) -> Unit)? = null,
    onLayoutAgain: ((GamepadScan.Info) -> Unit)? = null,
    assignment: PadAssignment = PadAssignment(),
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val devices by GamepadScan.devices.collectAsState()
    val vibrate: (GamepadScan.Info) -> Unit = onVibrate ?: { info -> vibratePad(context, info) }
    val states by PadTestInput.states.collectAsState()

    // Watch pad input only while the panel is open; let go when it closes
    DisposableEffect(Unit) {
        PadTestInput.start()
        onDispose { PadTestInput.stop() }
    }
    // Rescan while the panel is open: the list may lag behind the system (a pad just reconnected and the device id changed)
    LaunchedEffect(Unit) { GamepadScan.refreshNow(context) }
    LaunchedEffect(devices) { controller.devicesChanged(devices) }

    BackHandler(enabled = true) { onClose() }

    val selected = devices.firstOrNull { it.id == controller.selectedId }
        ?: devices.firstOrNull()

    BoxWithConstraints(
        modifier.fillMaxSize().background(NxPalette.Background).padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        val compact = maxWidth < 760.dp
        val sidePadding = if (maxWidth < 600.dp) 14.dp else 28.dp
        // Nudge the left-hand list leftward: the readout panel on the right has a fixed size (face-button diamond, stick dial), so it needs room
        val startPadding = if (maxWidth < 600.dp) 4.dp else 16.dp
        Column(
            Modifier.fillMaxSize().padding(start = startPadding, end = sidePadding).widthIn(max = 1040.dp)
                .align(Alignment.Center),
        ) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onClose() }) {
                    Icon(
                        Icons.Filled.Close,
                        stringResource(R.string.common_close),
                        tint = Color.White,
                    )
                }
                Text(
                    stringResource(R.string.pad_center_physical),
                    style = MaterialTheme.typography.titleLarge,
                    color = NxPalette.Brand,
                    modifier = Modifier.weight(1f),
                )
            }

            if (controller.recovered) {
                Text(
                    stringResource(R.string.pad_center_recovered),
                    style = MaterialTheme.typography.bodySmall,
                    color = NxPalette.Building,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                )
            }
            PhysicalControllerPage(
                controller = controller,
                devices = devices,
                selected = selected,
                state = selected?.let { states[it.id] },
                compact = compact,
                assignment = assignment,
                onVibrate = vibrate,
                onLayoutAgain = onLayoutAgain,
            )
        }
    }
}

/** Right page: what the selected pad looks like right now, plus the machine's own settings. */
@Composable
private fun ColumnScope.PhysicalControllerPage(
    controller: PadCenterController,
    devices: List<GamepadScan.Info>,
    selected: GamepadScan.Info?,
    state: PadTestState?,
    compact: Boolean,
    assignment: PadAssignment,
    onVibrate: (GamepadScan.Info) -> Unit,
    onLayoutAgain: ((GamepadScan.Info) -> Unit)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var centering by remember { mutableStateOf(-1) }   // -1 done, 0 the left stick is being measured, 1 the right one
    if (devices.isEmpty()) {
        Column(
            Modifier.weight(1f).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Filled.SportsEsports, null, Modifier.size(42.dp), tint = NxPalette.Unbuilt)
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.pad_center_none),
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
            )
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = { openBluetoothSettings(context) }) {
                Text(stringResource(R.string.pad_center_bluetooth))
            }
        }
        return
    }

    // The face diamond keeps its physical places, redraws the chosen labels and lights the game's target.
    Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.Top) {
        // Left: the pad list, with "Remap" below
        Column(
            Modifier.width(if (compact) 190.dp else 240.dp).fillMaxHeight()
                .verticalScroll(rememberScrollState()),
        ) {
            val repeatedNames = devices.groupingBy { it.name }.eachCount()
            devices.forEach { device ->
                val active = selected?.id == device.id
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (active) NxPalette.Surface else Color.Transparent)
                        .clickable { controller.select(device.id) }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            device.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (active) Color.White else Color(0xFFA9A9B2),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        // Who plays as whom: which player number this controller is (the assignment is per game; this shows the one for the running game)
                        val player = assignment.playerOf(device.profileKey)
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier.clip(RoundedCornerShape(4.dp))
                                .background(if (player < 0) NxPalette.Unbuilt.copy(alpha = 0.16f) else NxPalette.Brand.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                if (player < 0) stringResource(R.string.pad_center_idle)
                                else stringResource(R.string.pad_center_player, player + 1),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (player < 0) NxPalette.Unbuilt else NxPalette.Brand,
                                maxLines = 1,
                            )
                        }
                    }
                    if ((repeatedNames[device.name] ?: 0) > 1) {
                        Text(
                            stringResource(R.string.pad_center_custom_device, device.id),
                            style = MaterialTheme.typography.bodySmall,
                            color = NxPalette.Unbuilt,
                            maxLines = 1,
                        )
                    }
                    Text(
                        stringResource(
                            if (device.vibration) R.string.pad_center_vibration
                            else R.string.pad_center_no_vibration,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = NxPalette.Unbuilt,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        Spacer(Modifier.width(1.dp).fillMaxHeight().background(NxPalette.Surface))
        // Right: what it looks like right now
        Column(
            Modifier.weight(1f).fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(start = if (compact) 14.dp else 28.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        selected?.name.orEmpty(),
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(
                            if ((state?.eventCount ?: 0L) > 0L) R.string.pad_center_receiving
                            else R.string.pad_center_waiting,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if ((state?.eventCount ?: 0L) > 0L) NxPalette.Ready else Color(0xFFA9A9B2),
                    )
                    if (selected?.requiresProfileConfirmation == true) {
                        Text(
                            stringResource(R.string.pad_center_temporary_profile),
                            style = MaterialTheme.typography.bodySmall,
                            color = NxPalette.Building,
                        )
                    }
                }
                Text(
                    stringResource(R.string.pad_center_test_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = NxPalette.Unbuilt,
                )
            }
            if (selected != null) {
                Spacer(Modifier.height(16.dp))
                LayoutChoice(
                    byLabel = controller.profile(selected).labels,
                    onChange = { byLabel ->
                        if (!controller.setLayout(selected, byLabel)) {
                            Toast.makeText(context, R.string.pad_layout_save_failed, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
                Spacer(Modifier.height(12.dp))
            }
            Spacer(Modifier.height(16.dp))
            // Keep the layout preview directly below its choice; lower diagnostics can scroll.
            // The readout panel is in fixed dp (buttons, diamond, stick dial): if a narrow screen cannot fit it, scale the whole block down —
            // otherwise the key at the end of the row (the A to the right of the face buttons) is pushed off screen and invisible
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val available = maxWidth
                // Box draws its children stacked: the trigger row and the readout must stack vertically, so wrap them in a Column
                Column {
                    UtilityButtons(
                        state?.pressed.orEmpty(),
                        compact,
                        fitScale(available, utilityWidth(compact)),
                    )
                    Spacer(Modifier.height(16.dp))
                    ControllerDiagram(
                        state, compact,
                        fitScale(available, diagramWidth(compact)),
                        selected?.let { controller.profile(it).labels } ?: false,
                        selected?.let { controller.calibrationOf(it) } ?: PadCalibration(),
                    )
                }
            }
            if (selected != null) {
                Spacer(Modifier.height(24.dp))
                ReportChoice(
                    printCoded = controller.profile(selected).printCoded,
                    probing = controller.probing,
                    onDetect = { controller.startProbe() },
                    onCancel = { controller.cancelProbe() },
                )
            }
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(
                    if (selected?.axes.isNullOrEmpty()) R.string.pad_center_no_axes
                    else R.string.pad_center_test_hint,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = NxPalette.Unbuilt,
            )

            if (selected != null) {
                val profile = controller.profile(selected)
                // A new rest position or dead zone redraws the readout at once (the stick need not move first)
                LaunchedEffect(selected.id, profile.calibration) {
                    PadTestInput.recalibrate(selected.id, profile.calibration)
                }
                Spacer(Modifier.height(20.dp))
                // Face buttons: by position or by printed label, chosen below (this section only handles calibration and vibration)
                Text(
                    stringResource(R.string.pad_center_calibration),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(0xFFA9A9B2),
                )
                CalibrationSlider(
                    stringResource(R.string.pad_center_deadzone),
                    profile.calibration.deadzone,
                    PadCalibration.DEADZONE_RANGE,
                ) { value -> controller.setCalibration(selected, profile.calibration.copy(deadzone = value)) }
                // The right stick has its own dead zone, on the same 0..0.5 range as the left: the two are
                // independent, so a worn right stick is numbed without touching the left one and the other way round.
                CalibrationSlider(
                    stringResource(R.string.pad_center_deadzone_right),
                    profile.calibration.deadzoneRight,
                    PadCalibration.DEADZONE_RANGE,
                ) { value -> controller.setCalibration(selected, profile.calibration.copy(deadzoneRight = value)) }
                CalibrationSlider(
                    stringResource(R.string.pad_center_trigger),
                    profile.calibration.trigger,
                    PadCalibration.TRIGGER_RANGE,
                ) { value -> controller.setCalibration(selected, profile.calibration.copy(trigger = value)) }

                // A stick that no longer rests in the middle: measure where it does rest and take that off every value
                // (the host does the same). A widish dead zone only numbs it; this removes the offset.
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.pad_center_center_sticks),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(0xFFA9A9B2),
                )
                Text(
                    stringResource(R.string.pad_center_center_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = NxPalette.Unbuilt,
                )
                Spacer(Modifier.height(6.dp))
                fun rawStick(id: Int, right: Boolean): Pair<Float, Float>? {
                    val reading = PadTestInput.states.value[id] ?: return null
                    return if (right) reading.rawRightX to reading.rawRightY else reading.rawLeftX to reading.rawLeftY
                }
                fun center(stick: Int) {
                    centering = stick
                    scope.launch {
                        runCatching { controller.centerStick(selected, stick) { rawStick(selected.id, stick == 1) } }
                        centering = -1
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = { center(0) }, enabled = centering < 0, shape = RoundedCornerShape(6.dp)) {
                        Text(stringResource(R.string.pad_center_center_left))
                    }
                    OutlinedButton(onClick = { center(1) }, enabled = centering < 0, shape = RoundedCornerShape(6.dp)) {
                        Text(stringResource(R.string.pad_center_center_right))
                    }
                    if (centering >= 0) {
                        Text(
                            stringResource(R.string.pad_center_center_waiting),
                            style = MaterialTheme.typography.bodySmall,
                            color = NxPalette.Brand,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onLayoutAgain != null) {
                        // Ask the four-point question again (a controller whose buttons were confirmed wrong, or one
                        // that reports differently since a firmware update).
                        WideButton(stringResource(R.string.pad_center_layout_again)) { onLayoutAgain(selected) }
                        // Everything this controller has: layout, reporting mode and calibration.
                        WideButton(stringResource(R.string.pad_center_reset_defaults)) { controller.forget(selected) }
                    }
                    WideButton(stringResource(R.string.pad_center_vibrate)) { onVibrate(selected) }
                }
            }
        }
    }
}

/**
 * How face buttons are recognised: by position (the NS's four positions: X top, Y left, A right, B bottom) or by label (the A/B/X/Y printed on the pad).
 *
 * Same model as upstream (there it is one `labels` bit, with the environment variable `DM_PAD_LABEL` as the default); here it is stored per pad.
 * Once chosen, the readout panel immediately shows the new layout: the player presses a button and knows whether it is right.
 */
@Composable
internal fun LayoutChoice(byLabel: Boolean, onChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.pad_layout_title),
            style = MaterialTheme.typography.labelLarge,
            color = Color(0xFFA9A9B2),
        )
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LayoutOption(stringResource(R.string.pad_layout_position), !byLabel) { onChange(false) }
            LayoutOption(stringResource(R.string.pad_layout_label), byLabel) { onChange(true) }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.pad_layout_hint),
            style = MaterialTheme.typography.bodySmall,
            color = NxPalette.Unbuilt,
        )
    }
}

/** One layout option (the selected one is lit). */
@Composable
private fun LayoutOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(6.dp))
            .background(if (selected) NxPalette.Brand.copy(alpha = 0.18f) else NxPalette.Surface)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) NxPalette.Brand else Color(0xFFA9A9B2),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * How this hand reports: by position (the vast majority of pads) or by label (the firmware encodes the label in the code).
 *
 * The way to tell is to press "the button printed Y": a position-reporting pad reports 307, a label-reporting one 308.
 * Getting it wrong is fine — the diamond lights up the key the game received, so it is visible at a glance.
 */
@Composable
private fun ReportChoice(
    printCoded: Boolean,
    probing: Boolean,
    onDetect: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.pad_report_title),
                style = MaterialTheme.typography.labelLarge,
                color = Color(0xFFA9A9B2),
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(if (printCoded) R.string.pad_report_label else R.string.pad_report_position),
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFA9A9B2),
            )
            if (probing) {
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onCancel) {
                    Text(stringResource(R.string.common_cancel))
                }
            } else {
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onDetect) {
                    Text(stringResource(R.string.pad_report_detect))
                }
            }
        }
        if (probing) {
            Text(
                stringResource(R.string.pad_report_hint),
                style = MaterialTheme.typography.bodySmall,
                color = NxPalette.Building,
            )
        }
    }
}

/** The fixed-size things in the readout panel: one button, one diamond, one stick dial. */
private val BUTTON_SIZE = 38.dp
private val BUTTON_PAD = 2.dp
private val DIAMOND_GAP = 42.dp
private val STICK_SIZE = 112.dp

/** How wide one button is (including margins). */
private fun buttonWidth(): Dp = BUTTON_SIZE + BUTTON_PAD * 2

internal fun faceButtonSize(): Dp = BUTTON_SIZE

/** How wide one diamond is (left button + middle gap + right button). */
private fun diamondWidth(): Dp = buttonWidth() * 2 + DIAMOND_GAP

/** How wide the trigger row (ZL…ZR) is: 4 per row on narrow screens, 8 per row on wide ones. */
internal fun utilityWidth(compact: Boolean): Dp = buttonWidth() * if (compact) 4 else 8

/** How wide the readout is: two rows on narrow screens (d-pad + diamond / the two sticks), one row on wide ones. */
internal fun diagramWidth(compact: Boolean): Dp = if (compact) {
    maxOf(diamondWidth() * 2, STICK_SIZE * 2)
} else {
    diamondWidth() * 2 + STICK_SIZE * 2
}

/** If it does not fit, scale down proportionally to the available width (scaling is used only in the readout panel, so layout changes need no rework). */
internal fun fitScale(available: Dp, need: Dp): Float =
    if (need <= 0.dp) 1f else min(1f, available.value / need.value)

/** Shoulders and sticks: ZL, L, L3, SELECT, OPTION, R3, R, ZR. */
@Composable
internal fun UtilityButtons(pressed: Set<String>, compact: Boolean, scale: Float) {
    val items = listOf(
        "ZL" to "zl",
        "L" to "l",
        "L3" to "ls",
        "-" to "minus",
        "+" to "plus",
        "R3" to "rs",
        "R" to "r",
        "ZR" to "zr",
    )
    if (compact) {
        // Narrow screen: 8 do not fit in one row, so split into two rows (4 each)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy((8 * scale).dp)) {
            items.chunked(4).forEach { chunk ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    chunk.forEach { (label, key) -> TestButton(label, key in pressed, scale) }
                }
            }
        }
    } else {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { (label, key) -> TestButton(label, key in pressed, scale) }
        }
    }
}

/** The d-pad, the two sticks and the face buttons (the diamond on the pad: top, left, right, bottom). */
@Composable
internal fun ControllerDiagram(
    state: PadTestState?,
    compact: Boolean,
    scale: Float,
    labels: Boolean,
    calibration: PadCalibration = PadCalibration(),
) {
    if (compact) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy((20 * scale).dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Dpad(state?.pressed.orEmpty(), scale)
                FaceButtons(state?.pressed.orEmpty(), scale, labels)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                StickIndicator("L", state?.leftX ?: 0f, state?.leftY ?: 0f, scale,
                    calibration, false, state?.rawLeftX ?: 0f, state?.rawLeftY ?: 0f)
                StickIndicator("R", state?.rightX ?: 0f, state?.rightY ?: 0f, scale,
                    calibration, true, state?.rawRightX ?: 0f, state?.rawRightY ?: 0f)
            }
        }
    } else {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dpad(state?.pressed.orEmpty(), scale)
            StickIndicator("L", state?.leftX ?: 0f, state?.leftY ?: 0f, scale,
                calibration, false, state?.rawLeftX ?: 0f, state?.rawLeftY ?: 0f)
            StickIndicator("R", state?.rightX ?: 0f, state?.rightY ?: 0f, scale,
                calibration, true, state?.rawRightX ?: 0f, state?.rawRightY ?: 0f)
            FaceButtons(state?.pressed.orEmpty(), scale, labels)
        }
    }
}

@Composable
private fun Dpad(pressed: Set<String>, scale: Float) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        TestButton("↑", "up" in pressed, scale)
        Row {
            TestButton("←", "left" in pressed, scale)
            Spacer(Modifier.width(DIAMOND_GAP * scale))
            TestButton("→", "right" in pressed, scale)
        }
        TestButton("↓", "down" in pressed, scale)
    }
}

/**
 * The physical face diamond, relabelled for the chosen layout.
 *
 * Position is Switch X/Y/A/B; label is Xbox Y/X/B/A. The lit cell is the target the game received, so the labels
 * and highlight change together instead of showing a Nintendo diamond beside an Xbox choice.
 */
@Composable
internal fun FaceButtons(pressed: Set<String>, scale: Float, labels: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FaceButton(PadMapping.Face.TOP, pressed, scale, labels)
        Row {
            FaceButton(PadMapping.Face.LEFT, pressed, scale, labels)
            Spacer(Modifier.width(DIAMOND_GAP * scale))
            FaceButton(PadMapping.Face.RIGHT, pressed, scale, labels)
        }
        FaceButton(PadMapping.Face.BOTTOM, pressed, scale, labels)
    }
}

/** One face cell: the physical key's chosen label, lit when the game receives its target. */
@Composable
private fun FaceButton(position: Int, pressed: Set<String>, scale: Float, labels: Boolean) {
    val target = PadMapping.Face.labelForPosition(position, labels)
    TestButton(target?.uppercase().orEmpty(), target != null && target in pressed, scale)
}

@Composable
internal fun TestButton(
    label: String,
    pressed: Boolean,
    scale: Float,
    description: String? = null,
    idleColor: Color = NxPalette.Surface,
) {
    val state = stringResource(
        if (pressed) R.string.pad_center_pressed else R.string.pad_center_released,
    )
    val contentDescription = description?.let { "$it, $state" }
        ?: if (label.isBlank()) state else "$label, $state"
    Box(
        Modifier.padding(BUTTON_PAD * scale).size(BUTTON_SIZE * scale).clip(CircleShape)
            .background(if (pressed) NxPalette.Brand else idleColor)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (pressed) NxPalette.Background else Color(0xFFA9A9B2),
            style = MaterialTheme.typography.titleMedium,
            fontSize = ((if (label.length > 2) 10f else 17f) * scale).sp,
        )
    }
}

@Composable
private fun StickIndicator(
    label: String,
    x: Float,
    y: Float,
    scale: Float,
    calibration: PadCalibration,
    right: Boolean,
    rawX: Float,
    rawY: Float,
) {
    val deadzone = if (right) calibration.deadzoneRight else calibration.deadzone
    val rest = if (right) calibration.centerRight else calibration.centerLeft
    val description = stringResource(R.string.pad_center_stick_state, label, (x * 100).toInt(), (y * 100).toInt())
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.semantics { contentDescription = description },
    ) {
        Text(
            "$label  ${stringResource(R.string.pad_center_stick)}",
            style = MaterialTheme.typography.labelLarge,
            color = Color(0xFFA9A9B2),
        )
        Canvas(Modifier.padding(top = (8 * scale).dp).size(STICK_SIZE * scale)) {
            val center = Offset(size.width / 2, size.height / 2)
            val radius = size.minDimension * 0.43f
            drawCircle(NxPalette.Surface, radius, center)
            drawCircle(NxPalette.Unbuilt, radius, center, style = Stroke(2.dp.toPx()))
            drawLine(NxPalette.Surface, Offset(center.x - radius, center.y), Offset(center.x + radius, center.y), 1.dp.toPx())
            drawLine(NxPalette.Surface, Offset(center.x, center.y - radius), Offset(center.x, center.y + radius), 1.dp.toPx())
            // The dead zone, as a share of the gate's radius: a push that stays inside this circle reaches nothing.
            // It is drawn in the stick's own space, around its measured rest position, because the game's value has no
            // width there — the push leaves the zone at 0, so the dot is always at the middle while the raw one is inside.
            val restPoint = Offset(center.x + (rest?.x ?: 0f) * radius, center.y + (rest?.y ?: 0f) * radius)
            if (deadzone > 0f) {
                drawCircle(Color(0xFFA9A9B2).copy(alpha = 0.55f), deadzone * radius, restPoint, style = Stroke(1.5.dp.toPx()))
            }
            if (rest != null && rest.moves) {
                drawCircle(Color(0xFFA9A9B2).copy(alpha = 0.7f), 2.dp.toPx(), restPoint)
            }
            // Where the stick really is, when it is not where the game sees it (inside the zone, or held past the rim)
            val rawPoint = Offset(center.x + rawX * radius, center.y + rawY * radius)
            val dotPoint = Offset(center.x + x * radius, center.y + y * radius)
            if ((rawPoint - dotPoint).getDistance() > radius * 0.03f) {
                drawCircle(NxPalette.Brand.copy(alpha = 0.75f), 5.dp.toPx(), rawPoint, style = Stroke(1.2.dp.toPx()))
            }
            drawCircle(NxPalette.Brand, size.minDimension * 0.12f, dotPoint)
        }
    }
}

/** A button in a row of three: it fills its third and wraps its text instead of pushing the row off the panel. */
@Composable
private fun RowScope.WideButton(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.weight(1f),
        shape = RoundedCornerShape(6.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

/** One calibration slider. */
@Composable
private fun CalibrationSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = Color.White)
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

/** Open Bluetooth settings (a way out for the player when no pad is connected). */
private fun openBluetoothSettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        .onFailure { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
}
