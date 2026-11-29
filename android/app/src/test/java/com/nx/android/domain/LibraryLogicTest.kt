package com.nx.android.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The card's status: the running build, the data pack (a pack is a finished game), and what is left of a failed build */
class LibraryLogicTest {

    @Test
    fun `runtime update marks its pack as building without a source association`() {
        val pack = port(hostExists = true)
        assertEquals(GameStatus.PORTING, LibraryLogic.statusOf(entry(pack = pack), true, pack.pack.absolutePath, 0))
    }

    @Test
    fun `runtime updates block deletion and movement of their pack without source files`() {
        val path = "/ports/Game-data"
        assertEquals(GameCleanup.Outcome.BUSY_PORTING,
            LibraryLogic.removalBlocked(true, path, null, "0100000000010000", packPath = path))
        assertEquals(GameCleanup.Outcome.BUSY_PORTING,
            LibraryLogic.moveBlocked(true, path, null, "0100000000010000", false, packPath = path))
    }

    private fun tmpDir(): File = File.createTempFile("nx2a-port", "").let { f -> f.delete(); f.mkdirs(); f }

    private fun port(hostExists: Boolean): Ported {
        val pack = tmpDir()
        File(pack, "host").mkdirs()
        val host = File(pack, "host/libdmplay.so")
        if (hostExists) host.writeText("ELF")
        return Ported(pack, host, null, "0100000000010000", "Hades II", playerApiRevision = PlayerApiRevision.CURRENT)
    }

    private fun entry(pack: Ported? = null, work: File? = null, source: String? = null) =
        GameEntry("0100000000010000", pack, work, source)

    private fun packWith(name: String, runnable: Boolean): Ported {
        val p = port(hostExists = runnable)
        return p.copy(playerApiRevision = if (runnable) PlayerApiRevision.CURRENT else 0, name = name)
    }

    @Test
    fun `a finished port (pack and host together) makes the game done`() {
        assertEquals(GameStatus.DONE,
                     LibraryLogic.statusOf(entry(pack = port(hostExists = true)),
                                          portRunning = false, portGameFile = "", workStartedAt = 0L))
    }

    /** Source-file presence does not matter: running needs only the data pack */
    @Test
    fun `the game is done whether its source file is there or not`() {
        assertEquals(GameStatus.DONE,
                     LibraryLogic.statusOf(entry(pack = port(hostExists = true), source = "/sdcard/Games/Game.nsp"),
                                          portRunning = false, portGameFile = "", workStartedAt = 0L))
        assertEquals(GameStatus.DONE,
                     LibraryLogic.statusOf(entry(pack = port(hostExists = true), source = null),
                                          portRunning = false, portGameFile = "", workStartedAt = 0L))
    }

    /** The pack exists but the host is gone: the card still says "Playable"—the game page's Loading step restores the runtime */
    @Test
    fun `a pack whose host went away is still done`() {
        assertEquals(GameStatus.DONE,
                     LibraryLogic.statusOf(entry(pack = port(hostExists = false)),
                                          portRunning = false, portGameFile = "", workStartedAt = 0L))
    }

    /** A pack with an outdated runtime (interface version mismatch) is also "Playable": the game page handles that step itself */
    @Test
    fun `a pack with an outdated runtime is still done`() {
        val stale = port(hostExists = true).copy(playerApiRevision = 0)
        assertTrue(stale.needsRuntimeUpdate)
        assertEquals(GameStatus.DONE,
                     LibraryLogic.statusOf(entry(pack = stale),
                                          portRunning = false, portGameFile = "", workStartedAt = 0L))
    }

    @Test
    fun `a missing or different player interface revision requires a runtime update`() {
        val current = port(hostExists = true)
        assertTrue(current.runnable)
        assertTrue(current.copy(playerApiRevision = 0).needsRuntimeUpdate)
        assertTrue(current.copy(playerApiRevision = PlayerApiRevision.CURRENT + 1).needsRuntimeUpdate)
    }

    /** The game currently being built: Building */
    @Test
    fun `the game that is being built now is porting`() {
        val path = "/sdcard/Games/Game.nsp"
        assertEquals(GameStatus.PORTING,
                     LibraryLogic.statusOf(entry(work = tmpDir(), source = path),
                                          portRunning = true, portGameFile = path, workStartedAt = 0L))
    }

    /** The first build has no memory of a source file yet: a workspace being written is the evidence */
    @Test
    fun `the workspace being written means the build is running`() {
        val work = tmpDir()
        val started = System.currentTimeMillis() - 1000
        work.setLastModified(System.currentTimeMillis())
        assertEquals(GameStatus.PORTING,
                     LibraryLogic.statusOf(entry(work = work),
                                          portRunning = true, portGameFile = "/sdcard/Games/Game.nsp",
                                          workStartedAt = started))
    }

    /** Source-file presence does not change the card status: no pack means not ported. */
    @Test
    fun `a game without a pack is not ported whether source exists or not`() {
        val source = File.createTempFile("nx2a-source", ".xci").apply { writeText("x") }
        assertEquals(GameStatus.NOT_PORTED,
                     LibraryLogic.statusOf(entry(work = tmpDir(), source = source.absolutePath),
                                          portRunning = false, portGameFile = "", workStartedAt = 0L))
        assertEquals(GameStatus.NOT_PORTED,
                     LibraryLogic.statusOf(entry(work = tmpDir(), source = "/sdcard/Games/Game.nsp"),
                                          portRunning = false, portGameFile = "", workStartedAt = 0L))
        source.delete()
    }

    /** A rebuild failed but the old pack remains: the game is still playable */
    @Test
    fun `a finished port wins over a failed build`() {
        assertEquals(GameStatus.DONE,
                     LibraryLogic.statusOf(entry(pack = port(hostExists = true), work = tmpDir()),
                                          portRunning = false, portGameFile = "", workStartedAt = 0L))
    }

    /** A game being built is always Building */
    @Test
    fun `the running build wins over everything else`() {
        assertEquals(GameStatus.PORTING,
                     LibraryLogic.statusOf(entry(pack = port(hostExists = true), source = "/sdcard/Games/Game.nsp"),
                                          portRunning = true, portGameFile = "/sdcard/Games/Game.nsp",
                                          workStartedAt = 0L))
    }

    /** Merge: a pack and workspace with the same title ID become one card */
    @Test
    fun `a pack and a workspace of the same game make one card`() {
        val pack = port(hostExists = true)
        val work = tmpDir()
        val cards = LibraryLogic.merge(
            mapOf("0100000000010000" to pack),
            mapOf("0100000000010000" to work),
            mapOf("0100000000010000" to "/sdcard/Games/Game.nsp"),
        )
        assertEquals(1, cards.size)
        val card = cards[0]
        assertEquals("0100000000010000", card.titleId)
        assertEquals(pack.pack, card.pack!!.pack)
        assertEquals(work, card.work)
        assertEquals("/sdcard/Games/Game.nsp", card.sourcePath)
    }

    /** Workspace only (build failed or pack deleted): it still gets a card */
    @Test
    fun `a game with only a workspace still has a card`() {
        val work = tmpDir()
        val cards = LibraryLogic.merge(mapOf(), mapOf("0100000000010000" to work), mapOf())
        assertEquals(1, cards.size)
        assertNull(cards[0].pack)
        assertEquals(work, cards[0].work)
    }

    /** Nothing at all: no card in the library */
    @Test
    fun `nothing on the disk means no card`() {
        assertTrue(LibraryLogic.merge(mapOf(), mapOf(), mapOf()).isEmpty())
    }

    @Test
    fun `a runnable card pack wins over an incomplete internal candidate`() {
        val card = packWith("Card", runnable = true)
        val internal = packWith("Internal partial", runnable = false)
        val selected = LibraryLogic.preferPack(card, currentInternal = false, internal, candidateInternal = true)
        assertEquals(card.pack, selected.first.pack)
        assertTrue(selected.first.runnable)
        val internalRunnable = packWith("Internal", runnable = true)
        assertEquals(internalRunnable.pack,
            LibraryLogic.preferPack(card, false, internalRunnable, true).first.pack)
    }

    /** Two packs with the same title ID: the official profile (boots) wins over the temporary profile (experimental), regardless of scan order */
    @Test
    fun `a pack of a real profile wins over the provisional one`() {
        val provisional = packWith("Provisional", runnable = true).copy(status = "experimental")
        val real = packWith("Real", runnable = true).copy(status = "boots")
        assertEquals(real.pack, LibraryLogic.preferPack(provisional, true, real, true).first.pack)
        assertEquals(real.pack, LibraryLogic.preferPack(real, true, provisional, true).first.pack)
    }

    /** When two packs tie: the newer one wins (regardless of directory-name order) */
    @Test
    fun `the newer pack wins when the two are alike`() {
        val older = packWith("A pack", runnable = true).copy(status = "boots")
        val newer = packWith("Z pack", runnable = true).copy(status = "boots")
        older.pack.setLastModified(1_000_000L)
        newer.pack.setLastModified(2_000_000L)
        assertEquals(newer.pack, LibraryLogic.preferPack(older, true, newer, true).first.pack)
        assertEquals(newer.pack, LibraryLogic.preferPack(newer, true, older, true).first.pack)
    }

    /** Handling an old pack: delete it if it has no saves; move saves over if it has saves and the new pack does not; leave both alone if both have saves */
    @Test
    fun `an older pack is removed, its saves move, and two packs with saves stay`() {
        assertEquals(OlderPackAction.REMOVE, LibraryLogic.olderPackAction(oldHasSaves = false, newHasSaves = false))
        assertEquals(OlderPackAction.MOVE_SAVES_AND_REMOVE, LibraryLogic.olderPackAction(oldHasSaves = true, newHasSaves = false))
        assertEquals(OlderPackAction.KEEP, LibraryLogic.olderPackAction(oldHasSaves = true, newHasSaves = true))
        assertEquals(OlderPackAction.REMOVE, LibraryLogic.olderPackAction(oldHasSaves = false, newHasSaves = true))
    }

    /** A manifest-only empty shell is not a port: however new it is, it loses to a pack with a host (the card must show the real one) */
    @Test
    fun `a pack without a host never wins over the port it sits beside`() {
        val port = port(hostExists = true).copy(playerApiRevision = 0, name = "Real")   // Has a host, but the frontend is outdated
        val stub = packWith("Stub", runnable = false)                                   // Manifest only, no host
        stub.pack.setLastModified(2_000_000L)
        port.pack.setLastModified(1_000_000L)
        assertEquals(port.pack, LibraryLogic.preferPack(port, true, stub, true).first.pack)
        assertEquals(port.pack, LibraryLogic.preferPack(stub, true, port, true).first.pack)
    }

    @Test
    fun `a remembered source path supplies the label even when the file is gone`() {
        val card = entry(source = "/sdcard/Games/Hades II [0100000000010000].nsp")
        assertEquals("Hades II", card.label)
    }

    @Test
    fun `a filename title claim cannot bind another game but renamed files are accepted`() {
        assertTrue(LibraryLogic.sourceMatchesTitle("Game [0100000000010000].nsp", "0100000000010000"))
        assertTrue(!LibraryLogic.sourceMatchesTitle("Other [0100000000020000].nsp", "0100000000010000"))
        assertTrue(LibraryLogic.sourceMatchesTitle("downloaded-game.nsp", "0100000000010000"))
    }

    /** A game being built cannot be deleted; other games can (no game is running while the library page is visible anyway) */
    @Test
    fun `a game that is being ported cannot be deleted`() {
        val path = "/sdcard/Games/Game.nsp"
        assertEquals(GameCleanup.Outcome.BUSY_PORTING,
                     LibraryLogic.removalBlocked(portRunning = true, portGameFile = path, gamePath = path,
                                                titleId = "0100000000010000"))
        // Another game is building: this game can still be deleted
        assertEquals(null,
                     LibraryLogic.removalBlocked(portRunning = true, portGameFile = "/sdcard/Games/Other.nsp",
                                                gamePath = path, titleId = "0100000000010000"))
        // Nothing is running: it can be deleted
        assertEquals(null,
                     LibraryLogic.removalBlocked(portRunning = false, portGameFile = "", gamePath = path,
                                                titleId = "0100000000010000"))
    }

    /**
     * The gate's two decision layers (resolution happens outside): no game running in the ledger → launch; the running game is
     * this one → bring it to the foreground; a different game is running (including a cold start whose ledger lost its identity)
     * → refuse. Process state does not enter the decision: the ledger is its only source of truth.
     */
    @Test
    fun `the gate starts a game when nothing runs`() {
        assertEquals(LaunchDecision.START,
                     LibraryLogic.launchDecision(running = false, runningTitleId = "",
                                                requestedTitleId = "0100000000010000"))
    }

    @Test
    fun `the gate brings the running game back when it is the one asked for`() {
        assertEquals(LaunchDecision.RESUME,
                     LibraryLogic.launchDecision(running = true, runningTitleId = "0100000000010000",
                                                requestedTitleId = "0100000000010000"))
        // Title IDs are case-insensitive: a card and a package manifest count as the same game regardless of how the ID is written
        assertEquals(LaunchDecision.RESUME,
                     LibraryLogic.launchDecision(running = true, runningTitleId = "0100000000010000",
                                                requestedTitleId = "0100000000010000".lowercase()))
    }

    @Test
    fun `the gate refuses another game while one is running`() {
        assertEquals(LaunchDecision.REFUSE,
                     LibraryLogic.launchDecision(running = true, runningTitleId = "0100000000020000",
                                                requestedTitleId = "0100000000010000"))
    }

    @Test
    fun `a running game without a known identity refuses like any other game`() {
        // Cold start did not restore an identity (the player just upgraded the app): treat every launch request as "another game is running"
        assertEquals(LaunchDecision.REFUSE,
                     LibraryLogic.launchDecision(running = true, runningTitleId = "",
                                                requestedTitleId = "0100000000010000"))
    }

    /** Moving: a game being built or moved cannot be moved */
    @Test
    fun `a pack cannot be moved while the game is busy`() {
        val path = "/games/Game [0100000000010000].nsp"
        assertEquals(GameCleanup.Outcome.BUSY_MOVING,
                     LibraryLogic.moveBlocked(portRunning = false, portGameFile = "", gamePath = path,
                                              titleId = "0100000000010000", moving = true))
        assertEquals(GameCleanup.Outcome.BUSY_PORTING,
                     LibraryLogic.moveBlocked(portRunning = true, portGameFile = path, gamePath = path,
                                              titleId = "0100000000010000", moving = false))
        assertNull(
            LibraryLogic.moveBlocked(portRunning = false, portGameFile = "", gamePath = path,
                                     titleId = "0100000000010000", moving = false))
    }
}
