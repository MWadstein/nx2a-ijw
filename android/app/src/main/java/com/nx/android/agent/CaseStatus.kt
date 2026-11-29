package com.nx.android.agent

import org.json.JSONObject

/**
 * Case status: the message emitted by the pi agent itself.
 *
 * The assistant writes an nx-case fenced block at the end of its answer:
 *
 * ```nx-case
 * {"status": "fixed", "ids": "0100E8B028B54000", "summary": "The Legend of Heroes: Trails in the Sky 1st Chapter  black-screen issue is fixed"}
 * ```
 *
 * The App recognizes this format and renders it as a notice (such as "Fixed—Try it now"); if the assistant does not write this block,
 * nothing appears—this card reports what the assistant said, not something the App inferred.
 *
 * The convention is documented in the instructions (assets/nx2a/AGENTS.md and gamespec.md): include this block
 * only when the case status changes and the player should see it.
 */
data class AgentCaseStatus(
    /** fixed (fixed) / not-fixed (tried but did not work) / open (still open); pending confirmation goes through the confirmation gate, not here. */
    val status: String,
    /** That game's title ID: "Try it now" needs to know which game to launch. */
    val ids: String = "",
    /** One sentence: what was fixed and what remains (in the player's own language). */
    val summary: String = "",
)

/** The block sent by the assistant: extract it from a piece of text, leave the body, and take the status. */
object CaseStatusFormat {

    /** Name of the fenced block: the assistant writes ```nx-case. */
    const val FENCE = "nx-case"

    /** The three statuses the assistant can report. Others (pending confirmation, omitted) do not count. */
    val STATUSES = setOf("fixed", "not-fixed", "open")

    private val BLOCK = Regex("```$FENCE[ \\t]*\\r?\\n(.*?)```", RegexOption.DOT_MATCHES_ALL)

    /**
     * Extract the case status from a piece of text.
     *
     * @return The body (with the block removed) and the status (null if absent). If there are multiple blocks, the last one wins.
     */
    fun extract(text: String): Pair<String, AgentCaseStatus?> {
        var status: AgentCaseStatus? = null
        val stripped = BLOCK.replace(text) { match ->
            val parsed = parse(match.groupValues[1])
            if (parsed != null) status = parsed
            ""
        }
        return stripped.trimEnd() to status
    }

    /** The lines inside the block: a piece of JSON. If it cannot be parsed, it is not a status. */
    private fun parse(body: String): AgentCaseStatus? {
        val json = runCatching { JSONObject(body.trim()) }.getOrNull() ?: return null
        val state = json.optString("status").trim().lowercase()
        if (state !in STATUSES) return null
        return AgentCaseStatus(
            status = state,
            ids = json.optString("ids").trim(),
            summary = json.optString("summary").trim(),
        )
    }
}
