package com.nx.android.agent.env

import java.io.File
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * How the engine session directory is read: enumerate, sort by time, title (session name first, falling back to the time).
 */
class PiSessionCatalogTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val zone = TimeZone.getDefault()

    /** The fallback title is a local time: pin the zone so the test reads the same on every machine. */
    @Before
    fun pinTheZone() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
    }

    @After
    fun restoreTheZone() {
        TimeZone.setDefault(zone)
    }

    /** Build a session file: the head is a session header and some entries, optionally ending with a session name line. */
    private fun session(dir: File, name: String, named: String? = null, userText: String = "为啥闪退"): File {
        dir.mkdirs()
        val f = File(dir, name)
        val sb = StringBuilder()
        sb.append("""{"type":"session","version":3,"id":"abc","timestamp":"2026-11-22T10:33:53.596Z","cwd":"/x"}""").append('\n')
        sb.append("""{"type":"message","id":"1","parentId":null,"message":{"role":"user","content":[{"type":"text","text":"$userText"}]}}""").append('\n')
        if (named != null) {
            sb.append("""{"type":"session_info","id":"2","parentId":"1","timestamp":"2026-11-22T13:51:33.513Z","name":"$named"}""").append('\n')
        }
        f.writeText(sb.toString())
        return f
    }

    /** A sub-agent's own session: its parent session is written in the file head. */
    private fun subagentSession(dir: File, name: String, parent: String): File {
        dir.mkdirs()
        val f = File(dir, name)
        f.writeText(
            """{"type":"session","version":3,"id":"sub","timestamp":"2026-11-22T10:33:53.596Z","cwd":"/x","parentSession":"$parent"}""" +
                "\n" +
                """{"type":"message","id":"1","parentId":null,"message":{"role":"user","content":"task"}}""" + "\n",
        )
        return f
    }

    private fun catalog(): PiSessionCatalog = PiSessionCatalog(folder.newFolder("home"))

    @Test
    fun `no sessions is an empty list`() {
        assertTrue(catalog().list().isEmpty())
    }

    @Test
    fun `every session file becomes an entry`() {
        val home = folder.newFolder("home")
        val dir = File(home, ".pi/agent/sessions/--data-user-0-x--")
        session(dir, "2026-11-22T10-33-53-596Z_a.jsonl")
        session(dir, "2026-11-22T11-40-27-295Z_b.jsonl")
        val entries = PiSessionCatalog(home).list()
        assertEquals(2, entries.size)
        assertTrue(entries.all { it.path.endsWith(".jsonl") })
    }

    @Test
    fun `the newest session comes first`() {
        val home = folder.newFolder("home")
        val dir = File(home, ".pi/agent/sessions/--x--")
        val older = session(dir, "2026-11-22T10-33-53-596Z_a.jsonl")
        val newer = session(dir, "2026-11-22T11-40-27-295Z_b.jsonl")
        older.setLastModified(1_000L)
        newer.setLastModified(2_000L)
        val entries = PiSessionCatalog(home).list()
        assertEquals(newer.absolutePath, entries[0].path)
        assertEquals(older.absolutePath, entries[1].path)
    }

    @Test
    fun `the session name is the title`() {
        val home = folder.newFolder("home")
        val dir = File(home, ".pi/agent/sessions/--x--")
        session(dir, "2026-11-22T10-33-53-596Z_a.jsonl", named = "为啥这个游戏闪退")
        assertEquals("为啥这个游戏闪退", PiSessionCatalog(home).list().first().title)
    }

    @Test
    fun `a session without a name falls back to its time`() {
        val home = folder.newFolder("home")
        val dir = File(home, ".pi/agent/sessions/--x--")
        session(dir, "2026-11-22T10-33-53-596Z_a.jsonl")
        val title = PiSessionCatalog(home).list().first().title
        assertTrue(title.contains("11-22"))
        assertTrue(title.contains("18:33"))   // The file name is in UTC, convert to local time
    }

    @Test
    fun `a sub-agent's own session is not the player's`() {
        val home = folder.newFolder("home")
        val dir = File(home, ".pi/agent/sessions/--x--")
        val mine = session(dir, "2026-11-22T10-33-53-596Z_a.jsonl", named = "我的会话")
        subagentSession(dir, "2026-11-22T11-40-27-295Z_b.jsonl", mine.absolutePath)

        val entries = PiSessionCatalog(home).list()
        assertEquals(1, entries.size)
        assertEquals("我的会话", entries[0].title)
    }

    @Test
    fun `a session whose parent is gone is still not the player's`() {
        val home = folder.newFolder("home")
        val dir = File(home, ".pi/agent/sessions/--x--")
        session(dir, "2026-11-22T10-33-53-596Z_a.jsonl")
        subagentSession(dir, "2026-11-22T11-40-27-295Z_b.jsonl", "/gone/parent.jsonl")

        assertEquals(1, PiSessionCatalog(home).list().size)
    }

    @Test
    fun `the current session is the newest one of the player's`() {
        val home = folder.newFolder("home")
        val dir = File(home, ".pi/agent/sessions/--x--")
        val older = session(dir, "2026-11-22T10-33-53-596Z_a.jsonl", named = "上一局")
        val newer = session(dir, "2026-11-22T11-40-27-295Z_b.jsonl", named = "这一局")
        older.setLastModified(1_000L)
        newer.setLastModified(2_000L)

        assertEquals(newer.absolutePath, PiSessionCatalog(home).current()?.path)
    }

    @Test
    fun `a sub-agent's session is never the current one`() {
        val home = folder.newFolder("home")
        val dir = File(home, ".pi/agent/sessions/--x--")
        val mine = session(dir, "2026-11-22T10-33-53-596Z_a.jsonl", named = "我的会话")
        // the sub-agent writes its own session at the same time, and it is the newer file
        val theirs = subagentSession(dir, "2026-11-22T11-40-27-295Z_b.jsonl", mine.absolutePath)
        mine.setLastModified(1_000L)
        theirs.setLastModified(2_000L)

        assertEquals(mine.absolutePath, PiSessionCatalog(home).current()?.path)
    }

    @Test
    fun `no session at all leaves the current one unknown`() {
        assertNull(PiSessionCatalog(folder.newFolder("home")).current())
    }
}
