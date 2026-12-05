package com.nx.android.domain

import org.json.JSONObject
import java.io.File

/** File extensions the porter accepts for a game (whitelist, lowercase, no dot) */
val GAME_FILE_EXTENSIONS = setOf("nsp", "xci", "nsz", "xcz", "nup")

/** A game card's status, and the port options a game carries — pure vocabulary, shared by the layers */
enum class GameStatus {
    NOT_PORTED,
    PORTING,
    DONE,
}

/**
 * One card in the library: a game (title ID) + its three things — the data pack, the build workspace, and the source file used by the last build.
 *
 * The identity is the title ID, not a path: when the source file is moved or deleted, the card stays (the pack and workspace stay).
 *
 * An imported pack is a different matter: its identity is **its own path** ([imported]), so the same game can have one the app made
 * and one imported in the library, and each runs on its own.
 */
data class GameEntry(
    val titleId: String,        // The game's title ID (every card has one)
    val pack: Ported?,          // The data pack
    val work: File?,            // The build workspace
    val sourcePath: String?,    // The source file path used by the last build (the file may be gone)
    val imported: PortablePack.Imported? = null,   // An imported pack: the path is its identity
) {
    /** The source file used by the last build: is it still there */
    val source: File? get() = sourcePath?.let { File(it) }?.takeIf { it.isFile }

    /** This card is imported (not ported by the app itself) */
    val isImported: Boolean get() = imported != null

    /**
     * Whether this game can be exported as a folder: exporting means writing the app's own port as a folder you can carry away
     * (data pack + loose game files). An imported pack is already that folder, and the player's own files at that —
     * exporting again would just copy the player's own folder verbatim, which is pointless.
     */
    val exportable: Boolean get() = pack != null && !isImported

    /** The card's stable identity: imported cards are identified by their own path, local cards by title ID */
    val key: String get() = imported?.path ?: titleId

    /** The name on the card: the game name from the pack manifest; an imported card uses the name recorded at registration; without a pack, the file name from the remembered source path */
    val label: String get() = pack?.name?.trim()?.takeIf { it.isNotEmpty() }
        ?: imported?.name?.trim()?.takeIf { it.isNotEmpty() }
        ?: sourcePath?.let { GameIdentity.displayName(File(it)) }
        ?: titleId

    /**
     * The data pack reads the RomFS in the workspace (the manifest's romfs_at points into the workspace): the workspace is part of the game,
     * so clearing the build cache on its own would stop it running — such cards do not offer "clear build cache".
     */
    val romfsSharedWithWorkspace: Boolean
        get() = pack != null && GameCleanup.packReadsWorkspace(pack.romfsAt, work)

    /** The game's files are inside the pack (imported folders bring their own RomFS/; packs from the old PC tool do too) */
    val romfsInside: Boolean
        get() = pack != null && File(pack.pack, PortablePack.ROMFS).isDirectory
}


/**
 * Extra address space (alias region): -1 = Auto (unspecified, left to the porter's own rule: not added for profiles that passed testing,
 * 8 GB added for ones that did not), 0~48 GB for a player-chosen value. It is compiled into the host's memory layout, so changing it requires a rebuild.
 */
const val ALIAS_AUTO = -1

data class GameConfig(
    val touch: Boolean = false,
    val fps60: Boolean = false,
    val experimental: Boolean = false,
    val aliasHeadroom: Int = ALIAS_AUTO,
    /** The player's own system font (path to a .ttf): empty = use the one bundled with the app (includes CJK glyphs) */
    val sharedFont: String = "",
    /** Multithreaded replay: the game's Vulkan commands are recorded on their own threads (faster in busy scenes; turning it off requires re-porting) */
    val mtReplay: Boolean = false,
    /** Low memory mode: at most two shader translation processes (slower, but memory-tight devices will not be killed by the system) */
    val lowMem: Boolean = false,
    /** Allow corrupt dumps: files that fail the NCA hash check are written as-is (off by default, so a normal build reports the cause first) */
    val allowDamaged: Boolean = false,
)

/**
 * Per-game settings storage: one JSON entry per game. Pure values, no Android, tests run on the JVM.
 * Configs saved by older versions have no "alias" entry; reading it gives Auto, and the build behaves as it did then;
 * "font" / "mt" are likewise new, and old configs read as "empty / off".
 * Firmware is not per-game: it is one machine-wide set (imported into the environment and applied to every port), so it is not here.
 */
object GameConfigJson {

    fun encode(c: GameConfig): JSONObject = JSONObject()
        .put("touch", c.touch).put("fps60", c.fps60).put("exp", c.experimental)
        .put("alias", c.aliasHeadroom)
        .put("font", c.sharedFont).put("mt", c.mtReplay)
        .put("lowmem", c.lowMem).put("dmg", c.allowDamaged)

    fun decode(o: JSONObject): GameConfig = GameConfig(
        o.optBoolean("touch"), o.optBoolean("fps60"), o.optBoolean("exp"), o.optInt("alias", ALIAS_AUTO),
        o.optString("font", ""), o.optBoolean("mt", false), o.optBoolean("lowmem", false),
        o.optBoolean("dmg", false))
}

/** Moves filename-keyed legacy options to title IDs once the library can identify their games. */
object GameConfigMigration {
    fun migrateLegacy(configs: MutableMap<String, GameConfig>, games: List<GameEntry>): Boolean {
        var changed = false
        for (entry in games) {
            if (configs.containsKey(entry.titleId)) continue
            val sourceName = entry.sourcePath?.let { File(it).name } ?: continue
            val config = configs.remove(sourceName) ?: continue
            configs[entry.titleId] = config
            changed = true
        }
        return changed
    }
}

/**
 * A finished port: the data pack is the only product (the phone pipeline no longer produces an APK); the host program (libdmplay.so) is in the pack, and the app's
 * player copies it into the private directory and runs it directly. "Finished" means both the pack and the host are present.
 *
 * New-format packs (manifest has no host field): the runtime is not in the pack — it lives in the app's private shared directory (runtimes/<lowercase title ID>),
 * and the build marker on the directory side (build.json) records what that runtime was built from. The old format (manifest with host) still works, and can be
 * promoted by copying it into the shared directory on first launch.
 */
data class Ported(
    val pack: File,        // <App>-data/
    val host: File,        // The host inside the pack (default host/libdmplay.so, the same name as the manifest's "host" field); new-format packs do not have it
    val icon: File?,       // The icon inside the pack (icon.png), null when there is none
    val titleId: String,   // The title id from the manifest (saves and the private directory are split by it)
    val name: String = "", // The game name from the manifest
    val status: String = "", // The archive status from the manifest (playable / wip / boots / experimental): experimental ports warn the player that they have not been officially validated
    val playerApiRevision: Int = 0, // Missing or invalid revisions require a runtime update.
    val display: String = "", // The display version from the manifest (the game's own version, e.g. 1.1.1): old data packs have no such entry
    val romfsAt: String = "", // The manifest's romfs_at: the game's files are not in the pack but in the workspace (old data packs have no such entry: they bundle their own RomFS)
    val graphics: String = "", // The manifest's graphics: the graphics API the game uses itself (vulkan / gl / nvn, empty = unknown; old data packs have no such entry)
    val lan: Boolean? = null, // The manifest's lan: whether the game supports local wireless (null = the manifest has no such entry: an old data pack, filled in from the archive)
    val hostDeclared: Boolean = true, // The manifest declares host (= old format, the runtime is in the pack; no such field = new format, the runtime is in the shared directory). Defaults to true: constructed directly, it is treated as the old format (the pack carries the host)
    val noLsfg: Boolean? = null, // The manifest's no_lsfg (part of the build fingerprint; old data packs have no such entry)
    val profileH: String = "", // The manifest's profile_h (which profile this pack's runtime was compiled against): compared with the directory-side marker
    val marker: RuntimeBuildMarker? = null, // The build marker on the shared-directory side (new format only; the launch check reads only the directory side)
) {
    /** The pack has its runtime (a legacy pack's host file in place; a new-format one its folder marker): it is a port, not a leftover manifest. */
    val hasHost: Boolean get() = if (hostDeclared) host.isFile else marker != null

    /**
     * The pack can run: an old-format pack needs its host (built for the current player interface) inside;
     * a new-format one needs the runtime folder's build marker for the current interface. The game's files
     * have to be there either way.
     */
    val runnable: Boolean get() = !romfsMissing && when {
        hostDeclared -> host.isFile && playerApiRevision == PlayerApiRevision.CURRENT
        else -> marker != null && marker.playerApiRevision == PlayerApiRevision.CURRENT
    }

    /** Missing host or a different/legacy revision requires a runtime update. */
    val needsRuntimeUpdate: Boolean get() = when {
        hostDeclared -> !host.isFile || playerApiRevision != PlayerApiRevision.CURRENT
        else -> marker == null || marker.playerApiRevision != PlayerApiRevision.CURRENT
    }

    /**
     * The pack's RomFS is in the workspace (the port did not copy it into the pack): if that folder is gone the game cannot run — it needs re-porting.
     */
    val romfsMissing: Boolean get() = romfsAt.isNotEmpty() && !File(romfsAt).isDirectory
}

/**
 * The build marker on the shared-directory side (build.json): what this runtime was built from. The pre-launch fingerprint comparison reads only the directory side —
 * once the directory is promoted to be the source of truth, the version follows the source of truth (the app writes this marker itself when an old pack is promoted).
 */
data class RuntimeBuildMarker(
    val playerApiRevision: Int,
    val profileH: String,
    val noLsfg: Boolean?,   // A runtime promoted from an old pack does not know this entry (null = unrecorded, not compared)
)
