package com.nx.android.agent.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pointer to the active session: it can be set, retrieved, and cleared for a new session; old content (a session id from a previous version) reads back
 * as merely a mismatched string and is ignored.
 */
class AgentSessionStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store(): AgentSessionStore = AgentSessionStore(folder.newFolder("sessions"))

    @Test
    fun `the pointer starts empty`() {
        assertNull(store().activePath())
    }

    @Test
    fun `the pointer lands where it is put`() {
        val store = store()
        store.setActive("/ somewhere /a-session.jsonl".replace(" ", ""))
        assertEquals("/somewhere/a-session.jsonl", store.activePath())
    }

    @Test
    fun `a new session clears the pointer`() {
        val store = store()
        store.setActive("/somewhere/a.jsonl")
        store.clearActive()
        assertNull(store.activePath())
    }

    @Test
    fun `an old pointer value points at nothing`() {
        // the pointer names a session file; a session id from an older version names no file,
        // so there is no session the app can point at
        val dir = folder.newFolder("sessions")
        File(dir, "_active").writeText("s-1795305443005")
        assertNull(AgentSessionStore(dir).activePath())
    }

    @Test
    fun `the pointer does not take a session id`() {
        // the engine sometimes reports the session's id instead of its file: a pointer to it
        // resolves to no session at all, so the sub-agent panel finds nothing
        val store = store()
        store.setActive("s-1795305443005")
        assertNull(store.activePath())
    }
}
