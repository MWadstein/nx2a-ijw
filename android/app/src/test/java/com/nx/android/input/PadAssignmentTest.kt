package com.nx.android.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Who plays whom: which controller is which player in this game.
 *
 * Player 1 is always the phone (touchscreen virtual buttons + motion controls), with controllers connected to it;
 * the default is "Auto"—all unassigned controllers belong to it (as today: both controllers work in a single-player game).
 * Once one is locked to a player, the others are idle.
 */
class PadAssignmentTest {

    private val a = "device:aaaa"
    private val b = "device:bbbb"
    private val c = "device:cccc"

    @Test
    fun `by default every controller plays player 1`() {
        val assignment = PadAssignment()
        assertEquals(0, assignment.playerOf(a))
        assertEquals(0, assignment.playerOf(b))
        assertEquals(0, assignment.playerOf(c))
    }

    @Test
    fun `the assigned controller plays its player and the rest stay with player 1`() {
        val assignment = PadAssignment().assign(1, b)
        assertEquals(1, assignment.playerOf(b))
        assertEquals(0, assignment.playerOf(a))
        assertEquals(0, assignment.playerOf(c))
    }

    @Test
    fun `a controller plays one player only, it moves when it is assigned elsewhere`() {
        val assignment = PadAssignment().assign(1, b).assign(2, b)
        assertEquals(2, assignment.playerOf(b))
        assertEquals("", assignment.p1)
        assertEquals("", assignment.p2)
    }

    @Test
    fun `locking player 1 to one controller sets the others aside`() {
        val assignment = PadAssignment().assign(0, a)
        assertEquals(0, assignment.playerOf(a))
        assertEquals(-1, assignment.playerOf(b))
        assertEquals(-1, assignment.playerOf(c))
    }

    @Test
    fun `a locked player 1 does not take a controller another player has`() {
        val assignment = PadAssignment().assign(1, b).assign(0, a)
        assertEquals(0, assignment.playerOf(a))
        assertEquals(1, assignment.playerOf(b))
        assertEquals(-1, assignment.playerOf(c))
    }

    @Test
    fun `clearing a player gives its controller back to player 1`() {
        val assignment = PadAssignment().assign(1, b).assign(1, "")
        assertEquals(0, assignment.playerOf(b))
    }

    @Test
    fun `player 1 is taken while a controller in use plays it`() {
        // Auto: every unassigned controller counts as player 1 → the touchscreen virtual buttons yield
        assertTrue(PadAssignment().player1Taken(listOf(a)))
        // After assigning a controller to player 2, player 1 is free → the virtual buttons return (they are player 1's controller)
        assertFalse(PadAssignment().assign(1, a).player1Taken(listOf(a)))
        // Lock player 1 to another controller: this one is idle and no longer occupies player 1
        assertFalse(PadAssignment().assign(0, b).player1Taken(listOf(a)))
        // Both are active: the player-1 controller occupies the slot
        assertTrue(PadAssignment().assign(1, b).player1Taken(listOf(a, b)))
        // No active controllers: player 1 is free
        assertFalse(PadAssignment().player1Taken(emptyList()))
    }
}
