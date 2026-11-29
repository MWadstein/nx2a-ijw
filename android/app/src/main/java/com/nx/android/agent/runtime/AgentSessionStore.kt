package com.nx.android.agent.runtime

import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pointer to the active session: which engine session file is the conversation the player is in right now.
 *
 * Session content (messages, tool records, stats) lives in the engine, and the app keeps no second copy;
 * "which conversation the player was last in" is app-level state, so the pointer lives here. Session JSON
 * left behind by older versions sits in the same directory, neither read nor deleted.
 */
@Singleton
class AgentSessionStore internal constructor(private val dir: File) {

    /** The one used for injection: the pointer lives in the assistant's own directory. */
    @Inject
    constructor(workspace: AgentWorkspace) : this(File(workspace.root, "sessions"))

    private val activeFile: File get() = File(dir, "_active")

    /** The engine session file the player is in right now; null when there has been no session yet. */
    fun activePath(): String? =
        activeFile.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotBlank() }?.takeIf { it.endsWith(".jsonl") }

    /** The pointer lands on an engine session file. */
    fun setActive(path: String) {
        // The engine sometimes reports a session id (`s-…`) rather than a file path: no session id can be parsed from that value,
        // and if the pointer stored it, the subagent panel could never find this session's transcript again. The pointer only accepts files.
        if (!path.endsWith(".jsonl")) return
        dir.mkdirs()
        activeFile.writeText(path)
    }

    /** New session: the pointer starts empty; the engine opens a new file when the first prompt goes out, and the pointer follows then. */
    fun clearActive() {
        runCatching { activeFile.delete() }
    }
}
