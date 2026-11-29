package com.nx.android.game

/**
 * Android Game Mode: the mode the system assigns to the App (standard / performance).
 *
 * Upstream #294's rule: **only games rendered by the host itself** use the performance-mode timing policy—NVN and Vulkan games are rendered by host
 * replay (the host controls frame pacing), while OpenGL ES games are rendered by the phone's own driver (which the host cannot control, so system intervention remains). Upstream implements this as
 * a **per-port APK** flag (only for NVN ports); this branch uses one App for all games,
 * so it classifies by the game's graphics API: controllable ones forward to the host, and uncontrollable ones forward 0 (the host uses default pacing).
 *
 * Older data packages have no graphics field (empty = unknown) -> do not forward (conservative). ✓.
 */
object GameMode {

    /** Graphics APIs for games rendered by the host itself (graphics in the manifest): host replay renders them, and the host controls pacing. */
    private val HOST_DRAWN = setOf("nvn", "vulkan")

    /**
     * System-reported mode and the game's graphics API -> mode forwarded to the host.
     *
     * System-reported: 2 = performance (GameManager.GAME_MODE_PERFORMANCE), 1 = standard, -1 = unsupported on this device.
     * The host only recognizes 2 (perf_android.c policy: the game's own cadence takes precedence in performance mode). ✓.
     */
    fun forward(systemMode: Int, graphics: String): Int =
        if (graphics.lowercase() in HOST_DRAWN) systemMode else 0
}
