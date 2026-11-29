package com.nx.android.agent.ui

import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.parseMarkdown
import com.nx.android.agent.AgentMessage
import com.nx.android.agent.AgentRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The markdown is parsed ahead of time, so the answers reach the screen with their final height:
 * the list does not jump while the player reads it, and the first open lands at the true bottom.
 *
 * The parsing lives in the conversation state, not in the panel: the panel is not composed on a
 * cold start, so a prewarm there would only start when the player opens the drawer — too late.
 */
class AgentMarkdownCacheTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun cache() = AgentMarkdownCache(scope)

    @Test
    fun `the answers are parsed ahead of the screen`() = runBlocking {
        val cache = cache()
        val messages = listOf(
            AgentMessage(1L, AgentRole.USER, "看日志"),
            AgentMessage(2L, AgentRole.ASSISTANT, "## 原因\n\n着色器切分失败"),
        )
        cache.ensureAll(messages, streamingId = null)
        withTimeout(10_000) { cache.ready.first { it.containsKey(2L) } }
        assertTrue(cache.ready.value.containsKey(2L))
    }

    @Test
    fun `the message being written waits for the turn to end`() = runBlocking {
        val cache = cache()
        val messages = listOf(
            AgentMessage(1L, AgentRole.ASSISTANT, "正在写"),
            AgentMessage(2L, AgentRole.ASSISTANT, "写完了"),
        )
        cache.ensureAll(messages, streamingId = 1L)
        withTimeout(10_000) { cache.ready.first { it.containsKey(2L) } }
        // Do not lay out the message being generated: lay it out after this turn ends
        assertFalse(cache.ready.value.containsKey(1L))
    }

    @Test
    fun `the player's own words are not parsed`() = runBlocking {
        val cache = cache()
        cache.ensureAll(listOf(AgentMessage(7L, AgentRole.USER, "看日志")), streamingId = null)
        // The user side is shown as-is, no formatting needed
        assertFalse(cache.ready.value.containsKey(7L))
    }

    @Test
    fun `a message is parsed once`() = runBlocking {
        val cache = cache()
        val message = AgentMessage(3L, AgentRole.ASSISTANT, "## 标题")
        cache.ensureAll(listOf(message), streamingId = null)
        withTimeout(10_000) { cache.ready.first { it.containsKey(3L) } }
        val first = cache.ready.value[3L]
        // Prepare again: still the same copy, parsing does not rerun
        cache.ensureAll(listOf(message), streamingId = null)
        assertEquals(first, cache.ready.value[3L])
    }

    /**
     * Switching conversations: no old AST entry is kept.
     *
     * Message ids restart from the beginning in each conversation — the new conversation's 2nd message collides with the old conversation's 2nd message's key,
     * so the old answer gets rendered as the new one. After clearing, the cache is empty and the new answer formats itself.
     */
    @Test
    fun `a new conversation starts with an empty cache`() = runBlocking {
        val cache = cache()
        cache.ensureAll(listOf(AgentMessage(2L, AgentRole.ASSISTANT, "上一段对话的答案")), streamingId = null)
        withTimeout(10_000) { cache.ready.first { it.containsKey(2L) } }

        cache.clear()

        assertTrue(cache.ready.value.isEmpty())
    }

    @Test
    fun `the cache fills again after a clear`() = runBlocking {
        val cache = cache()
        cache.ensureAll(listOf(AgentMessage(2L, AgentRole.ASSISTANT, "上一段对话的答案")), streamingId = null)
        withTimeout(10_000) { cache.ready.first { it.containsKey(2L) } }
        cache.clear()

        cache.ensureAll(listOf(AgentMessage(2L, AgentRole.ASSISTANT, "新对话的答案")), streamingId = null)

        withTimeout(10_000) { cache.ready.first { it.containsKey(2L) } }
        assertTrue(cache.ready.value.containsKey(2L))
    }

    /**
     * A parse that started before the clear is not accepted when it lands: the old conversation's answer must not slip back in.
     */
    @Test
    fun `a parse that lands after the clear does not come back`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cache = AgentMarkdownCache(scope) { text ->
            gate.await()   // Parsing is stuck here, waiting for the test to let it go
            (parseMarkdown(text) as? State.Success)?.let { PreparsedMarkdownState(it) }
        }
        try {
            cache.ensure(2L, "上一段对话的答案")
            // Parsing has started (waiting on the latch); switch conversations now
            cache.clear()
            gate.complete(Unit)

            // Give it a moment to land: the one that lands must not appear again
            delay(500)
            assertTrue(cache.ready.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}

/**
 * The first open lands at the conversation's true bottom — and it gets exactly one chance:
 * marking it done before the messages are there means the drawer never lands at all.
 */
class AgentFirstOpenTest {

    @Test
    fun `the first open follows the bottom`() {
        assertTrue(shouldFollowToBottom(open = true, followed = false, messageCount = 3))
    }

    @Test
    fun `a closed drawer does not follow`() {
        assertFalse(shouldFollowToBottom(open = false, followed = false, messageCount = 3))
    }

    @Test
    fun `the second open keeps the place the player left`() {
        assertFalse(shouldFollowToBottom(open = true, followed = true, messageCount = 3))
    }

    @Test
    fun `no messages yet means no chance is spent`() {
        assertFalse(shouldFollowToBottom(open = true, followed = false, messageCount = 0))
    }
}
