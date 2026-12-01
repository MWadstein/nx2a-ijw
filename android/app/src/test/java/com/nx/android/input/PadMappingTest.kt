package com.nx.android.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Default dictionary: how controller buttons are recognized.
 *
 * The game speaks the NS diamond (X top, A right, B bottom, Y left). A code the four-point question taught plays the
 * position it was pressed at; everything else follows the standard Linux table, and a key without a scan code falls
 * back to Android's name.
 */
class PadMappingTest {

    /** The codes a Switch-mode pad reports: top X 307, right A 304, bottom B 305, left Y 308. */
    private val legendPad = listOf(
        PadMapping.Scan.NORTH,
        PadMapping.Scan.SOUTH,
        PadMapping.Scan.EAST,
        PadMapping.Scan.WEST,
    )

    /** The codes a pad that reports by position sends: the standard Linux diamond. */
    private val positionPad = listOf(
        PadMapping.Scan.NORTH,
        PadMapping.Scan.EAST,
        PadMapping.Scan.SOUTH,
        PadMapping.Scan.WEST,
    )

    @Test
    fun `without an answer the standard table applies`() {
        assertEquals("b", PadMapping.resolveButton(PadMapping.Scan.SOUTH, 0))
        assertEquals("a", PadMapping.resolveButton(PadMapping.Scan.EAST, 0))
        assertEquals("x", PadMapping.resolveButton(PadMapping.Scan.NORTH, 0))
        assertEquals("y", PadMapping.resolveButton(PadMapping.Scan.WEST, 0))
        assertEquals("l", PadMapping.resolveButton(PadMapping.Scan.L1, 0))
        assertEquals("plus", PadMapping.resolveButton(PadMapping.Scan.START, 0))
        assertEquals("up", PadMapping.resolveButton(0, PadMapping.Key.DPAD_UP))
        assertEquals("b", PadMapping.resolveButton(0, PadMapping.Key.BUTTON_A))
        assertNull(PadMapping.resolveButton(PadMapping.Scan.L3 + 100, 0))
        assertNull(PadMapping.resolveButton(0, 9999))
    }

    @Test
    fun `the four answers decide the diamond, whatever the codes are`() {
        // A pad in its Switch mode: its printed A (the right-hand button) reports 304, its B (bottom) 305.
        assertEquals("a", PadMapping.resolveButton(PadMapping.Scan.SOUTH, 0, face = legendPad))
        assertEquals("b", PadMapping.resolveButton(PadMapping.Scan.EAST, 0, face = legendPad))
        assertEquals("x", PadMapping.resolveButton(PadMapping.Scan.NORTH, 0, face = legendPad))
        assertEquals("y", PadMapping.resolveButton(PadMapping.Scan.WEST, 0, face = legendPad))
        // A pad that reports by position: the same numbers mean the standard diamond and the game sees the same keys.
        assertEquals("b", PadMapping.resolveButton(PadMapping.Scan.SOUTH, 0, face = positionPad))
        assertEquals("a", PadMapping.resolveButton(PadMapping.Scan.EAST, 0, face = positionPad))
        assertEquals("x", PadMapping.resolveButton(PadMapping.Scan.NORTH, 0, face = positionPad))
        assertEquals("y", PadMapping.resolveButton(PadMapping.Scan.WEST, 0, face = positionPad))
    }

    @Test
    fun `the rest of the controller is untouched by the answers`() {
        assertEquals("l", PadMapping.resolveButton(PadMapping.Scan.L1, 0, face = legendPad))
        assertEquals("zr", PadMapping.resolveButton(PadMapping.Scan.R2, 0, face = legendPad))
        assertEquals("minus", PadMapping.resolveButton(PadMapping.Scan.SELECT, 0, face = legendPad))
        assertEquals("up", PadMapping.resolveButton(0, PadMapping.Key.DPAD_UP, face = legendPad))
        // a face code that was not one of the four answers keeps the standard reading
        assertEquals("x", PadMapping.resolveButton(307, 0, face = listOf(0, 0, 0, 0)))
    }

    @Test
    fun `a pad without scan codes is taught by its key codes`() {
        val keys = listOf(
            PadMapping.Key.BUTTON_X,
            PadMapping.Key.BUTTON_A,
            PadMapping.Key.BUTTON_B,
            PadMapping.Key.BUTTON_Y,
        )
        assertEquals("x", PadMapping.resolveButton(0, PadMapping.Key.BUTTON_X, faceKeys = keys))
        assertEquals("a", PadMapping.resolveButton(0, PadMapping.Key.BUTTON_A, faceKeys = keys))
        assertEquals("b", PadMapping.resolveButton(0, PadMapping.Key.BUTTON_B, faceKeys = keys))
        assertEquals("y", PadMapping.resolveButton(0, PadMapping.Key.BUTTON_Y, faceKeys = keys))
        // and without that answer the generic layout stands
        assertEquals("b", PadMapping.resolveButton(0, PadMapping.Key.BUTTON_A))
    }

    @Test
    fun `the question's order is the diamond's`() {
        assertEquals(
            listOf(PadMapping.Face.TOP, PadMapping.Face.RIGHT, PadMapping.Face.BOTTOM, PadMapping.Face.LEFT).toList(),
            PadMapping.Face.ORDER.toList(),
        )
        assertEquals("x", PadMapping.Face.targetForPosition(PadMapping.Face.TOP))
        assertEquals("a", PadMapping.Face.targetForPosition(PadMapping.Face.RIGHT))
        assertEquals("b", PadMapping.Face.targetForPosition(PadMapping.Face.BOTTOM))
        assertEquals("y", PadMapping.Face.targetForPosition(PadMapping.Face.LEFT))
    }

    @Test
    fun `the face codes are the four buttons`() {
        assertTrue(PadMapping.Face.isFace(PadMapping.Scan.NORTH))
        assertTrue(PadMapping.Face.isFace(PadMapping.Scan.WEST))
        assertTrue(PadMapping.Face.isFace(PadMapping.Scan.EAST))
        assertTrue(PadMapping.Face.isFace(PadMapping.Scan.SOUTH))
        assertFalse(PadMapping.Face.isFace(PadMapping.Scan.L1))
        assertTrue(PadMapping.Face.isFaceKey(PadMapping.Key.BUTTON_A))
        assertTrue(PadMapping.Face.isFaceKey(PadMapping.Key.BUTTON_Y))
        assertFalse(PadMapping.Face.isFaceKey(PadMapping.Key.BUTTON_L1))
    }
}
