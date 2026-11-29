package com.nx.android.data

import android.content.Context
import com.nx.android.input.PadAssignment
import org.json.JSONObject
import java.io.File

/**
 * Who plays whom: which controller is which player in this game (**one set per game**), stored in one file.
 *
 * A file (`files/players/<title ID>.json`) rather than SharedPreferences: assignments are changed in the game
 * (the game's drawer is in the `:play` process), while the home page's controller center is in the main process—each
 * process has its own SharedPreferences cache, so one process cannot see the other's writes (the controller center
 * would show an old player badge). The file is the source of truth read directly by both sides, just like controller profiles
 * (`files/pads/profiles.json`).
 *
 * It stores the controller's fingerprint (not the device ID): unplugging and reconnecting it leaves the fingerprint
 * unchanged, so it is still the same player.
 */
class PadPlayers(private val ctx: Context, private val titleId: String) {

    companion object {
        /** Controller-center assignments are global (not per game); the game drawer's "Who plays whom" reads and writes the same set */
        const val GLOBAL = "global"
    }


    private val store = PadPlayersStore(
        File(File(ctx.filesDir, PadPlayersStore.DIR), "${titleId.lowercase()}.json"),
    )

    /** Read this game's assignments. */
    fun load(): PadAssignment {
        store.read()?.let { return it }
        // The old copy (in SharedPreferences): read it and migrate it into the file
        legacy()?.let { legacy ->
            save(legacy)
            return legacy
        }
        return PadAssignment()
    }

    /** Write this game's assignments. */
    fun save(a: PadAssignment) {
        store.write(a)
        // Write the old copy too, so it is still there if we fall back
        val prefs = legacyPrefs()
        for (i in 1..4) prefs.edit().putString("players.${titleId.lowercase()}.$i", a.padOf(i - 1)).apply()
    }

    /** The old copy (SharedPreferences): used only when the file does not exist yet. */
    private fun legacy(): PadAssignment? {
        val prefs = legacyPrefs()
        val base = "players.${titleId.lowercase()}"
        val values = (1..4).map { prefs.getString("$base.$it", "") ?: "" }
        if (values.all { it.isEmpty() }) return null
        return PadAssignment(values[0], values[1], values[2], values[3])
    }

    private fun legacyPrefs() = ctx.getSharedPreferences(PrefsStore.NAME, Context.MODE_PRIVATE)
}

/**
 * The assignment file itself (pure file I/O, testable on the JVM).
 *
 * Format:
 * ```
 * { "schemaVersion": 1, "players": { "1": "<fingerprint>", "2": "", "3": "", "4": "" } }
 * ```
 * If it cannot be read (missing or corrupt), there are no assignments: player 1 is automatic and the others are empty.
 */
class PadPlayersStore(private val file: File) {

    companion object {
        const val SCHEMA_VERSION = 1
        const val DIR = "players"
    }

    /** Read this game's assignments (null if missing or corrupt). */
    fun read(): PadAssignment? = runCatching {
        val slots = JSONObject(file.readText()).optJSONObject("players") ?: return@runCatching null
        PadAssignment(
            p1 = slots.optString("1", ""),
            p2 = slots.optString("2", ""),
            p3 = slots.optString("3", ""),
            p4 = slots.optString("4", ""),
        )
    }.getOrNull()

    /** Write this game's assignments (write a temporary file, then rename it, so a mid-write process death cannot corrupt it). */
    fun write(a: PadAssignment) {
        val slots = JSONObject()
        slots.put("1", a.p1); slots.put("2", a.p2); slots.put("3", a.p3); slots.put("4", a.p4)
        val json = JSONObject()
        json.put("schemaVersion", SCHEMA_VERSION)
        json.put("players", slots)
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".new")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(file)) { file.writeText(json.toString()); tmp.delete() }
        }
    }
}
