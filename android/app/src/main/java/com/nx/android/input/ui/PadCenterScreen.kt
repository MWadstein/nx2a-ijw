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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Vibration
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
import kotlin.math.min

/**
 * 手柄中心：接在手机上的物理手柄看得见、摸得着。
 *
 * 布局：左边是手柄的列表，右边是它此刻的样子（按键、摇杆、扳机），
 * 改键在左边那个按钮后面（另开一页）。
 *
 * 开着的时候游戏照常跑，但手柄的输入静音（进不了游戏）—— 面板上显示的正是被静音的那些输入。
 * 面板是 App 自己的 Compose 覆盖层，不是宿主的暂停菜单。
 */
@Composable
fun PadCenterScreen(
    controller: PadCenterController,
    onClose: () -> Unit,
    onVibrate: ((GamepadScan.Info) -> Unit)? = null,
    assignment: PadAssignment = PadAssignment(),
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val devices by GamepadScan.devices.collectAsState()
    val vibrate: (GamepadScan.Info) -> Unit = onVibrate ?: { info -> vibratePad(context, info) }
    val states by PadTestInput.states.collectAsState()

    // 面板开着的时候才看手柄的输入；关掉就放手
    DisposableEffect(Unit) {
        PadTestInput.start()
        onDispose { PadTestInput.stop() }
    }
    // 面板开着的时候重扫一遍：列表可能落后于系统（手柄刚重连，设备 id 变了）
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
        // 左边的列表往左贴一点：右边那块示波面板是固定尺寸的（面键的菱形、摇杆盘），得留地方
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
            )
        }
    }
}

/** 右页：选中的那只手柄此刻的样子，加上这台机器自己的设置。 */
@Composable
private fun ColumnScope.PhysicalControllerPage(
    controller: PadCenterController,
    devices: List<GamepadScan.Info>,
    selected: GamepadScan.Info?,
    state: PadTestState?,
    compact: Boolean,
    assignment: PadAssignment,
    onVibrate: (GamepadScan.Info) -> Unit,
) {
    val context = LocalContext.current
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
        // 左：手柄的列表，下面是「改键」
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
                        // 谁玩谁：这只控制器当几号玩家（指派是每个游戏一份，这里看的是正在跑的那个游戏的）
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
        // 右：此刻的样子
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
            // 示波面板是固定 dp 的（按键、菱形、摇杆盘）：窄屏放不下就整块等比缩小 ——
            // 不缩的话行尾的键（面键右边的 A）被顶出屏幕，看不见
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val available = maxWidth
                // Box 的子元素是叠着画的：扳机行和示波图要竖着排，里面套一层 Column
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
                Spacer(Modifier.height(20.dp))
                // 面键：按哪颗实体键来，由改键页里的绑定说了算（这里只做校准与振动）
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
                CalibrationSlider(
                    stringResource(R.string.pad_center_trigger),
                    profile.calibration.trigger,
                    PadCalibration.TRIGGER_RANGE,
                ) { value -> controller.setCalibration(selected, profile.calibration.copy(trigger = value)) }
                Spacer(Modifier.height(4.dp))
                OutlinedButton(onClick = { onVibrate(selected) }, shape = RoundedCornerShape(6.dp)) {
                    Icon(Icons.Filled.Vibration, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.pad_center_vibrate))
                }
            }
        }
    }
}

/**
 * 面键怎么认：按位置（NS 的四个位置：上 X、左 Y、右 A、下 B）还是按印字（手柄上印的 A/B/X/Y）。
 *
 * 与上游是同一个模型（那边是 `labels` 一个位，环境变量 `DM_PAD_LABEL` 是默认值），这里逐手柄存。
 * 选完示波面板立刻按新布局显示：玩家按一按就知道对不对。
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

/** 布局的一个选项（选中的那个亮着）。 */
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
 * 这只手怎么上报：按位置（绝大多数手柄）还是按印字（固件把印字编进了代码里）。
 *
 * 认的方式是按一下「印着 Y 的那颗键」：按位置上报的手柄报 307，按印字上报的报 308。
 * 认错了不要紧——菱形上亮的是游戏收到的键，一眼能看出来。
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

/** 示波面板里那几件固定尺寸的东西：一颗按键、一个菱形、一只摇杆盘。 */
private val BUTTON_SIZE = 38.dp
private val BUTTON_PAD = 2.dp
private val DIAMOND_GAP = 42.dp
private val STICK_SIZE = 112.dp

/** 一颗按键占多宽（含边距）。 */
private fun buttonWidth(): Dp = BUTTON_SIZE + BUTTON_PAD * 2

internal fun faceButtonSize(): Dp = BUTTON_SIZE

/** 一个菱形占多宽（左键 + 中缝 + 右键）。 */
private fun diamondWidth(): Dp = buttonWidth() * 2 + DIAMOND_GAP

/** 扳机那一行（ZL…ZR）占多宽：窄屏一行 4 颗，宽屏一行 8 颗。 */
internal fun utilityWidth(compact: Boolean): Dp = buttonWidth() * if (compact) 4 else 8

/** 示波图占多宽：窄屏两行（十字键+菱形 / 两根摇杆），宽屏一行排开。 */
internal fun diagramWidth(compact: Boolean): Dp = if (compact) {
    maxOf(diamondWidth() * 2, STICK_SIZE * 2)
} else {
    diamondWidth() * 2 + STICK_SIZE * 2
}

/** 放不下就按可用宽度等比缩小（缩放只在示波面板里用，改了排版不用重来）。 */
internal fun fitScale(available: Dp, need: Dp): Float =
    if (need <= 0.dp) 1f else min(1f, available.value / need.value)

/** 肩键与摇杆：ZL、L、L3、SELECT、OPTION、R3、R、ZR。 */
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
        // 窄屏：一行放不下 8 颗，分成两行（每行 4 颗）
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

/** 十字键、两根摇杆与面键（面键是手柄上的那个菱形：上、左、右、下）。 */
@Composable
internal fun ControllerDiagram(
    state: PadTestState?,
    compact: Boolean,
    scale: Float,
    labels: Boolean,
) {
    if (compact) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy((20 * scale).dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Dpad(state?.pressed.orEmpty(), scale)
                FaceButtons(state?.pressed.orEmpty(), scale, labels)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                StickIndicator("L", state?.leftX ?: 0f, state?.leftY ?: 0f, scale)
                StickIndicator("R", state?.rightX ?: 0f, state?.rightY ?: 0f, scale)
            }
        }
    } else {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dpad(state?.pressed.orEmpty(), scale)
            StickIndicator("L", state?.leftX ?: 0f, state?.leftY ?: 0f, scale)
            StickIndicator("R", state?.rightX ?: 0f, state?.rightY ?: 0f, scale)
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
private fun StickIndicator(label: String, x: Float, y: Float, scale: Float) {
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
            drawCircle(NxPalette.Brand, size.minDimension * 0.12f, Offset(center.x + x * radius, center.y + y * radius))
        }
    }
}

/** 一条校准的滑条。 */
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

/** 打开蓝牙设置（没接手柄时给玩家一条路）。 */
private fun openBluetoothSettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        .onFailure { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
}
