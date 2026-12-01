package com.nx.android.input

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Calibration for one gamepad: each stick's dead zone and rest position, and the trigger thresholds.
 *
 * A stick nobody touched has no dead zone (0) and its trigger fires as soon as it moves (0); the controller starts fully
 * sensitive, and a dead zone is something the player adds.
 *
 * The two sticks are calibrated apart: a worn right stick can be numbed without numbing the left one, and either
 * stick can be told where it rests (the app measures that, see [PadCenterController.centerSticks]).
 */
data class PadCalibration(
    val deadzone: Float = DEFAULT_DEADZONE,
    /** The right stick's own dead zone; the left one's when it was never set. */
    val deadzoneRight: Float = deadzone,
    val trigger: Float = DEFAULT_TRIGGER,
    /** Where the left stick rests (null: the middle, as it should). */
    val centerLeft: StickCenter? = null,
    /** Where the right stick rests (null: the middle). */
    val centerRight: StickCenter? = null,
) {
    /** Has the player changed this? (If not, it need not be written to the profile; the host uses its defaults.) */
    val configured: Boolean
        get() = deadzone != DEFAULT_DEADZONE || deadzoneRight != deadzone || trigger != DEFAULT_TRIGGER ||
            centerLeft != null || centerRight != null

    companion object {
        const val DEFAULT_DEADZONE = 0f
        const val DEFAULT_TRIGGER = 0f

        /** Allowed dead-zone range (too large a value makes the gamepad drift by itself). */
        val DEADZONE_RANGE = 0f..0.5f

        /** Allowed trigger-threshold range. */
        val TRIGGER_RANGE = 0f..0.95f
    }
}

/** Where a stick comes to rest, as the controller reports it (x and y, each about -1..1). */
data class StickCenter(val x: Float, val y: Float) {
    /** Does it sit far enough off the middle to be worth correcting? (A hundredth of the travel, or less, is noise.) */
    val moves: Boolean get() = abs(x) > 0.01f || abs(y) > 0.01f

    companion object {
        val MIDDLE = StickCenter(0f, 0f)
    }
}

/**
 * A stick's value for the game: the rest position taken off, then a radial dead zone that keeps the push's
 * direction and stretches what is left of the travel back to the full range. Same arithmetic as the host's
 * `pad_map_stick` (nxnative/dm/android/pad_map.h), so the panel shows what the game receives.
 *
 * The value leaves the dead zone at 0 instead of jumping to its width, and a diagonal stays a diagonal.
 */
fun stickValue(x: Float, y: Float, center: StickCenter?, deadzone: Float): Pair<Float, Float> {
    val cx = center?.x ?: 0f
    val cy = center?.y ?: 0f
    val vx = x - cx
    val vy = y - cy
    val m = hypot(vx, vy)
    if (deadzone >= 1f || m <= deadzone) return 0f to 0f
    val k = (m - deadzone) / ((1f - deadzone) * m)
    return vx * k to vy * k
}
