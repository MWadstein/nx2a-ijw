package com.nx.android.game

import com.nx.android.game.hud.HudData
import com.nx.android.game.hud.HudField
import com.nx.android.game.hud.HostSample
import com.nx.android.game.hud.HudRole
import com.nx.android.game.hud.HudSample
import com.nx.android.game.hud.ThermalReadings
import com.nx.android.game.hud.driverWarning
import com.nx.android.game.hud.loaderPresent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Performance HUD arithmetic and rendering: frame-rate delta, frame time, temperature tiers and units, and the power row while charging */
class HudRenderTest {

    private fun host(game: Long, gen: Long, spanNs: Long, spans: Long) = HostSample(game, gen, spanNs, spans, 16_666_667)

    @Test
    fun `the frame rate comes from the difference between two host samples`() {
        // 60 frames of 16.666 ms each, then 60 more
        val a = host(100, 0, 1_000_000_020, 60)
        val b = host(160, 0, 2_000_000_040, 120)
        val s = HudData.stats(a, b, 1000)
        assertEquals(60.0, s.gameFps!!, 0.01)
        assertEquals(60.0, s.presentedFps!!, 0.01)
        assertEquals(16.666, s.frameMs!!, 0.01)   // the mean of the intervals between the game's frames
    }

    @Test
    fun `GPU use comes from the host's cumulative busy timer`() {
        val a = host(100, 0, 1_000_000_020, 60).copy(gpuNs = 1_000_000_000)
        val b = host(160, 0, 2_000_000_040, 120).copy(gpuNs = 1_500_000_000)
        val s = HudData.stats(a, b, 1000)
        assertEquals(50.0, s.gpuPercent!!, 0.01)
    }

    @Test
    fun `an old host without the GPU timer leaves the device fallback in charge`() {
        val a = host(100, 0, 1_000_000_020, 60)
        val b = host(160, 0, 2_000_000_040, 120)
        assertNull(HudData.stats(a, b, 1000).gpuPercent)
    }

    @Test
    fun `the generated frames count towards what reaches the screen`() {
        val a = host(100, 0, 1_000_000_020, 60)
        val b = host(160, 120, 2_000_000_040, 120)
        val s = HudData.stats(a, b, 1000)
        assertEquals(60.0, s.gameFps!!, 0.01)
        assertEquals(180.0, s.presentedFps!!, 0.01)
    }

    @Test
    fun `the first sample has nothing to compare with`() {
        val s = HudData.stats(null, host(10, 0, 1_000_000, 1), 1000)
        assertNull(s.gameFps); assertNull(s.presentedFps); assertNull(s.frameMs); assertNull(s.gpuPercent)
    }

    @Test
    fun `a game that is not running shows no frame rate`() {
        val a = host(100, 0, 1_000_000_020, 60)
        val b = host(100, 0, 1_000_000_020, 60)
        val s = HudData.stats(a, b, 1000)
        assertNull(s.gameFps); assertNull(s.presentedFps)
    }

    @Test
    fun `the fields are drawn in a fixed order and the unselected ones are left out`() {
        val sample = HudSample(gameFps = 60.0, cpuPercent = 42f, tempC = 40f)
        val lines = HudData.render(sample, setOf(HudField.TEMP, HudField.FPS, HudField.CPU))
        assertEquals(listOf("60 fps", "CPU 42%", "40.0°C"), lines.map { it.text })
        assertEquals(HudRole.ACCENT, lines[0].role)
        assertEquals(HudRole.GOOD, lines[2].role)
    }

    @Test
    fun `the frame generation names its engine and shows the presented rate`() {
        val sample = HudSample(gameFps = 60.0, presentedFps = 120.0, fgState = HudData.FG_GENERATING)
        val lines = HudData.render(sample, setOf(HudField.FPS), engineLabel = "LSFG x2")
        assertEquals("LSFG x2 120 fps", lines[0].text)   // one number: what reaches the screen
    }

    @Test
    fun `the label follows the host's state, so it does not blink while the generation holds back`() {
        // the generation is on but held itself back (the game's rate is not steady enough): the label stays
        val waiting = HudSample(gameFps = 30.0, presentedFps = 30.0, fgState = HudData.FG_ON)
        assertEquals("LSFG x2 30 fps", HudData.render(waiting, setOf(HudField.FPS), engineLabel = "LSFG x2")[0].text)
        // the generation is off: no label, the game's own rate
        val off = HudSample(gameFps = 30.0, presentedFps = 30.0, fgState = HudData.FG_OFF)
        assertEquals("30 fps", HudData.render(off, setOf(HudField.FPS), engineLabel = "LSFG x2")[0].text)
        // the host cannot do it: it says so instead of showing the engine's name
        val bad = HudSample(gameFps = 30.0, presentedFps = 30.0, fgState = HudData.FG_UNAVAILABLE)
        assertEquals("no LSFG 30 fps", HudData.render(bad, setOf(HudField.FPS), engineLabel = "LSFG x2")[0].text)
        // no state yet (the host is not up): no label
        assertEquals("30 fps", HudData.render(HudSample(gameFps = 30.0), setOf(HudField.FPS), engineLabel = "LSFG x2")[0].text)
    }

    @Test
    fun `the host's status line gives its state`() {
        assertEquals(HudData.FG_GENERATING, HudData.fgState("1 generating"))
        assertEquals(HudData.FG_ON, HudData.fgState("2 on, waiting for a steady frame rate"))
        assertEquals(HudData.FG_UNAVAILABLE, HudData.fgState("-1 no Lossless.dll (the app looks in …)"))
        assertEquals(HudData.FG_OFF, HudData.fgState("0 off"))
        assertNull(HudData.fgState(null))
    }

    @Test
    fun `the frame time is hidden while the frame generation is on`() {
        val on = HudSample(gameFps = 60.0, presentedFps = 120.0, frameMs = 16.7, fgState = HudData.FG_GENERATING)
        assertEquals(listOf("LSFG x2 120 fps"), HudData.render(on, setOf(HudField.FPS, HudField.FRAME_TIME), engineLabel = "LSFG x2").map { it.text })
        val idle = HudSample(gameFps = 60.0, presentedFps = 60.0, frameMs = 16.7, fgState = HudData.FG_OFF)
        assertEquals(listOf("60 fps", "16.7 ms"), HudData.render(idle, setOf(HudField.FPS, HudField.FRAME_TIME), engineLabel = "LSFG x2").map { it.text })
    }

    @Test
    fun `the temperature grades good, warn and bad, and converts to Fahrenheit`() {
        assertEquals(HudRole.GOOD, HudData.tempRole(41.9f))
        assertEquals(HudRole.WARN, HudData.tempRole(42f))
        assertEquals(HudRole.WARN, HudData.tempRole(46.9f))
        assertEquals(HudRole.BAD, HudData.tempRole(47f))
        assertEquals(HudRole.PLAIN, HudData.tempRole(null))
        val sample = HudSample(tempC = 40f)
        assertEquals("40.0°C", HudData.render(sample, setOf(HudField.TEMP))[0].text)
        assertEquals("104.0°F", HudData.render(sample, setOf(HudField.TEMP), fahrenheit = true)[0].text)
    }

    @Test
    fun `only the temperature beside a usage reading is color graded`() {
        val sample = HudSample(cpuPercent = 42f, cpuTempC = 95f, gpuPercent = 64f, gpuTempC = 61f)
        val lines = HudData.render(sample, setOf(HudField.CPU, HudField.GPU))
        assertEquals(listOf("CPU 42% 95.0°C", "GPU 64% 61.0°C"), lines.map { it.text })
        assertEquals(HudRole.PLAIN, lines[0].parts!![0].role)    // the percentage stays neutral
        assertEquals(HudRole.BAD, lines[0].parts!![1].role)     // only the hot CPU reading is red
        assertEquals(HudRole.PLAIN, lines[1].parts!![0].role)
        assertEquals(HudRole.GOOD, lines[1].parts!![1].role)
        val fahrenheit = HudData.render(sample, setOf(HudField.CPU), fahrenheit = true)
        assertEquals("CPU 42% 203.0°F", fahrenheit[0].text)
    }

    @Test
    fun `thermal zones are selected and normalized without Android`() {
        assertEquals(36.9f, ThermalReadings.normalizeC(36900f)!!, 0.01f)
        assertEquals(36.9f, ThermalReadings.normalizeC(369f)!!, 0.01f)
        assertEquals(36f, ThermalReadings.normalizeC(36f)!!, 0.01f)
        assertNull(ThermalReadings.normalizeC(0f))
        val zones = sequenceOf(
            "cpu-1-0-0" to 101000f, "cpuss-1-0" to 81000f,
            "pmih010x_lite_tz" to 47000f, "gpuss-0" to 61000f,
        )
        assertEquals(101f, ThermalReadings.hottest(zones, ThermalReadings::isCpuZone)!!, 0.01f)
        assertEquals(61f, ThermalReadings.hottest(
            sequenceOf("cpu-1-0-0" to 101000f, "gpuss-0" to 61000f), ThermalReadings::isGpuZone,
        )!!, 0.01f)
    }

    @Test
    fun `the charging battery shows a marker, not watts`() {
        val charging = HudSample(powerW = 3.2f, capacity = 80, charging = true)
        val line = HudData.render(charging, setOf(HudField.POWER), chargingText = "Charging")[0]
        assertEquals("Charging 80%", line.text)
        assertEquals(HudRole.ACCENT, line.role)
        val running = HudSample(powerW = 6.2f, capacity = 80)
        assertEquals("6.2 W 80%", HudData.render(running, setOf(HudField.POWER))[0].text)
    }

    @Test
    fun `a reading the device does not offer shows a placeholder, not a made-up number`() {
        val lines = HudData.render(HudSample(), setOf(HudField.FPS, HudField.CPU, HudField.GPU, HudField.APP_RAM, HudField.SYS_RAM, HudField.TEMP))
        assertEquals(listOf("—", "CPU —", "GPU —", "RAM —", "MEM —", "—"), lines.map { it.text })
    }

    @Test
    fun `the fields survive a round trip through the preferences`() {
        val fields = setOf(HudField.FPS, HudField.GPU, HudField.POWER)
        assertEquals(fields, HudField.of(HudField.keys(fields).split(",")))
        assertTrue(HudField.of(listOf("NOPE")).isEmpty())
    }

    @Test
    fun `a named driver is marked as unloaded when the loader is missing`() {
        val dir = Files.createTempDirectory("hud-loader")
        try {
            assertFalse(loaderPresent(dir.toFile().absolutePath))
            assertFalse(loaderPresent(null))
            assertEquals("Turnip (NOT LOADED: device driver)", driverWarning("Turnip", false))
            Files.write(dir.resolve("libadrenotools.so"), byteArrayOf(1))
            assertTrue(loaderPresent(dir.toFile().absolutePath))
            assertEquals("Turnip", driverWarning("Turnip", true))
        } finally {
            Files.deleteIfExists(dir.resolve("libadrenotools.so"))
            Files.deleteIfExists(dir)
        }
    }
}
