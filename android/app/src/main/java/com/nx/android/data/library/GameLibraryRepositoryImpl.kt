package com.nx.android.data.library

import android.content.Context
import android.util.Log
import com.nx.android.core.storage.AppPaths
import com.nx.android.data.PrefsStore
import com.nx.android.data.PrefsStore.Companion.LIB_IMPORTED
import com.nx.android.data.PrefsStore.Companion.LIB_MEMORIES_MIGRATED
import com.nx.android.data.PrefsStore.Companion.LIB_PACKS
import com.nx.android.data.PrefsStore.Companion.LIB_PORTS
import com.nx.android.data.PrefsStore.Companion.LIB_SOURCES
import com.nx.android.data.StorageVolumes
import com.nx.android.domain.GameIdentity
import com.nx.android.domain.GameEntry
import com.nx.android.domain.LibraryLogic
import com.nx.android.domain.PortablePack
import com.nx.android.domain.Ported
import com.nx.android.domain.GameCleanup
import com.nx.android.domain.StorageUsage
import com.nx.android.domain.library.GameLibraryRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject

@Singleton
class GameLibraryRepositoryImpl @Inject constructor(
    private val prefs: PrefsStore,
    private val paths: AppPaths,
    @ApplicationContext private val context: Context,
) : GameLibraryRepository {
    private var packPaths = HashMap<String, String>()
    private var sources = HashMap<String, String>()
    private var imported = LinkedHashMap<String, PortablePack.Imported>()

    init { loadMemories() }

    @Synchronized
    override fun scan(): List<GameEntry> {
        val started = System.currentTimeMillis()
        val byTitle = HashMap<String, Ported>()
        val byTitleInternal = HashMap<String, Boolean>()
        val removable = StorageVolumes.removablePortsDirs(context).map { it.second }
        for (dir in removable) {
        for ((titleId, candidate) in LibraryFileScanner.outIndex(dir, paths.runtimes)) {
                val chosen = LibraryLogic.preferPack(byTitle[titleId], byTitleInternal[titleId] == true,
                    candidate, candidateInternal = false)
                byTitle[titleId] = chosen.first
                byTitleInternal[titleId] = chosen.second
            }
        }
        for ((titleId, candidate) in LibraryFileScanner.outIndex(paths.ports, paths.runtimes)) {
            val chosen = LibraryLogic.preferPack(byTitle[titleId], byTitleInternal[titleId] == true,
                candidate, candidateInternal = true)
            byTitle[titleId] = chosen.first
            byTitleInternal[titleId] = chosen.second
        }
        val work = LibraryFileScanner.workIndex(paths.work)
        val result = LibraryLogic.merge(byTitle, work, sources, importedEntries())
        byTitle.forEach { (titleId, pack) -> packPaths[titleId] = pack.pack.absolutePath }
        savePackPaths()
        Log.i("nx2a", "library scan: ${System.currentTimeMillis() - started} ms, " +
            "${byTitle.size} packs on ${portsDirs().size} volumes, ${result.size} games")
        return result
    }

    /**
     * The imported folders as library cards: each one is its own card (the path is its identity),
     * even when the game is in the library already. A folder that cannot be reached (the card is
     * not plugged in) keeps its card: the player sees that it is out of reach.
     */
    private fun importedEntries(): List<GameEntry> = imported.values.mapNotNull { record ->
        val dir = File(record.path)
        val ported = LibraryFileScanner.portFromPack(dir, paths.runtimes)
        if (ported != null) GameEntry(ported.titleId, ported, null, null, record)
        else GameEntry(record.titleId, null, null, null, record)
    }

    override fun portsDirs(): List<File> = listOf(paths.ports) + StorageVolumes.removablePortsDirs(context).map { it.second }

    /**
     * Storage usage sources for each game in the library: its workspace and data package.
     *
     * Usage statistics measure according to this list (see `appstate/StorageUsageState.kt`): one item = one game,
     * and several segments within an item = several directories (workspace / data package). Each volume may have its own package copy; an unreachable
     * copy (card absent) is marked "unreachable," not treated as 0.
     */
    @Synchronized
    override fun usageItems(games: List<GameEntry>): List<StorageUsage.Item> {
        val items = ArrayList<StorageUsage.Item>()
        val claimedPacks = HashSet<String>()
        val claimedWork = HashSet<String>()

        for (e in games) {
            val parts = ArrayList<StorageUsage.Part>()
            val work = e.work ?: GameCleanup.workspaceOf(e.titleId, workRoot())
            if (work != null) {
                parts += StorageUsage.Part(StorageUsage.Role.WORKSPACE, work.absolutePath)
                claimedWork += work.absolutePath
            }
            for (p in packsOf(e)) {
                parts += StorageUsage.Part(StorageUsage.Role.PACK, p.absolutePath)
                claimedPacks += p.absolutePath
            }
            for (p in unreachablePacks(e)) {
                parts += StorageUsage.Part(StorageUsage.Role.PACK, p.absolutePath, state = StorageUsage.State.UNKNOWN)
            }
            // Imported package: the files are outside the app (in a player-selected directory); the app does not own those bytes and does not measure them
            if (e.isImported && e.imported != null) {
                parts += StorageUsage.Part(StorageUsage.Role.OUTSIDE, e.imported.path, state = StorageUsage.State.UNKNOWN)
            }
            items += StorageUsage.Item(
                id = e.key,
                name = e.label,
                icon = e.pack?.icon?.absolutePath.orEmpty(),
                // A snapshot is an immutable value: provide a copy here instead of exposing the list while it is still being assembled
                parts = parts.toList(),
            )
        }

        // Fallback: things that take up space but correspond to no game in the library (workspaces whose game cannot be identified). No one manages them, but their size should still be reported.
        val orphans = ArrayList<StorageUsage.Part>()
        for (d in portsDirs()) {
            for (p in d.listFiles() ?: emptyArray()) {
                if (!p.isDirectory || p.absolutePath in claimedPacks) continue
                orphans += StorageUsage.Part(StorageUsage.Role.PACK, p.absolutePath)
            }
        }
        for (w in workRoot().listFiles() ?: emptyArray()) {
            if (!w.isDirectory || w.absolutePath in claimedWork) continue
            orphans += StorageUsage.Part(StorageUsage.Role.WORKSPACE, w.absolutePath)
        }
        if (orphans.isNotEmpty()) {
            items += StorageUsage.Item(id = StorageUsage.ORPHAN_ID, name = "", parts = orphans.toList())
        }
        return items
    }


    override fun internalPortsDir(): File = paths.ports
    override fun workRoot(): File = paths.work
    override fun existingWorkspace(titleId: String): File? =
        GameCleanup.workspaceOf(titleId, paths.work)?.takeIf(File::exists)
    override fun runtimeDir(titleId: String): File = File(paths.runtimes, titleId.lowercase())
    override fun partialPacks(): List<File> = portsDirs().flatMap(LibraryFileScanner::partials)
    override fun workFolderIn(from: Long, to: Long): String? = LibraryFileScanner.workFolderIn(paths.work, from, to)
    override fun portFromPack(pack: File): Ported? = LibraryFileScanner.portFromPack(pack, paths.runtimes)
    override fun packDirOf(entry: GameEntry): File? = entry.pack?.pack?.parentFile
    override fun packDirOf(source: File, games: List<GameEntry>): File? =
        games.firstOrNull { it.sourcePath == source.absolutePath }?.pack?.pack?.parentFile

    override fun packsOf(entry: GameEntry): List<File> {
        // Imported packages are outside the app's own directories: they are not on these volumes (their location is the folder selected by the player)
        if (entry.isImported) return emptyList()
        val packs = ArrayList<File>()
        for (dir in portsDirs()) {
            for (pack in dir.listFiles() ?: emptyArray()) {
                if (!pack.isDirectory || !pack.name.endsWith("-data")) continue
                val titleId = LibraryFileScanner.manifestTitleId(pack) ?: continue
                if (titleId.equals(entry.titleId, ignoreCase = true)) packs += pack
            }
        }
        return packs
    }

    @Synchronized
    override fun unreachablePacks(entry: GameEntry): List<File> {
        // If an imported package is unreachable, it is unreachable (the card is absent): it is not in the path cache
        if (entry.isImported) return emptyList()
        val path = packPaths[entry.titleId] ?: return emptyList()
        val pack = File(path)
        if (pack.exists()) return emptyList()
        val volumeRoot = LibraryFileScanner.volumeRootOf(pack) ?: return emptyList()
        return if (volumeRoot.isDirectory) emptyList() else listOf(pack)
    }

    @Synchronized
    override fun rememberPackPath(titleId: String, path: String) {
        packPaths[titleId] = path
        savePackPaths()
    }

    @Synchronized
    override fun rememberSource(titleId: String, source: String) {
        sources[titleId] = source
        saveSources()
    }

    @Synchronized
    override fun noteDone(source: String, pack: String): String? {
        if (source.isEmpty() || pack.isEmpty()) return null
        val ported = LibraryFileScanner.portFromPack(File(pack)) ?: return null
        sources[ported.titleId] = source
        packPaths[ported.titleId] = ported.pack.absolutePath
        saveSources()
        savePackPaths()
        // the same game under another pack name (the pack's name is the profile's ipa): the older one goes, its saves come along
        OlderPackCleanup.removeOlderPacks(ported.pack, portsDirs()).forEach { Log.i("nx2a", it) }
        return ported.titleId
    }

    @Synchronized
    override fun forget(titleId: String) {
        sources.remove(titleId)
        packPaths.remove(titleId)
        saveSources()
        savePackPaths()
    }

    /**
     * Register an imported folder: its path is its identity.
     *
     * Do not register the same folder twice (it is already in the library); not a byte of game data is changed—only the DLC and system
     * data rows are pointed to its current location.
     */
    @Synchronized
    override fun registerImported(dir: File, validation: PortablePack.Validation): PortablePack.Imported? {
        val path = dir.absolutePath
        if (imported.containsKey(path)) return null
        val record = PortablePack.Imported(path, validation.titleId, validation.name)
        imported[path] = record
        saveImported()
        PortablePackFiles.placeEnv(dir)
        return record
    }

    /** Forget an imported folder: leave the files in place (they belong to the player). */
    @Synchronized
    override fun forgetImported(path: String) {
        if (imported.remove(path) != null) saveImported()
    }

    @Synchronized
    override fun importedPacks(): List<PortablePack.Imported> = imported.values.toList()

    /**
     * Export a completed port: one folder (data package + loose game files).
     *
     * Exporting changes nothing in the app: the game remains playable.
     *
     * No lock is held here: exporting copies tens of GB, and holding a lock for that long would block library scans and storage statistics together. It only reads the package from the parameters,
     * not this state.
     */
    override fun exportPack(entry: GameEntry, targetDir: File,
                            onProgress: (PortablePack.Progress) -> Unit): PortablePack.Result {
        val pack = entry.pack ?: return PortablePack.Result.fail("no_pack")
        return PortablePackFiles.export(pack.pack, pack.romfsAt, targetDir, entry.label, onProgress)
    }

    private fun loadMemories() {
        packPaths = readMap(LIB_PACKS)
        sources = readMap(LIB_SOURCES)
        imported = readImported()
        if (!prefs.bool(LIB_MEMORIES_MIGRATED)) {
            try {
                val legacy = prefs.json(LIB_PORTS)
                for (source in legacy.keys()) {
                    val value = legacy.get(source)
                    val titleId = (value as? JSONObject)?.optString("title").orEmpty()
                    val path = (value as? JSONObject)?.optString("path") ?: (value as? String).orEmpty()
                    if (titleId.isEmpty()) continue
                    if (path.isNotEmpty() && packPaths[titleId] == null) packPaths[titleId] = path
                    if (sources[titleId] == null) sources[titleId] = source
                }
            } catch (_: Exception) { }
            prefs.put(LIB_MEMORIES_MIGRATED, true)
        }
        saveSources()
        savePackPaths()
    }

    private fun readMap(key: String): HashMap<String, String> = try {
        val map = HashMap<String, String>()
        val json = prefs.json(key)
        for (titleId in json.keys()) json.optString(titleId).takeIf { it.isNotEmpty() }?.let { map[titleId] = it }
        map
    } catch (_: Exception) { HashMap() }

    private fun savePackPaths() = saveMap(LIB_PACKS, packPaths)
    private fun saveSources() = saveMap(LIB_SOURCES, sources)

    private fun saveMap(key: String, values: Map<String, String>) {
        val json = JSONObject()
        values.forEach { (titleId, path) -> json.put(titleId, path) }
        prefs.putJson(key, json)
    }

    /**
     * Registered imported folders: path → the game it contains.
     *
     * Remembering the game's name and title ID keeps its card in the library while the folder is unreachable (card not inserted).
     */
    private fun readImported(): LinkedHashMap<String, PortablePack.Imported> {
        val out = LinkedHashMap<String, PortablePack.Imported>()
        try {
            val json = prefs.json(LIB_IMPORTED)
            for (path in json.keys()) {
                val o = json.optJSONObject(path) ?: continue
                val titleId = o.optString("title_id")
                if (titleId.isEmpty()) continue
                out[path] = PortablePack.Imported(path, titleId, o.optString("name"))
            }
        } catch (_: Exception) { }
        return out
    }

    private fun saveImported() {
        val json = JSONObject()
        imported.forEach { (path, record) ->
            json.put(path, JSONObject().put("title_id", record.titleId).put("name", record.name))
        }
        prefs.putJson(LIB_IMPORTED, json)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class GameLibraryDataModule {
    @Binds
    @Singleton
    abstract fun bindGameLibraryRepository(impl: GameLibraryRepositoryImpl): GameLibraryRepository
}
