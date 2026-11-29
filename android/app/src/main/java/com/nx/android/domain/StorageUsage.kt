package com.nx.android.domain

import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext

/**
 * The pure file portion of storage accounting (the "Storage" section of spec app-storage-usage).
 *
 * This object does only four things: **measure a directory tree** (bytes and file count),
 * **detect whether its contents changed** (a fingerprint), **save a measurement result as JSON**,
 * and **decide whether to measure** (reuse the result for the day). It knows nothing about Android,
 * the UI, or what a "game" is—those live in `appstate/StorageUsageState.kt`. It can therefore be
 * tested directly on the JVM.
 *
 * **Model**: an item = one game (or a pile of unmanaged things); an item consists of several
 * "segments", and a segment = a directory (a workspace or data pack). Each segment has its own
 * state and figures: when the card is absent, its segment is inaccessible, not 0—it is unknown.
 *
 * Three conventions (also shown in the panel):
 * - Count symbolic links themselves only (do not follow them or include what they point to);
 * - Count hard links per link (the same content linked N times counts N times);
 * - A measurement stopped midway (budget reached or cancelled) ⇒ the result is a **lower bound**,
 *   marked as partial rather than presented as a complete figure.
 */
object StorageUsage {

    /** A short visit to the storage section should not start a directory walk. */
    const val SCAN_GATE_MS = 400L

    /** Role of a directory segment. */
    enum class Role {
        /** Build workspace (build cache). */
        WORKSPACE,

        /** Data pack. */
        PACK,

        /** Files outside the App (imported packs: they are in a player-chosen directory and are not counted by the App). */
        OUTSIDE,
    }

    /** Segment state. */
    enum class State {
        /** Not measured yet (the skeleton shown when the panel opens). */
        PENDING,
        /** Being measured. */
        RUNNING,
        /** Measured, with complete figures. */
        DONE,
        /** Only partially measured: the figures are a lower bound. */
        PARTIAL,
        /** Cannot be measured (the directory is unreadable). */
        FAILED,
        /** Inaccessible (the volume containing it is not present on the phone). */
        UNKNOWN,
    }

    /** A directory segment within an item. */
    data class Part(
        val role: Role,
        val path: String,
        val bytes: Long = 0L,
        val files: Int = 0,
        val state: State = State.PENDING,
    )

    /** An item = a game, or unregistered packs and leftovers. */
    data class Item(
        /** Stable identifier (title ID or source path for a game; fixed for the catch-all item). */
        val id: String,
        /** Display name (the game title; the catch-all item is "Unregistered packs and leftovers"). */
        val name: String,
        /** Cover (icon.png from the pack): draw a thumbnail for this item in the panel. */
        val icon: String = "",
        val parts: List<Part> = emptyList(),
        /** Content fingerprint: whether this item changed (measure again if it did). */
        val fingerprint: String = "",
    ) {
        /** Total: inaccessible and unmeasurable segments are excluded—they are unknown, not 0. */
        val bytes: Long
            get() = parts.filter { it.state == State.DONE || it.state == State.PARTIAL }.sumOf { it.bytes }

        /** Total file count. */
        val files: Int
            get() = parts.filter { it.state == State.DONE || it.state == State.PARTIAL }.sumOf { it.files }

        /** Whether this item's true total may exceed the reported lower bound (inaccessible / unmeasurable / partially measured). */
        val partial: Boolean
            get() = parts.any { it.role != Role.OUTSIDE && (it.state == State.PARTIAL || it.state == State.UNKNOWN || it.state == State.FAILED) }

        /** Whether this item was imported (its files are outside the App and excluded from the total). */
        val outside: Boolean
            get() = parts.any { it.role == Role.OUTSIDE }
    }

    /** Result of one measurement. */
    data class Snapshot(
        val items: List<Item> = emptyList(),
        /** Measurement completion time (0 = never measured). */
        val scannedAt: Long = 0L,
        /** Measurement in progress. */
        val scanning: Boolean = false,
        /**
         * The previous measurement was interrupted (the player left the section).
         *
         * A partial result does not count as "measured today": the next visit must measure again.
         * It lives only in memory—an incomplete measurement is never saved to disk.
         */
        val interrupted: Boolean = false,
    )

    /** Per-item measurement budget: file-count limit. */
    const val MAX_FILES = 500_000

    /** Per-item measurement budget: time limit in milliseconds. */
    const val MAX_MILLIS = 20_000L

    /** Cancellation-check interval in files: the check itself has overhead, but throttling makes it negligible. */
    private const val CANCEL_CHECK_EVERY = 512

    /** Snapshot schema version: discard and recalculate if it cannot be read. */
    const val SCHEMA = "nx2a.usage.v2"

    /** Identifier of the catch-all item: things that take up space but do not correspond to any game in the library. */
    const val ORPHAN_ID = "orphan"

    /** Counters accumulated while measuring a tree (if cancelled, the portion already measured is the lower bound). */
    class Acc {
        var bytes: Long = 0L
        var files: Int = 0
    }

    /**
     * Measure a directory tree, accumulating into [acc].
     *
     * - Directory does not exist ⇒ nothing to count ([State.DONE], 0 bytes): not a failure;
     * - Root directory is unreadable ⇒ [State.FAILED];
     * - An intermediate directory is unreadable or deleted during measurement ⇒ skip it; the whole
     *   result is a lower bound ([State.PARTIAL]);
     * - Budget reached (file count or time) ⇒ stop with a lower bound ([State.PARTIAL]);
     * - Coroutine cancelled ⇒ throw the cancellation exception; the caller keeps the portion already
     *   measured in [acc] as the lower bound.
     */
    suspend fun measure(
        dir: File,
        acc: Acc,
        maxFiles: Int = MAX_FILES,
        maxMillis: Long = MAX_MILLIS,
    ): State {
        if (!dir.exists()) return State.DONE
        val root = try {
            dir.toPath()
        } catch (e: Exception) {
            return State.FAILED
        }
        val deadline = System.nanoTime() + maxMillis * 1_000_000L
        val pending = ArrayDeque<Path>()
        pending.addLast(root)
        var partial = false       // One location is unreadable: the figures are a lower bound.
        var budgetHit = false     // Budget reached: stop; the figures are a lower bound.
        while (pending.isNotEmpty() && !budgetHit) {
            coroutineContext.ensureActive()
            val current = pending.removeLast()
            val entries: List<Path> = try {
                Files.newDirectoryStream(current).use { it.toList() }
            } catch (e: IOException) {
                if (current == root) return State.FAILED
                // An intermediate directory is unreadable (deleted or no permission): skip it, measure the rest, and report a lower bound.
                partial = true
                continue
            }
            for (path in entries) {
                if (acc.files >= maxFiles || System.nanoTime() >= deadline) {
                    budgetHit = true
                    break
                }
                val attrs = try {
                    Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                } catch (e: IOException) {
                    // Deleted or unreadable during measurement: skip this item; the overall result is a lower bound.
                    partial = true
                    continue
                }
                when {
                    attrs.isDirectory -> pending.addLast(path)
                    attrs.isRegularFile -> {
                        acc.bytes += attrs.size()
                        acc.files++
                    }
                    // Symbolic link: count the link itself (under NOFOLLOW_LINKS, size is the link's own length).
                    attrs.isSymbolicLink -> {
                        acc.bytes += attrs.size()
                        acc.files++
                    }
                    // Device nodes, pipes, etc.: do not count them.
                    else -> Unit
                }
                if (acc.files % CANCEL_CHECK_EVERY == 0) coroutineContext.ensureActive()
            }
        }
        return if (partial || budgetHit) State.PARTIAL else State.DONE
    }

    /**
     * Content fingerprint for this directory segment: its top-level entries (name + type).
     *
     * Only the top level is examined, and only **names**: adding or removing a data pack or build
     * directory changes exactly that level, meaning "there is one more thing we have not measured".
     * Changes to hundreds of thousands of files below it do not trigger this—they are not "one more
     * thing", so there is no need to measure again today (the player can tap "rescan" for the latest).
     *
     * Directory missing or unreadable ⇒ empty fingerprint.
     */
    fun fingerprintOf(dir: File): String {
        val children = dir.listFiles() ?: return ""
        val sb = StringBuilder()
        for (c in children.sortedBy { it.name }) {
            sb.append(c.name).append(if (c.isDirectory) "/;" else ";")
        }
        return sb.toString()
    }

    /** Whether this timestamp is today (in the device's local timezone). */
    fun isToday(at: Long): Boolean {
        if (at <= 0L) return false
        val zone = ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()
        return day == today
    }

    /**
     * The item's fingerprint for the day: assembled from its segments' fingerprints.
     *
     * An inaccessible segment (card absent) has no fingerprint, so skip it.
     */
    suspend fun itemFingerprint(item: Item, fingerprintOf: suspend (File) -> String): String {
        val sb = StringBuilder()
        for (p in item.parts) {
            if (p.state == State.UNKNOWN) continue
            sb.append(p.role.name).append(':').append(p.path).append('=')
            sb.append(fingerprintOf(File(p.path))).append('|')
        }
        return sb.toString()
    }

    /**
     * Parse a stored fingerprint back into "which segment → which names".
     *
     * The stored format is segment by segment: `role:path=name;name2;|role:path=name3;|`.
     */
    private fun parseFingerprint(fp: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (chunk in fp.split('|')) {
            if (chunk.isEmpty()) continue
            val eq = chunk.indexOf('=')
            if (eq <= 0) continue
            out[chunk.substring(0, eq)] = chunk.substring(eq + 1)
        }
        return out
    }

    /**
     * Whether this item's contents are still the same as when last measured.
     *
     * **Compare only accessible segments**: when the card is absent, no fingerprint can be computed
     * for its segment, and comparing it with the stored fingerprint would never match ⇒ the player
     * would remeasure the workspace every time they opened the section. Just skip the inaccessible
     * segment (it has no figures to compare anyway).
     *
     * Extra segments in the stored record (the player deleted a data pack) are not compared: they
     * are no longer in the inventory.
     */
    suspend fun fingerprintMatches(
        item: Item,
        stored: String,
        fingerprintOf: suspend (File) -> String,
    ): Boolean {
        if (stored.isEmpty()) return false
        val storedParts = parseFingerprint(stored)
        for (p in item.parts) {
            if (p.state == State.UNKNOWN) continue      // Inaccessible: there is nothing to compare.
            val key = p.role.name + ":" + p.path
            val have = storedParts[key] ?: return false  // This segment is absent from the stored record ⇒ the inventory changed.
            if (have != fingerprintOf(File(p.path))) return false
        }
        return true
    }

    /**
     * Measure once (or skip it), then save the result to disk.
     *
     * - Measured today and still the same content ⇒ do not traverse; use the saved result;
     * - Write the file only after finishing: a partial figure does not count as "measured today"
     *   (nothing is written when cancelled);
     * - Publish segment by segment: publish each segment as soon as it is measured ([publish]),
     *   without waiting for all of them.
     *
     * [measureItem] measures one segment, [fingerprintOf] computes a content fingerprint (both are
     * placed on a background thread by the caller), and [target] is the on-disk destination.
     */
    suspend fun scanAndSave(
        snapshot: Snapshot,
        target: File,
        force: Boolean = false,
        publish: (Snapshot) -> Unit = {},
        fingerprintOf: suspend (File) -> String = { StorageUsage.fingerprintOf(it) },
        measureItem: suspend (File, Acc) -> State,
    ): Snapshot {
        if (!force && !snapshot.interrupted && snapshot.scannedAt > 0L && isToday(snapshot.scannedAt)) {
            // Measured today: check whether it was the current content (a new game / pack in the inventory ⇒ measure again).
            var same = true
            for (item in snapshot.items) {
                if (item.parts.any { it.state == State.PENDING }) { same = false; break }
                if (!fingerprintMatches(item, item.fingerprint, fingerprintOf)) { same = false; break }
            }
            if (same) return snapshot
        }
        // Before rescanning, invalidate the old figures: this round's total is accumulated only from this round's measurements,
        // rather than presenting the previous round's figures as current usage (inaccessible segments have no figures and are left alone).
        var current = snapshot.resetMeasured().copy(scanning = true)
        publish(current)
        try {
            for (item in current.items) {
                for (p in item.parts) {
                    // Do not measure inaccessible items (card absent): label them honestly as "inaccessible, size unknown".
                    if (p.state == State.UNKNOWN) continue
                    // Start measuring this segment: mark it "measuring" first so that segment moves in the panel.
                    current = current.withPart(item.id, p.role, p.path) { it.copy(state = State.RUNNING) }
                    publish(current)
                    val acc = Acc()
                    val state = try {
                        measureItem(File(p.path), acc)
                    } catch (e: CancellationException) {
                        // The panel was closed: keep the segment already measured as a lower bound (partial, not saved to disk).
                        current = current.withPart(item.id, p.role, p.path) {
                            it.copy(bytes = acc.bytes, files = acc.files, state = State.PARTIAL)
                        }
                        publish(current)
                        throw e
                    }
                    current = current.withPart(item.id, p.role, p.path) {
                        it.copy(bytes = acc.bytes, files = acc.files, state = state)
                    }
                    publish(current)
                }
                val fp = itemFingerprint(item, fingerprintOf)
                current = current.withFingerprint(item.id, fp)
                publish(current)
            }
            current = current.copy(scannedAt = System.currentTimeMillis(), scanning = false)
            publish(current)
            write(target, current)
            return current
        } catch (e: CancellationException) {
            // A partial result does not count as "measured today": measure again on the next visit (this version lives only in memory).
            current = current.copy(scanning = false, interrupted = true)
            publish(current)
            throw e
        } catch (e: Exception) {
            current = current.copy(scanning = false)
            publish(current)
            throw e
        }
    }

    /**
     * Replace one segment in an item (for progress publication).
     *
     * **Publish a new list every time**: the published snapshot must be an immutable value. Keeping a
     * reference to a list that is still being mutated hides whether "this version is newer than the
     * last" (the two snapshots look the same), so the UI skips an update—the total stays stale while
     * the rows show new figures.
     */
    private fun Snapshot.withPart(id: String, role: Role, path: String, transform: (Part) -> Part): Snapshot =
        copy(items = items.map { item ->
            if (item.id != id) item
            else item.copy(parts = item.parts.map { p ->
                if (p.role == role && p.path == path) transform(p) else p
            })
        })

    /** Reset the segments to be measured to "unmeasured" (invalidate old figures before rescanning). */
    private fun Snapshot.resetMeasured(): Snapshot =
        copy(items = items.map { item ->
            item.copy(parts = item.parts.map { p ->
                if (p.state == State.UNKNOWN) p else p.copy(bytes = 0L, files = 0, state = State.PENDING)
            })
        })

    /** Replace an item's fingerprint. */
    private fun Snapshot.withFingerprint(id: String, fingerprint: String): Snapshot =
        copy(items = items.map { if (it.id == id) it.copy(fingerprint = fingerprint) else it })

    /** Write one measurement as JSON (for saving to disk). */
    fun render(snapshot: Snapshot): String {
        val root = JSONObject()
        root.put("schema", SCHEMA)
        root.put("measuredAt", snapshot.scannedAt)
        val items = JSONArray()
        snapshot.items.forEach { item ->
            val parts = JSONArray()
            item.parts.forEach { p ->
                parts.put(JSONObject()
                    .put("role", p.role.name)
                    .put("path", p.path)
                    .put("bytes", p.bytes)
                    .put("files", p.files)
                    .put("state", p.state.name))
            }
            items.put(JSONObject()
                .put("id", item.id)
                .put("name", item.name)
                .put("icon", item.icon)
                .put("fp", item.fingerprint)
                .put("parts", parts))
        }
        root.put("items", items)
        return root.toString()
    }

    /** Read a saved measurement (treat an unreadable one as absent). */
    fun parse(text: String): Snapshot? = try {
        val root = JSONObject(text)
        if (root.optString("schema") != SCHEMA) null
        else {
            val items = mutableListOf<Item>()
            val array = root.optJSONArray("items") ?: JSONArray()
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val id = o.optString("id").takeIf { it.isNotEmpty() } ?: continue
                val parts = mutableListOf<Part>()
                val partsArray = o.optJSONArray("parts") ?: JSONArray()
                for (j in 0 until partsArray.length()) {
                    val po = partsArray.optJSONObject(j) ?: continue
                    val role = runCatching { Role.valueOf(po.optString("role")) }.getOrDefault(Role.PACK)
                    parts += Part(
                        role = role,
                        path = po.optString("path"),
                        bytes = po.optLong("bytes"),
                        files = po.optInt("files"),
                        state = runCatching { State.valueOf(po.optString("state")) }.getOrDefault(State.DONE),
                    )
                }
                items += Item(
                    id = id,
                    name = o.optString("name").ifEmpty { id },
                    icon = o.optString("icon"),
                    parts = parts,
                    fingerprint = o.optString("fp"),
                )
            }
            Snapshot(items = items, scannedAt = root.optLong("measuredAt"))
        }
    } catch (e: Exception) {
        null
    }

    /** Write one measurement to disk (treat an unreadable one as absent). */
    fun write(target: File, snapshot: Snapshot) {
        runCatching { target.writeText(render(snapshot)) }
    }

    /** Read one measurement from disk (null if absent). */
    fun read(target: File): Snapshot? {
        if (!target.isFile) return null
        val text = runCatching { target.readText() }.getOrNull() ?: return null
        return parse(text)
    }
}

/** Storage statistics operations consumed by the storage feature and replaceable in JVM tests. */
interface StorageUsageController {
    val snapshot: StorageUsage.Snapshot
    fun load()
    suspend fun prepare()
    suspend fun scan(force: Boolean = false)
}
