package com.nx.android.agent.ui

import com.mikepenz.markdown.model.MarkdownState
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.parseMarkdown
import com.nx.android.agent.AgentMessage
import com.nx.android.agent.AgentRole
import java.util.LinkedHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Markdown preparse cache: parsing is completed in the background ahead of time so the height is correct as soon as an item appears.
 *
 * The rendering library parses asynchronously itself—it starts only when an item scrolls into view, then the height changes again once parsing finishes. Scrolling a long answer
 * therefore stutters and jumps: the estimated height is a guess, and the true height appears only after parsing completes. Preparing
 * the AST ahead of time means scrolling no longer waits for it, and the height does not need to change again.
 *
 * The cache is bounded (retaining the most recent batch): memory use stays bounded; when scrolling back to a very old message, it may already have been evicted, in which case fall back
 * to the library's own asynchronous parsing (that message's height will still jump once).
 *
 * Switching conversations requires clearing the cache: an item's key is its message id, and ids restart from 1 in a new session (1, 2, 3……)—
 * message 2 in the new conversation would collide with message 2 in the old one, causing the old answer's AST to be used and the previous
 * conversation's answer to appear on screen. Clearing plus a generation counter (which rejects parses started before the clear) is what makes this safe.
 *
 * @param parse Parse a piece of text (tests can supply a controllable implementation)
 */
class AgentMarkdownCache(
    private val scope: CoroutineScope,
    private val parse: suspend (String) -> MarkdownState? = { text ->
        (parseMarkdown(text) as? State.Success)?.let { PreparsedMarkdownState(it) }
    },
) {

    private companion object {
        /** How many entries to retain: enough for the player to browse a conversation without exhausting memory. */
        const val KEEP = 50
    }

    private val lock = Any()
    private val parsed = LinkedHashMap<Long, MarkdownState>(0, 0.75f, true)
    /** The source text for each prepared AST: if the text changes, it must be prepared again. */
    private val parsedText = LinkedHashMap<Long, String>(0, 0.75f, true)
    private val inFlight = mutableSetOf<Long>()
    /** Entries that could not be parsed (id → text): retrying the same text would produce the same result, so do not retry it repeatedly. */
    private val failed = LinkedHashMap<Long, String>()
    /** Number of clears: reject a parse that finishes if it was started before a clear. */
    private var generation = 0L
    private val _ready = MutableStateFlow<Map<Long, MarkdownState>>(emptyMap())

    /** Successfully parsed entries: items are retrieved by id. */
    val ready: StateFlow<Map<Long, MarkdownState>> = _ready.asStateFlow()

    /**
     * Prepare the ASTs for these messages: prepare assistant messages, but wait for the one currently being generated to finish.
     *
     * This step belongs in the state layer (not the panel)—on a cold panel start, nothing is composed at all, so prewarming there would accomplish nothing:
     * parsing would begin only at first open, and scrolling to the bottom would stop halfway. Starting here at app launch means the height is already set at first open.
     */
    fun ensureAll(messages: List<AgentMessage>, streamingId: Long?) {
        for (m in messages) {
            if (m.role != AgentRole.ASSISTANT) continue
            if (m.id == streamingId) continue   // The message currently being generated: lay it out after this round finishes.
            ensure(m.id, m.text)
        }
    }

    /** Is this message's AST ready? If not, prepare a copy in the background. */
    fun ensure(id: Long, text: String) {
        if (text.isBlank()) return
        val gen = synchronized(lock) {
            // Already prepared: it counts only if the text is still the same. If the text changes (the assistant's case-status block is stripped),
            // prepare it again—otherwise the screen keeps an old AST.
            if (parsed.containsKey(id) && parsedText[id] == text) return
            if (failed[id] == text) return   // This text could not be parsed: retry after the text changes.
            if (!inFlight.add(id)) return
            generation
        }
        scope.launch(Dispatchers.Default) {
            val ready = try {
                parse(text)
            } catch (t: Throwable) {
                null
            }
            synchronized(lock) {
                inFlight.remove(id)
                // The cache was cleared: this parse belongs to the old conversation, so do not let it return.
                if (gen != generation) return@synchronized
                if (ready != null) {
                    parsed[id] = ready
                    parsedText[id] = text
                    while (parsed.size > KEEP) {
                        val oldest = parsed.keys.firstOrNull() ?: break
                        parsed.remove(oldest)
                        parsedText.remove(oldest)
                    }
                } else {
                    // Parsing failed: remember this text instead of retrying it on every refresh.
                    failed[id] = text
                    while (failed.size > KEEP) {
                        val oldest = failed.keys.firstOrNull() ?: break
                        failed.remove(oldest)
                    }
                }
            }
            if (ready != null) _ready.value = synchronized(lock) { parsed.toMap() }
        }
    }

    /**
     * Switching conversations: keep none of the old ASTs.
     *
     * Message ids restart independently for each conversation—message 2 in the new conversation would collide with the
     * key for message 2 in the old one, and the screen would render the old answer as the new answer. After clearing, the cache is empty, and the rendering library parses the current
     * text itself (a parse started before the clear is not allowed to return either).
     */
    fun clear() {
        synchronized(lock) {
            generation++
            parsed.clear()
            parsedText.clear()
            failed.clear()
            inFlight.clear()
        }
        _ready.value = emptyMap()
    }
}

/** Already-parsed Markdown: hand it directly to the renderer without waiting for another parse. */
class PreparsedMarkdownState(private val parsed: State.Success) : MarkdownState {
    private val flow = MutableStateFlow<State>(parsed)
    override val state: StateFlow<State> = flow.asStateFlow()
    override val links: StateFlow<Map<String, String?>> = MutableStateFlow(emptyMap())
    override suspend fun parse(): State = parsed
}
