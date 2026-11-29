package com.nx.android.game

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Rules for forwarding Android game mode to the host (upstream #294): games rendered by the host itself (NVN and Vulkan replays)
 * use the performance-mode scheduling policy; OpenGL ES games (rendered by the phone's own driver) and old data packages (graphics API unknown) are not forwarded.
 */
class GameModeTest {

    @Test
    fun `the performance mode reaches a game the host draws`() {
        assertEquals(2, GameMode.forward(2, "nvn"))
        assertEquals(2, GameMode.forward(2, "vulkan"))
    }

    @Test
    fun `the standard mode reaches the host too`() {
        assertEquals(1, GameMode.forward(1, "nvn"))
    }

    @Test
    fun `a game the phone's own driver draws keeps the system's own handling`() {
        assertEquals(0, GameMode.forward(2, "gl"))
    }

    @Test
    fun `an old pack without the graphics field is left alone`() {
        assertEquals(0, GameMode.forward(2, ""))
    }

    @Test
    fun `the case of the field does not matter`() {
        assertEquals(2, GameMode.forward(2, "NVN"))
    }
}
