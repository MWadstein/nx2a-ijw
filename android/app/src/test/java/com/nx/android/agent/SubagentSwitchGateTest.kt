package com.nx.android.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gate before switching sessions: ask the player first if the current session has running subtasks.
 *
 * Subagents live with the session—switching away interrupts the running ones. This gate checks only one thing:
 * whether anything is still running.
 */
class SubagentSwitchGateTest {

    private fun run(status: String) = AgentSubagent(
        id = "a1",
        type = "gamespec",
        description = "fix the crash",
        status = status,
    )

    @Test
    fun `a running sub-agent asks before the session is switched away`() {
        assertTrue(needsConfirmBeforeSwitch(listOf(run("running"))))
    }

    @Test
    fun `a finished one does not ask`() {
        assertFalse(needsConfirmBeforeSwitch(listOf(run("completed"))))
    }

    @Test
    fun `an interrupted one does not ask`() {
        // An interrupted run is no longer running: it will not do anything more and cannot stop the player from going elsewhere
        assertFalse(needsConfirmBeforeSwitch(listOf(run("interrupted"))))
    }

    @Test
    fun `a failed one does not ask`() {
        assertFalse(needsConfirmBeforeSwitch(listOf(run("error"))))
    }

    @Test
    fun `nothing running means nothing to ask`() {
        assertFalse(needsConfirmBeforeSwitch(emptyList()))
    }

    @Test
    fun `one running among the finished ones still asks`() {
        assertTrue(needsConfirmBeforeSwitch(listOf(run("completed"), run("running"))))
    }
}
