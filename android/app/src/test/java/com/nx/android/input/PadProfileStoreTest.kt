package com.nx.android.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Pad profiles: one per pad, stored in the app's own directory; a corrupt one is treated as absent (back to the factory mapping).
 */
class PadProfileStoreTest {

    private fun store(dir: File) = PadProfileStore(File(dir, PadProfileStore.FILE_NAME))

    @Test
    fun `a profile comes back as it went in`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            val store = store(dir)
            val profiles = mapOf(
                "device:abc" to PadProfileStore.Profile(
                    key = "device:abc",
                    name = "Xbox Controller",
                    labels = true,
                    printCoded = true,
                    calibration = PadCalibration(deadzone = 0.2f, trigger = 0.6f),
                ),
            )
            store.save(profiles)
            val loaded = store.load().profiles
            val profile = loaded["device:abc"]
            assertNotNull(profile)
            assertEquals("Xbox Controller", profile!!.name)
            assertTrue(profile.labels)
            assertTrue(profile.layoutConfirmed)
            assertTrue(profile.printCoded)
            assertEquals(0.2f, profile.calibration.deadzone, 0.0001f)
            assertEquals(0.6f, profile.calibration.trigger, 0.0001f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a broken file is a file with no profiles, not a crash`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            val file = File(dir, PadProfileStore.FILE_NAME)
            file.parentFile?.mkdirs()
            file.writeText("{ this is not json")
            val result = store(dir).load()
            assertTrue(result.profiles.isEmpty())
            assertTrue(result.recoveredFromCorruption)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the backup is used when the file is broken`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            val store = store(dir)
            store.save(mapOf("device:abc" to PadProfileStore.Profile(key = "device:abc", labels = true)))
            File(dir, PadProfileStore.FILE_NAME).writeText("broken")
            val result = store.load()
            assertTrue(result.recoveredFromCorruption)
            assertTrue(result.profiles["device:abc"]!!.labels)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an explicit positional confirmation is stored`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            val profile = PadProfileStore.Profile(key = "device:x", labels = false, layoutConfirmed = true)
            store(dir).save(mapOf(profile.key to profile))
            val loaded = store(dir).load().profiles[profile.key]!!
            assertFalse(loaded.labels)
            assertTrue(loaded.layoutConfirmed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an old positional profile still asks once`() {
        val raw = """{"schemaVersion":1,"pads":{"device:x":{"labels":false}}}"""
        val profile = store(Files.createTempDirectory("nx2a-pad").toFile()).decode(raw)["device:x"]!!
        assertFalse(profile.layoutConfirmed)
    }

    @Test
    fun `a failed write reports failure instead of pretending the profile was saved`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            val file = File(dir, PadProfileStore.FILE_NAME)
            assertTrue(file.mkdirs())   // a directory where the JSON file belongs makes writeText fail
            val profiles = mapOf("device:x" to PadProfileStore.Profile(key = "device:x", labels = true))
            assertFalse(store(dir).save(profiles))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an old profile with bindings still reads`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            val store = store(dir)
            // Old profiles stored per-key bindings (there is no per-key remapping now): they read fine, the bindings just do not count
            val raw = """{"schemaVersion":1,"pads":{"device:x":{"labels":true,
                "bindings":{"scan:305":"a","nonsense":"a"},
                "disabled":["scan:314"]}}}"""
            val profiles = store.decode(raw)
            val profile = profiles["device:x"]!!
            assertTrue(profile.labels)
            assertTrue(profile.layoutConfirmed)   // An old profile chose by-label, treated as already confirmed
            assertFalse(profile.printCoded)   // An old profile has no such bit: positional reporting (which is what the vast majority of pads do)
            assertEquals("", profile.name)   // No name in the profile means empty
        } finally {
            dir.deleteRecursively()
        }
    }
}
