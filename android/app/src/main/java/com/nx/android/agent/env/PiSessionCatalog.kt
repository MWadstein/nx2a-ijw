package com.nx.android.agent.env

import com.nx.android.agent.runtime.AgentEngineStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject

/**
 * How to read the engine's session catalog: one jsonl file is one session, newest first.
 *
 * The engine's RPC has no "list sessions" command—the catalog is one of the few things the app must enumerate itself.
 * Keep the coupling contained here: use only the filename, timestamps, and the session name in the file header;
 * all message content goes through RPC, without parsing its internal format.
 */
@Singleton
class PiSessionCatalog internal constructor(private val home: File) {

    /** The one used for injection: the session catalog is under the engine's own HOME. */
    @Inject
    constructor(engine: AgentEngineStore) : this(engine.home)

    /** One row in the dropdown: the session file's path, title, and last activity time. */
    data class Entry(val path: String, val title: String, val updatedAt: Long)

    /** All of the engine's sessions, newest first. If the directory is missing (engine not installed/no sessions yet), return an empty list. */
    fun list(): List<Entry> {
        return sessionFiles().mapNotNull { f ->
            val head = headOf(f)
            // A subagent's own session is not the player's: its header says which agent spawned it.
            if (head.isSubagent) return@mapNotNull null
            Entry(f.absolutePath, head.title, f.lastModified())
        }.sortedByDescending { it.updatedAt }
    }

    /**
     * The session the engine is currently responding in: the newest **player** session file.
     *
     * The engine writes this turn into the session file it is responding in, so the newest player file is the current session.
     * Subagent session files are being written at the same time and are skipped—they do not belong to any player session.
     *
     * Why this is needed: the engine's `_active` pointer is set to the real path only when a turn **ends**, and subagents run during that turn.
     * Thus, a subagent spawned in the first turn cannot find its own transcript (the panel is empty), and only sees it in the second turn.
     * The pointer is "the answer as of the end of the previous turn"; this gives "the answer right now".
     */
    fun current(): Entry? {
        for (f in sessionFiles().sortedByDescending { it.lastModified() }) {
            val head = headOf(f)
            if (head.isSubagent) continue
            return Entry(f.absolutePath, head.title, f.lastModified())
        }
        return null
    }

    /** The engine's session files (across all working directories). */
    private fun sessionFiles(): List<File> {
        val sessions = File(home, ".pi/agent/sessions")
        return sessions.listFiles { f -> f.isDirectory }
            ?.flatMap { dir -> dir.listFiles { f -> f.isFile && f.extension == "jsonl" }?.toList() ?: emptyList() }
            .orEmpty()
    }

    /** The session's head: its name, and whether a sub-agent owns it. */
    private data class Head(val title: String, val isSubagent: Boolean)

    /**
     * Title: prefer the session name—sessions we create write the name into the header during the first turn,
     * so reading a small part of the header is enough; if it is absent (an older session from elsewhere), fall back to the timestamp in the filename.
     *
     * The same header answers another question: who owns this session. A subagent's session header names its parent session;
     * a player's does not—so subagent sessions stay out of the player's list.
     */
    private fun headOf(f: File): Head {
        var name: String? = null
        var isSubagent = false
        runCatching {
            f.inputStream().use { stream ->
                val head = ByteArray(64 * 1024)
                val n = stream.read(head)
                val lines = String(head, 0, n, Charsets.UTF_8).split('\n')
                lines.firstOrNull()?.takeIf { it.isNotBlank() }?.let { first ->
                    val header = runCatching { JSONObject(first) }.getOrNull()
                    if (header != null && !header.optString("parentSession").isNullOrBlank()) {
                        isSubagent = true
                    }
                }
                for (line in lines) {
                    if (!line.contains("\"session_info\"")) continue
                    runCatching { JSONObject(line).optString("name") }.getOrNull()
                        ?.takeIf { it.isNotBlank() }?.let { name = it }
                }
            }
        }
        return Head(name ?: timeTitle(f.name), isSubagent)
    }

    /** Make the timestamp in the filename (UTC) readable in local time. */
    private fun timeTitle(name: String): String {
        val parsed = runCatching {
            SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(name.take(19))
        }.getOrNull()
        return if (parsed != null) {
            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(parsed)
        } else {
            "会话"
        }
    }
}
