package com.nx.android.data.library

import com.nx.android.domain.GameCleanup
import java.io.File

/** File-system execution for a previously reviewed cleanup plan. */
object GameCleanupFiles {
    /**
     * Delete them.
     *
     * Do not measure their size: a workspace can be several GB with hundreds of thousands of files; walking the tree takes several seconds and freezes the dialog. The space is reclaimed as soon as they are deleted,
     * and the player wants "delete everything," not "report a count first."
     */
    fun delete(plan: GameCleanup.Plan): GameCleanup.Deleted {
        val failed = ArrayList<File>()
        for (t in plan.targets) {
            val gone = try { !t.file.exists() || t.file.deleteRecursively() } catch (e: Exception) { false }
            if (!gone) failed += t.file
        }
        return GameCleanup.Deleted(failed, plan.workspaceKnown)
    }
}
