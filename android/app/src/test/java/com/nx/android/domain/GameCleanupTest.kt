package com.nx.android.domain

import com.nx.android.data.library.GameCleanupFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Delete a game's build data: data pack, workspace, and partial pack; the game's source files belong to the player and are left untouched. */
class GameCleanupTest {

    private fun tmpDir(): File = File.createTempFile("nx2a-clean", "").let { f -> f.delete(); f.mkdirs(); f }

    /** A fake private directory: ports/ and work/. */
    private class Tree {
        val root = File.createTempFile("nx2a-clean", "").let { f -> f.delete(); f.mkdirs(); f }
        val ports = File(root, "ports").apply { mkdirs() }
        val work = File(root, "work").apply { mkdirs() }

        fun pack(name: String): File = File(ports, name).apply { mkdirs() }
        fun workspace(titleId: String): File = File(work, "${titleId}_build").apply { mkdirs() }
        fun file(dir: File, name: String, bytes: Int): File = File(dir, name).apply { writeBytes(ByteArray(bytes)) }
    }

    @Test
    fun `the plan holds the pack, the workspace and the half-made packs`() {
        val t = Tree()
        val pack = t.pack("Game-data")
        val ws = t.workspace("0100000000010000")
        val partial = t.pack("Other-data.partial")

        val plan = GameCleanup.plan("0100000000010000", listOf(pack), ws, listOf(partial))

        assertEquals(3, plan.targets.size)
        assertTrue(plan.workspaceKnown)
        assertTrue(plan.targets.any { it.kind == GameCleanup.Kind.PACK })
        assertTrue(plan.targets.any { it.kind == GameCleanup.Kind.WORKSPACE })
        assertTrue(plan.targets.any { it.kind == GameCleanup.Kind.PARTIAL })
        assertTrue(ws.exists() && partial.exists())   // The plan is only a plan; nothing has been deleted yet.
    }

    @Test
    fun `deleting takes the three away and leaves the game's own file alone`() {
        val t = Tree()
        val game = File(t.root, "Game [0100000000010000].nsp").apply { writeText("NSP") }
        val pack = t.pack("Game-data")
        val ws = t.workspace("0100000000010000")
        val partial = t.pack("Game-data.partial")
        t.file(pack, "romfs.bin", 1024)

        val plan = GameCleanup.plan("0100000000010000", listOf(pack), ws, listOf(partial))
        val result = GameCleanupFiles.delete(plan)

        assertTrue(result.failed.isEmpty())
        assertFalse(pack.exists())
        assertFalse(ws.exists())
        assertFalse(partial.exists())
        assertTrue(game.exists())        // The source files belong to the player; leave them alone
    }

    @Test
    fun `a build in flight keeps its half-made pack`() {
        val t = Tree()
        val partial = t.pack("Game-data.partial")
        val pack = t.pack("Game-data")

        val plan = GameCleanup.plan("0100000000010000", listOf(pack), null, emptyList())
        GameCleanupFiles.delete(plan)

        assertTrue(partial.exists())    // Another build is writing to it, cannot delete
        assertFalse(pack.exists())
    }

    /** Clear build cache: the data pack is not in the manifest (leave it alone); the game still plays */
    @Test
    fun `clearing the cache leaves the data pack alone`() {
        val t = Tree()
        val pack = t.pack("Game-data")
        val ws = t.workspace("0100000000010000")
        val partial = t.pack("Game-data.partial")

        val plan = GameCleanup.plan("0100000000010000", emptyList(), ws, listOf(partial))
        assertFalse(plan.targets.any { it.kind == GameCleanup.Kind.PACK })
        GameCleanupFiles.delete(plan)

        assertTrue(pack.exists())       // Data packs and saves are left untouched
        assertFalse(ws.exists())
        assertFalse(partial.exists())
    }

    @Test
    fun `a file name without a title ID leaves the workspace unknown`() {
        val t = Tree()
        val plan = GameCleanup.plan(null, emptyList(), null, emptyList())
        assertFalse(plan.workspaceKnown)
        assertTrue(plan.targets.isEmpty())
    }

    @Test
    fun `the workspace is the folder of the title ID`() {
        val t = Tree()
        assertEquals(File(t.work, "0100000000010000_build"),
                     GameCleanup.workspaceOf("0100000000010000", t.work))
        assertEquals(null, GameCleanup.workspaceOf(null, t.work))
    }

    /** Multiple volumes: delete private and on-card packs together, and also clear the half-finished leftovers from an interrupted move on the card */
    @Test
    fun `the packs on every volume go with the game`() {
        val t = Tree()
        val card = File(t.root, "card/ports").apply { mkdirs() }
        val private = t.pack("Game-data")
        val onCard = File(card, "Game-data").apply { mkdirs() }
        val cardPartial = File(card, "Game-data.partial").apply { mkdirs() }

        val plan = GameCleanup.plan("0100000000010000", listOf(private, onCard), null, listOf(cardPartial))
        assertEquals(3, plan.targets.size)      // Two packs + a half-finished leftover on the card
        GameCleanupFiles.delete(plan)

        assertFalse(private.exists())
        assertFalse(onCard.exists())
        assertFalse(cardPartial.exists())
    }

    /** The pack's RomFS lives in the workspace: clearing the workspace alone would stop the game from running, so the plan must carry that fact */
    @Test
    fun `the plan says when the work folder holds the game's files`() {
        val t = Tree()
        val ws = t.workspace("0100000000010000")

        val used = GameCleanup.plan("0100000000010000", emptyList(), ws, emptyList(), workspaceInUse = true)
        assertTrue(used.workspaceInUse)

        val own = GameCleanup.plan("0100000000010000", emptyList(), ws, emptyList())
        assertFalse(own.workspaceInUse)   // The old pack has built-in RomFS, so the workspace can be deleted freely.
    }

    /** A new pack with shared RomFS: romfs_at points into the workspace; an old pack has built-in RomFS (no romfs_at), so its workspace can be deleted freely. */
    @Test
    fun `a pack reading the work folder's romfs is told apart from an old self-contained one`() {
        val t = Tree()
        val ws = t.workspace("0100000000010000")
        val romfs = File(ws, "extract/v1/RomFS").apply { mkdirs() }

        assertTrue(GameCleanup.packReadsWorkspace(romfs.absolutePath, ws))
        assertFalse(GameCleanup.packReadsWorkspace("", ws))              // The old pack bundles its own RomFS
        assertFalse(GameCleanup.packReadsWorkspace("/elsewhere/RomFS", ws))  // Points outside the workspace
        assertFalse(GameCleanup.packReadsWorkspace(romfs.absolutePath, null)) // Workspace unknown
    }

    /** The card knows whether its pack reads RomFS from the workspace: such a card does not offer "Clear build cache" */
    @Test
    fun `a card knows when its pack shares the romfs with the work folder`() {
        val t = Tree()
        val ws = t.workspace("0100000000010000")
        val romfs = File(ws, "extract/v1/RomFS").apply { mkdirs() }
        val pack = t.pack("Game-data")

        val shared = Ported(pack, File(pack, "host/libdmplay.so"), null, "0100000000010000",
            romfsAt = romfs.absolutePath)
        assertTrue(GameEntry("0100000000010000", shared, ws, null).romfsSharedWithWorkspace)

        val own = Ported(pack, File(pack, "host/libdmplay.so"), null, "0100000000010000")
        assertFalse(GameEntry("0100000000010000", own, ws, null).romfsSharedWithWorkspace)
        assertFalse(GameEntry("0100000000010000", shared, null, null).romfsSharedWithWorkspace) // Workspace unknown
        assertFalse(GameEntry("0100000000010000", null, ws, null).romfsSharedWithWorkspace)         // No packs
    }
}
