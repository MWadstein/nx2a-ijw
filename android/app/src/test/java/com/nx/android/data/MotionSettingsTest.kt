package com.nx.android.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Two motion-control switches: the env line passed to the host and the runtime ctl line */
class MotionSettingsTest {

    @Test
    fun `the motion on gives the host its row`() {
        assertEquals(
            listOf("DM_MOTION=1", "DM_MOTION_RAW=0"),
            MotionKnobs(on = true, raw = false).envLines().toList(),
        )
    }

    @Test
    fun `the measured direction is a second row`() {
        assertEquals(
            listOf("DM_MOTION=1", "DM_MOTION_RAW=1"),
            MotionKnobs(on = true, raw = true).envLines().toList(),
        )
    }

    @Test
    fun `the motion off says so`() {
        assertEquals("DM_MOTION=0", MotionKnobs(on = false, raw = false).envLines()[0])
    }
}
