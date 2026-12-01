package com.nx.android.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The game profiles package as a release carries it: where it is and what it is called.
 */
class ProfilesPackageTest {

    @Test
    fun `the tag of a release carries the v the version name does not`() {
        assertEquals("v0.3.0-alpha15", ProfilesPackage.tag("0.3.0-alpha15"))
        assertEquals("v0.3.0-alpha15", ProfilesPackage.tag("v0.3.0-alpha15"))
    }

    @Test
    fun `the url of a package is the release's asset`() {
        assertEquals(
            "https://github.com/MWadstein/nx2androidX/releases/download/v0.3.0-alpha15/nx2a-profiles-r1-bf1e4edd.zip",
            ProfilesPackage.assetUrl("v0.3.0-alpha15", "nx2a-profiles-r1-bf1e4edd.zip"),
        )
    }

    @Test
    fun `only a package newer than the build's profiles is taken automatically`() {
        assertTrue(ProfilesPackage.newerThanBuild(2, 1))
        assertFalse(ProfilesPackage.newerThanBuild(1, 1))
        assertFalse(ProfilesPackage.newerThanBuild(0, 1))
        assertFalse(ProfilesPackage.newerThanBuild(2, 0))   // the build carries no manifest: nothing to compare
    }

    @Test
    fun `the stamp of a package is its own manifest`() {
        val file = java.io.File.createTempFile("nx2a-profiles-", ".zip")
        file.deleteOnExit()
        java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("manifest.json"))
            zip.write("""{"revision": 3, "commit": "abc", "date": "2026-01-02"}""".toByteArray())
            zip.closeEntry()
        }
        assertEquals(ProfilesPackage.Stamp(3, "2026-01-02"), ProfilesPackage.stampOf(file))
    }

    @Test
    fun `a package without a manifest has no stamp`() {
        val file = java.io.File.createTempFile("nx2a-profiles-", ".zip")
        file.deleteOnExit()
        java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("0100000000010000/game.tsv"))
            zip.write(byteArrayOf(1))
            zip.closeEntry()
        }
        assertEquals(null, ProfilesPackage.stampOf(file))
    }

    @Test
    fun `the name of a package is the last part of its url`() {
        assertEquals(
            "nx2a-profiles-r1-bf1e4edd.zip",
            ProfilesPackage.nameIn("https://github.com/MWadstein/nx2androidX/releases/download/v0.3.0-alpha15/nx2a-profiles-r1-bf1e4edd.zip"),
        )
    }
    @Test
    fun `the assets page is a plain web page`() {
        assertEquals(
            "https://github.com/MWadstein/nx2androidX/releases/expanded_assets/v0.3.0-alpha15",
            ProfilesPackage.assetsPage("v0.3.0-alpha15"),
        )
    }

    @Test
    fun `the packages a release carries are found in its assets page`() {
        val html = """
            <div><a href="/MWadstein/nx2androidX/releases/download/v0.3.0-alpha15/nx2a-profiles-r1-bf1e4edd.zip">nx2a-profiles-r1-bf1e4edd.zip</a></div>
            <div><a href="/MWadstein/nx2androidX/releases/download/v0.3.0-alpha15/app-release.apk">app-release.apk</a></div>
        """.trimIndent()
        assertEquals(listOf("nx2a-profiles-r1-bf1e4edd.zip"), ProfilesPackage.packageNamesIn(html))
    }

    @Test
    fun `a release without a package says so`() {
        val html = """<div><a href="/MWadstein/nx2androidX/releases/download/v0.3.0-alpha15/app-release.apk">app-release.apk</a></div>"""
        assertTrue(ProfilesPackage.packageNamesIn(html).isEmpty())
    }

    @Test
    fun `the release's own addresses carry the v, whatever the caller has`() {
        val bare = ProfilesPackage.assetsPage("0.4.1-alpha02")
        assertEquals("https://github.com/MWadstein/nx2androidX/releases/expanded_assets/v0.4.1-alpha02", bare)
        assertEquals(bare, ProfilesPackage.assetsPage("v0.4.1-alpha02"))
        assertEquals(
            "https://github.com/MWadstein/nx2androidX/releases/download/v0.4.1-alpha02/nx2a-profiles.zip",
            ProfilesPackage.assetUrl("0.4.1-alpha02", "nx2a-profiles.zip"),
        )
    }

    @Test
    fun `a release of the nx2Arm line is not this line`() {
        val mine = """<a href="/MWadstein/nx2androidX/releases/download/v0.4.1-alpha02/nx2android-v0.4.1-alpha02.apk">apk</a>"""
        val theirs = """<a href="/MWadstein/nx2androidX/releases/download/v0.4.1-alpha04/nx2arm-v0.4.1-alpha04.apk">apk</a>
                        <a href="/MWadstein/nx2androidX/releases/download/v0.4.1-alpha04/nx2arm-profiles-r1-bf1e4edd.zip">zip</a>"""
        assertTrue(ProfilesPackage.isThisLine(mine))
        assertTrue(ProfilesPackage.isThisLine("""<a href="x/nx2a-profiles-r2-bf1e4edd-d4169c5a.zip">zip</a>"""))
        assertTrue(
            "this line's APKs carry the project's name, nx2androidX",
            ProfilesPackage.isThisLine(
                """<a href="/MWadstein/nx2androidX/releases/download/v1.0.1/nx2androidX-v1.0.1.apk">apk</a>""",
            ),
        )
        assertFalse(ProfilesPackage.isThisLine(theirs))
        assertFalse(ProfilesPackage.isThisLine(""))
    }

    @Test
    fun `a package name that carries its digest is still found`() {
        val html = """
            <div><a href="/MWadstein/nx2androidX/releases/download/v0.4.1-alpha05/nx2a-profiles-r2-bf1e4edd-d4169c5a.zip">nx2a-profiles-r2-bf1e4edd-d4169c5a.zip</a></div>
            <div><a href="/MWadstein/nx2androidX/releases/download/v0.4.1-alpha05/nx2arm-profiles-r2-bf1e4edd-d4169c5a.zip">nx2arm-profiles-r2-bf1e4edd-d4169c5a.zip</a></div>
        """.trimIndent()
        assertEquals(listOf("nx2a-profiles-r2-bf1e4edd-d4169c5a.zip"), ProfilesPackage.packageNamesIn(html))
    }

    @Test
    fun `the revision says which package is newer, and 0 when it does not say`() {
        assertEquals(1, ProfilesPackage.revisionOrder(3, 2))
        assertEquals(-1, ProfilesPackage.revisionOrder(1, 2))
        assertEquals(0, ProfilesPackage.revisionOrder(2, 2))
        assertEquals(0, ProfilesPackage.revisionOrder(0, 2))
        assertEquals(0, ProfilesPackage.revisionOrder(2, 0))
    }
}
