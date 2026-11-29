package com.nx.android.agent.env

import com.nx.android.agent.AgentMessage
import com.nx.android.agent.AgentNotification
import com.nx.android.agent.AgentRole
import com.nx.android.agent.AgentSubagentCallParser
import com.nx.android.agent.AgentToolCard
import com.nx.android.agent.AgentToolState
import org.json.JSONObject

/**
 * Engine messages → panel messages: a pure mapping, so JVM tests can feed it JSON directly.
 *
 * One engine "turn" is a run of alternating assistant/toolResult messages after a user message (a turn with tools has more than one model message);
 * one panel turn is two messages: the player's words + the assistant's answer (tools folded inside). This is what collapses that alternating
 * run into the panel's shape:
 *
 * - system is skipped (injected guidance, not rendered)
 * - thinking goes into the turn's other slot (the folded part: the model's own reasoning, not the answer)
 * - the assistant's text parts are joined into the answer body, toolCall parts open a tool card
 * - toolResult is matched back to the card by toolCallId: isError decides success, the first text part becomes the result summary
 * - a custom sub-agent completion notice → a notice card (other custom messages are still ignored)
 * - each assistant's usage.output accumulates = what this turn's answer generated itself
 * - the player's words have the injected blocks stripped ([local state]/[assistant memory]/[page context]), keeping only the part after "player says:"
 * - a turn that never finished (the engine is gone: no trailing assistant with stopReason stop/aborted) → the player message is marked
 *   "interrupted"; the player pressing stop (aborted) is their own ending, not an interruption
 */
object PiHistoryMapper {

    /** The two ways a turn ends: answered (stop) and the player pressed stop (aborted). */
    private val TERMINAL = setOf("stop", "aborted")

    /** The boundary between the injected block and the player's own words. */
    private const val PLAYER_SAYS = "player says:"

    fun map(messages: List<JSONObject>): List<AgentMessage> {
        val out = mutableListOf<AgentMessage>()
        var nextId = 1L

        // The turn being assembled
        var question: String? = null
        var cards = mutableListOf<AgentToolCard>()
        var text = StringBuilder()
        var thinking = StringBuilder()
        var tokens = 0L
        var terminated = false
        val notices = mutableListOf<AgentNotification>()

        fun closeTurn() {
            val words = question ?: return
            out += AgentMessage(nextId++, AgentRole.USER, words, pending = !terminated)
            if (text.isNotEmpty() || cards.isNotEmpty() || notices.isNotEmpty() || thinking.isNotEmpty()) {
                out += AgentMessage(
                    nextId++, AgentRole.ASSISTANT, text.toString(),
                    tools = cards.toList(), thinking = thinking.toString(), tokens = tokens,
                    notifications = notices.toList(),
                )
            }
            cards = mutableListOf()
            text = StringBuilder()
            thinking = StringBuilder()
            tokens = 0L
            terminated = false
            notices.clear()
        }

        for (raw in messages) {
            when (raw.optString("role")) {
                "system" -> Unit

                "user" -> {
                    closeTurn()
                    question = playerWords(raw)
                }

                "assistant" -> {
                    if (question == null) continue   // No player words yet: the session's preamble
                    val parts = raw.optJSONArray("content") ?: continue
                    for (i in 0 until parts.length()) {
                        val p = parts.optJSONObject(i) ?: continue
                        when (p.optString("type")) {
                            "text" -> text.append(p.optString("text"))
                            // The reasoning: the folded part (the model's own reasoning, not the answer)
                            "thinking" -> thinking.append(p.optString("thinking", p.optString("text")))
                            "toolCall" -> {
                                val call = AgentSubagentCallParser.of(
                                    p.optString("name"),
                                    p.optJSONObject("arguments"),
                                    p.optString("id"),
                                )
                                cards += AgentToolCard(
                                    id = p.optString("id"),
                                    name = p.optString("name"),
                                    argsSummary = if (call != null) {
                                        call.description.ifBlank { call.type }
                                    } else {
                                        p.optJSONObject("arguments")?.toString()?.take(60) ?: ""
                                    },
                                    state = AgentToolState.RUNNING,
                                    subagent = call,
                                )
                            }
                        }
                    }
                    raw.optJSONObject("usage")?.let { tokens += it.optLong("output", 0L) }
                    if (raw.optString("stopReason") in TERMINAL) terminated = true
                }

                // The sub-agent finished: the engine drops its completion notice into the conversation, and this stretch is one card
                "custom" -> {
                    val notice = noticeOf(raw) ?: continue
                    if (question == null) {
                        out += AgentMessage(
                            nextId++, AgentRole.ASSISTANT, "", notifications = listOf(notice),
                        )
                    } else {
                        notices.add(notice)
                    }
                }

                "toolResult" -> {
                    if (question == null) continue
                    val idx = cards.indexOfFirst { it.id == raw.optString("toolCallId") }
                    if (idx >= 0) {
                        cards[idx] = cards[idx].copy(
                            state = if (raw.optBoolean("isError")) AgentToolState.FAILED else AgentToolState.DONE,
                            resultSummary = firstText(raw)?.take(80),
                        )
                    }
                }
            }
        }
        closeTurn()
        return out
    }

    /** The player's words: join the text parts, then strip the injected blocks. */
    private fun playerWords(m: JSONObject): String {
        val parts = m.optJSONArray("content")
        val joined = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                if (p.optString("type") == "text") joined.append(p.optString("text"))
            }
        } else if (m.optString("content").isNotBlank()) {
            joined.append(m.optString("content"))
        }
        val words = joined.toString()
        return if (words.contains(PLAYER_SAYS)) words.substringAfterLast(PLAYER_SAYS).trim() else words
    }

    /** Result summary: the first text part. */
    private fun firstText(m: JSONObject): String? {
        val parts = m.optJSONArray("content")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                if (p.optString("type") == "text") return p.optString("text")
            }
            return null
        }
        return m.optString("content").takeIf { it.isNotBlank() }
    }

    /**
     * Sub-agent completion notice: only the one the engine itself sends counts; other custom messages are still ignored.
     */
    private fun noticeOf(m: JSONObject): AgentNotification? {
        if (m.optString("customType") != SubagentNotifications.MESSAGE_TYPE) return null
        val text = firstText(m) ?: m.optString("content")
        if (text.isBlank()) return null
        return SubagentNotifications.parse(text)
    }
}
