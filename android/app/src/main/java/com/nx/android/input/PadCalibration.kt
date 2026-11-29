package com.nx.android.input

/**
 * Calibration for one gamepad: stick dead zones and trigger thresholds.
 *
 * These are the same defaults the host has always used (dead zone 0.12, trigger 0.5)—without custom settings, behavior is unchanged.
 */
data class PadCalibration(
    val deadzone: Float = DEFAULT_DEADZONE,
    val trigger: Float = DEFAULT_TRIGGER,
) {
    /** Has the player changed this? (If not, it need not be written to the profile; the host uses its defaults.) */
    val configured: Boolean get() = deadzone != DEFAULT_DEADZONE || trigger != DEFAULT_TRIGGER

    companion object {
        const val DEFAULT_DEADZONE = 0.12f
        const val DEFAULT_TRIGGER = 0.5f

        /** Allowed dead-zone range (too large a value makes the gamepad drift by itself). */
        val DEADZONE_RANGE = 0f..0.5f

        /** Allowed trigger-threshold range. */
        val TRIGGER_RANGE = 0.05f..0.95f
    }
}
