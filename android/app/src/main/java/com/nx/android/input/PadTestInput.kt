package com.nx.android.input

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A controller's current state (the oscilloscope panel in Controller Center): pressed keys and stick offsets.
 *
 * Observe only, never consume: these events still reach the game (unless Controller Center is open,
 * in which case it consumes them itself).
 */
data class PadTestState(
    val deviceId: Int,
    val name: String,
    val pressed: Set<String> = emptySet(),
    val leftX: Float = 0f,
    val leftY: Float = 0f,
    val rightX: Float = 0f,
    val rightY: Float = 0f,
    val eventCount: Long = 0,
)

/**
 * Controller input telemetry: passively receives data and never consumes events.
 *
 * Highlights the **game's** keys (after mapping): if the player presses the button printed A on the
 * controller and the mapping is "by position", B lights up—this is the layer the panel shows.
 */
object PadTestInput {

    /** One state per device. */
    private val mutableStates = MutableStateFlow<Map<Int, PadTestState>>(emptyMap())
    val states: StateFlow<Map<Int, PadTestState>> = mutableStates.asStateFlow()

    @Volatile private var observing = false
    private val keyPressed = HashMap<Int, MutableSet<String>>()
    private val axisDirections = HashMap<Int, Set<String>>()

    /** Start watching (when Controller Center opens). */
    fun start() {
        observing = true
        keyPressed.clear()
        axisDirections.clear()
        mutableStates.value = emptyMap()
    }

    /** Stop watching. */
    fun stop() {
        observing = false
        keyPressed.clear()
        axisDirections.clear()
        mutableStates.value = emptyMap()
    }

    /**
     * The layout or reporting method changed: the target keys derived from held buttons changed, so
     * the panel's highlights must be redrawn (otherwise the old target stays lit, making it look as
     * though two buttons are pressed).
     */
    fun clearPressed() {
        if (!observing) return
        keyPressed.clear()
        axisDirections.clear()
        mutableStates.value = mutableStates.value.mapValues { (_, state) ->
            state.copy(pressed = emptySet())
        }
    }

    /** A disconnected controller disappears from the panel. */
    fun retainDevices(deviceIds: Set<Int>) {
        if (!observing) return
        mutableStates.value = mutableStates.value.filterKeys { it in deviceIds }
        keyPressed.keys.retainAll(deviceIds)
        axisDirections.keys.retainAll(deviceIds)
    }

    /**
     * One key event.
     *
     * @param resolve Which game key this physical key maps to (null: this key does not reach the game). Supplied by Controller Center from the profile.
     */
    fun onKey(event: KeyEvent, resolve: (deviceId: Int, scanCode: Int, keyCode: Int) -> String?) {
        if (!observing) return
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return
        if (event.repeatCount > 0 && event.action == KeyEvent.ACTION_DOWN) return
        val device = event.device ?: return
        if (!GamepadScan.isGamepad(device)) return
        val target = resolve(device.id, event.scanCode, event.keyCode) ?: return
        val pressed = keyPressed.getOrPut(device.id) { mutableSetOf() }
        if (event.action == KeyEvent.ACTION_DOWN) pressed.add(target) else pressed.remove(target)
        update(device) {
            it.copy(pressed = pressed + axisDirections[device.id].orEmpty())
        }
    }

    /**
     * Movement of one stick or trigger.
     *
     * @param deadzone This controller's dead zone (the panel shows **what the game receives**: offsets inside the dead zone count as 0).
     */
    fun onMotion(event: MotionEvent, deadzone: Float = 0f) {
        if (!observing) return
        if (event.actionMasked != MotionEvent.ACTION_MOVE) return
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK)) return
        val device = event.device ?: return
        if (!GamepadScan.isGamepad(device)) return
        val ranges = device.motionRanges.filter { it.isFromSource(InputDevice.SOURCE_JOYSTICK) }
            .associateBy { it.axis }
        fun value(axis: Int): Float = if (axis in ranges) event.getAxisValue(axis).coerceIn(-1f, 1f) else 0f
        fun stick(axis: Int): Float {
            val v = value(axis)
            return if (v > -deadzone && v < deadzone) 0f else v
        }
        val leftX = stick(MotionEvent.AXIS_X)
        val leftY = stick(MotionEvent.AXIS_Y)
        // The right stick from the device's own roles — the same read the game gets (the app works them
        // out of the ranges and pushes them to the host): RX/RY when the device is that kind, Z/RZ otherwise.
        val rxStick = GamepadScan.devices.value.firstOrNull { it.id == device.id }?.roles?.rxStick
            ?: (MotionEvent.AXIS_RX in ranges)
        val rightX = if (rxStick) stick(MotionEvent.AXIS_RX) else stick(MotionEvent.AXIS_Z)
        val rightY = if (rxStick) stick(MotionEvent.AXIS_RY) else stick(MotionEvent.AXIS_RZ)
        val hatX = value(MotionEvent.AXIS_HAT_X)
        val hatY = value(MotionEvent.AXIS_HAT_Y)
        val directions = buildSet {
            if (hatX < -0.5f) add("left")
            if (hatX > 0.5f) add("right")
            if (hatY < -0.5f) add("up")
            if (hatY > 0.5f) add("down")
        }
        axisDirections[device.id] = directions
        update(device) {
            it.copy(
                pressed = keyPressed[device.id].orEmpty() + directions,
                leftX = leftX,
                leftY = leftY,
                rightX = rightX,
                rightY = rightY,
            )
        }
    }

    private inline fun update(device: InputDevice, transform: (PadTestState) -> PadTestState) {
        val current = mutableStates.value[device.id] ?: PadTestState(device.id, device.name)
        mutableStates.value = mutableStates.value + (
            device.id to transform(current).copy(name = device.name, eventCount = current.eventCount + 1)
            )
    }
}
