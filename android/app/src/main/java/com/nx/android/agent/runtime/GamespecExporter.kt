package com.nx.android.agent.runtime

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.nx.android.core.storage.AppPaths
import com.nx.android.data.SaveShare
import com.nx.android.domain.UpdateVersion
import com.nx.android.domain.environment.GuestProcessLauncher
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Export a playthrough archive: run the packager in the environment and put the zip in the downloads directory.
 *
 * The archive itself is left untouched—an export is a snapshot, and logging can continue afterward. This is the package players use when reporting issues.
 */
@Singleton
class GamespecExporter @Inject constructor(
    private val paths: AppPaths,
    private val guest: GuestProcessLauncher,
) {

    /**
     * Package a playthrough archive.
     *
     * @return the zip in the downloads directory on success; on failure, the reason in one sentence for the player
     */
    suspend fun export(context: Context, titleId: String): Result<File> {
        if (titleId.isBlank()) return Result.failure(IllegalArgumentException("no title id"))
        val tmp = File(paths.tmp, "gamespec-export.zip")
        val failure = runCatching {
            val tool = File(File(paths.tool, "tools"), "gamespec_pack.py")
            if (!tool.isFile) return@runCatching "the packer is not on this phone"
            val process = guest.guest(listOf(tool.absolutePath, "--game", titleId, "--out", tmp.absolutePath))
            val output = process.inputStream.bufferedReader().readText()
            val code = process.waitFor()
            if (code != 0) {
                output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.lastOrNull()
                    ?: "the packer exited with code $code"
            } else null
        }.getOrElse { it.message ?: "the export failed" }
        if (failure != null) return Result.failure(IllegalStateException(failure))

        // The shared file is the same as the one in the downloads directory: players can also find it in a file manager.
        val dir = File(SaveShare.packagesDir(context), "gamespec")
        val target = File(dir, "$titleId-gamespec.zip")
        runCatching {
            dir.mkdirs()
            tmp.copyTo(target, overwrite = true)
        }.onFailure { return Result.failure(it) }
        return Result.success(target)
    }

    companion object {
        /**
         * Issue-reporting page: players use the exported package there to describe the problem.
         *
         * Go straight to the "Case file" template: package, device, version, and attachments are all in the form, so players do not need to choose a template themselves.
         */
        const val ISSUE_URL = "${UpdateVersion.REPO_URL}/issues/new?template=case_file.yml"
    }
}

/**
 * Open the issue-reporting page: after a successful export, send the player there to attach the package in the form.
 *
 * If there is no browser, fail quietly—there is no other way to reach it from the app.
 */
fun openGamespecIssue(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GamespecExporter.ISSUE_URL)))
    } catch (e: Exception) {
        // No browser: there is no other way to reach it from the app, so fail quietly.
    }
}
