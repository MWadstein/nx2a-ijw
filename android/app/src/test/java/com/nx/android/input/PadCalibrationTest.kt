package com.nx.android.input

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The stick arithmetic (the panel shows what the game receives): the same numbers as the host's `pad_map_stick`.
 */
class PadCalibrationTest {

    @Test
    fun `a stick at rest gives nothing`() {
        val (x, y) = stickValue(0.05f, 0.02f, null, 0.12f)
        assertEquals(0f, x, 0f)
        assertEquals(0f, y, 0f)
    }

    @Test
    fun `the edge starts at 0 and the rim stays the rim`() {
        val (edgeX, edgeY) = stickValue(0.2f, 0f, null, 0.2f)
        assertEquals(0f, edgeX, 1e-6f)   // no jump to the dead zone's width
        assertEquals(0f, edgeY, 1e-6f)
        val (rimX, _) = stickValue(1f, 0f, null, 0.2f)
        assertEquals(1f, rimX, 1e-6f)
    }

    @Test
    fun `a diagonal stays a diagonal`() {
        val (x, y) = stickValue(0.5f, 0.5f, null, 0.1f)
        assertEquals(x, y, 1e-6f)
    }

    @Test
    fun `the measured rest position is taken off first`() {
        val (x, y) = stickValue(0.1f, 0.1f, StickCenter(0.1f, 0.1f), 0.2f)
        assertEquals(0f, x, 0f)
        assertEquals(0f, y, 0f)
    }
}
