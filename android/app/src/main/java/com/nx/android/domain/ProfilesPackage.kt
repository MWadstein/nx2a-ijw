package com.nx.android.domain

import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

/**
 * The game profiles package as a release carries it.
 *
 * The package is the release's second artifact: the release that carries this build's version has it as an
 * asset, under the name the app's own manifest gives. The app can therefore fetch it without asking anybody
 * where it is - and it can check what came back against the digest in its own manifest.
 *
 * Free of Android, so the tests run on the JVM.
 */
object ProfilesPackage {

    /** The tag of a release: the app's version name with the v in front (the tags carry it, the version does not) */
    fun tag(versionName: String): String = if (versionName.startsWith("v")) versionName else "v$versionName"

    /** The url of a package as a release carries it */
    fun assetUrl(releaseTag: String, packageName: String): String =
        "${UpdateVersion.REPO_URL}/releases/download/$releaseTag/$packageName"

    /** The page that lists what a release carries: a plain web page, so no API's rate limit */
    fun assetsPage(releaseTag: String): String = "${UpdateVersion.REPO_URL}/releases/expanded_assets/$releaseTag"

    /** The names of the packages a release carries (the assets page says them), empty when it carries none */
    fun packageNamesIn(html: String): List<String> =
        Regex("""(nx2a-profiles-[A-Za-z0-9._-]+\.zip)""").findAll(html).map { it.groupValues[1] }.distinct().toList()

    /** The name a package has in its url (the same name serves every release, so it does not say which one) */
    fun nameIn(url: String): String = url.substringAfterLast('/')

    /** What a package's own manifest says about the profiles in it */
    data class Stamp(val revision: Int, val date: String)

    /**
     * The stamp a package's own manifest gives, null when it carries none (a package cut before the manifest, or not a package).
     *
     * The manifest is read without touching the profiles: it is the first entry, so this stays cheap.
     */
    fun stampOf(file: File): Stamp? = runCatching {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("manifest.json") ?: return null
            val json = JSONObject(zip.getInputStream(entry).readBytes().toString(Charsets.UTF_8))
            Stamp(json.optInt("revision", 0), json.optString("date", ""))
        }
    }.getOrNull()

    /**
     * Whether a package was cut before the profiles this build carries.
     *
     * The revision counts the syncs of upstream's profiles; a fix made here does not bump it, so two packages of the same
     * revision are told apart by their date (YYYY-MM-DD, so the text compares). Without dates only the revision decides.
     *
     * A package older than the build must not replace the build's own profiles: its older game.tsv and patches.py are what
     * makes a game crash after an update (Xenoblade X 1.0.2 lost its malloc cut that way). The importer keeps a profile the
     * layer already has, but an empty layer would take the package as it comes - the app refuses the package instead.
     */
    fun olderThanBuild(revision: Int, date: String, buildRevision: Int, buildDate: String): Boolean {
        if (revision < buildRevision) return true
        if (revision > buildRevision) return false
        if (date.isEmpty() || buildDate.isEmpty()) return false
        return date < buildDate
    }

    /**
     * Which package is newer, by the revisions alone: 1 when the first is newer, -1 when it is older, 0 when the
     * revision does not say (one of them is unknown) or they are the same.
     *
     * The environment check reads it to word its row: a package newer than the build's is fine (the engine reads
     * profiles as data) and one older than the build's is the state that needs an import.
     */
    fun revisionOrder(revision: Int, expectedRevision: Int): Int = when {
        revision <= 0 || expectedRevision <= 0 -> 0
        revision > expectedRevision -> 1
        revision < expectedRevision -> -1
        else -> 0
    }

    /** What the online update of the package is doing */
    sealed interface Update {
        /** Nothing is going on */
        data object Idle : Update

        /** The package is on its way (0 to 1) */
        data class Downloading(val progress: Float) : Update

        /** It did not work out; the reason is the tool's own word */
        data class Failed(val reason: String) : Update
    }
}
