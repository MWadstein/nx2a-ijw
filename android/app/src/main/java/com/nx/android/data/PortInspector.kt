package com.nx.android.data

import com.nx.android.domain.GameInfoJson
import com.nx.android.domain.GameInspector
import com.nx.android.domain.Inspection
import com.nx.android.domain.environment.GuestProcessLauncher
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The porter's own reading of a game file: `porter inspect --json` in the guest.
 *
 * It is the same reading the desktop GUI takes when the player picks a file, so the app and the desktop tool
 * say the same things about the same game. The guest's Python starts in seconds, so the caller keeps the answer
 * and does not ask twice for the same file.
 */
@Singleton
class PortInspector @Inject constructor(
    private val launcher: GuestProcessLauncher,
) : GameInspector {

    override suspend fun inspect(gameFile: String, keys: String): Inspection = withContext(Dispatchers.IO) {
        val args = mutableListOf("-m", "porter", "inspect", gameFile, "--json")
        if (keys.isNotBlank()) args += listOf("-k", keys)
        val process = runCatching { launcher.guest(args) }.getOrNull()
            ?: return@withContext Inspection(failure = "the porting tools did not start")
        val (out, err) = output(process, TIMEOUT_MS)
        val info = GameInfoJson.decode(out)
        val why = if (info == null) GameInfoJson.failure(out) else ""
        // the porter says why in the report itself when it cannot read the file; a guest that crashed or hung
        // writes nothing usable, so its last line stands in for the answer
        val failure = when {
            info != null -> ""
            why.isNotEmpty() -> why
            else -> err.lines().lastOrNull { it.isNotBlank() }?.trim() ?: "the game file could not be read"
        }
        Inspection(info, failure)
    }

    /**
     * The guest's output, read until it is done: the report on stdout and the rest of the text on stderr.
     *
     * The reading stops when the process is gone. A guest that hangs is killed and nothing comes back — the
     * caller treats it as "no answer" rather than waiting forever.
     */
    private fun output(process: Process, timeoutMs: Long): Pair<String, String> {
        val out = StringBuilder()
        val err = StringBuilder()
        fun pump(stream: java.io.InputStream, into: StringBuilder) = Thread {
            runCatching { stream.bufferedReader().forEachLine { into.append(it).append('\n') } }
        }.apply { isDaemon = true; start() }
        pump(process.inputStream, out)
        pump(process.errorStream, err)
        if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            return "" to ""
        }
        return out.toString() to err.toString()
    }

    companion object {
        /** The guest Python starts in seconds; a read that takes longer than this is not going to arrive. */
        const val TIMEOUT_MS = 90_000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class InspectorDataModule {
    @Binds
    @Singleton
    abstract fun bindGameInspector(impl: PortInspector): GameInspector
}
