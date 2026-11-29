package com.nx.android.data.firmware

import android.content.Context
import com.nx.android.data.PrefsStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Firmware: one device-wide copy (an emulator firmware package: a zip with many .nca files at its root).
 *
 * The player selects this zip in the environment checklist (the top-bar pill), the environment section of Settings, onboarding, or the build page; it is extracted here to
 * the App's private directory (files/firmware/, with .nca files directly at this level—this is the "system content folder" required by the porter,
 * and nx_extract scans only one level).
 *
 * The port command passes --firmware pointing to that directory; if nothing is imported, this option is omitted—firmware is **optional**
 * and needed only by games that read console system data (such as Mii).
 */
@Singleton
class FirmwareRepository @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val prefs: PrefsStore,
) {
    /** Extracted directory: firmware/ under the App's private directory. */
    val dir: File get() = File(ctx.filesDir, "firmware")

    /** Imported firmware (the zip's name): empty = not imported. */
    val imported: String get() = prefs.str(PrefsStore.FIRMWARE)

    /** Folder required by the porter: available only after an import that actually contains .nca files. */
    val folder: String? get() = dir.takeIf { d ->
        d.isDirectory && d.listFiles()?.any { it.name.endsWith(".nca") } == true
    }?.absolutePath

    /** Extract a zip to the private directory: clear the old copy first; return the number of files written. */
    fun unpack(zip: File): Int {
        val target = dir
        target.deleteRecursively()
        target.mkdirs()
        val n = unpackZip(zip, target)
        prefs.put(PrefsStore.FIRMWARE, zip.name)
        return n
    }

    /** Forget firmware: delete the copy in the private directory. */
    fun clear() {
        dir.deleteRecursively()
        prefs.put(PrefsStore.FIRMWARE, "")
    }
}

/**
 * Extract a zip to target: keep only the final filename component of each entry (flattening the directory structure because the porter scans only one level),
 * discard entries whose paths contain ".." or start with "/", and return the number of files written.
 * Pure function: tests run on the JVM.
 */
fun unpackZip(zip: File, target: File): Int {
    var n = 0
    ZipFile(zip).use { z ->
        val entries = z.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (e.isDirectory) continue
            val raw = e.name
            if (raw.startsWith("/") || raw.split('/').any { it == ".." }) continue
            val name = raw.substringAfterLast('/')
            if (name.isEmpty() || name == "." || name == "..") continue
            val out = File(target, name)
            z.getInputStream(e).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
            n++
        }
    }
    return n
}
