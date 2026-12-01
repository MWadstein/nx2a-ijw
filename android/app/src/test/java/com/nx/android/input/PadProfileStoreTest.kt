package com.nx.android.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
                    face = listOf(307, 304, 305, 308),
                    calibration = PadCalibration(deadzone = 0.2f, trigger = 0.6f),
                ),
            )
            store.save(profiles)
            val loaded = store.load().profiles
            val profile = loaded["device:abc"]
            assertNotNull(profile)
            assertEquals("Xbox Controller", profile!!.name)
            assertTrue(profile.layoutConfirmed)
            assertEquals(listOf(307, 304, 305, 308), profile.face)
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
            store.save(mapOf("device:abc" to PadProfileStore.Profile(key = "device:abc", face = listOf(307, 304, 305, 308))))
            File(dir, PadProfileStore.FILE_NAME).writeText("broken")
            val result = store.load()
            assertTrue(result.recoveredFromCorruption)
            assertTrue(result.profiles["device:abc"]!!.layoutConfirmed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the four answers are what confirms a layout`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            val profile = PadProfileStore.Profile(key = "device:x", face = listOf(307, 304, 305, 308))
            store(dir).save(mapOf(profile.key to profile))
            val loaded = store(dir).load().profiles[profile.key]!!
            assertEquals(listOf(307, 304, 305, 308), loaded.face)
            assertTrue(loaded.layoutConfirmed)
            // three answers are not a layout: the question is asked again
            assertFalse(PadProfileStore.Profile(key = "device:y", face = listOf(307, 304, 305)).layoutConfirmed)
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
            val profiles = mapOf("device:x" to PadProfileStore.Profile(key = "device:x", face = listOf(307, 304, 305, 308)))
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
            assertFalse(profile.layoutConfirmed)   // It never answered the four-point question, so the question is asked once
            assertTrue(profile.face.isEmpty())
            assertEquals("", profile.name)   // No name in the profile means empty
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the four answers come back`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            val store = store(dir)
            store.save(mapOf("device:abc" to PadProfileStore.Profile(
                key = "device:abc",
                face = listOf(307, 304, 305, 308),
                faceKeys = listOf(99, 96, 97, 100),
            )))
            val profile = store.load().profiles.getValue("device:abc")
            assertEquals(listOf(307, 304, 305, 308), profile.face)
            assertEquals(listOf(99, 96, 97, 100), profile.faceKeys)
            assertTrue(profile.layoutConfirmed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a profile written before the answers still reads`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            // An old file (labels/printCoded/keyLabels) answers nothing: the question is asked again.
            val old = """{"schemaVersion":1,"pads":{"device:abc":{"name":"Pad","persistent":true,"labels":false,"layoutConfirmed":true,"printCoded":false}}}"""
            val profile = store(dir).decode(old).getValue("device:abc")
            assertFalse(profile.layoutConfirmed)
            assertTrue(profile.face.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the calibration keeps each stick and its rest position`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            val store = store(dir)
            val calibration = PadCalibration(
                deadzone = 0.1f,
                deadzoneRight = 0.35f,
                trigger = 0.6f,
                centerLeft = StickCenter(0.05f, -0.03f),
                centerRight = StickCenter(-0.02f, 0.04f),
            )
            store.save(mapOf("device:abc" to PadProfileStore.Profile(key = "device:abc", calibration = calibration)))
            val loaded = store.load().profiles.getValue("device:abc").calibration
            assertEquals(0.1f, loaded.deadzone, 0.0001f)
            assertEquals(0.35f, loaded.deadzoneRight, 0.0001f)
            assertEquals(0.05f, loaded.centerLeft!!.x, 0.0001f)
            assertEquals(-0.03f, loaded.centerLeft!!.y, 0.0001f)
            assertEquals(-0.02f, loaded.centerRight!!.x, 0.0001f)
            assertEquals(0.04f, loaded.centerRight!!.y, 0.0001f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a calibration written before the sticks were separate still reads`() {
        val dir = Files.createTempDirectory("nx2a-pad").toFile()
        try {
            val old = """{"schemaVersion":1,"pads":{"device:abc":{"name":"Pad","persistent":true,"calibration":{"deadzone":0.2,"trigger":0.6}}}}"""
            val calibration = store(dir).decode(old).getValue("device:abc").calibration
            assertEquals(0.2f, calibration.deadzone, 0.0001f)
            assertEquals(0.2f, calibration.deadzoneRight, 0.0001f)   // the right stick shares the left one's
            assertEquals(0.6f, calibration.trigger, 0.0001f)
            assertNull(calibration.centerLeft)
            assertNull(calibration.centerRight)
        } finally {
            dir.deleteRecursively()
        }
    }
}
