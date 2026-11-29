package com.nx.android.domain

import java.io.File

/**
 * The library card's status, as pure rules (free of Android, so the tests run on the JVM): the port that runs
 * now paints its game yellow, a finished port paints the game green, and a game that has no pack is grey.
 *
 * Having a pack means "playable": for a pack whose runtime is outdated or missing, the game page's Loading
 * fills it in on the first run (that step is transparent to the player). Having no pack means "not ported
 * yet" — what it needs is a build, not a run.
 */
object LibraryLogic {

    /**
     * A title ID present in a filename is an explicit identity claim and must agree with the card.
     * Renamed files have no claim here; the porter will confirm their content when the build starts.
     */
    fun sourceMatchesTitle(candidateName: String, expectedTitleId: String): Boolean {
        val claimed = GameIdentity.titleIdIn(candidateName) ?: return true
        return claimed.equals(expectedTitleId, ignoreCase = true)
    }

    /**
     * What state this game is in now:
     * - Building → yellow;
     * - Pack present → green, playable (an outdated/missing runtime is filled in by the game page's Loading);
     * - No pack → grey, not ported yet (or the last build did not produce one).
     *
     * Whether the source files exist and the build history play no part in deciding the state.
     */
    fun statusOf(entry: GameEntry, portRunning: Boolean, portGameFile: String, workStartedAt: Long): GameStatus = when {
        portRunning && building(entry, portGameFile, workStartedAt) -> GameStatus.PORTING
        // A pack present means playable: an outdated or missing runtime is filled in by the game page's Loading on the first run
        // (an imported pack also needs its own RomFS/: those are the game files in the player's own folder)
        entry.pack != null && (!entry.isImported || entry.romfsInside) -> GameStatus.DONE
        else -> GameStatus.NOT_PORTED
    }

    /**
     * Whether this build is working on this game: the source file it builds from is this game's, or this game's
     * workspace is being written (on the first build there is no memory of a source file, so only the workspace
     * can be looked at).
     */
    private fun building(entry: GameEntry, portGameFile: String, workStartedAt: Long): Boolean {
        if (portGameFile.isNotEmpty() && (entry.sourcePath == portGameFile || entry.pack?.pack?.absolutePath == portGameFile)) return true
        val work = entry.work ?: return false
        return workStartedAt > 0 && work.lastModified() >= workStartedAt
    }

    /**
     * Build the library cards: packs and workspaces combine into one card per title ID.
     *
     * One card per title ID: packs and workspaces both belong to it. The source file is only an attachment
     * ([sources] remembers which file it was last built from); its absence does not affect the card.
     *
     * An imported pack is listed on its own by path: the same game can have an app-built copy and an imported
     * one in the library, and neither replaces the other.
     */
    fun merge(packs: Map<String, Ported>, work: Map<String, File>, sources: Map<String, String>,
              imported: List<GameEntry> = emptyList()): List<GameEntry> {
        val entries = LinkedHashMap<String, GameEntry>()
        for ((tid, pack) in packs) entries[tid] = GameEntry(tid, pack, work[tid], sources[tid])
        for ((tid, w) in work) {
            if (!entries.containsKey(tid)) entries[tid] = GameEntry(tid, null, w, sources[tid])
        }
        val all = entries.values + imported
        return all.sortedBy { it.label.lowercase() }
    }

    /**
     * Choose one visible pack for a title while retaining the other packs for cleanup.
     *
     * One title ID can have two packs (the pack name comes from the archive's ipa key: the game was built from
     * a temporary archive first and later from the official one, so the name changed and the old pack stayed
     * behind). Only one is shown, and the comparison must be about the pack itself, not scan order: a pack with
     * a host wins (a manifest-only shell is not a port) → playable wins → archive status (officially working
     * beats a temporary archive) → newer → the phone's own storage → pack name.
     */
    fun preferPack(current: Ported?, currentInternal: Boolean,
                   candidate: Ported, candidateInternal: Boolean): Pair<Ported, Boolean> {
        if (current == null) return candidate to candidateInternal
        val better = if (candidate.hasHost != current.hasHost) candidate.hasHost
            else if (candidate.runnable != current.runnable) candidate.runnable
            else comparePacks(candidate, candidateInternal, current, currentInternal) > 0
        return if (better) candidate to candidateInternal else current to currentInternal
    }

    /** Which of two packs is better: archive status → newer → the phone's own storage → pack name (the same across devices and scans) */
    private fun comparePacks(a: Ported, aInternal: Boolean, b: Ported, bInternal: Boolean): Int {
        val status = statusRank(a.status) - statusRank(b.status)
        if (status != 0) return status
        val made = a.pack.lastModified() - b.pack.lastModified()
        if (made != 0L) return if (made > 0) 1 else -1
        if (aInternal != bInternal) return if (aInternal) 1 else -1
        return a.pack.name.compareTo(b.pack.name)
    }

    /** Ranking of archive status: officially working (playable / wip / boots) beats a temporary archive (experimental) */
    fun statusRank(status: String): Int = when (status.lowercase()) {
        "playable" -> 3
        "wip" -> 2
        "boots" -> 1
        else -> 0
    }

    /**
     * What to do with an old pack of the same title ID: if it has no save, delete it; if it has a save and the new
     * pack has none, move the save into the new pack and then delete; if both have saves, leave both alone — the
     * player's data is never destroyed silently.
     */
    fun olderPackAction(oldHasSaves: Boolean, newHasSaves: Boolean): OlderPackAction = when {
        !oldHasSaves -> OlderPackAction.REMOVE
        newHasSaves -> OlderPackAction.KEEP
        else -> OlderPackAction.MOVE_SAVES_AND_REMOVE
    }

    /**
     * The gate's two-level decision (resolution happens outside; what comes in is an already-resolved game): is a
     * game running according to the ledger? None running → launch; the running one is this game → bring it to the
     * foreground (no restart); a different one is running → refuse (the caller brings that running game to the
     * foreground and explains). When the ledger has no identity (the name was not read back after a cold start),
     * treat it as "another game is running".
     */
    fun launchDecision(running: Boolean, runningTitleId: String, requestedTitleId: String): LaunchDecision = when {
        !running -> LaunchDecision.START
        runningTitleId.equals(requestedTitleId, ignoreCase = true) -> LaunchDecision.RESUME
        else -> LaunchDecision.REFUSE
    }

    /**
     * Whether this game can be deleted now: being ported or running both block it — return the reason; return null
     * if it can be deleted.
     *
     * For the running game the save in the pack is being written, and deleting it would corrupt the session in play.
     */
    fun removalBlocked(portRunning: Boolean, portGameFile: String, gamePath: String?,
                       titleId: String?,
                       packPath: String? = null): GameCleanup.Outcome? = when {
        portRunning && (portGameFile == gamePath || portGameFile == packPath) -> GameCleanup.Outcome.BUSY_PORTING
        else -> null
    }

    /**
     * Whether this game's pack can be moved now: building, running or already moving all block it — return the
     * reason; return null if it can be moved.
     *
     * During a move the game's pack is being written: moving it again or deleting it would corrupt that move.
     */
    fun moveBlocked(portRunning: Boolean, portGameFile: String, gamePath: String?,
                    titleId: String?,
                    moving: Boolean, packPath: String? = null): GameCleanup.Outcome? = when {
        moving -> GameCleanup.Outcome.BUSY_MOVING
        portRunning && (portGameFile == gamePath || portGameFile == packPath) -> GameCleanup.Outcome.BUSY_PORTING
        else -> null
    }
}

/** The decision the gate gives on "Run": fresh launch, return to the running game, or refuse (a different game is running) */
enum class LaunchDecision { START, RESUME, REFUSE }

/** What to do with an old pack of the same title ID */
enum class OlderPackAction { REMOVE, MOVE_SAVES_AND_REMOVE, KEEP }
