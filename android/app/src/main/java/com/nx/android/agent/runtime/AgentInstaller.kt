package com.nx.android.agent.runtime

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nx.android.BuildConfig
import com.nx.android.R
import com.nx.android.core.storage.AppPaths
import com.nx.android.data.Env
import com.nx.android.data.PrefsStore
import com.nx.android.data.ProfilesDownloader
import com.nx.android.domain.ProfilesPackage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * The engine's install: download the package this build names, check it, unpack it where the engine
 * reads it, and keep the old one when anything goes wrong.
 *
 * The package is a release asset of the app's own version (the same road the profiles package takes),
 * pinned by the `agent.json` the APK carries. A build whose release does not carry it says so; it
 * never starts a download it cannot verify.
 */
@Singleton
class AgentInstaller @Inject constructor(
    private val paths: AppPaths,
    private val setup: AgentSetup,
    private val secrets: AgentSecrets,
    private val prefs: PrefsStore,
    private val env: Env,
    @ApplicationContext private val ctx: Context,
) {

    sealed interface State {
        data object Idle : State
        data class Downloading(val progress: Float) : State
        data class Failed(val reason: String) : State
        data object Unavailable : State
    }

    /** Whether the release this build names carries the engine; checked without downloading it. */
    enum class Availability { Unknown, Checking, Available, Missing }

    /** The package this build expects (null when the build carries no `agent.json`). */
    val packageInfo: AgentPackage? by lazy {
        runCatching {
            ctx.assets.open("agent.json").use { AgentPackage.read(it.readBytes().toString(Charsets.UTF_8)) }
        }.getOrNull()
    }

    var state by mutableStateOf<State>(State.Idle)
        private set

    /** The release check the section shows before the player presses Install. */
    var availability by mutableStateOf(Availability.Unknown)
        private set
    var availabilityReason by mutableStateOf("")
        private set

    /** What the engine takes on disk; read once in the background and kept for install and uninstall. */
    var installedSize by mutableStateOf(0L)
        private set

    @Volatile private var cancelled = false

    init {
        thread(name = "agent-size") { installedSize = sizeOnDisk() }
    }

    /** How much the installed engine takes on disk (0 when it is not there). */
    private fun sizeOnDisk(): Long = runCatching {
        paths.agentRuntime.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)

    fun install() {
        if (state is State.Downloading) return
        val info = packageInfo ?: run { state = State.Unavailable; return }
        cancelled = false
        state = State.Downloading(0f)
        thread(name = "agent-install") {
            val zip = File(paths.files, "import/agent.zip")
            try {
                val url = ProfilesPackage.assetUrl(ProfilesPackage.tag(BuildConfig.VERSION_NAME), info.name)
                ProfilesDownloader.download(url, zip, { p -> post { state = State.Downloading(p) } }, { cancelled })
                    .getOrThrow()
                // the player may have cancelled or uninstalled while the stream was finishing
                if (cancelled) throw IOException("cancelled")
                if (sha256(zip) != info.sha256) throw IOException("the download did not match this build")
                unpack(zip)
                installedSize = sizeOnDisk()
                setup.refresh()
                post { state = State.Idle }
            } catch (e: Exception) {
                val reason = e.message.orEmpty().ifBlank { "the download failed" }
                post {
                    state = when {
                        cancelled -> State.Idle
                        reason.startsWith("HTTP 404") ->
                            State.Failed(ctx.getString(R.string.agent_install_not_released))
                        else -> State.Failed(reason)
                    }
                }
            } finally {
                zip.delete()
            }
        }
    }

    fun cancel() {
        cancelled = true
        state = State.Idle
    }

    /**
     * Asks the release whether it carries the engine, before the player presses Install. It reads
     * only the response headers: a build whose release has no asset, or a phone with no line, says
     * so on the row instead of turning the attempt into a download.
     */
    fun checkAvailability() {
        if (availability == Availability.Checking) return
        val info = packageInfo ?: return
        availability = Availability.Checking
        availabilityReason = ""
        val url = ProfilesPackage.assetUrl(ProfilesPackage.tag(BuildConfig.VERSION_NAME), info.name)
        thread(name = "agent-check") {
            var code = 0
            var failed = false
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("User-Agent", "nx2android")
                    // one byte at most: the headers say whether the asset is there
                    setRequestProperty("Range", "bytes=0-0")
                }
                try {
                    code = conn.responseCode
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                failed = true
            }
            post {
                if (!failed && code in 200..299) {
                    availability = Availability.Available
                } else {
                    availability = Availability.Missing
                    availabilityReason = ctx.getString(
                        if (!failed && (code == 404 || code == 410)) R.string.agent_install_not_released
                        else R.string.agent_error_network,
                    )
                }
            }
        }
    }

    /**
     * Takes the assistant's folder away and nothing else: the engine, the model profiles, the
     * conversations and the memory all live under it. The keystore key and the placement
     * preferences go too; the offer's "shown" flag stays, so the intro does not come back.
     */
    fun remove() {
        cancel()
        thread(name = "agent-uninstall") {
            paths.agent.deleteRecursively()
            File(paths.nxHome, "AGENTS.md").delete()
            File(paths.nxHome, "AGENTS.md.seed").delete()
            secrets.forget()
            post {
                prefs.put(PrefsStore.AGENT_ON, true)
                prefs.put(PrefsStore.AGENT_APP, true)
                prefs.put(PrefsStore.AGENT_BADGE, true)
                installedSize = 0L
                availability = Availability.Unknown
                availabilityReason = ""
                setup.refresh()
                state = State.Idle
            }
        }
    }

    private fun unpack(zip: File) {
        val runtime = paths.agentRuntime
        runtime.parentFile?.mkdirs()
        val tmp = File(runtime.parentFile, "runtime.tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val entry = z.nextEntry ?: break
                val name = entry.name
                if (name.isBlank() || name.startsWith("/") || name.split('/').contains("..")) continue
                val out = File(tmp, name)
                if (entry.isDirectory) {
                    out.mkdirs()
                    continue
                }
                out.parentFile?.mkdirs()
                out.outputStream().use { o -> z.copyTo(o) }
            }
        }
        val pi = File(tmp, "pi")
        if (!pi.isFile) throw IOException("the engine package carries no pi")
        val declared = runCatching {
            JSONObject(File(tmp, "manifest.json").readText()).optString("sha256").trim().lowercase()
        }.getOrDefault("")
        if (declared.isEmpty() || sha256(pi) != declared) throw IOException("the engine did not match its manifest")
        pi.setExecutable(true, false)
        // the engine is built for /lib, which Android does not have: give it the environment's own
        // interpreter while it is still in the temporary folder, so a failure leaves the old engine alone
        env.patchEngine(pi)

        // the swap: the old engine goes aside, the new one takes its place, and only then is the old
        // one dropped. A failure puts the old one back.
        val old = File(runtime.parentFile, "runtime.old")
        old.deleteRecursively()
        if (runtime.exists() && !runtime.renameTo(old)) throw IOException("the old engine could not be moved aside")
        if (!tmp.renameTo(runtime)) {
            old.renameTo(runtime)
            throw IOException("the engine could not be put in place")
        }
        old.deleteRecursively()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun post(block: () -> Unit) {
        Handler(Looper.getMainLooper()).post(block)
    }
}
