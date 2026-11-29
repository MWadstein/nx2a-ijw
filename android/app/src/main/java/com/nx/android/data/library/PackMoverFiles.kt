package com.nx.android.data.library

import com.nx.android.domain.PackMover
import java.io.File
import java.io.IOException
import java.util.ArrayDeque

/**
 * Move a data pack to another volume (the App's own directory on a removable card), or move it back.
 *
 * Move rules (the same as when the porter builds a pack, datapack.build):
 * - Write a partial file `<name>-data.partial` first, then rename it after completion—same-volume
 *   renames are atomic, so nobody sees a half-written file.
 * - Verify each file's length while copying, accumulate file and byte counts, and count the copy as
 *   successful only when they match the source tree (the manifest counts build artifacts only;
 *   played packs also contain runtime logs and pipeline caches, so the source tree itself is checked).
 * - Delete the source pack only after the copy is in place; if any step fails, leave the source untouched.
 * - Replace a same-named pack on the target, but preserve its exported save backups (saves/).
 *
 * Pure file operations with no Android dependency; tests run on the JVM.
 */
object PackMoverFiles {

    /** How often to report progress (after this many copied bytes): too small a value overloads the UI; too large adds no useful detail. */
    private const val CHUNK_REPORT = 4L * 1024 * 1024

    /** Copied file count and byte count (one each for the copy and the source tree). */
    private data class Copied(val target: Count, val source: Count)

    /** File count and byte count. */
    private data class Count(val files: Int, val bytes: Long)

    /**
     * Move [pack] to [targetDir] (which will be created).
     *
     * A missing source pack, missing target volume, insufficient space, or interrupted copy all
     * fail, leaving the source pack untouched.
     *
     * @param onProgress Report progress after each copied file (no reports by default).
     */
    fun move(pack: File, targetDir: File, onProgress: (PackMover.Progress) -> Unit = {}): PackMover.Result {
        if (!pack.isDirectory) return PackMover.Result.fail("the pack is not there")
        val target = File(targetDir, pack.name)
        if (target.absolutePath == pack.absolutePath) return PackMover.Result.ok()
        val tmp = File(targetDir, pack.name + ".partial")
        val keep = File(targetDir, pack.name + ".saves-keep")   // Exported save backup from the old pack, moved aside before replacement.
        try {
            targetDir.mkdirs()
            if (!targetDir.isDirectory) return PackMover.Result.fail("the target folder cannot be created")
            // Move the old pack's exported save backup aside first (it is not a build artifact; it belongs to the player).
            if (target.isDirectory) {
                val exported = File(target, "saves")
                if (exported.isDirectory) {
                    keep.deleteRecursively()
                    if (!exported.renameTo(keep)) return PackMover.Result.fail("the old pack's saves cannot be put aside")
                }
            }
            tmp.deleteRecursively()
            // Prescan: how large the source tree is (stat only, no content reads)—the progress bar needs a denominator.
            val total = measure(pack)
            onProgress(PackMover.Progress(0, total.files, 0L, total.bytes))
            val copied = copyTree(pack, tmp, total, onProgress)
            if (copied == null) {
                tmp.deleteRecursively()          // Halfway through the move: leave no partial file behind.
                return PackMover.Result.fail("a file cannot be copied")
            }
            // Verify that the copied tree matches the source tree (file and byte counts).
            if (copied.target.files != copied.source.files || copied.target.bytes != copied.source.bytes) {
                tmp.deleteRecursively()
                return PackMover.Result.fail("the copy does not match the pack")
            }
            // Finalize: delete the old pack and rename the partial file to its final name.
            target.deleteRecursively()
            if (!tmp.renameTo(target)) {
                tmp.deleteRecursively()
                return PackMover.Result.fail("the pack cannot be put in place")
            }
            if (keep.isDirectory) {
                val exported = File(target, "saves")
                exported.parentFile?.mkdirs()
                exported.deleteRecursively()
                keep.renameTo(exported)
                keep.deleteRecursively()
            }
            pack.deleteRecursively()
            return PackMover.Result(true, null, copied.target.files, copied.target.bytes)
        } catch (e: Exception) {
            tmp.deleteRecursively()
            keep.deleteRecursively()
            return PackMover.Result.fail(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Size of a tree (stat only: count files and bytes without reading contents). */
    private fun measure(src: File): Count {
        var files = 0
        var bytes = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(src)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            for (child in dir.listFiles() ?: emptyArray()) {
                if (child.isDirectory) stack.addLast(child)
                else {
                    files++
                    bytes += child.length()
                }
            }
        }
        return Count(files, bytes)
    }

    /**
     * Copy a tree, verifying each file's length.
     * null means success; a string is the reason for failure.
     *
     * Count both sides: the source tree and the copy. The manifest (nx2a-data.json) is included—it is
     * a file in the pack, while played packs also contain host-written logs, Vulkan pipeline caches,
     * and player-modified settings (none of which are in the manifest).
     *
     * Progress is reported per **chunk**, not just per file: a pack may be a single 6 GB file
     * (data.cpk), and file-only reporting would leave the progress bar at 0%, looking frozen.
     */
    private fun copyTree(src: File, dst: File, total: Count, onProgress: (PackMover.Progress) -> Unit): Copied? {
        dst.mkdirs()
        if (!dst.isDirectory) return null
        var files = 0
        var bytes = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(src)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                val out = File(dst, child.relativeTo(src).path)
                if (child.isDirectory) {
                    out.mkdirs()
                    stack.addLast(child)
                } else {
                    out.parentFile?.mkdirs()
                    // How many bytes of this file have been copied (report every 4 MB; more often and the UI cannot keep up).
                    var inFile = 0L
                    val ok = copyFile(child, out) { copied ->
                        inFile = copied
                        onProgress(PackMover.Progress(files, total.files, bytes + inFile, total.bytes))
                    }
                    if (!ok) return null
                    files++
                    bytes += out.length()
                    onProgress(PackMover.Progress(files, total.files, bytes, total.bytes))
                }
            }
        }
        // The source tree was counted during the prescan; the copy must match it.
        return Copied(Count(files, bytes), total)
    }

    /**
     * Copy one file and verify its length afterward.
     *
     * @param onChunk After each copied chunk, report how many bytes of this file have been copied (for progress display).
     */
    private fun copyFile(src: File, dst: File, onChunk: (Long) -> Unit = {}): Boolean {
        try {
            var copied = 0L
            var reported = 0L
            src.inputStream().use { input ->
                dst.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        copied += n
                        if (copied - reported >= CHUNK_REPORT) {
                            reported = copied
                            onChunk(copied)
                        }
                    }
                }
            }
            onChunk(copied)
            return src.length() == dst.length()
        } catch (e: IOException) {
            return false
        }
    }
}
