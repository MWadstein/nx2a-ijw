package com.nx.android.data.library

import com.nx.android.domain.LibraryLogic
import com.nx.android.domain.OlderPackAction
import java.io.File

/**
 * Two packages for the same game and title ID: the package name is taken from the profile's ipa key, and the game was first built with a temporary profile
 * (the package name changes with the profile's ipa), then switched to the official profile, leaving the old package behind. The library shows only one package (merged by title ID),
 * so the old one is invisible to the player; deletion is also by title ID and would remove both. Therefore, once the new package is on disk,
 * clean up the old package: delete it directly if it has no saves, or move its saves into the new package first. If both have saves, leave both alone—
 * the player's data must not be silently destroyed.
 */
object OlderPackCleanup {

    /**
     * Once the new package is on disk, clean up old packages with the same title ID. -> Every message shown to the player.
     *
     * An old package counts regardless of which volume it is on (when the player moves a package to a card, the old and new packages may be on different volumes).
     */
    fun removeOlderPacks(newPack: File, portsDirs: List<File>): List<String> {
        val out = ArrayList<String>()
        val titleId = LibraryFileScanner.manifestTitleId(newPack) ?: return out
        val newSaves = savesIn(newPack)
        val seen = HashSet<String>()
        for (dir in portsDirs) {
            for (old in dir.listFiles() ?: emptyArray()) {
                if (!old.isDirectory || old.name == newPack.name) continue
                val key = old.absolutePath
                if (!seen.add(key)) continue
                val oldTitle = LibraryFileScanner.manifestTitleId(old) ?: continue   // not a pack (no manifest): leave it alone
                if (!oldTitle.equals(titleId, ignoreCase = true)) continue   // another game (a regional release has its own title ID)
                when (LibraryLogic.olderPackAction(savesIn(old), newSaves)) {
                    OlderPackAction.KEEP ->
                        out.add("the older pack of this game (${old.name}) holds saves as well: delete it by hand if you do not want it")
                    OlderPackAction.MOVE_SAVES_AND_REMOVE -> {
                        if (!moveSaves(old, newPack)) {   // the saves did not move: the old pack stays
                            out.add("the saves of the older pack of this game (${old.name}) could not be moved: it stays")
                            continue
                        }
                        out.add("the saves of the older pack of this game (${old.name}) moved to the new pack")
                        if (delete(old)) out.add("removed the older pack of this game: ${old.name}")
                    }
                    OlderPackAction.REMOVE ->
                        if (delete(old)) out.add("removed the older pack of this game: ${old.name}")
                }
            }
        }
        return out
    }

    /** The pack's saves (the folder the save manager looks in): a pack without one has nothing to keep */
    private fun savesIn(pack: File): Boolean {
        val saves = File(pack, "saves")
        return saves.isDirectory && (saves.listFiles()?.isNotEmpty() == true)
    }

    /** The older pack's saves go into the new pack, where the save manager looks for them */
    private fun moveSaves(old: File, newPack: File): Boolean {
        val from = File(old, "saves")
        val to = File(newPack, "saves")
        return try {
            if (to.isDirectory) to.deleteRecursively()   // an empty folder: the move wants the name
            if (from.renameTo(to)) return true
            to.mkdirs()
            from.copyRecursively(to, overwrite = true)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun delete(pack: File): Boolean = try { !pack.exists() || pack.deleteRecursively() } catch (e: Exception) { false }
}
