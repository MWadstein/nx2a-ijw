package com.nx.android.data

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager

/**
 * Motion: rotating the device drives the game's six-axis sensor (the host side is dm_motion_set; the bow in
 * Tears of the Kingdom aims with it).
 *
 * Two switches:
 * - On or off: defaults to whether the device has a gyroscope (leave it off if not)
 * - Keep the swing direction: use the measured direction rather than the waveform the host generates (the
 *   host side is DM_MOTION_RAW)
 *
 * Pure values: the env line is assembled here and testable on the JVM. Before launch the env line is handed to
 * the host; while running, the drawer switches go straight through JNI (the host re-reads the environment
 * every 250 ms, so changes take effect immediately without restarting the running game).
 */
data class MotionKnobs(val on: Boolean, val raw: Boolean) {

    /** Env line handed to the host at launch */
    fun envLines(): Array<String> = arrayOf(
        "DM_MOTION=${if (on) 1 else 0}",
        "DM_MOTION_RAW=${if (raw) 1 else 0}",
    )
}

/**
 * Motion switch: one per game (like the other drawer rows: frame-rate tier and frame generation are also per game).
 *
 * The default follows whether the device has a gyroscope; once the player changes it, their choice wins.
 */
class MotionSettings(private val prefs: PrefsStore, private val titleId: String) {

    private val base = "motion.${titleId.lowercase()}"

    fun load(hasGyro: Boolean): MotionKnobs = MotionKnobs(
        on = prefs.bool("$base.on", hasGyro),
        raw = prefs.bool("$base.raw", false),
    )

    fun save(k: MotionKnobs) {
        prefs.put("$base.on", k.on)
        prefs.put("$base.raw", k.raw)
    }
}

/** Whether this device has a gyroscope (motion aiming needs it) */
fun hasGyroscope(context: Context): Boolean =
    (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)
        ?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
