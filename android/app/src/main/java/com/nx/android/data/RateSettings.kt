package com.nx.android.data

/**
 * Frame-rate modes (plain values, JVM-testable): 0 follows the game (adaptive, freely rises/falls), while 60/40/30 pin that rate.
 * On the host side this is perf_android.c's fps_pin: adaptive frame rate switches between 60/40/30 itself, but pinning a rate stops the switching.
 */
data class RatePin(val fps: Int) {

    companion object {
        /** Options list: follow the game first (0), followed by the host's three rates. */
        val PINS = intArrayOf(0, 60, 40, 30)

        /** Only rates recognized by the host count (any other value means freely adaptive). */
        fun valid(v: Int) = v in PINS

        /** Position in the options list (-1 = not a host rate). */
        fun indexOf(v: Int) = PINS.indexOf(v)
    }
}

/**
 * A game's performance preferences: frame-rate mode and GPU boost, wrapped in prefs (keyed by Title ID).
 * A missing key = the player has not chosen: the profile's own defaults (android.tsv's DM_FPS_PIN / DM_GPU_TURBO) continue to apply.
 */
class RateSettings(private val prefs: PrefsStore, private val titleId: String) {

    private val base = "rate.${titleId.lowercase()}"

    /** The player's chosen rate; null = not chosen (the profile default remains in effect). */
    fun load(): RatePin? = prefs.str("$base.pin").toIntOrNull()?.takeIf { RatePin.valid(it) }?.let { RatePin(it) }

    fun save(pin: RatePin) {
        if (RatePin.valid(pin.fps)) prefs.put("$base.pin", pin.fps.toString())
    }

    /** The player's chosen GPU clock; null = not chosen (the profile default remains in effect). */
    fun loadTurbo(): String? = prefs.str("$base.turbo").takeIf { validTurbo(it) }

    fun saveTurbo(mode: String) {
        if (validTurbo(mode)) prefs.put("$base.turbo", mode)
    }

    /** The player's chosen DLSS upscaler mode; null = not chosen (host default remains in effect). */
    fun loadDlssMode(): String? = prefs.str("$base.dlss_mode").takeIf { validDlssMode(it) }

    fun saveDlssMode(mode: String) {
        if (validDlssMode(mode)) prefs.put("$base.dlss_mode", mode)
    }

    /** The player's chosen DLSS sharpness (0..100); null = not chosen (host default 50% remains in effect). */
    fun loadDlssSharp(): Int? = prefs.str("$base.dlss_sharp").toIntOrNull()?.takeIf { it in 0..100 }

    fun saveDlssSharp(pct: Int) {
        if (pct in 0..100) prefs.put("$base.dlss_sharp", pct.toString())
    }

    companion object {
        /** Three persistent drawer modes: off / always maximum / when frames drop. */
        fun validTurbo(mode: String) = mode == "0" || mode == "1" || mode == "auto"

        /** Three persistent DLSS upscaler modes: temporal / spatial / bilinear. */
        fun validDlssMode(mode: String) = mode == "sgsr2" || mode == "sgsr1" || mode == "bilinear"
    }
}
