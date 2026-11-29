package com.nx.android.input

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Controller profile: one per controller, stored in the App's own directory (grouped by profile key).
 *
 * It records what the player has configured for this **controller**: whether face buttons use position or printed labels, how this controller reports input (by position or
 * by printed label), the dead zone, and trigger thresholds.
 * It is **not game-specific**: switching games keeps the same profile.
 *
 * If it is corrupted: treat the entire profile as absent (returning to the factory mapping), and move the bad file aside for reference—the controller center can still open normally.
 */
class PadProfileStore(private val file: File) {

    /** A single controller's profile. */
    data class Profile(
        val key: String,
        val name: String = "",
        val persistent: Boolean = true,
        /** Face buttons by position (false, the four NS positions) or by printed label (true, the A/B/X/Y printed on the controller). */
        val labels: Boolean = false,
        /** The player explicitly confirmed this layout; old label-mode profiles count as confirmed. */
        val layoutConfirmed: Boolean = labels,
        /**
         * Does this controller report by printed label (true) or by position (false)?
         *
         * The firmware decides: a label-reporting controller encodes "which label is printed" in its code (the one labeled X reports 307,
         * the one labeled Y reports 308), so the same "by position/by label" table does not work for it. Pressing "the one labeled Y" in the controller center
         * identifies which kind it is.
         */
        val printCoded: Boolean = false,
        val calibration: PadCalibration = PadCalibration(),
    )

    /** The profile that was read and the read result (bad or degraded). */
    data class LoadResult(
        val profiles: Map<String, Profile>,
        val recoveredFromCorruption: Boolean = false,
    )

    companion object {
        const val SCHEMA_VERSION = 1
        const val FILE_NAME = "profiles.json"
        const val BAD_SUFFIX = ".bad"

        /** Encoding for no profile file: the home screen passes the session profile to :play with the startup intent. */
        fun encodeProfiles(profiles: Map<String, Profile>): String {
            val pads = JSONObject()
            profiles.toSortedMap().forEach { (key, profile) ->
                val entry = JSONObject()
                    .put("name", profile.name)
                    .put("persistent", profile.persistent)
                    .put("labels", profile.labels)
                    .put("layoutConfirmed", profile.layoutConfirmed)
                    .put("printCoded", profile.printCoded)
                if (profile.calibration.configured) {
                    entry.put("calibration", JSONObject()
                        .put("deadzone", profile.calibration.deadzone.toDouble())
                        .put("trigger", profile.calibration.trigger.toDouble()))
                }
                pads.put(key, entry)
            }
            return JSONObject()
                .put("schemaVersion", SCHEMA_VERSION)
                .put("pads", pads)
                .toString()
        }
    }

    private val backup: File get() = File(file.parentFile, file.name + ".bak")

    /** Read all profiles (a corrupted one is treated as empty). */
    fun load(): LoadResult {
        val raw = readTextOrNull(file) ?: return LoadResult(emptyMap())
        val decoded = runCatching { decode(raw) }.getOrNull()
        if (decoded != null) return LoadResult(decoded)
        val rawBackup = readTextOrNull(backup)
        val recovered = rawBackup?.let { runCatching { decode(it) }.getOrNull() }
        if (recovered != null) {
            runCatching { file.writeText(rawBackup) }
            return LoadResult(recovered, recoveredFromCorruption = true)
        }
        // If it cannot be read at all: move the bad file aside and treat it as no profile (returning to the factory mapping).
        runCatching {
            file.copyTo(File(file.parentFile, file.name + BAD_SUFFIX), overwrite = true)
            file.delete()
        }
        return LoadResult(emptyMap(), recoveredFromCorruption = true)
    }

    /** Write all profiles (backup first, then the main file); saving succeeds only if the main file is written successfully. */
    fun save(profiles: Map<String, Profile>): Boolean {
        val parent = file.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) return false
        val encoded = encode(profiles)
        if (!runCatching { file.writeText(encoded) }.isSuccess) return false
        runCatching { backup.writeText(encoded) }   // Write the backup on a best-effort basis; the main file is already readable by another process.
        return true
    }

    /** Text form of a profile (unit tests use this directly without touching the disk). */
    fun encode(profiles: Map<String, Profile>): String = encodeProfiles(profiles)

    /** Read back the text form of a profile (discard invalid data; do not throw). */
    fun decode(raw: String): Map<String, Profile> {
        val root = JSONObject(raw)
        require(root.optInt("schemaVersion", -1) == SCHEMA_VERSION) { "Unsupported profile schema" }
        val pads = root.optJSONObject("pads") ?: throw IllegalArgumentException("Missing pad profiles")
        val out = linkedMapOf<String, Profile>()
        for (key in pads.keys()) {
            val entry = pads.optJSONObject(key) ?: continue
            val calibration = entry.optJSONObject("calibration")?.let {
                PadCalibration(
                    deadzone = it.optDouble("deadzone", PadCalibration.DEFAULT_DEADZONE.toDouble()).toFloat(),
                    trigger = it.optDouble("trigger", PadCalibration.DEFAULT_TRIGGER.toDouble()).toFloat(),
                )
            } ?: PadCalibration()
            val labels = entry.optBoolean("labels", false)
            out[key] = Profile(
                key = key,
                name = entry.optString("name", ""),
                persistent = entry.optBoolean("persistent", true),
                labels = labels,
                layoutConfirmed = entry.optBoolean("layoutConfirmed", labels),
                printCoded = entry.optBoolean("printCoded", false),
                calibration = calibration,
            )
        }
        return out
    }

    private fun readTextOrNull(target: File): String? =
        if (!target.isFile) null else runCatching { target.readText() }.getOrNull()
}
