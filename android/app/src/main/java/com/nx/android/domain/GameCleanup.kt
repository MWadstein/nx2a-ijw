package com.nx.android.domain

import java.io.File
import java.util.Locale

/**
 * Build data a game leaves on the phone: the data pack (if porting succeeded), the workspace (several GB, where the porter
 * unpacks and rewrites), a partial pack (left when packaging was interrupted), and the shared runtime copy
 * (runtimes/<title ID>, the only canonical copy; leaving it behind makes it a permanent orphan). Deleting a game means
 * deleting these—the player's own game source files are untouched.
 *
 * Pure file operations with no Android dependencies; tests run on the JVM.
 */
object GameCleanup {

    /** Result of deleting a game: deleted, rejected (building / running / moving / workspace in use), or failed */
    enum class Outcome { DONE, BUSY_PORTING, BUSY_RUNNING, BUSY_MOVING, WORKSPACE_IN_USE, FAILED }

    data class Result(
        val outcome: Outcome,
        val workspaceKnown: Boolean = true,  // Whether the workspace location is known (it is not if the filename has no title ID)
        val failed: List<File> = emptyList(),
    )

    /** Things to delete */
    enum class Kind { PACK, WORKSPACE, PARTIAL, RUNTIME }

    data class Target(val file: File, val kind: Kind)

    /**
     * A deletion plan: what to delete and whether the workspace location is known.
     *
     * [workspaceKnown] is false because the game filename has no title ID (usually renamed by the downloader),
     * so the workspace named after the title ID cannot be found—we must say so rather than pretend everything was deleted.
     *
     * [workspaceInUse] is true because the data pack reads RomFS from the workspace (it was not copied into the pack
     * during porting): deleting the workspace alone would break the game, so the whole thing must be deleted.
     */
    data class Plan(
        val targets: List<Target>,
        val workspaceKnown: Boolean,
        val workspaceInUse: Boolean = false,
    )

    /** Result after deletion: what could not be deleted */
    data class Deleted(
        val failed: List<File>,
        val workspaceKnown: Boolean,
    )

    /**
     * Things to delete for this game.
     *
     * @param titleId This game's title ID (from the filename or data-pack manifest); null = workspace location unknown
     * @param packs Completed data packs for this game (there may be one per volume: private storage or a removable card)
     * @param keepPartials Keep partial packs: another build is writing them, and deleting them would kill that build
     * @param workspaceInUse The data pack reads RomFS from the workspace: deleting the workspace alone would break the game
     */
    fun plan(titleId: String?, packs: List<File>, workspace: File?, partials: List<File>,
             workspaceInUse: Boolean = false, runtime: File? = null): Plan {
        val targets = ArrayList<Target>()
        packs.forEach { targets += Target(it, Kind.PACK) }
        workspace?.let { targets += Target(it, Kind.WORKSPACE) }
        partials.forEach { targets += Target(it, Kind.PARTIAL) }
        runtime?.let { targets += Target(it, Kind.RUNTIME) }
        return Plan(targets, workspaceKnown = titleId != null, workspaceInUse = workspaceInUse)
    }

    /** Workspace: <work>/<title ID>_build (the directory the porter creates from the title ID); without a title ID, its location is unknown */
    fun workspaceOf(titleId: String?, workRoot: File): File? {
        if (titleId.isNullOrBlank()) return null
        return File(workRoot, "${titleId.uppercase(Locale.US)}_build")
    }

    /**
     * The data pack reads RomFS from the workspace (the manifest's romfs_at points into the workspace; it was not copied
     * into the pack during porting): that directory is part of the game, and clearing the workspace alone would stop the
     * game from running.
     *
     * Older packs bundle their RomFS (no romfs_at): the workspace can be deleted freely.
     */
    fun packReadsWorkspace(romfsAt: String, workspace: File?): Boolean {
        if (romfsAt.isEmpty() || workspace == null) return false
        return File(romfsAt).toPath().startsWith(workspace.toPath())
    }


}
