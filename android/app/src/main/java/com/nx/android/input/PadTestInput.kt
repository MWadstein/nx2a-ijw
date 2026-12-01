package com.nx.android.input

import android.os.Handler
import android.os.Looper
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
    /** The sticks as the controller reports them, before the calibration: the "centre the sticks" capture reads these. */
    val rawLeftX: Float = 0f,
    val rawLeftY: Float = 0f,
    val rawRightX: Float = 0f,
    val rawRightY: Float = 0f,
    /** The hat and the triggers as reported: a threshold change redraws the directions from these. */
    val rawHatX: Float = 0f,
    val rawHatY: Float = 0f,
    val triggerLeft: Float = 0f,
    val triggerRight: Float = 0f,
    /** The controller reports this trigger as travel, so its threshold (not a key event) decides when it presses. */
    val triggerLeftAxis: Boolean = false,
    val triggerRightAxis: Boolean = false,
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

    /** A trigger whose travel is above this is moving: its own key no longer presses it (a digital trigger never reads this). */
    private const val TRIGGER_REST = 0.02f

    /**
     * How long a trigger's key waits before it counts.
     *
     * A controller can send its trigger key and its travel at the same time. The key fires at the first touch, so
     * pressing it straight away makes the trigger flash before the threshold takes over. The wait is short enough
     * to feel immediate and long enough for the first travel sample to arrive: if it does, the key is dropped and the
     * threshold alone decides. A digital trigger sends no travel, so its key presses after this wait.
     */
    private const val TRIGGER_GRACE_MS = 50L

    @Volatile private var observing = false
    private val keyPressed = HashMap<Int, MutableSet<String>>()
    private val axisDirections = HashMap<Int, Set<String>>()
    /** Trigger keys held but not yet counted: the travel arriving first cancels them. */
    private val triggerHeld = HashMap<String, Runnable>()
    /**
     * Triggers that pressed by their key alone: no travel ever came, so they are digital and their next press does
     * not wait. A travel sample clears it (the pad was switched back), and the next press waits again.
     */
    private val digitalTriggers = mutableSetOf<String>()
    /** Made when a trigger key first needs it: the unit tests never prepare a Looper, and must not need one. */
    private var handler: Handler? = null

    /** Start watching (when Controller Center opens). */
    fun start() {
        observing = true
        keyPressed.clear()
        axisDirections.clear()
        triggerHeld.clear()
        digitalTriggers.clear()
        handler?.removeCallbacksAndMessages(null)
        mutableStates.value = emptyMap()
    }

    /** Stop watching. */
    fun stop() {
        observing = false
        keyPressed.clear()
        axisDirections.clear()
        triggerHeld.clear()
        digitalTriggers.clear()
        handler?.removeCallbacksAndMessages(null)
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
        triggerHeld.clear()
        handler?.removeCallbacksAndMessages(null)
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

    /** The grace is over: a trigger key with no travel behind it is a digital trigger's, and it counts. */
    private fun settleTriggerKey(deviceId: Int, target: String, key: String) {
        if (!observing || key !in triggerHeld) return
        triggerHeld.remove(key)
        val state = mutableStates.value[deviceId] ?: return
        if (travelOf(state, target) > TRIGGER_REST) return   // the travel took over: the key is not the answer
        digitalTriggers.add(key)   // no travel at all: a digital trigger, and its next press does not wait
        keyPressed.getOrPut(deviceId) { mutableSetOf() }.add(target)
        mutableStates.value = mutableStates.value + (
            deviceId to state.copy(pressed = keysOf(deviceId, state.triggerLeft, state.triggerRight) + axisDirections[deviceId].orEmpty())
            )
    }

    private fun cancelTrigger(deviceId: Int, target: String) {
        triggerHeld.remove(deviceId.toString() + target)?.let { handler?.removeCallbacks(it) }
    }

    private fun travelOf(state: PadTestState?, target: String): Float = when (target) {
        "zl" -> state?.triggerLeft ?: 0f
        "zr" -> state?.triggerRight ?: 0f
        else -> 0f
    }

    /** The held keys, minus a trigger's own key while its travel is moving (the axis and the threshold own it then). */
    private fun keysOf(deviceId: Int, triggerLeft: Float, triggerRight: Float): Set<String> {
        val held = keyPressed[deviceId].orEmpty()
        if (held.isEmpty()) return held
        return held - buildSet {
            if (triggerLeft > TRIGGER_REST) add("zl")
            if (triggerRight > TRIGGER_REST) add("zr")
        }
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
        val current = mutableStates.value[device.id]
        if (target == "zl" || target == "zr") {
            // A trigger that reports travel owns its own key: while the travel is moving the axis and the
            // threshold decide, and the key only counts at rest (a digital trigger, or one switched to digital).
            val travel = travelOf(current, target)
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (travel > TRIGGER_REST) return
                val key = device.id.toString() + target
                if (key in digitalTriggers) {   // this trigger never sends travel: press at once
                    keyPressed.getOrPut(device.id) { mutableSetOf() }.add(target)
                    update(device) { it.copy(pressed = keysOf(device.id, it.triggerLeft, it.triggerRight) + axisDirections[device.id].orEmpty()) }
                    return
                }
                // Wait for the first travel sample: a controller that sends both would otherwise flash the
                // trigger on at the first touch, before the threshold takes over.
                val settle = Runnable { settleTriggerKey(device.id, target, key) }
                triggerHeld[key] = settle
                val h = handler ?: Handler(Looper.getMainLooper()).also { handler = it }
                h.postDelayed(settle, TRIGGER_GRACE_MS)
                return
            }
            cancelTrigger(device.id, target)
            keyPressed[device.id]?.remove(target)
            update(device) { it.copy(pressed = keysOf(device.id, current?.triggerLeft ?: 0f, current?.triggerRight ?: 0f) + axisDirections[device.id].orEmpty()) }
            return
        }
        val pressed = keyPressed.getOrPut(device.id) { mutableSetOf() }
        if (event.action == KeyEvent.ACTION_DOWN) pressed.add(target) else pressed.remove(target)
        update(device) {
            it.copy(pressed = keysOf(device.id, current?.triggerLeft ?: 0f, current?.triggerRight ?: 0f) + axisDirections[device.id].orEmpty())
        }
    }

    /**
     * The calibration changed: the values already on screen are worked out again from the same raw readings.
     *
     * A stick is processed when its event arrives, so without this a new rest position or dead zone would only show
     * once the stick moved — a stick that was just centred would keep looking off-centre, and a dead-zone slider
     * would look dead until the stick was pushed.
     */
    fun recalibrate(deviceId: Int, calibration: PadCalibration) {
        if (!observing) return
        val state = mutableStates.value[deviceId] ?: return
        val (leftX, leftY) = stickValue(state.rawLeftX, state.rawLeftY, calibration.centerLeft, calibration.deadzone)
        val (rightX, rightY) = stickValue(state.rawRightX, state.rawRightY, calibration.centerRight, calibration.deadzoneRight)
        val directions = directionsOf(
            state.rawHatX,
            state.rawHatY,
            state.triggerLeft,
            state.triggerLeftAxis,
            state.triggerRight,
            state.triggerRightAxis,
            calibration,
        )
        axisDirections[deviceId] = directions
        mutableStates.value = mutableStates.value + (
            deviceId to state.copy(
                leftX = leftX,
                leftY = leftY,
                rightX = rightX,
                rightY = rightY,
                pressed = keysOf(deviceId, state.triggerLeft, state.triggerRight) + directions,
            )
            )
    }

    /**
     * Movement of one stick or trigger.
     *
     * @param calibration This controller's calibration: the panel shows **what the game receives** (its rest position
     * taken off, then its own dead zone — the same arithmetic as the host's `pad_map_stick`).
     */
    fun onMotion(event: MotionEvent, calibration: PadCalibration = PadCalibration()) {
        if (!observing) return
        if (event.actionMasked != MotionEvent.ACTION_MOVE) return
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK)) return
        val device = event.device ?: return
        if (!GamepadScan.isGamepad(device)) return
        val ranges = device.motionRanges.filter { it.isFromSource(InputDevice.SOURCE_JOYSTICK) }
            .associateBy { it.axis }
        fun value(axis: Int): Float = if (axis in ranges) event.getAxisValue(axis).coerceIn(-1f, 1f) else 0f
        val rawLeftX = value(MotionEvent.AXIS_X)
        val rawLeftY = value(MotionEvent.AXIS_Y)
        // The right stick from the device's own roles — the same read the game gets (the app works them
        // out of the ranges and pushes them to the host): RX/RY when the device is that kind, Z/RZ otherwise.
        val roles = GamepadScan.devices.value.firstOrNull { it.id == device.id }?.roles
        val rxStick = roles?.rxStick ?: (MotionEvent.AXIS_RX in ranges)
        val zTrig = roles?.zTrig ?: false
        val rawRightX = value(if (rxStick) MotionEvent.AXIS_RX else MotionEvent.AXIS_Z)
        val rawRightY = value(if (rxStick) MotionEvent.AXIS_RY else MotionEvent.AXIS_RZ)
        val (leftX, leftY) = stickValue(rawLeftX, rawLeftY, calibration.centerLeft, calibration.deadzone)
        val (rightX, rightY) = stickValue(rawRightX, rawRightY, calibration.centerRight, calibration.deadzoneRight)
        // A joystick whose triggers sit on Z/RZ has no right stick: the host zeroes it, so the panel does too.
        val rightStickX = if (zTrig) 0f else rightX
        val rightStickY = if (zTrig) 0f else rightY
        // The triggers as the host reads them: Z/RZ for a trigger joystick, else LTRIGGER/RTRIGGER falling
        // back to BRAKE/GAS. The threshold decides when the key presses; the travel is kept for redrawing.
        fun trigger(left: Boolean): Pair<Float, Boolean> {
            if (zTrig) return value(if (left) MotionEvent.AXIS_Z else MotionEvent.AXIS_RZ).coerceIn(0f, 1f) to true
            val main = if (left) MotionEvent.AXIS_LTRIGGER else MotionEvent.AXIS_RTRIGGER
            val fallback = if (left) MotionEvent.AXIS_BRAKE else MotionEvent.AXIS_GAS
            if (main in ranges) {
                val v = value(main).coerceIn(0f, 1f)
                if (v != 0f || fallback !in ranges) return v to true
                return value(fallback).coerceIn(0f, 1f) to true
            }
            if (fallback in ranges) return value(fallback).coerceIn(0f, 1f) to true
            return 0f to false
        }
        val (triggerLeft, leftIsAxis) = trigger(left = true)
        val (triggerRight, rightIsAxis) = trigger(left = false)
        val hatX = value(MotionEvent.AXIS_HAT_X)
        val hatY = value(MotionEvent.AXIS_HAT_Y)
        // a trigger's travel arriving cancels its key that was still waiting out the grace
        if (triggerLeft > TRIGGER_REST) { cancelTrigger(device.id, "zl"); digitalTriggers.remove(device.id.toString() + "zl") }
        if (triggerRight > TRIGGER_REST) { cancelTrigger(device.id, "zr"); digitalTriggers.remove(device.id.toString() + "zr") }
        val directions = directionsOf(hatX, hatY, triggerLeft, leftIsAxis, triggerRight, rightIsAxis, calibration)
        axisDirections[device.id] = directions
        update(device) {
            it.copy(
                pressed = keysOf(device.id, triggerLeft, triggerRight) + directions,
                leftX = leftX,
                leftY = leftY,
                rightX = rightStickX,
                rightY = rightStickY,
                rawLeftX = rawLeftX,
                rawLeftY = rawLeftY,
                rawRightX = rawRightX,
                rawRightY = rawRightY,
                rawHatX = hatX,
                rawHatY = hatY,
                triggerLeft = triggerLeft,
                triggerRight = triggerRight,
                triggerLeftAxis = leftIsAxis,
                triggerRightAxis = rightIsAxis,
            )
        }
    }

    /** The game keys a hat or a trigger produces right now, with this calibration's trigger threshold. */
    private fun directionsOf(
        hatX: Float,
        hatY: Float,
        triggerLeft: Float,
        leftIsAxis: Boolean,
        triggerRight: Float,
        rightIsAxis: Boolean,
        calibration: PadCalibration,
    ): Set<String> = buildSet {
        if (hatX < -0.5f) add("left")
        if (hatX > 0.5f) add("right")
        if (hatY < -0.5f) add("up")
        if (hatY > 0.5f) add("down")
        if (leftIsAxis && triggerLeft > maxOf(calibration.trigger, TRIGGER_REST)) add("zl")
        if (rightIsAxis && triggerRight > maxOf(calibration.trigger, TRIGGER_REST)) add("zr")
    }

    private inline fun update(device: InputDevice, transform: (PadTestState) -> PadTestState) {
        val current = mutableStates.value[device.id] ?: PadTestState(device.id, device.name)
        mutableStates.value = mutableStates.value + (
            device.id to transform(current).copy(name = device.name, eventCount = current.eventCount + 1)
            )
    }
}
