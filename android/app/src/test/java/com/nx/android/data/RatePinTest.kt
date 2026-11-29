package com.nx.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Framerate modes: only modes recognized by the host count; each option maps one-to-one to a value. */
class RatePinTest {

    @Test
    fun `only the host's steps are valid`() {
        assertTrue(RatePin.valid(0))    // Follow the game
        assertTrue(RatePin.valid(60)); assertTrue(RatePin.valid(40)); assertTrue(RatePin.valid(30))
        assertFalse(RatePin.valid(50)); assertFalse(RatePin.valid(-1)); assertFalse(RatePin.valid(120))
    }

    @Test
    fun `the options and the values line up`() {
        assertEquals(listOf(0, 60, 40, 30), RatePin.PINS.toList())
        assertEquals(0, RatePin.indexOf(0))
        assertEquals(1, RatePin.indexOf(60))
        assertEquals(2, RatePin.indexOf(40))
        assertEquals(3, RatePin.indexOf(30))
        assertEquals(-1, RatePin.indexOf(50))   // A level the host does not recognize: free adaptive
    }

    @Test
    fun `only the drawer's GPU clock modes persist`() {
        assertTrue(RateSettings.validTurbo("0"))
        assertTrue(RateSettings.validTurbo("1"))
        assertTrue(RateSettings.validTurbo("auto"))
        assertFalse(RateSettings.validTurbo(""))
        assertFalse(RateSettings.validTurbo("need"))
    }
}
