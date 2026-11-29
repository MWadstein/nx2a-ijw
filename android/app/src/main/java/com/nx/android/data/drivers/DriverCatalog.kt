package com.nx.android.data.drivers

import android.content.Context
import com.nx.android.R
import com.nx.android.domain.drivers.Driver
import com.nx.android.domain.drivers.DriverNote
import com.nx.android.domain.drivers.DriverRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A driver that can be obtained: its name, location, and the GPU vendor it is for. */
/**
 * Drivers available to the App: three builds from Adreno-Tools-Drivers release v39, plus two Turnip 710 builds
 * (a generic build and one tuned specifically for Switch emulators), each with a fixed URL.
 *
 * Do not ask GitHub "what is recent": the unauthenticated API allows only 60 requests per URL per hour, and phones sharing the same egress address often
 * cannot load the listing page; fixed URLs do not have that problem. To update a version, change its URL.
 */
object DriverCatalog {

    private const val BASE = "https://github.com/StevenMXZ/Adreno-Tools-Drivers/releases/download/v39/"
    private const val TURNIP_710 = "https://github.com/Vauzi-17/710/releases/download/4.6/"

    val RELEASES = listOf(
        DriverRelease("Turnip_Gen8_V39.zip", "Turnip Gen8 V39", "Turnip Gen8 V39",
            DriverNote.GPU_8XX, BASE + "Turnip_Gen8_V39.zip"),
        // the Switch build first: it is the one this app's games want (a Switch emulator runs on it)
        DriverRelease("Turnip-710-720-722-v4.6-sw.zip", "Turnip 710 v4.6 (Switch)", "710 720 & 722 v4.6-sw",
            DriverNote.GPU_7XX_8XX_SWITCH, TURNIP_710 + "Turnip-710-720-722-v4.6-sw.zip"),
        DriverRelease("Turnip-710-720-722-v4.6.zip", "Turnip 710 v4.6", "710 720 & 722 v4.6",
            DriverNote.GPU_6XX_7XX_8XX, TURNIP_710 + "Turnip-710-720-722-v4.6.zip"),
        DriverRelease("Turnip_v27.0.0-R2.zip", "Turnip 27.0.0-R2", "Turnip 27.0.0-R2",
            DriverNote.GPU_7XX, BASE + "Turnip_v27.0.0-R2.zip"),
        DriverRelease("Turnip_v27.0.0-R2-Oneui.zip", "Turnip 27.0.0-R2 (OneUI)", "Turnip 27.0.0-R2-Oneui",
            DriverNote.GPU_7XX_ONE_UI, BASE + "Turnip_v27.0.0-R2-Oneui.zip"),
    )

    /** The built-in driver (in assets; no network required). */
    val SHIPPED = RELEASES.first { it.file == "Turnip_Gen8_V39.zip" }

    /**
     * Download and install a driver. Progress ranges from 0 to 1. The download goes into a .part file in the cache, and it counts only once installed—
     * a failed installation will not leave half a driver in the App's directory.
     */
    suspend fun download(context: Context, release: DriverRelease, onProgress: (Float) -> Unit,
                         abis: Array<String> = emptyArray()): Result<Driver> =
        withContext(Dispatchers.IO) {
            val tmp = File(File(context.cacheDir, "driver_download"), release.file + ".part")
            runCatching {
                tmp.parentFile?.mkdirs()
                val conn = (URL(release.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 60000
                    setRequestProperty("User-Agent", "nx2android")
                }
                try {
                    if (conn.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${conn.responseCode}")
                    val total = conn.contentLengthLong.takeIf { it > 0 } ?: 0L
                    conn.inputStream.use { input ->
                        tmp.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var done = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                done += read
                                if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                }
                tmp.inputStream().use { Drivers.install(context, it, abis).getOrThrow() }
            }.also { tmp.delete() }
        }
}
