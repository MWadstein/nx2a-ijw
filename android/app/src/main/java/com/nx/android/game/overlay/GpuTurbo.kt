package com.nx.android.game.overlay

/**
 * The three GPU boost tiers (the host side is DM_GPU_TURBO in perf_android.c):
 * off (the governor's own frequency), always at the highest frequency, and raise only on dropped frames.
 *
 * The host re-reads that environment variable every 60 presents, so changes take effect immediately without
 * restarting the game.
 */
object GpuTurbo {
    /** Off: the GPU uses the governor's frequency. */
    const val OFF = "0"

    /** Always highest: cooler and faster, hotter and more power-hungry. */
    const val ON = "1"

    /** Raise only on dropped frames: go to the highest frequency when the picture cannot keep up, and drop back when idle. */
    const val AUTO = "auto"

    /** Order of the three tiers: off, always, on dropped frames. The drawer's dropdown follows this order. */
    val MODES = listOf(OFF, ON, AUTO)

    /** Normalise the value the host gives: anything unrecognised counts as "off" (the host side means the same). */
    fun normalize(raw: String?): String = when (raw) {
        ON -> ON
        AUTO -> AUTO
        else -> OFF
    }
}
