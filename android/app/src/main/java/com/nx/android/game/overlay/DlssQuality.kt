package com.nx.android.game.overlay

/**
 * Switch 2 (NVN2) DLSS upscaling options shown in the in-game drawer's Quality tab
 * (host side: DM_VK_DLSS_MODE and DM_VK_DLSS_SHARP in gfx_vk_exec_copies.inc).
 */
object DlssQuality {
    const val SGSR2 = "sgsr2"
    const val SGSR1 = "sgsr1"
    const val BILINEAR = "bilinear"

    /** Order of the three upscaler modes in the Quality tab dropdown. */
    val MODES = listOf(SGSR2, SGSR1, BILINEAR)

    /** Sharpness presets (percent) for SGSR 2.0 and SGSR 1.0. */
    val SHARP_PRESETS = listOf(0, 25, 50, 75, 100)

    const val DEFAULT_SHARP = 50

    fun normalizeMode(raw: String?): String = when (raw) {
        SGSR1, "1", "on" -> SGSR1
        BILINEAR, "0", "off" -> BILINEAR
        else -> SGSR2
    }

    fun normalizeSharp(raw: Int): Int {
        val clamped = raw.coerceIn(0, 100)
        return SHARP_PRESETS.minByOrNull { kotlin.math.abs(it - clamped) } ?: DEFAULT_SHARP
    }
}
