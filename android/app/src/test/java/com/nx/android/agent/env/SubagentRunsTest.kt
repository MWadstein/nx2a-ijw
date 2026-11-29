package com.nx.android.agent.env

import com.nx.android.agent.AgentSubagent
import com.nx.android.agent.AgentSubagentCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Combine finished and running entries into one list: ordering, and where types and tasks come from.
 *
 * One record = one run. When the same agent runs a second time, the ID stays the same but there is another record—the UI must distinguish them.
 */
class SubagentRunsTest {

    private fun finished(
        id: String,
        startedAt: Long,
        status: String = "completed",
        prompt: String? = null,
    ) = AgentSubagent(
        id = id,
        type = "general-purpose",
        description = "Run marker echo",
        status = status,
        startedAt = startedAt,
        completedAt = startedAt + 100,
        prompt = prompt,
    )

    private fun transcript(
        id: String,
        prompt: String,
        spawnedAt: Long,
        runIndex: Int = 1,
        interrupted: Boolean = false,
        messages: List<org.json.JSONObject> = emptyList(),
    ) = SubagentTranscripts.Transcript(
        agentId = id,
        prompt = prompt,
        messages = messages,
        spawnedAt = spawnedAt,
        runIndex = runIndex,
        interrupted = interrupted,
    )

    @Test
    fun `a running run carries what it has spent so far`() {
        // The running entry: sum the usage from each response at the end of its transcript
        val usage = org.json.JSONObject()
            .put("input", 5)
            .put("output", 20)
            .put("cacheRead", 0)
            .put("cacheWrite", 0)
        val answer = org.json.JSONObject().put("role", "assistant").put("usage", usage)
        val merged = SubagentRuns.merge(
            finished = emptyList(),
            live = listOf(transcript("d", "run echo", 40L, messages = listOf(answer))),
            calls = emptyList(),
        )
        assertEquals(25L, merged.first().usage.total)
        assertEquals(20L, merged.first().usage.output)
    }

    @Test
    fun `a finished run wins over its transcript`() {
        val merged = SubagentRuns.merge(
            finished = listOf(finished("a", 10L)),
            live = listOf(transcript("a", "run echo", 10L)),
            calls = emptyList(),
        )
        assertEquals(1, merged.size)
        assertEquals("completed", merged.first().status)
    }

    @Test
    fun `a running run takes its type and its task from the call`() {
        val merged = SubagentRuns.merge(
            finished = emptyList(),
            live = listOf(transcript("b", "run echo MARKER_TEST", 20L)),
            calls = listOf(
                AgentSubagentCall("general-purpose", "Run marker echo", "run echo MARKER_TEST"),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals("running", merged.first().status)
        assertEquals("general-purpose", merged.first().type)
        assertEquals("Run marker echo", merged.first().description)
    }

    @Test
    fun `a running run without a call falls back to its prompt`() {
        val merged = SubagentRuns.merge(
            finished = emptyList(),
            live = listOf(transcript("c", "check the log\nand tell me", 30L)),
            calls = emptyList(),
        )
        assertEquals("check the log", merged.first().description)
        assertEquals("", merged.first().type)
    }

    @Test
    fun `the runs come out oldest first`() {
        val merged = SubagentRuns.merge(
            finished = listOf(finished("a", 10L), finished("b", 40L)),
            live = listOf(transcript("c", "x", 20L)),
            calls = emptyList(),
        )
        assertEquals(listOf("a", "c", "b"), merged.map { it.id })
    }

    @Test
    fun `nothing at all is an empty list`() {
        assertTrue(SubagentRuns.merge(emptyList(), emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `a continued run is not swallowed by the finished one`() {
        // Same agent: the first run finished (one record), the second is running (two user messages in the transcript)
        val merged = SubagentRuns.merge(
            finished = listOf(finished("a", 10L, prompt = "first task")),
            live = listOf(transcript("a", "first task", 20L, runIndex = 2)),
            calls = emptyList(),
        )
        assertEquals(2, merged.size)
        assertEquals("completed", merged[0].status)
        assertEquals("running", merged[1].status)
    }

    @Test
    fun `a continued run shows its own id of the run`() {
        val merged = SubagentRuns.merge(
            finished = listOf(finished("a", 10L)),
            live = listOf(transcript("a", "first task", 20L, runIndex = 2)),
            calls = emptyList(),
        )
        assertEquals(2, merged.map { it.runId }.distinct().size)
    }

    @Test
    fun `a transcript of a run that ended is not a running one`() {
        // One record = one completed run; only one user message in the transcript = one run → nothing is running
        val merged = SubagentRuns.merge(
            finished = listOf(finished("a", 10L)),
            live = listOf(transcript("a", "first task", 20L, runIndex = 1)),
            calls = emptyList(),
        )
        assertEquals(1, merged.size)
        assertEquals("completed", merged.first().status)
    }

    @Test
    fun `the call that started a run is found by its task`() {
        val runs = listOf(finished("a", 10L, prompt = "first task"))
        val link = SubagentRuns.link(
            calls = listOf(
                AgentSubagentCall("gamespec", "Diagnose", "first task", toolCallId = "call-1"),
            ),
            runs = runs,
        )
        assertEquals("a#10", link.byCall["call-1"]?.runId)
    }

    @Test
    fun `the call that continued a run is found by the agent it points at`() {
        // First run (completed) + second run (resumed, currently running)
        val runs = SubagentRuns.merge(
            finished = listOf(finished("a", 10L, prompt = "first task")),
            live = listOf(transcript("a", "first task", 20L, runIndex = 2)),
            calls = emptyList(),
        )
        val link = SubagentRuns.link(
            calls = listOf(
                AgentSubagentCall("gamespec", "Diagnose", "first task", toolCallId = "call-1"),
                AgentSubagentCall(
                    "gamespec", "Implement", "now implement it",
                    resumeId = "a", toolCallId = "call-2",
                ),
            ),
            runs = runs,
        )
        // The first invocation matches the first run; the resumed invocation matches the resumed run
        assertEquals("completed", link.byCall["call-1"]?.status)
        assertEquals("running", link.byCall["call-2"]?.status)
        assertEquals("Implement", link.byRun[link.byCall["call-2"]!!.runId]?.description)
    }

    @Test
    fun `a call without a handle is not linked to anything`() {
        val link = SubagentRuns.link(
            calls = listOf(AgentSubagentCall("gamespec", "Diagnose", "first task")),
            runs = listOf(finished("a", 10L, prompt = "first task")),
        )
        assertTrue(link.byCall.isEmpty())
    }

    @Test
    fun `a run nobody called has no link`() {
        val link = SubagentRuns.link(
            calls = emptyList(),
            runs = listOf(finished("a", 10L)),
        )
        assertNull(link.byRun["a#10"])
    }

    @Test
    fun `a run the app killed is interrupted, not running`() {
        // The app died, and the engine died with it: the transcript stops there and will never gain another line
        val merged = SubagentRuns.merge(
            finished = emptyList(),
            live = listOf(transcript("d", "measure the crash", 40L, interrupted = true)),
            calls = emptyList(),
        )
        assertEquals("interrupted", merged.first().status)
        assertTrue(!merged.first().running)
    }

    @Test
    fun `a run the session switch cut off is interrupted, not running`() {
        // Switching sessions makes the engine interrupt running subagents: the engine adds an "interrupted" record,
        // so that transcript is no longer treated as the running entry
        val merged = SubagentRuns.merge(
            finished = listOf(finished("e", 50L, status = "interrupted")),
            live = listOf(transcript("e", "fix the crash", 50L, runIndex = 1)),
            calls = emptyList(),
        )
        assertEquals(1, merged.size)
        assertEquals("interrupted", merged.first().status)
        assertTrue(!merged.first().running)
        // Interrupted is not failed: it did not fail, it simply did not finish
        assertTrue(!merged.first().failed)
    }

    @Test
    fun `a transcript older than the app process belongs to the last one`() {
        // Left by the previous process: anything written before this process started belongs to the previous process's run
        assertTrue(SubagentRuns.interrupted(writtenAt = 1_000L, processStartedAt = 10_000L))
    }

    @Test
    fun `a transcript the running process wrote is not interrupted`() {
        assertTrue(!SubagentRuns.interrupted(writtenAt = 20_000L, processStartedAt = 10_000L))
        // The first second after startup: grace period
        assertTrue(!SubagentRuns.interrupted(writtenAt = 9_500L, processStartedAt = 10_000L))
        // Never written: unknown, so do not claim otherwise
        assertTrue(!SubagentRuns.interrupted(writtenAt = 0L, processStartedAt = 10_000L))
    }
}
