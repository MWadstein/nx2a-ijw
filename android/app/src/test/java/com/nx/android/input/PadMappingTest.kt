package com.nx.android.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Default mapping dictionary: how controller buttons are recognized.
 *
 * Two dimensions: **reporting method** (whether the controller's firmware reports by position or by printed label) and **mode** (the player's choice of position/label).
 * Position (scan code) is authoritative: the A/B/X/Y mentioned by the game refer to the four positions on an NS controller
 * (X up, Y left, A right, B down). Android's names for keys (BUTTON_A, BUTTON_X…) differ by controller,
 * so position decides, with names used only as a fallback.
 */
class PadMappingTest {

    @Test
    fun `the default dictionary is the Switch's layout by position`() {
        assertEquals("b", PadMapping.defaultTarget(PadMapping.Scan.SOUTH, 0))
        assertEquals("a", PadMapping.defaultTarget(PadMapping.Scan.EAST, 0))
        assertEquals("x", PadMapping.defaultTarget(PadMapping.Scan.NORTH, 0))
        assertEquals("y", PadMapping.defaultTarget(PadMapping.Scan.WEST, 0))
        assertEquals("l", PadMapping.defaultTarget(PadMapping.Scan.L1, 0))
        assertEquals("r", PadMapping.defaultTarget(PadMapping.Scan.R1, 0))
        assertEquals("zl", PadMapping.defaultTarget(PadMapping.Scan.L2, 0))
        assertEquals("zr", PadMapping.defaultTarget(PadMapping.Scan.R2, 0))
        assertEquals("ls", PadMapping.defaultTarget(PadMapping.Scan.L3, 0))
        assertEquals("rs", PadMapping.defaultTarget(PadMapping.Scan.R3, 0))
        assertEquals("plus", PadMapping.defaultTarget(PadMapping.Scan.START, 0))
        assertEquals("minus", PadMapping.defaultTarget(PadMapping.Scan.SELECT, 0))
        // the d-pad has no scan code: the key code's name it is
        assertEquals("up", PadMapping.defaultTarget(0, PadMapping.Key.DPAD_UP))
        assertEquals("down", PadMapping.defaultTarget(0, PadMapping.Key.DPAD_DOWN))
        assertEquals("left", PadMapping.defaultTarget(0, PadMapping.Key.DPAD_LEFT))
        assertEquals("right", PadMapping.defaultTarget(0, PadMapping.Key.DPAD_RIGHT))
        assertNull(PadMapping.defaultTarget(306, 0))
        assertNull(PadMapping.defaultTarget(0, 9999))
    }

    @Test
    fun `the position wins over the key code's name`() {
        // Nintendo controllers call the top button BUTTON_Y (keyCode 100) and the left one BUTTON_X:
        // Names differ between vendors' controllers; position is what decides
        assertEquals("x", PadMapping.defaultTarget(PadMapping.Scan.NORTH, PadMapping.Key.BUTTON_Y))
        assertEquals("y", PadMapping.defaultTarget(PadMapping.Scan.WEST, PadMapping.Key.BUTTON_X))
        // A controller with a generic key layout: name and position already line up
        assertEquals("x", PadMapping.defaultTarget(PadMapping.Scan.NORTH, PadMapping.Key.BUTTON_X))
        assertEquals("b", PadMapping.defaultTarget(PadMapping.Scan.SOUTH, PadMapping.Key.BUTTON_A))
    }

    @Test
    fun `by label the face buttons are the Xbox print`() {
        // By label: which game button the A/B/X/Y printed on the controller maps to (bottom A, right B, top Y, left X)
        assertEquals("a", PadMapping.defaultTarget(PadMapping.Scan.SOUTH, 0, labels = true))
        assertEquals("b", PadMapping.defaultTarget(PadMapping.Scan.EAST, 0, labels = true))
        assertEquals("y", PadMapping.defaultTarget(PadMapping.Scan.NORTH, 0, labels = true))
        assertEquals("x", PadMapping.defaultTarget(PadMapping.Scan.WEST, 0, labels = true))
        // the rest is the same either way
        assertEquals("l", PadMapping.defaultTarget(PadMapping.Scan.L1, 0, labels = true))
        assertEquals("plus", PadMapping.defaultTarget(PadMapping.Scan.START, 0, labels = true))
    }

    @Test
    fun `a controller that reports by its print swaps the top and the left`() {
        // This firmware encodes which letter is printed into the code: the X-labeled one reports 307, the Y-labeled one reports 308.
        // By position: the top button (308, labeled Y) should be NS's X — the label-based table does not match, so swap them.
        assertEquals("x", PadMapping.defaultTarget(PadMapping.Scan.WEST, 0, labels = false, printCoded = true))
        assertEquals("y", PadMapping.defaultTarget(PadMapping.Scan.NORTH, 0, labels = false, printCoded = true))
        // By label: the code name is the label, trust it
        assertEquals("x", PadMapping.defaultTarget(PadMapping.Scan.NORTH, 0, labels = true, printCoded = true))
        assertEquals("y", PadMapping.defaultTarget(PadMapping.Scan.WEST, 0, labels = true, printCoded = true))
        // The bottom-right two buttons agree across both firmwares
        assertEquals("a", PadMapping.defaultTarget(PadMapping.Scan.EAST, 0, labels = false, printCoded = true))
        assertEquals("b", PadMapping.defaultTarget(PadMapping.Scan.SOUTH, 0, labels = false, printCoded = true))
        assertEquals("b", PadMapping.defaultTarget(PadMapping.Scan.EAST, 0, labels = true, printCoded = true))
        assertEquals("a", PadMapping.defaultTarget(PadMapping.Scan.SOUTH, 0, labels = true, printCoded = true))
    }

    @Test
    fun `the key code is the fallback when there is no scan code`() {
        // The D-pad has no scan codes: go by the Android names (no ambiguity there)
        assertEquals("up", PadMapping.defaultTarget(0, PadMapping.Key.DPAD_UP))
        // Face buttons without scan codes also fall back to key codes: one set for by-position, one for by-label
        assertEquals("b", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_A))
        assertEquals("a", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_A, labels = true))
    }

    @Test
    fun `the key code fallback knows the reporting kind too`() {
        // Reported by label: the code name is the label; trust it when going by label
        assertEquals("x", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_X, labels = true, printCoded = true))
        assertEquals("y", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_Y, labels = true, printCoded = true))
        // By position: the X-labeled one is on the left, and NS's left is Y
        assertEquals("y", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_X, labels = false, printCoded = true))
        assertEquals("x", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_Y, labels = false, printCoded = true))
    }

    @Test
    fun `resolve button is the dictionary with the layout`() {
        assertEquals("x", PadMapping.resolveButton(labels = false, printCoded = false, scanCode = PadMapping.Scan.NORTH, keyCode = 0))
        assertEquals("y", PadMapping.resolveButton(labels = true, printCoded = false, scanCode = PadMapping.Scan.NORTH, keyCode = 0))
        // a key that is not in the dictionary at all: nothing
        assertNull(PadMapping.resolveButton(labels = false, printCoded = false, scanCode = 306, keyCode = 0))
    }

    @Test
    fun `a pad whose key codes carry the printed legend names its buttons`() {
        // A Switch-mode pad reports its printed letters: A on the right, B at the bottom, X on top, Y on the left.
        // The key code fallback then reads the code as the letter itself, in both face-button modes.
        for (labels in listOf(false, true)) {
            assertEquals("b", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_B, labels = labels, keyLabels = true))
            assertEquals("a", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_A, labels = labels, keyLabels = true))
            assertEquals("y", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_Y, labels = labels, keyLabels = true))
            assertEquals("x", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_X, labels = labels, keyLabels = true))
        }
        // The attributes are still the attributes
        assertEquals("l", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_L1, keyLabels = true))
        assertEquals("plus", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_START, keyLabels = true))
        // Without the legend the generic naming stays
        assertEquals("b", PadMapping.defaultTarget(0, PadMapping.Key.BUTTON_A))
    }

    @Test
    fun `a legend pad's scan codes are its letters`() {
        // Switch mode swaps A and B together with their codes: the printed A (right) reports 304, the printed B (bottom) 305.
        assertEquals("a", PadMapping.defaultTarget(PadMapping.Scan.SOUTH, PadMapping.Key.BUTTON_A, keyLabels = true))
        assertEquals("b", PadMapping.defaultTarget(PadMapping.Scan.EAST, PadMapping.Key.BUTTON_B, keyLabels = true))
        assertEquals("x", PadMapping.defaultTarget(PadMapping.Scan.NORTH, PadMapping.Key.BUTTON_X, keyLabels = true))
        assertEquals("y", PadMapping.defaultTarget(PadMapping.Scan.WEST, PadMapping.Key.BUTTON_Y, keyLabels = true))
        // the same in by-label mode: the letter printed is the game key
        assertEquals("a", PadMapping.defaultTarget(PadMapping.Scan.SOUTH, PadMapping.Key.BUTTON_A, labels = true, keyLabels = true))
        assertEquals("b", PadMapping.defaultTarget(PadMapping.Scan.EAST, PadMapping.Key.BUTTON_B, labels = true, keyLabels = true))
        // the rest of the table is untouched
        assertEquals("l", PadMapping.defaultTarget(PadMapping.Scan.L1, 0, keyLabels = true))
        assertEquals("plus", PadMapping.defaultTarget(PadMapping.Scan.START, 0, keyLabels = true))
        // and the prompt asks for the right button at 304
        assertEquals(PadMapping.Scan.SOUTH, PadMapping.Face.scanCodeForPosition(PadMapping.Face.RIGHT, false, keyLabels = true))
        assertEquals(PadMapping.Scan.EAST, PadMapping.Face.scanCodeForPosition(PadMapping.Face.BOTTOM, false, keyLabels = true))
        assertEquals(PadMapping.Scan.NORTH, PadMapping.Face.scanCodeForPosition(PadMapping.Face.TOP, false, keyLabels = true))
        assertEquals(PadMapping.Scan.WEST, PadMapping.Face.scanCodeForPosition(PadMapping.Face.LEFT, false, keyLabels = true))
    }

    @Test
    fun `the prompt compares a legend pad by its legend`() {
        assertEquals(PadMapping.Key.BUTTON_X, PadMapping.Face.keyCodeForPosition(PadMapping.Face.TOP, keyLabels = true))
        assertEquals(PadMapping.Key.BUTTON_A, PadMapping.Face.keyCodeForPosition(PadMapping.Face.RIGHT, keyLabels = true))
        assertEquals(PadMapping.Key.BUTTON_B, PadMapping.Face.keyCodeForPosition(PadMapping.Face.BOTTOM, keyLabels = true))
        assertEquals(PadMapping.Key.BUTTON_Y, PadMapping.Face.keyCodeForPosition(PadMapping.Face.LEFT, keyLabels = true))
        // and the generic naming when the pad does not print them
        assertEquals(PadMapping.Key.BUTTON_X, PadMapping.Face.keyCodeForPosition(PadMapping.Face.TOP, keyLabels = false))
        assertEquals(PadMapping.Key.BUTTON_B, PadMapping.Face.keyCodeForPosition(PadMapping.Face.RIGHT, keyLabels = false))
        assertEquals(PadMapping.Key.BUTTON_A, PadMapping.Face.keyCodeForPosition(PadMapping.Face.BOTTOM, keyLabels = false))
        assertEquals(PadMapping.Key.BUTTON_Y, PadMapping.Face.keyCodeForPosition(PadMapping.Face.LEFT, keyLabels = false))
    }

    @Test
    fun `the face codes are the four buttons`() {
        assertTrue(PadMapping.Face.isFace(PadMapping.Scan.NORTH))
        assertTrue(PadMapping.Face.isFace(PadMapping.Scan.WEST))
        assertTrue(PadMapping.Face.isFace(PadMapping.Scan.EAST))
        assertTrue(PadMapping.Face.isFace(PadMapping.Scan.SOUTH))
        assertFalse(PadMapping.Face.isFace(PadMapping.Scan.L1))
    }

    @Test
    fun `physical positions resolve to the right reported codes`() {
        assertEquals(PadMapping.Scan.NORTH, PadMapping.Face.scanCodeForPosition(PadMapping.Face.TOP, false))
        assertEquals(PadMapping.Scan.WEST, PadMapping.Face.scanCodeForPosition(PadMapping.Face.LEFT, false))
        assertEquals(PadMapping.Scan.WEST, PadMapping.Face.scanCodeForPosition(PadMapping.Face.TOP, true))
        assertEquals(PadMapping.Scan.NORTH, PadMapping.Face.scanCodeForPosition(PadMapping.Face.LEFT, true))
        assertEquals(PadMapping.Scan.EAST, PadMapping.Face.scanCodeForPosition(PadMapping.Face.RIGHT, false))
        assertEquals(PadMapping.Scan.EAST, PadMapping.Face.scanCodeForPosition(PadMapping.Face.RIGHT, true))
        assertEquals(PadMapping.Scan.SOUTH, PadMapping.Face.scanCodeForPosition(PadMapping.Face.BOTTOM, false))
        assertEquals(PadMapping.Scan.SOUTH, PadMapping.Face.scanCodeForPosition(PadMapping.Face.BOTTOM, true))
    }

    @Test
    fun `the preview follows the chosen face-button layout`() {
        assertEquals("x", PadMapping.Face.labelForPosition(PadMapping.Face.TOP, labels = false))
        assertEquals("y", PadMapping.Face.labelForPosition(PadMapping.Face.LEFT, labels = false))
        assertEquals("a", PadMapping.Face.labelForPosition(PadMapping.Face.RIGHT, labels = false))
        assertEquals("b", PadMapping.Face.labelForPosition(PadMapping.Face.BOTTOM, labels = false))

        assertEquals("y", PadMapping.Face.labelForPosition(PadMapping.Face.TOP, labels = true))
        assertEquals("x", PadMapping.Face.labelForPosition(PadMapping.Face.LEFT, labels = true))
        assertEquals("b", PadMapping.Face.labelForPosition(PadMapping.Face.RIGHT, labels = true))
        assertEquals("a", PadMapping.Face.labelForPosition(PadMapping.Face.BOTTOM, labels = true))
    }
}
