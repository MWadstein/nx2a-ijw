package com.nx.android.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mapping table pushed to the host (line-based text): this is what the host reads (nxnative/dm/android/pad_map.h).
 */
class PadSpecTest {

    @Test
    fun `the table is one block per device`() {
        val text = PadSpec.build(listOf(
            PadSpec.Device(
                deviceId = 3,
                labels = true,
                player = 1,
                calibration = PadCalibration(deadzone = 0.15f, trigger = 0.55f),
            ),
            PadSpec.Device(deviceId = 7, labels = false),
        ))
        val lines = text.trim().lines()
        assertEquals("v1", lines[0])
        assertEquals("dev 3 labels=1 coded=0 player=1 dz=0.15 tr=0.55", lines[1])
        assertTrue(lines.contains("dev 7 labels=0 coded=0 player=0 dz=0 tr=0"))
    }

    @Test
    fun `the table carries only the layout, the player and the calibration`() {
        val text = PadSpec.build(listOf(
            PadSpec.Device(deviceId = 1, labels = false),
        ))
        assertTrue(!text.contains("bind"))
        assertTrue(!text.contains("unbind"))
        assertEquals("dev 1 labels=0 coded=0 player=0 dz=0 tr=0", text.trim().lines()[1])
    }

    @Test
    fun `the reporting kind rides in the dev line`() {
        // Gamepads that report printed labels: the host uses a different face-button table (the code names are the printed labels).
        val text = PadSpec.build(listOf(
            PadSpec.Device(deviceId = 5, labels = true, printCoded = true),
            PadSpec.Device(deviceId = 6, labels = false),
        ))
        val lines = text.trim().lines()
        assertEquals("dev 5 labels=1 coded=1 player=0 dz=0 tr=0", lines[1])
        assertEquals("dev 6 labels=0 coded=0 player=0 dz=0 tr=0", lines[2])
    }

    @Test
    fun `the legend key codes ride in the dev line`() {
        // A pad whose key codes carry its printed legend: the host reads the code names as the letters themselves.
        val text = PadSpec.build(listOf(
            PadSpec.Device(deviceId = 6, labels = false, keyLabels = true),
            PadSpec.Device(deviceId = 7, labels = true),
        ))
        val lines = text.trim().lines()
        assertEquals("dev 6 labels=0 coded=0 keylabels=1 player=0 dz=0 tr=0", lines[1])
        assertEquals("dev 7 labels=1 coded=0 player=0 dz=0 tr=0", lines[2])
    }

    @Test
    fun `the axis roles ride in the dev line`() {
        val text = PadSpec.build(listOf(
            PadSpec.Device(deviceId = 2, labels = false, zTrig = true, rxStick = true),
            PadSpec.Device(deviceId = 3, labels = false, zTrig = true),
            PadSpec.Device(deviceId = 4, labels = false),
        ))
        val lines = text.trim().lines()
        assertEquals("dev 2 labels=0 coded=0 player=0 dz=0 tr=0 ztrig=1 rxstick=1", lines[1])
        assertEquals("dev 3 labels=0 coded=0 player=0 dz=0 tr=0 ztrig=1", lines[2])
        assertEquals("dev 4 labels=0 coded=0 player=0 dz=0 tr=0", lines[3])   // No glyphs means no new keys: byte-for-byte identical to the old table.
    }

    @Test
    fun `each stick's dead zone and rest position ride in the dev line`() {
        val text = PadSpec.build(listOf(
            PadSpec.Device(
                deviceId = 8,
                labels = false,
                calibration = PadCalibration(
                    deadzone = 0.1f,
                    deadzoneRight = 0.3f,
                    centerLeft = StickCenter(0.04f, -0.02f),
                    centerRight = StickCenter(0f, 0.05f),
                ),
            ),
            PadSpec.Device(deviceId = 9, labels = false, calibration = PadCalibration(deadzone = 0.1f)),
        ))
        val lines = text.trim().lines()
        assertEquals("dev 8 labels=0 coded=0 player=0 dz=0.1 dzr=0.3 cl=0.04,-0.02 cr=0,0.05 tr=0", lines[1])
        // Nothing set: no new keys — the right stick shares the left dead zone and neither rests off the middle.
        assertEquals("dev 9 labels=0 coded=0 player=0 dz=0.1 tr=0", lines[2])
        // The two zones are independent, so the right one may be smaller than the left.
        val smaller = PadSpec.build(listOf(
            PadSpec.Device(deviceId = 10, labels = false, calibration = PadCalibration(deadzone = 0.3f, deadzoneRight = 0.05f)),
        ))
        assertEquals("dev 10 labels=0 coded=0 player=0 dz=0.3 dzr=0.05 tr=0", smaller.trim().lines()[1])
    }
}
