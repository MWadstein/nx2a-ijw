package com.nx.android.domain

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** An imported pack is identified by its own path: the same game can have two, each running on its own */
class PortablePackLibraryTest {

    private fun tmpDir(): File = File.createTempFile("nx2a-imported", "").let { f -> f.delete(); f.mkdirs(); f }

    /** An imported folder: manifest + the game files inside the pack */
    private fun importedFolder(name: String = "Test Game"): File {
        val dir = tmpDir()
        File(dir, "RomFS/content").mkdirs()
        File(dir, "RomFS/content/a.bin").writeBytes(ByteArray(16))
        File(dir, "nx2a-data.json").writeText(
            JSONObject().put("title_id", "0100000000010000").put("name", name).toString())
        return dir
    }

    /** A fake pack: the pack carries the game files and no host program (the runtime is built on this phone) */
    private fun fakePort(dir: File): Ported = Ported(
        pack = dir, host = File(dir, "host/libdmplay.so"), icon = null,
        titleId = "0100000000010000", name = "Test Game", hostDeclared = false)

    /** The same game: the app's own copy and an imported one side by side, neither consuming the other */
    @Test
    fun `an imported pack sits beside the pack the app made`() {
        val dir = importedFolder()
        val local = GameEntry("0100000000010000", fakePort(dir), null, "/sdcard/Games/Test.nsp")
        val imported = GameEntry("0100000000010000", fakePort(dir), null, null,
            PortablePack.Imported(dir.absolutePath, "0100000000010000", "Test Game"))

        val merged = LibraryLogic.merge(
            mapOf("0100000000010000" to local.pack!!), emptyMap(), emptyMap(), listOf(imported))

        assertEquals(2, merged.size)
        assertEquals(2, merged.map { it.key }.distinct().size)   // Two identities
        assertTrue(merged.any { it.isImported })
        assertTrue(merged.any { !it.isImported })
        assertNotEquals(merged[0].key, merged[1].key)
    }

    /** An imported pack: the runtime is built by this phone itself, and the game runs the first time */
    @Test
    fun `an imported pack with its files inside is a finished game`() {
        val dir = importedFolder()
        val entry = GameEntry("0100000000010000", fakePort(dir), null, null,
            PortablePack.Imported(dir.absolutePath, "0100000000010000", "Test Game"))

        assertTrue(entry.romfsInside)
        assertEquals(GameStatus.DONE,
            LibraryLogic.statusOf(entry, portRunning = false, portGameFile = "", workStartedAt = 0L))
    }

    /** An unreachable imported folder (the card is not there): it is not a playable game */
    @Test
    fun `an imported pack that cannot be reached is not a finished game`() {
        val entry = GameEntry("0100000000010000", null, null, null,
            PortablePack.Imported(tmpDir().absolutePath, "0100000000010000", "Test Game"))

        assertEquals(GameStatus.NOT_PORTED,
            LibraryLogic.statusOf(entry, portRunning = false, portGameFile = "", workStartedAt = 0L))
    }

    /** The name on the card: the one recorded at registration */
    @Test
    fun `an imported card carries the name it was registered with`() {
        val dir = importedFolder("Test Game")
        val entry = GameEntry("0100000000010000", null, null, null,
            PortablePack.Imported(dir.absolutePath, "0100000000010000", "Test Game"))

        assertEquals("Test Game", entry.label)
        assertEquals(dir.absolutePath, entry.key)
    }

    /**
     * An imported pack cannot be exported as a folder: it already is that folder (the player's own files),
     * and exporting again would just copy it verbatim.
     */
    @Test
    fun `an imported pack cannot be exported as a folder`() {
        val dir = importedFolder()
        val imported = GameEntry("0100000000010000", fakePort(dir), null, null,
            PortablePack.Imported(dir.absolutePath, "0100000000010000", "Test Game"))

        assertFalse(imported.exportable)
    }

    /** A port the app made itself can be exported as a folder: both the one in the private directory and the one moved to the card */
    @Test
    fun `the app's own pack can be exported as a folder`() {
        val local = GameEntry("0100000000010000", fakePort(tmpDir()), null, "/sdcard/Games/Test.nsp")
        assertTrue(local.exportable)

        val onCard = GameEntry("0100000000010000",
            fakePort(File("/storage/1234-5678/nx2android/ports/Test Game-data")), null, null)
        assertTrue(onCard.exportable)
    }
}
