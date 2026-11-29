package com.nx.android.game.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Touch stick: the origin is the finger-down point, with a dead zone around it and full scale at the edge. */
class PadStickTest {

    /** One stick: center at (0.5, 0.8), radius (half-width) 0.08 of the window height. */
    private val stick = PadControl(
        name = "stick_l", kind = "stick", btn = 0L,
        cx = 0.5f, cy = 0.8f, hw = 0.08f, hh = 0.08f, r = 0.04f, reach = 0.04f, s = 1f,
    )

    private val H = 1000f   // Window height (pixels).

    /** Press and drag to (x, y) (in window-height units), returning what the game receives. */
    private fun drag(x: Float, y: Float, ctrls: List<PadControl> = listOf(stick)): PadOutput {
        val r = PadRouter()
        val out = PadOutput()
        val ids = intArrayOf(0)
        // Press: finger down at (x, y).
        r.route(PadRouter.ACTION_DOWN, 0, ids, floatArrayOf(x * H), floatArrayOf(y * H), 1, ctrls, H, out)
        // Drag to (x, y) (the same point): offset is 0.
        return out
    }

    /** After pressing, drag to (tx, ty) (in window-height units). */
    private fun dragTo(downX: Float, downY: Float, tx: Float, ty: Float, ctrls: List<PadControl> = listOf(stick)): PadOutput {
        val r = PadRouter()
        val out = PadOutput()
        val ids = intArrayOf(0)
        r.route(PadRouter.ACTION_DOWN, 0, ids, floatArrayOf(downX * H), floatArrayOf(downY * H), 1, ctrls, H, out)
        r.route(PadRouter.ACTION_MOVE, 0, ids, floatArrayOf(tx * H), floatArrayOf(ty * H), 1, ctrls, H, out)
        return out
    }

    @Test
    fun `the finger's landing point is the origin`() {
        // Press on the stick's edge (right side) and stay still: no offset, so zero (the origin is the touch-down point, not the control center)
        val out = dragTo(0.5f + 0.08f, 0.8f, 0.5f + 0.08f, 0.8f)
        assertEquals(0, out.lx)
        assertEquals(0, out.ly)
        // Drag right from the touch-down point by a full radius: full scale (a count or two off in floating point does not matter)
        val full = dragTo(0.5f + 0.08f, 0.8f, 0.5f + 0.16f, 0.8f)
        assertTrue(abs(full.lx - PadRouter.STICK_MAX) <= 2)
    }

    @Test
    fun `a thumb on the rim has output right away`() {
        // Press slightly right of the stick center (0.04 from center, stick radius 0.08), then drag right another 0.04: there is output
        val out = dragTo(0.5f + 0.04f, 0.8f, 0.5f + 0.08f, 0.8f)
        assertTrue("the stick moved to the right", out.lx > 0)
        // Offset is (0.08 - 0.04) / 0.08 = 0.5; past the dead zone it is rescaled over the remaining travel: (0.5 - 0.05) / 0.95
        val v = 0.5f
        val expect = (((v - PadRouter.STICK_DEAD) / (1f - PadRouter.STICK_DEAD)) * PadRouter.STICK_MAX).toInt()
        assertEquals(expect, out.lx)
    }

    @Test
    fun `the dead zone around the landing point is quiet`() {
        // Press at the center and drag 0.02 (25% of the 0.08 stick radius, just past the 5% dead zone)
        val out = dragTo(0.5f, 0.8f, 0.5f + 0.001f, 0.8f)
        assertEquals(0, out.lx)
        assertEquals(0, out.ly)
    }

    @Test
    fun `the rim is the full deflection`() {
        val out = dragTo(0.5f, 0.8f, 0.5f + 0.08f, 0.8f)
        assertTrue(abs(out.lx - PadRouter.STICK_MAX) <= 2)
    }

    @Test
    fun `the right stick is finer at low speed`() {
        val right = stick.copy(name = "stick_r", cx = 0.8f)
        val leftOut = dragTo(0.5f, 0.8f, 0.5f + 0.04f, 0.8f)
        val rightOut = dragTo(0.8f, 0.8f, 0.8f + 0.04f, 0.8f, listOf(right))
        // Same offset, the right stick gives less (finer at low speed), but at full deflection it is just as full
        assertTrue("the right stick gives less at low speed", rightOut.rx < leftOut.lx)
        val rightFull = dragTo(0.8f, 0.8f, 0.8f + 0.08f, 0.8f, listOf(right))
        val leftFull = dragTo(0.5f, 0.8f, 0.5f + 0.08f, 0.8f)
        assertEquals(leftFull.lx, rightFull.rx)
    }

    @Test
    fun `the knob shows the value the game gets`() {
        val r = PadRouter()
        val out = PadOutput()
        val ids = intArrayOf(0)
        r.route(PadRouter.ACTION_DOWN, 0, ids, floatArrayOf(0.5f * H), floatArrayOf(0.8f * H), 1, listOf(stick), H, out)
        r.route(PadRouter.ACTION_MOVE, 0, ids, floatArrayOf((0.5f + 0.04f) * H), floatArrayOf(0.8f * H), 1, listOf(stick), H, out)
        // The value at the sphere center is exactly what the game receives (scaled back by STICK_MAX)
        val fromGame = out.lx.toFloat() / PadRouter.STICK_MAX
        assertEquals(fromGame, r.knobs[0], 0.001f)
    }

    @Test
    fun `a touch outside the pad is the game's own`() {
        val out = drag(0.2f, 0.2f, ctrls = listOf(stick))
        assertEquals(0, out.buttons.toInt())
        assertEquals(0, out.lx)
        // This touch was passed to the game (as a game touch point).
        assertEquals(1, out.ids.size)
    }
}
