package com.nx.android.data

import android.content.Context
import android.os.Environment
import com.nx.android.R
import java.io.File

/**
 * Browsable storage volumes: internal storage first, then SD card volumes by their volume ID under `/storage`.
 *
 * The standard way to enumerate SD card volumes: the first element of `getExternalFilesDirs(null)` is the internal volume
 * (`/storage/emulated/0/Android/data/<pkg>/files`); trimming the `/Android/data/<pkg>/files` prefix from the rest gives
 * each volume's root. With all-files access in hand, plain java.io reads work fine.
 */
object StorageVolumes {

    /**
     * The app's own ports directory on a removable volume (SD card): volume name → that directory
     * (`<card>/Android/data/<package>/files/ports`, the same shape as the one in private storage: the data packs live under the ports directory).
     *
     * The standard way to enumerate SD card volumes: the first element of `getExternalFilesDirs(null)` is the internal volume
     * (`/storage/emulated/0/Android/data/<pkg>/files`); trimming the `/Android/data/<pkg>/files` prefix from the rest gives
     * each volume's root. With all-files access in hand, plain java.io reads work fine.
     */
    fun removablePortsDirs(ctx: Context): List<Pair<String, File>> {
        val primary = Environment.getExternalStorageDirectory().absolutePath
        val out = LinkedHashMap<String, File>()
        for (dir in ctx.getExternalFilesDirs(null)) {
            val path = dir?.path ?: continue
            if (!path.startsWith("/storage/")) continue
            val root = path.substringBefore("/Android/data")
            if (root == primary) continue          // Internal storage: packs there go through FUSE, slower than the private directory, so it is not a landing spot
            if (!File(root).isDirectory) continue  // The card is gone
            out[root.substringAfterLast('/')] = File(dir, "ports")
        }
        return out.toList()
    }

    /** Volume name → volume root (internal storage first) */
    fun list(ctx: Context, locale: AppLocale): List<Pair<String, File>> {
        val out = mutableListOf<Pair<String, File>>()
        val internal = Environment.getExternalStorageDirectory()
        if (internal.isDirectory) out += locale.str(R.string.storage_internal) to internal
        for (dir in ctx.getExternalFilesDirs(null)) {
            val path = dir?.path ?: continue
            if (!path.startsWith("/storage/")) continue
            val root = path.substringBefore("/Android/data")
            if (root == internal.path || out.any { it.second.path == root }) continue
            if (File(root).isDirectory) out += locale.str(R.string.storage_sd_card, root.substringAfterLast('/')) to File(root)
        }
        return out
    }
}
