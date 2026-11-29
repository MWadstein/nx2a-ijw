package com.nx.android.game.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

/** Three GPU overclocking tiers: off, always maximum, and boost only when frames drop; treat an unrecognized value as "off" */
class GpuTurboTest {

    @Test
    fun `the host's three modes`() {
        assertEquals(listOf("0", "1", "auto"), GpuTurbo.MODES)
    }

    @Test
    fun `the two live modes stand`() {
        assertEquals(GpuTurbo.ON, GpuTurbo.normalize("1"))
        assertEquals(GpuTurbo.AUTO, GpuTurbo.normalize("auto"))
    }

    @Test
    fun `anything else is off`() {
        assertEquals(GpuTurbo.OFF, GpuTurbo.normalize(null))
        assertEquals(GpuTurbo.OFF, GpuTurbo.normalize("0"))
        assertEquals(GpuTurbo.OFF, GpuTurbo.normalize("junk"))
    }
}
