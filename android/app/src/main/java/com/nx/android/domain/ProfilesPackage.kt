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
        "${UpdateVersion.REPO_URL}/releases/download/${tag(releaseTag)}/$packageName"

    /** The page that lists what a release carries: a plain web page, so no API's rate limit */
    fun assetsPage(releaseTag: String): String = "${UpdateVersion.REPO_URL}/releases/expanded_assets/${tag(releaseTag)}"

    /**
     * Whether a release is of this app's line. The repository's releases are shared with the nx2Arm line, and both
     * write the same version tags: only the assets tell them apart - this line's carry nx2a-ijw-*.apk and
     * nx2a-profiles-*.zip, that one's carry nx2arm-*.
     */
    fun isThisLine(html: String): Boolean =
        packageNamesIn(html).isNotEmpty() || APK.containsMatchIn(html)

    private val APK = Regex("""(?:nx2a-ijw|nx2androidX?)-[A-Za-z0-9._-]+\.apk""")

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
     * Whether a package of another release is newer than the build's own profiles: only such a one is taken
     * automatically.
     *
     * A package of another release whose revision is the same or lower is not this build's profiles: it cannot
     * make the environment check green (the digests differ) and an older one can crash a game (its older game.tsv
     * and patches.py are what Xenoblade X 1.0.2 lost its malloc cut to). This build's own package always passes -
     * the caller checks that separately.
     */
    fun newerThanBuild(revision: Int, buildRevision: Int): Boolean =
        buildRevision > 0 && revision > buildRevision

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
