package com.nx.android.game.input

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Hidden controls do not respond to touch: their area acts as if the control were absent, and the touch goes to the game.
 * (Controls are hidden by the player with a long press in the editor; the remaining controls are still drawn during gameplay.)
 */
class PadRouterHiddenTest {

    /** A square button (0.1 window-height units on each side) */
    private fun button(name: String, btn: Long, hidden: Boolean = false) = PadControl(
        name = name,
        kind = "button",
        btn = btn,
        cx = 0.5f, cy = 0.5f,
        hw = 0.05f, hh = 0.05f,
        r = 0.01f, reach = 0.01f,
        s = 1f,
        hidden = hidden,
    )

    /** Press once (with the finger at the exact center of the control) */
    private fun press(c: PadControl, H: Float = 100f): PadOutput {
        val out = PadOutput()
        PadRouter().route(
            PadRouter.ACTION_DOWN, 0,
            intArrayOf(0), floatArrayOf(c.cx * H), floatArrayOf(c.cy * H), 1,
            listOf(c), H, out,
        )
        return out
    }

    @Test
    fun `a visible control answers with its button`() {
        val out = press(button("zl", 1L shl 8))
        assertEquals(1L shl 8, out.buttons)
        assertEquals(0, out.ids.size)   // This touch is a button press, not a touch on the game's screen
    }

    @Test
    fun `a hidden control answers nothing`() {
        val out = press(button("zl", 1L shl 8, hidden = true))
        assertEquals(0L, out.buttons)
        assertEquals(1, out.ids.size)   // This touch goes to the game
    }

    @Test
    fun `the hidden flag does not move the control`() {
        val shown = button("zl", 1L shl 8)
        val ghost = button("zl", 1L shl 8, hidden = true)
        assertEquals(shown.cx, ghost.cx, 0f)
        assertEquals(shown.hw, ghost.hw, 0f)
        assertEquals(shown.name, ghost.name)
    }
}
