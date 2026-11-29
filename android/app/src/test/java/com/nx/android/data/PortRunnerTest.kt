package com.nx.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port command line: no output directory (the data package lands in the App's own directory); extra address space is included only when the player selects a value (Auto omits the argument). */
class PortRunnerTest {

    private fun args(aliasHeadroom: Int, touch: Boolean = false, fps60: Boolean = false,
                     experimental: Boolean = false, noLsfg: Boolean = false,
                     sharedFont: String = "", firmware: String = "", mtReplay: Boolean = false,
                     deviceLanguage: String = "", lowMem: Boolean = false,
                     allowDamaged: Boolean = false): List<String> =
        PortRunner.portArgs("/sdcard/game.nsp", "/keys/prod.keys", touch, fps60,
            experimental, aliasHeadroom, noLsfg, sharedFont, firmware, mtReplay, deviceLanguage, lowMem, allowDamaged)

    @Test
    fun `Auto passes no address space at all`() {
        val a = args(-1)
        assertFalse("no --alias-headroom on Auto", a.contains("--alias-headroom"))
        assertEquals(listOf("-m", "porter", "port", "/sdcard/game.nsp", "-k", "/keys/prod.keys",
            "--progress", "json", "--app"), a)
    }

    @Test
    fun `the command line has no output folder`() {
        val a = args(-1)
        assertFalse("no -o on the command line", a.contains("-o"))
        assertFalse("no --out on the command line", a.contains("--out"))
    }

    @Test
    fun `a manual value goes on the command line`() {
        val a = args(16)
        val i = a.indexOf("--alias-headroom")
        assertTrue("the option is there", i >= 0)
        assertEquals("16", a[i + 1])
    }

    @Test
    fun `zero is a value of its own, not Auto`() {
        val a = args(0)
        val i = a.indexOf("--alias-headroom")
        assertTrue("the option is there", i >= 0)
        assertEquals("0", a[i + 1])
    }

    @Test
    fun `the other options keep their places`() {
        val a = args(-1, touch = true, fps60 = true, experimental = true, noLsfg = true, allowDamaged = true)
        assertTrue(a.contains("--touch"))
        assertTrue(a.contains("--fps60"))
        assertTrue(a.contains("--experimental"))
        assertTrue(a.contains("--allow-damaged"))
        assertTrue(a.contains("--no-lsfg"))
    }

    /** Player overrides: their own system font, the device-wide firmware copy, and multithreaded replay. */
    @Test
    fun `the player's own font and the firmware folder go on the command line`() {
        val a = args(-1, sharedFont = "/sdcard/font.ttf", firmware = "/data/user/0/com.nx.android/files/firmware")
        val i = a.indexOf("--shared-font")
        assertTrue("the font is there", i >= 0)
        assertEquals("/sdcard/font.ttf", a[i + 1])
        val j = a.indexOf("--firmware")
        assertTrue("the firmware folder is there", j >= 0)
        assertEquals("/data/user/0/com.nx.android/files/firmware", a[j + 1])
    }

    @Test
    fun `no font and no firmware means no options at all`() {
        val a = args(-1)
        assertFalse("no --shared-font without one", a.contains("--shared-font"))
        assertFalse("no --firmware without one", a.contains("--firmware"))
        assertFalse("no --mt-replay without it", a.contains("--mt-replay"))
    }

    @Test
    fun `the multithread replay is a switch`() {
        val a = args(-1, mtReplay = true)
        assertTrue(a.contains("--mt-replay"))
    }

    /** The phone's own language: follow it if the game supports it (a wish, not a requirement: the port does not fail over it) */
    @Test
    fun `the phone's own language goes on the command line`() {
        val a = args(-1, deviceLanguage = "zh-CN")
        val i = a.indexOf("--language-preferred")
        assertTrue("the option is there", i >= 0)
        assertEquals("zh-CN", a[i + 1])
    }

    @Test
    fun `no language means no option`() {
        val a = args(-1)
        assertFalse("no --language-preferred without one", a.contains("--language-preferred"))
    }

    /** Memory-constrained device: run fewer translation processes (omitted by default; the porter chooses based on free memory). */
    @Test
    fun `the low memory mode is a switch`() {
        val a = args(-1, lowMem = true)
        assertTrue(a.contains("--low-mem"))
    }

    @Test
    fun `no low memory mode means no option`() {
        val a = args(-1)
        assertFalse("no --low-mem without it", a.contains("--low-mem"))
    }

    /** The guest has no DNS: a 60 fps port rides the app's own CONNECT proxy on loopback. */
    @Test
    fun `the proxy variables point at the in-app listener`() {
        val env = PortRunner.proxyEnv(7879)
        assertEquals("http://127.0.0.1:7879", env["http_proxy"])
        assertEquals(env["http_proxy"], env["https_proxy"])
        assertEquals(2, env.size)
    }
}
