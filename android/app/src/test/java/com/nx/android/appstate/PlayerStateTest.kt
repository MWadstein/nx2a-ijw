package com.nx.android.appstate

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The player's gate: process presence is a fact queried once at click time (no polling, no caching), while identity
 * (title ID and name) is the memory of "who was last launched", stored in preferences for use by the gate after a cold start.
 * Only the identity read/write round trip is tested here—the gate's decision table is in LibraryLogicTest.
 */
class PlayerStateTest {

    @Test
    fun `the launched identity is read back`() {
        val p = PlayerState(MemoryIdentityStore())
        p.markLaunched("0100000000010000", "Hades II")
        assertEquals("0100000000010000", p.currentTitleId())
        assertEquals("Hades II", p.currentName())
    }

    @Test
    fun `a door without a launch answers empty`() {
        val p = PlayerState(MemoryIdentityStore())
        assertEquals("", p.currentTitleId())
        assertEquals("", p.currentName())
    }

    @Test
    fun `a new launch replaces the identity`() {
        val store = MemoryIdentityStore()
        val p = PlayerState(store)
        p.markLaunched("0100000000010000", "Hades II")
        p.markLaunched("0100000000020000", "Another game")
        assertEquals("0100000000020000", p.currentTitleId())
        assertEquals("Another game", p.currentName())
    }
}
