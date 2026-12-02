package com.nx.android.domain.drivers

/**
 * The driver a game that never picked one runs on. The launch sends it as the `DM_VK_DRIVER` row only when the
 * game's own env.txt has no such row, so a game the player set to the device's own driver (an empty row) keeps that.
 */
interface DriverDefaults {
    /** An installed driver's library path, or null for the device's own driver. */
    fun driver(): String?

    /** [path] an installed driver's library path, or null/blank for the device's own driver. */
    fun set(path: String?)
}
