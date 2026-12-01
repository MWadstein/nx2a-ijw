package com.nx.android.feature.builds

import com.nx.android.domain.GameInfo
import com.nx.android.domain.GameInspector
import com.nx.android.domain.Inspection
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameInfoReaderTest {

    @Test
    fun `the same file is read again, so a changed game folder is seen`() = runTest {
        val inspector = FakeInspector()
        inspector.answers["/games/one.nsp"] = Inspection(GameInfo(titleId = "0100AAAA00000000", packVersion = "v0"))
        val reader = GameInfoReader(inspector, backgroundScope)

        reader.read(File("/games/one.nsp"), "")
        runCurrent()
        assertEquals(1, inspector.calls.size)
        assertEquals("v0", reader.info?.packVersion)

        // the folder changed under it (an update NSP renamed in): the reading is taken again
        inspector.answers["/games/one.nsp"] = Inspection(GameInfo(titleId = "0100AAAA00000000", packVersion = "v65536"))
        reader.read(File("/games/one.nsp"), "")
        runCurrent()
        // no cache: the guest ran again, and the fresh answer is what the page sees
        assertEquals(2, inspector.calls.size)
        assertEquals(2, reader.reads)
        assertEquals("v65536", reader.info?.packVersion)
    }

    @Test
    fun `an answer that arrives after another file was picked is dropped`() = runTest {
        val inspector = FakeInspector()
        val gate = CompletableDeferred<Inspection?>()
        inspector.gates["/games/one.nsp"] = gate
        inspector.answers["/games/two.nsp"] = Inspection(GameInfo(titleId = "0100BBBB00000000"))
        val reader = GameInfoReader(inspector, backgroundScope)

        reader.read(File("/games/one.nsp"), "")
        runCurrent()
        reader.read(File("/games/two.nsp"), "")
        runCurrent()
        gate.complete(Inspection(GameInfo(titleId = "0100AAAA00000000")))
        runCurrent()

        // the late answer belongs to the file the player left behind
        assertEquals("0100BBBB00000000", reader.info?.titleId)
    }

    @Test
    fun `clearing the target puts the answer away`() = runTest {
        val inspector = FakeInspector()
        inspector.answers["/games/one.nsp"] = Inspection(GameInfo(titleId = "0100AAAA00000000"))
        val reader = GameInfoReader(inspector, backgroundScope)

        reader.read(File("/games/one.nsp"), "")
        runCurrent()
        assertEquals("0100AAAA00000000", reader.info?.titleId)

        reader.clear()
        assertNull(reader.info)
        assertEquals(false, reader.reading)
    }

    @Test
    fun `a file the porter could not read keeps its own words`() = runTest {
        val inspector = FakeInspector()
        inspector.answers["/games/broken.nsp"] = Inspection(
            failure = "broken.nsp is truncated: x.nca runs 8 bytes past the end of the file")
        val reader = GameInfoReader(inspector, backgroundScope)

        reader.read(File("/games/broken.nsp"), "")
        runCurrent()
        // nothing was read, but the page has something to show and to refuse the port with
        assertNull(reader.info)
        assertEquals("broken.nsp is truncated: x.nca runs 8 bytes past the end of the file", reader.failure)

        // another file's reading puts the words away
        inspector.answers["/games/ok.nsp"] = Inspection(GameInfo(titleId = "0100AAAA00000000"))
        reader.read(File("/games/ok.nsp"), "")
        runCurrent()
        assertEquals("", reader.failure)
        assertEquals("0100AAAA00000000", reader.info?.titleId)

        // and so does clearing the target
        inspector.answers["/games/broken.nsp"] = Inspection(failure = "no game found")
        reader.read(File("/games/broken.nsp"), "")
        runCurrent()
        assertEquals("no game found", reader.failure)
        reader.clear()
        assertNull(reader.info)
        assertEquals("", reader.failure)
    }

    private class FakeInspector : GameInspector {
        val calls = mutableListOf<String>()
        val answers = HashMap<String, Inspection>()
        val gates = HashMap<String, CompletableDeferred<Inspection?>>()

        override suspend fun inspect(gameFile: String, keys: String): Inspection {
            calls += gameFile
            gates[gameFile]?.let { return it.await() ?: Inspection() }
            return answers[gameFile] ?: Inspection()
        }
    }
}
