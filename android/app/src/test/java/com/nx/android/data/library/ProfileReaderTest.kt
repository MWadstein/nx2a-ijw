package com.nx.android.data.library

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Keys in a profile: graphics API, multiplayer, device requirements, and working status. */
class ProfileReaderTest {

    @Test
    fun `the keys are read from the profile's own rows`() {
        val p = parseProfile(
            """
            # Football Manager 26 Touch on Android
            status	playable
            graphics	gl
            lan	1
            requires	bcn
            """.trimIndent(),
        )
        assertEquals("playable", p.status)
        assertEquals("gl", p.graphics)
        assertTrue(p.lan)
        assertEquals(listOf("bcn"), p.requires)
    }

    @Test
    fun `a profile without the new keys says nothing`() {
        val p = parseProfile("status\twip\ntested\t1.0 Pixel\n")
        assertEquals("wip", p.status)
        assertEquals("", p.graphics)
        assertFalse(p.lan)
        assertEquals(emptyList<String>(), p.requires)
    }

    @Test
    fun `the profile folder is the upper case title id`() {
        val dir = File.createTempFile("nx2a_profiles", "")
        dir.delete(); dir.mkdirs()
        try {
            val d = File(dir, "01001300232F4000"); d.mkdirs()
            File(d, "android.tsv").writeText("status\tplayable\ngraphics\tnvn\n")
            assertTrue(profileFile(dir, "01001300232F4000")?.isFile == true)
            assertTrue(profileFile(dir, "01001300232f4000")?.isFile == true)   // Lowercase is accepted too
            assertEquals(null, profileFile(dir, "0100000000000000"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `lan is only yes when it says one`() {
        assertFalse(parseProfile("lan\t0\n").lan)
        assertFalse(parseProfile("lan\n").lan)
        assertTrue(parseProfile("lan\t1\n").lan)
    }
}
