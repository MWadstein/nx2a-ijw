package com.nx.android.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Axis event sets and axis role inference: the array order is the contract with the host (jni's dm_java_event.axis),
 * and role inference decides which axes a pad's triggers and right stick are on (the Xbox family and the old NS convention are exactly opposite).
 */
class PadAxesTest {

    @Test
    fun `the axis array keeps the host's slot order`() {
        val slots = PadAxes.read { axis -> axis.toFloat() }
        assertEquals(PadAxes.COUNT, slots.size)
        // The first 10 slots are the old order (old hosts read only those); RX/RY are the two appended
        assertEquals(
            listOf(0f, 1f, 11f, 14f, 17f, 18f, 15f, 16f, 23f, 22f, 12f, 13f),
            slots.toList(),
        )
    }

    /** The stick's four axes (bidirectional, -1..1). */
    private fun stick(vararg axes: Int): List<PadAxes.Range> =
        axes.map { PadAxes.Range(it, -1f, 1f) }

    @Test
    fun `a pad with no known topology gets no roles`() {
        // Z/RZ bidirectional (the old-convention right stick), no RX/RY: NS controllers and the legacy Android convention
        val roles = PadAxes.rolesOf(stick(0, 1, 11, 14))
        assertEquals(PadAxes.Roles(), roles)
    }

    @Test
    fun `a pad whose triggers live on Z RZ gets the ztrig role`() {
        // Xbox family: Z/RZ unidirectional (0..1), the right stick is on RX/RY
        val roles = PadAxes.rolesOf(listOf(
            PadAxes.Range(0, -1f, 1f), PadAxes.Range(1, -1f, 1f),
            PadAxes.Range(11, 0f, 1f), PadAxes.Range(14, 0f, 1f),
            PadAxes.Range(12, -1f, 1f), PadAxes.Range(13, -1f, 1f),
        ))
        assertTrue(roles.zTrig)
        assertTrue(roles.rxStick)
    }

    @Test
    fun `a kernel range of 0 to 255 is not a trigger`() {
        // GameSir-X5 Lite: the kernel's ABS_Z/ABS_RZ are 0..255 (center 128) — that is the right stick.
        // If the framework reports it as-is, looking only at the lower bound mistakes it for a trigger (and the right stick goes missing with it).
        val roles = PadAxes.rolesOf(listOf(
            PadAxes.Range(0, 0f, 255f), PadAxes.Range(1, 0f, 255f),
            PadAxes.Range(11, 0f, 255f), PadAxes.Range(14, 0f, 255f),
        ))
        assertFalse(roles.zTrig)
        assertFalse(roles.rxStick)
    }

    @Test
    fun `rx ry present means the right stick lives there`() {
        // Both pairs present and both bidirectional (some controllers report both for compatibility): the right stick uses RX/RY, and Z/RZ is not treated as a trigger
        val roles = PadAxes.rolesOf(listOf(
            PadAxes.Range(11, -1f, 1f), PadAxes.Range(14, -1f, 1f),
            PadAxes.Range(12, -1f, 1f), PadAxes.Range(13, -1f, 1f),
        ))
        assertFalse(roles.zTrig)
        assertTrue(roles.rxStick)
    }

    @Test
    fun `ztrig without rx ry still claims the triggers`() {
        val roles = PadAxes.rolesOf(listOf(
            PadAxes.Range(0, -1f, 1f), PadAxes.Range(1, -1f, 1f),
            PadAxes.Range(11, 0f, 1f), PadAxes.Range(14, 0f, 1f),
        ))
        assertTrue(roles.zTrig)
        assertFalse(roles.rxStick)
    }

    @Test
    fun `half a trigger pair is not a trigger pair`() {
        // Only Z unidirectional and RZ bidirectional: do not claim it (both must be unidirectional)
        val roles = PadAxes.rolesOf(listOf(
            PadAxes.Range(11, 0f, 1f), PadAxes.Range(14, -1f, 1f),
            PadAxes.Range(12, -1f, 1f), PadAxes.Range(13, -1f, 1f),
        ))
        assertFalse(roles.zTrig)
        assertTrue(roles.rxStick)
    }

    @Test
    fun `a stick-only pad has no z rz at all`() {
        val roles = PadAxes.rolesOf(listOf(
            PadAxes.Range(0, -1f, 1f), PadAxes.Range(1, -1f, 1f),
            PadAxes.Range(12, -1f, 1f), PadAxes.Range(13, -1f, 1f),
            PadAxes.Range(17, 0f, 1f), PadAxes.Range(18, 0f, 1f),
        ))
        assertFalse(roles.zTrig)
        assertTrue(roles.rxStick)
    }
}
