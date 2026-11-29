package com.nx.android.input

import android.view.InputDevice
import android.view.MotionEvent

/**
 * Axis event collection and inference of axis roles.
 *
 * The App compresses a controller's axes into a **fixed-length array** for the host (jni's dm_java_event.axis); the order is defined here:
 * X Y Z RZ LTRIGGER RTRIGGER HAT_X HAT_Y BRAKE GAS RX RY—the first 10 retain the old order, and RX/RY were appended
 * (old hosts read only the first 10, so appending does not break them).
 *
 * Which axes carry sticks and triggers **varies by controller**: NS controllers and older Android conventions place the right stick on Z/RZ and triggers on LTRIGGER/RTRIGGER;
 * Xbox-family controllers (USB xpad and Bluetooth XInput-style) do the opposite—triggers on Z/RZ (unidirectional: starting at 0), right stick on RX/RY.
 * [rolesOf] determines which convention applies from the ranges reported by the device: unidirectional Z/RZ is the signature of triggers. Unrecognized controllers receive no roles,
 * and the host consumes them by the old convention (byte-for-byte compatible with before).
 */
object PadAxes {

    /** Length of the event axis array (aligned with axis[12] in the host struct). */
    const val COUNT = 12

    /** Order of the event axis array: slot i corresponds to this Android axis. */
    val SLOT_AXES = intArrayOf(
        MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
        MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y,
        MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS, MotionEvent.AXIS_RX, MotionEvent.AXIS_RY,
    )

    /** Read the full set of axes from an event (the App and controller center share this constructor, so both see the same values). */
    fun read(event: MotionEvent): FloatArray = read { event.getAxisValue(it) }

    /** Core reading logic (takes injected values, so tests do not need to construct MotionEvent). */
    fun read(read: (Int) -> Float): FloatArray = FloatArray(COUNT) { i -> read(SLOT_AXES[i]) }

    /**
     * A controller's axis roles: which axes carry its triggers and right stick. If both are absent = use the old convention (Z/RZ as the right stick,
     * triggers on LTRIGGER/RTRIGGER, with 0 falling back to BRAKE/GAS).
     */
    data class Roles(
        val zTrig: Boolean = false,   // Triggers on Z/RZ (unidirectional): the host reads ZL/ZR from these two axes.
        val rxStick: Boolean = false, // Right stick on RX/RY: the host's right stick reads these two axes instead.
    )

    /** Android axis IDs (MotionEvent constants): role inference only cares about these four. */
    private const val AXIS_Z = 11
    private const val AXIS_RX = 12
    private const val AXIS_RY = 13
    private const val AXIS_RZ = 14

    /** Range of one axis (after framework normalization: sticks -1..1, unidirectional triggers 0..1). */
    data class Range(val axis: Int, val min: Float, val max: Float)

    /**
     * Infer roles from ranges: inputs are each axis's (id, minimum, maximum).
     *
     * Z/RZ count as triggers only when **both are unidirectional** (minimum >= 0 and maximum <= 1)—sticks are always bidirectional (-1..1),
     * which is the clearest distinction between the two layouts. The maximum check cannot be omitted: some controllers' kernel ranges are 0..255
     * (center at 128), and if the framework reports them unchanged, the minimum is also 0; checking only the minimum would misclassify the **right stick** as triggers.
     * Capping the maximum at 1 prefers a missed detection (the old path remains) over a false one.
     * RX/RY present and bidirectional -> the right stick is on those two axes.
     */
    fun rolesOf(ranges: List<Range>): Roles {
        val byAxis = ranges.associateBy { it.axis }
        val rxStick = (byAxis[AXIS_RX]?.let { it.min < 0f } == true) &&
            (byAxis[AXIS_RY]?.let { it.min < 0f } == true)
        val zTrig = (byAxis[AXIS_Z]?.let { it.min >= 0f && it.max <= 1f } == true) &&
            (byAxis[AXIS_RZ]?.let { it.min >= 0f && it.max <= 1f } == true)
        return Roles(zTrig = zTrig, rxStick = rxStick)
    }

    /** Infer from the device (looking only at the ranges reported for the stick axes). */
    fun rolesOf(device: InputDevice): Roles = rolesOf(
        device.motionRanges
            .filter { it.isFromSource(InputDevice.SOURCE_JOYSTICK) }
            .map { Range(it.axis, it.min, it.max) },
    )
}
