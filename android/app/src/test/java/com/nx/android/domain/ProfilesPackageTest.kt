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
            "https://github.com/zFitness/nx2androidX/releases/download/v0.3.0-alpha15/nx2a-profiles-r1-bf1e4edd.zip",
            ProfilesPackage.assetUrl("v0.3.0-alpha15", "nx2a-profiles-r1-bf1e4edd.zip"),
        )
    }

    @Test
    fun `a package of an earlier revision is older than the build`() {
        assertTrue(ProfilesPackage.olderThanBuild(0, "2026-11-29", 1, "2026-11-29"))
        assertFalse(ProfilesPackage.olderThanBuild(2, "2020-01-01", 1, "2026-11-29"))
    }

    @Test
    fun `packages of one revision are told apart by their date`() {
        assertTrue(ProfilesPackage.olderThanBuild(1, "2026-11-29", 1, "2026-11-30"))
        assertFalse(ProfilesPackage.olderThanBuild(1, "2026-11-30", 1, "2026-11-30"))
        assertFalse(ProfilesPackage.olderThanBuild(1, "2026-12-01", 1, "2026-11-30"))
    }

    @Test
    fun `without dates only the revision decides`() {
        assertFalse(ProfilesPackage.olderThanBuild(1, "", 1, "2026-11-30"))
        assertFalse(ProfilesPackage.olderThanBuild(1, "2026-11-29", 1, ""))
        assertTrue(ProfilesPackage.olderThanBuild(1, "", 2, ""))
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
            ProfilesPackage.nameIn("https://github.com/zFitness/nx2androidX/releases/download/v0.3.0-alpha15/nx2a-profiles-r1-bf1e4edd.zip"),
        )
    }
    @Test
    fun `the assets page is a plain web page`() {
        assertEquals(
            "https://github.com/zFitness/nx2androidX/releases/expanded_assets/v0.3.0-alpha15",
            ProfilesPackage.assetsPage("v0.3.0-alpha15"),
        )
    }

    @Test
    fun `the packages a release carries are found in its assets page`() {
        val html = """
            <div><a href="/zFitness/nx2androidX/releases/download/v0.3.0-alpha15/nx2a-profiles-r1-bf1e4edd.zip">nx2a-profiles-r1-bf1e4edd.zip</a></div>
            <div><a href="/zFitness/nx2androidX/releases/download/v0.3.0-alpha15/app-release.apk">app-release.apk</a></div>
        """.trimIndent()
        assertEquals(listOf("nx2a-profiles-r1-bf1e4edd.zip"), ProfilesPackage.packageNamesIn(html))
    }

    @Test
    fun `a release without a package says so`() {
        val html = """<div><a href="/zFitness/nx2androidX/releases/download/v0.3.0-alpha15/app-release.apk">app-release.apk</a></div>"""
        assertTrue(ProfilesPackage.packageNamesIn(html).isEmpty())
    }

    @Test
    fun `a package name that carries its digest is still found`() {
        val html = """
            <div><a href="/zFitness/nx2androidX/releases/download/v0.4.1-alpha05/nx2a-profiles-r2-bf1e4edd-d4169c5a.zip">nx2a-profiles-r2-bf1e4edd-d4169c5a.zip</a></div>
            <div><a href="/zFitness/nx2androidX/releases/download/v0.4.1-alpha05/nx2arm-profiles-r2-bf1e4edd-d4169c5a.zip">nx2arm-profiles-r2-bf1e4edd-d4169c5a.zip</a></div>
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
