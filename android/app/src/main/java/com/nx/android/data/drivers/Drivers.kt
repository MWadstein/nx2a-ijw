package com.nx.android.data.drivers

import android.content.Context
import com.nx.android.domain.drivers.Driver
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.ZipInputStream

/**
 * Vulkan drivers the player has installed: one folder per driver in the app's private directory, holding the driver library and its bundled meta.json.
 * One folder per driver is required — every Turnip package from AdrenoTools names its library libvulkan_freedreno.so,
 * so two in the same directory would overwrite each other.
 */
/** What the driver's bundled meta.json says */
data class DriverMeta(val name: String, val version: String, val vendor: String, val library: String)

/**
 * Installed drivers: install, list, delete. Drivers live in the app's own private directory (sdcard cannot be dlopen'd),
 * and the host loads them by absolute path at run time (DM_VK_DRIVER in dm/android/gfx_vk_core.c).
 */
object Drivers {

    private const val META = "meta.json"

    /**
     * Why a driver was refused. A code, not a sentence: the words for it live in the app's own resources
     * (see `ui/Failures.kt`).
     */
    enum class Refusal { NO_DRIVER, NO_LIBRARY, NOT_A_DRIVER, BAD_ELF, WRONG_ABI, NOT_LOADABLE }

    /** A driver that was refused: the reason. */
    class Refused(val refusal: Refusal) : IOException(refusal.name)

    /** The driver bundled with the app (in assets): installable without a network */
    const val SHIPPED_ASSET = "drivers/Turnip_Gen8_V39.zip"
    const val SHIPPED_NAME = "Turnip Gen8 V39"

    /** The marker for a bundled driver: it lives in the folder, so the app's own ones cannot be deleted */
    private const val SHIPPED_MARK = ".shipped"

    /** Where drivers are installed: the app's private directory, one folder per driver */
    fun root(context: Context) = File(context.filesDir, "drivers").apply { mkdirs() }

    /** Driver metadata: name, version, library name. None if it cannot be parsed */
    fun parseMeta(json: String): DriverMeta? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val name = o.optString("name").trim()
        val lib = o.optString("libraryName").trim()
        if (name.isEmpty() || lib.isEmpty()) return null
        return DriverMeta(name, o.optString("driverVersion").trim(), o.optString("vendor").trim(), lib)
    }

    /** Turn a driver's own name into a folder name */
    fun idOf(name: String) = name.trim().replace(Regex("[^A-Za-z0-9._-]+"), "_")

    /**
     * A cheap, pure check of a driver library before it becomes selectable: is it really an ELF shared
     * object for this device? This cannot prove the host can load it (that needs a real dlopen in the
     * game process), but it stops a random .so or a driver built for the wrong CPU from getting in.
     * An empty ABI list skips the machine check — used by JVM tests that write placeholder libraries.
     */
    fun validateLibrary(file: File, abis: Array<String>): Refusal? {
        if (!file.isFile) return Refusal.NO_LIBRARY
        if (!file.name.endsWith(".so", ignoreCase = true)) return Refusal.NOT_A_DRIVER
        if (file.length() < MIN_LIBRARY_BYTES) return Refusal.BAD_ELF
        val head = ByteArray(20)
        try { RandomAccessFile(file, "r").use { it.readFully(head) } }
        catch (e: IOException) { return Refusal.BAD_ELF }
        if (head[0] != 0x7F.toByte() || head[1] != 'E'.code.toByte() || head[2] != 'L'.code.toByte() ||
            head[3] != 'F'.code.toByte() || head[5] != 1.toByte()) return Refusal.BAD_ELF
        val wanted = abis.map(::abiShape).filter { it.first != 0 }
        if (wanted.isNotEmpty()) {
            val elfClass = head[4].toInt() and 0xFF
            val machine = (head[18].toInt() and 0xFF) or ((head[19].toInt() and 0xFF) shl 8)
            if (wanted.none { it.first == elfClass && it.second == machine }) return Refusal.WRONG_ABI
        }
        return null
    }

    /** ELF class (1 = 32-bit, 2 = 64-bit) and e_machine for the ABIs Android can run here. */
    private fun abiShape(abi: String): Pair<Int, Int> = when (abi) {
        "arm64-v8a" -> 2 to 183
        "armeabi-v7a", "armeabi" -> 1 to 40
        "x86_64" -> 2 to 62
        "x86" -> 1 to 3
        else -> 0 to 0
    }

    private const val MIN_LIBRARY_BYTES = 4096L

    /** Installed drivers, sorted by their names */
    fun list(context: Context): List<Driver> =
        root(context).listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.mapNotNull { read(it) }?.sortedBy { it.label.lowercase() } ?: emptyList()

    private fun read(dir: File): Driver? {
        val meta = parseMeta(runCatching { File(dir, META).readText() }.getOrDefault("")) ?: return null
        val lib = File(dir, meta.library)
        if (!lib.isFile) return null
        return Driver(dir.name, meta.name, meta.version, meta.vendor, lib,
            shipped = File(dir, SHIPPED_MARK).isFile)
    }

    /**
     * Unpack a driver archive into a directory: the library metadata and the driver library both end up there. Pure file work, no Android,
     * so it can be tested on the JVM. Directory levels inside the archive are flattened (an AdrenoTools package is one meta.json and one driver library file).
     */
    fun unpack(archive: InputStream, stage: File): DriverMeta {
        stage.mkdirs()
        var meta: DriverMeta? = null
        ZipInputStream(archive).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val base = entry.name.substringAfterLast('/')
                if (!entry.isDirectory && base.isNotEmpty() && base != "." && base != ".." && !base.startsWith(".")) {
                    val out = File(stage, base)
                    out.outputStream().use { zip.copyTo(it) }
                    if (base == META) meta = parseMeta(out.readText())
                }
                entry = zip.nextEntry
            }
        }
        val m = meta ?: throw Refused(Refusal.NO_DRIVER)
        if (!File(stage, m.library).isFile) throw Refused(Refusal.NO_LIBRARY)
        return m
    }

    /**
     * Install a driver (from a zip stream): the library and metadata go into the driver's own folder, and an older version of the same name is replaced.
     */
    fun install(context: Context, archive: InputStream, abis: Array<String> = emptyArray()): Result<Driver> = runCatching {
        val stage = File(root(context), ".install").apply { deleteRecursively() }
        val m = unpack(archive, stage)
        validateLibrary(File(stage, m.library), abis)?.let { throw Refused(it) }
        val id = idOf(m.name)
        val dst = File(root(context), id)
        dst.deleteRecursively()
        if (!stage.renameTo(dst)) { stage.copyRecursively(dst, true); stage.deleteRecursively() }
        Driver(id, m.name, m.version, m.vendor, File(dst, m.library))
    }

    /** Install the driver bundled with the app (in assets, no network needed) */
    fun installShipped(context: Context): Result<Driver> = runCatching {
        context.assets.open(SHIPPED_ASSET).use { install(context, it).getOrThrow() }
    }

    /** Whether this build has the bundled driver in it (builds without that version simply do not) */
    fun shippedArchivePresent(context: Context): Boolean =
        runCatching { context.assets.open(SHIPPED_ASSET).close(); true }.getOrDefault(false)

    /**
     * Put the bundled driver in place: if the folder is gone, unpack it from assets again.
     *
     * It is part of the app, not the player's data: there is no "install" step and it cannot be deleted (the install button the player does not press).
     * Checked once on every app start — only a file check, and nothing happens if it is already there.
     */
    fun ensureShipped(context: Context): Boolean {
        val root = root(context)
        if (root.listFiles()?.any { it.isDirectory && File(it, SHIPPED_MARK).isFile } == true) return true
        val r = installShipped(context)
        val driver = r.getOrNull() ?: return false
        File(File(root, driver.id), SHIPPED_MARK).writeText("")
        return true
    }

    /**
     * Install a file the player picked: a driver archive (the AdrenoTools format), or a driver library itself.
     * Anything else cannot be installed.
     */
    fun install(context: Context, file: File, abis: Array<String> = emptyArray()): Result<Driver> {
        val name = file.name.lowercase()
        return when {
            name.endsWith(".zip") -> runCatching { file.inputStream().use { install(context, it, abis).getOrThrow() } }
            name.endsWith(".so") -> installLibrary(context, file, abis)
            else -> Result.failure(Refused(Refusal.NOT_A_DRIVER))
        }
    }

    /** Install a driver library with no metadata: drop the library in and write a metadata file */
    private fun installLibrary(context: Context, file: File, abis: Array<String>): Result<Driver> = runCatching {
        validateLibrary(file, abis)?.let { throw Refused(it) }
        val name = file.name.removeSuffix(".so")
        val dir = File(root(context), idOf(name)).apply { deleteRecursively(); mkdirs() }
        file.copyTo(File(dir, file.name), overwrite = true)
        val meta = JSONObject().put("schemaVersion", 1).put("name", name).put("libraryName", file.name)
        File(dir, META).writeText(meta.toString())
        Driver(dir.name, name, "", "", File(dir, file.name))
    }

    /** Delete a driver: it is deleted only once its folder is gone. The bundled one cannot be deleted (it is not the player's data) */
    fun remove(context: Context, id: String): Boolean {
        val dir = File(root(context), id)
        if (!dir.isDirectory) return false
        if (File(dir, SHIPPED_MARK).isFile) return false
        return dir.deleteRecursively()
    }
}
