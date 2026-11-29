package com.nx.android.appstate

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nx.android.data.library.GameProfile
import com.nx.android.data.library.LibrarySnapshot
import com.nx.android.data.library.ProfileReader
import com.nx.android.domain.GameCleanup
import com.nx.android.domain.GameConfig
import com.nx.android.domain.library.GameConfigRepository
import com.nx.android.domain.library.GameLibraryRepository
import com.nx.android.domain.GameEntry
import com.nx.android.domain.GameStatus
import com.nx.android.domain.LibraryLogic
import com.nx.android.domain.PackMover
import com.nx.android.domain.PortablePack
import com.nx.android.data.AppLog
import com.nx.android.domain.Ported
import java.io.File
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The library: the games the player built, what became of each one, and each game's own port options.
 *
 * A card's identity is the game's **title ID**, not a file path: the source file may be moved away or deleted
 * (players do it to free space), and the game stays in the library — playable, with its pack.
 *
 * The card list is the union of two sources, merged by title ID:
 *  - **the data packs** in the app's own folders (the private one and the removable card's), read from their
 *    manifests;
 *  - **the work folders** the porter left behind (`<title ID>_build`) — a build that failed or whose pack was
 *    deleted still has its workspace, so the game stays in the library and the player can clean it up.
 *
 * Two small memories, neither of them an identity:
 *  - **the pack path** each title ID was last seen at — the storage page says "out of reach" for the pack on a
 *    card that is not plugged in;
 *  - **the source file** each title ID was last built from — the rebuild button uses it (the player does not have
 *    to pick the file again when it has not moved).
 *
 * [portsDir] is the app's own ports folder: the data packs the porter writes there, found by their title ID.
 * [workRoot] is the porter's work folder: the unpacked game and the shader work of every build, one folder per
 * title ID. Deleting a game takes both away.
 */
@Singleton
class LibraryState @Inject constructor(private val port: PortState,
                   private val libraryRepository: GameLibraryRepository,
                   private val configRepository: GameConfigRepository,
                   private val operations: LibraryOperationCoordinator,
                   private val profiles: ProfileReader,
                   private val snapshot: LibrarySnapshot) {

    /** Card in the library: one per game */
    var games by mutableStateOf(listOf<GameEntry>()); private set

    var scanning by mutableStateOf(false); private set

    /** Game selected in the row view (hero), following list expansion and collapse */
    var heroIndex by mutableStateOf(0); private set

    /** Game whose configuration panel is open */
    var selected by mutableStateOf<GameEntry?>(null)

    /** Game focused by the build page: the library's "▶ Build" takes the player there (the counterpart to NX2Apple's activeBuildID) */
    var buildsTarget by mutableStateOf<File?>(null)

    private val scanExecutor = Executors.newSingleThreadExecutor { Thread(it, "library-scan") }
    private val scanCoordinator = LatestScanCoordinator(
        executor = scanExecutor,
        scan = {
            libraryRepository.scan().also { result ->
                runCatching { configRepository.migrateLegacyConfigs(result) }
                    .onFailure { AppLog.line("Library config migration failed: ${it.message}") }
                // the snapshot the assistant and the phone's tools read: the whole list, not ten of them
                runCatching { snapshot.write(result) { statusOf(it) } }
                    .onFailure { AppLog.line("Library snapshot failed: ${it.message}") }
            }
        },
        publish = { games = it },
        setScanning = { scanning = it },
        onFailure = { AppLog.line("Library scan failed: ${it.message}") },
    )

    /** Select a game in the row view (using the filtered list; clamp an out-of-range selection) */
    fun selectHero(index: Int, count: Int) {
        heroIndex = if (count > 0) index.coerceIn(0, count - 1) else 0
    }

    // ---- Scan the library (packages and workspaces, merged into cards by title ID) ----------------------------------------------------------------------

    /**
     * Scan once: packages (the app's own directories) and workspaces (created by the porting tool), merged into cards by title ID.
     *
     * Missing source files do not mean the game is gone: if the package or workspace remains, the card remains.
     */
    fun rescan() {
        scanCoordinator.request()
    }

    /** Port directory: one private directory plus those on inserted removable cards */
    fun portsDirs(): List<File> = libraryRepository.portsDirs()

    /** The port directory in the app's private storage (packages are here unless the player moved them to a card) */
    fun internalPortsDir(): File = libraryRepository.internalPortsDir()

    /** Where this game's package currently is: the private directory or one on a card (rebuilds follow it) */
    fun packDirOf(e: GameEntry): File? = libraryRepository.packDirOf(e)

    /** The build page uses source files: use them to locate the card's package directory (new packages land there on rebuild) */
    fun packDirOf(f: File): File? = libraryRepository.packDirOf(f, games)

    fun portFromPack(file: File): Ported? = libraryRepository.portFromPack(file)

    /** This game's data packages on each volume (there may be one per volume) */
    fun packsOf(e: GameEntry): List<File> = libraryRepository.packsOf(e)

    /** What this game requires: the app-bundled profile (graphics API, multiplayer, device requirements) */
    fun profileOf(titleId: String): GameProfile? = profiles.of(titleId)

    /** This game's status */
    fun statusOf(e: GameEntry): GameStatus =
        LibraryLogic.statusOf(e, port.running, port.gameFile, port.startedAt)

    /** The build page uses source files: use them to locate the card (treat the game as never built if it is not found) */
    fun statusOf(f: File): GameStatus = entryOf(f)?.let { statusOf(it) } ?: GameStatus.NOT_PORTED

    /** The card corresponding to the source file (it was last built from this file) */
    fun entryOf(f: File): GameEntry? {
        val path = f.absolutePath
        return games.firstOrNull { it.sourcePath == path }
    }

    /** A completed port of this game (its package) */
    fun portOf(e: GameEntry): Ported? = e.pack

    /** The build page uses source files: use them to locate the card's package */
    fun portOf(f: File): Ported? = entryOf(f)?.pack

    /**
     * Delete a game: remove it from the library and delete its build data (data packages, workspaces, incomplete packages).
     * Game source files belong to the player and are left untouched. Nothing is changed while a build or the game is running.
     *
     * Imported games are different: that folder contains the player's files, and the app only registered it—removing it forgets the path and leaves the files in place.
     */
    fun remove(e: GameEntry): GameCleanup.Result {
        val result = if (e.isImported) operations.removeImported(e) else operations.remove(e)
        if (result.outcome !in setOf(GameCleanup.Outcome.BUSY_PORTING, GameCleanup.Outcome.BUSY_RUNNING, GameCleanup.Outcome.BUSY_MOVING)) rescan()
        return result
    }

    fun clearCache(e: GameEntry): GameCleanup.Result {
        val result = operations.clearCache(e)
        if (result.outcome !in setOf(GameCleanup.Outcome.BUSY_PORTING, GameCleanup.Outcome.BUSY_RUNNING, GameCleanup.Outcome.BUSY_MOVING)) rescan()
        return result
    }

    fun removalBlocked(e: GameEntry): GameCleanup.Outcome? = operations.removalBlocked(e)

    fun planRemoval(e: GameEntry): GameCleanup.Plan = operations.planRemoval(e)

    fun planCache(e: GameEntry): GameCleanup.Plan = operations.planCache(e)

    fun movePack(e: GameEntry, targetDir: File, onProgress: (PackMover.Progress) -> Unit = {}): PackMover.Result =
        operations.movePack(e, targetDir, onProgress).also { if (it.ok) rescan() }

    fun moveBlocked(e: GameEntry): GameCleanup.Outcome? = operations.moveBlocked(e)

    /**
     * Export a completed port: one folder (data package + loose game files).
     *
     * Exporting changes nothing in the app: the game remains playable.
     */
    fun exportPack(e: GameEntry, targetDir: File, onProgress: (PortablePack.Progress) -> Unit = {}): PortablePack.Result =
        operations.exportPack(e, targetDir, onProgress)

    /**
     * Import a folder exported by someone else: register its path and run the game in place.
     *
     * Not a byte of game data in that folder is changed; the app only points the package's own management file (env.txt) to its current location.
     */
    fun importPack(dir: File): PortablePack.Validation {
        val validation = PortablePack.validate(dir)
        if (!validation.ok) return validation
        val registered = operations.registerImported(dir, validation)
        if (registered == null) return PortablePack.Validation(false, "already_imported", validation.titleId, validation.name)
        rescan()
        return validation
    }

    /** Remove an imported game: forget the path only; leave the files in that folder in place */
    fun forgetImported(e: GameEntry): Boolean {
        val path = e.imported?.path ?: return false
        operations.forgetImported(path)
        rescan()
        return true
    }

    /** Packages unreachable while the card is absent: the path is remembered, but the volume is gone (they cannot be deleted, so report that honestly) */
    fun unreachablePacks(e: GameEntry): List<File> = libraryRepository.unreachablePacks(e)

    /** This game's title ID */
    fun titleIdOf(e: GameEntry): String? = e.titleId

    /** A build succeeded: record which source file this game was built from (use it for rebuilds) */
    fun noteDone(source: String, pack: String) {
        val titleId = libraryRepository.noteDone(source, pack) ?: return
        configRepository.migrateSourceConfig(source, titleId)
        rescan()
    }

    /**
     * A build did not succeed (failed, canceled, or process killed): learn its title ID from the workspace directory name.
     *
     * Only one build runs at a time, so any workspace modified during that build belongs to it—but check the time window carefully:
     * only workspaces modified between the build's start and end count (not those from a later build).
     */
    fun noteFailed(source: String) {
        if (source.isEmpty()) return
        val rec = port.history.firstOrNull { it.game == source } ?: return
        val from = rec.startedAt
        val to = rec.startedAt + rec.seconds * 1000 + 10_000   // Leave a little slack (a directory's mtime is its last write time)
        val tid = libraryRepository.workFolderIn(from, to) ?: return
        libraryRepository.rememberSource(tid, source)
        rescan()
    }

    /** The port options a game carries: its own, or the old app's globals as the defaults */
    fun configOf(e: GameEntry): GameConfig = configRepository.forTitle(e.titleId)

    /** The build page uses source files: use them to find that card's configuration */
    fun configOf(f: File): GameConfig = configRepository.forSource(entryOf(f)?.sourcePath ?: f.absolutePath,
        entryOf(f)?.titleId)

    fun setConfig(e: GameEntry, c: GameConfig) = configRepository.set(e.titleId, null, c)

    /** The build page uses source files: games never built are recorded by path; built games use the card (by title ID) */
    fun setConfig(f: File, c: GameConfig) = configRepository.set(entryOf(f)?.titleId, f.absolutePath, c)

    /** Library list (sorted by name) */
    fun visible(): List<GameEntry> = games
}
