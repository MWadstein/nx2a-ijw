package com.nx.android.data

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Profile-pack freshness: something in this version's profile pack that is missing from the player's copy—prompt them to import it; say nothing if the player already has it,
 * or if the game does not exist at all.
 */
class ProfilesPackTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val tid = "0100000000010000"

    private fun pack() = ProfilesPack(setOf(tid), folder.root)

    @Test
    fun `the package has the game and the player's layer does not - the player's package is older`() {
        assertTrue(pack().stale(tid))
    }

    @Test
    fun `the player's layer has the game - nothing to say`() {
        File(folder.root, tid).mkdirs()
        assertFalse(pack().stale(tid))
    }

    @Test
    fun `a game the package does not have is not stale`() {
        assertFalse(pack().stale("01000FFFFFFFF000"))
    }

    @Test
    fun `no game read yet is not stale`() {
        assertFalse(pack().stale(""))
    }
}