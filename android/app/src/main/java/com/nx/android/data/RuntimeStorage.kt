package com.nx.android.data

import com.nx.android.BuildConfig
import com.nx.android.core.storage.AppPaths
import com.nx.android.domain.PlayerApiRevision
import com.nx.android.domain.Ported
import com.nx.android.domain.RuntimeBuildMarker
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The shared runtime directory (filesDir/runtimes/<lowercase title ID>): one per game (build options are compiled into the host, so hosts built with
 * different options are not the same thing). build.json in this directory is the build marker—the pre-launch fingerprint check reads only it;
 * all three write paths (porting, rebuilding, and promotion of an old package) update it (the marker is written last: a runtime without a marker is treated as needing a rebuild rather than loaded with incomplete information).
 *
 * Shared storage is noexec: .so files must live in a private directory to be dlopen'ed. Startup is zero-copy—the game loads this copy directly from the directory.
 */
@Singleton
class RuntimeStorage @Inject constructor(private val paths: AppPaths) {

    companion object {
        const val MARKER_FILE = "build.json"
        private const val HOST_FILE = "libdmplay.so"

        /** the managed hooks, beside the host (the loader's own library loads them) */
        val HOOKS = setOf("libhook_impl.so", "libmain_hook.so", "libfile_redirect_hook.so", "libgsl_alloc_hook.so")

        /** what the app expects a runtime to have been built with right now */
        fun expected(): RuntimeBuildMarker = RuntimeBuildMarker(
            playerApiRevision = PlayerApiRevision.CURRENT,
            profileH = "",           // compared against the pack's own manifest, not a constant
            noLsfg = !BuildConfig.NX_LSFG,
        )
    }

    /** the folder that holds this game's runtime (one per title ID; the ID is normalized to lowercase) */
    fun dir(titleId: String): File = File(paths.files, "runtimes/${titleId.lowercase()}")

    /** the build marker a folder carries, or null when there is none (a half-made or foreign runtime) */
    fun readMarker(dir: File): RuntimeBuildMarker? = try {
        val o = JSONObject(File(dir, MARKER_FILE).readText())
        RuntimeBuildMarker(
            playerApiRevision = o.optInt("player_api_revision", 0),
            profileH = o.optString("profile_h"),
            noLsfg = if (o.has("no_lsfg")) o.optBoolean("no_lsfg") else null,
        )
    } catch (_: Exception) {
        null
    }

    fun readMarker(titleId: String): RuntimeBuildMarker? = readMarker(dir(titleId))

    /** the host this folder's runtime loads (the file must be there: [complete] says whether it is) */
    fun hostOf(dir: File): File = File(dir, HOST_FILE)

    /** the folder holds a whole runtime: the host and the loader's hooks, nothing half in place */
    fun complete(dir: File): Boolean =
        dir.isDirectory && hostOf(dir).isFile && HOOKS.all { File(dir, it).isFile }

    /**
     * The folder's runtime matches what this pack needs: the marker is there, built for the current
     * interface, its lsfg switch the app's own (when the marker knows it), and its profile the one this
     * pack was built with (when both sides say which that was).
     */
    fun matches(ported: Ported, marker: RuntimeBuildMarker?): Boolean {
        if (marker == null) return false
        val expected = expected()
        if (marker.playerApiRevision != expected.playerApiRevision) return false
        if (marker.noLsfg != null && marker.noLsfg != expected.noLsfg) return false
        val packProfile = ported.profileH
        if (packProfile.isNotEmpty() && marker.profileH.isNotEmpty() && packProfile != marker.profileH) return false
        return true
    }

    /** writes the marker into place (atomic; the marker goes in last, after the runtime's files) */
    fun writeMarker(dir: File, marker: RuntimeBuildMarker) {
        dir.mkdirs()
        val pending = File(dir, "$MARKER_FILE.part")
        pending.writeText(JSONObject().let { o ->
            o.put("player_api_revision", marker.playerApiRevision)
            o.put("profile_h", marker.profileH)
            marker.noLsfg?.let { o.put("no_lsfg", it) }
            o.toString()
        })
        if (!pending.renameTo(File(dir, MARKER_FILE))) {
            pending.copyTo(File(dir, MARKER_FILE), overwrite = true)
            pending.delete()
        }
    }
}
