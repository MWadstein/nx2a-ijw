package com.nx.android.data.playback

import com.nx.android.domain.drivers.Driver
import com.nx.android.domain.drivers.DriverDefaults
import com.nx.android.domain.drivers.DriverRelease
import com.nx.android.domain.drivers.DriverRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RunOptionsRepositoryImplTest {
    @Test
    fun `updates retain unrelated env rows and become visible on the next read`() = runBlocking {
        val root = Files.createTempDirectory("nx2a-run-options").toFile()
        try {
            val pack = File(root, "pack").apply { mkdirs() }
            File(pack, "languages.txt").writeText("en-US\tEnglish\nja\tJapanese\n")
            File(pack, "drivers.txt").writeText("included.so\nmissing.so\n")
            File(File(pack, "drivers"), "included.so").apply { parentFile?.mkdirs(); writeText("driver") }
            File(pack, "env.txt").writeText("# profile row\nDM_CUSTOM=kept\nDM_LANG=en-US\n")
            val repository = RunOptionsRepositoryImpl(Dispatchers.Unconfined, FakeDrivers(null), FakeDefaults())

            val loaded = repository.read(pack)
            val updated = repository.update(pack, "ja", "included.so")
            val after = repository.read(pack)

            assertEquals(listOf("en-US" to "English", "ja" to "Japanese"), loaded.languages)
            assertEquals(listOf("included.so"), loaded.packDrivers)
            assertEquals("ja", updated.language)
            assertEquals("included.so", updated.driver)
            assertEquals(updated, after)
            val env = File(pack, "env.txt").readText()
            assertTrue(env.contains("# profile row"))
            assertTrue(env.contains("DM_CUSTOM=kept"))
            assertTrue(env.contains("DM_LANG=ja"))
            assertTrue(env.contains("DM_VK_DRIVER=included.so"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `the app's default driver is reported for a game with no row of its own`() = runBlocking {
        val root = Files.createTempDirectory("nx2a-run-options").toFile()
        try {
            val pack = File(root, "pack").apply { mkdirs() }
            File(pack, "env.txt").writeText("DM_ROOT=/sdcard/x\n")
            val repository = RunOptionsRepositoryImpl(Dispatchers.Unconfined, FakeDrivers(null),
                FakeDefaults("/data/user/0/com.nx/drivers/Turnip/libvulkan_freedreno.so"))

            val snapshot = repository.read(pack)
            assertNull(snapshot.driver)
            assertEquals("/data/user/0/com.nx/drivers/Turnip/libvulkan_freedreno.so", snapshot.defaultDriver)

            // a game the player set to the device's own driver keeps its empty row: the default does not override it
            File(pack, "env.txt").writeText("DM_VK_DRIVER=\n")
            val explicit = repository.read(pack)
            assertEquals("", explicit.driver)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a game whose driver was never picked has no row and runs on the device's own driver`() = runBlocking {
        val root = Files.createTempDirectory("nx2a-run-options").toFile()
        try {
            val pack = File(root, "pack").apply { mkdirs() }
            File(pack, "env.txt").writeText("DM_ROOT=/sdcard/x\n")
            val repository = RunOptionsRepositoryImpl(Dispatchers.Unconfined, FakeDrivers(null), FakeDefaults())

            val snapshot = repository.read(pack)

            assertNull(snapshot.driver)
            assertEquals("DM_ROOT=/sdcard/x\n", File(pack, "env.txt").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `the player's own choice is kept, the device's own driver included`() = runBlocking {
        val root = Files.createTempDirectory("nx2a-run-options").toFile()
        try {
            val pack = File(root, "pack").apply { mkdirs() }
            val builtIn = File(root, "drivers/Turnip_Gen8_V39/libvulkan_freedreno.so")
            val repository = RunOptionsRepositoryImpl(Dispatchers.Unconfined, FakeDrivers(builtIn), FakeDefaults())

            // the player picked the device's own driver: an empty row, not the absence of the row
            File(pack, "env.txt").writeText("DM_VK_DRIVER=\n")
            val kept = repository.read(pack)
            assertEquals("", kept.driver)
            assertTrue(File(pack, "env.txt").readText().contains("DM_VK_DRIVER="))
            assertTrue(!File(pack, "env.txt").readText().contains(builtIn.absolutePath))

            // a path to a driver that is not installed any more must not be presented as a choice
            File(pack, "env.txt").writeText("DM_VK_DRIVER=/other/driver.so\n")
            val other = repository.read(pack)
            assertEquals("", other.driver)
            assertTrue(other.driverResetToSystem)
            assertTrue(File(pack, "env.txt").readText().contains("DM_VK_DRIVER="))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a driver that is still installed is kept, and picking a missing one falls back`() = runBlocking {
        val root = Files.createTempDirectory("nx2a-run-options").toFile()
        try {
            val pack = File(root, "pack").apply { mkdirs() }
            val builtIn = File(root, "drivers/Turnip_Gen8_V39/libvulkan_freedreno.so").apply {
                parentFile?.mkdirs(); writeText("driver")
            }
            val repository = RunOptionsRepositoryImpl(Dispatchers.Unconfined, FakeDrivers(builtIn), FakeDefaults())

            File(pack, "env.txt").writeText("DM_VK_DRIVER=" + builtIn.absolutePath + "\n")
            val kept = repository.read(pack)
            assertEquals(builtIn.absolutePath, kept.driver)
            assertFalse(kept.driverResetToSystem)

            val picked = repository.update(pack, null, "/gone/driver.so")
            assertEquals("", picked.driver)
            assertTrue(picked.driverResetToSystem)
            assertEquals("", PackEnvStore.current(pack).second)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `no built-in driver leaves the pack alone`() = runBlocking {
        val root = Files.createTempDirectory("nx2a-run-options").toFile()
        try {
            val pack = File(root, "pack").apply { mkdirs() }
            val repository = RunOptionsRepositoryImpl(Dispatchers.Unconfined, FakeDrivers(null), FakeDefaults())

            val snapshot = repository.read(pack)

            assertNull(snapshot.driver)
            assertTrue(!File(pack, "env.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}

/** The drivers the app has: an imported one or none. */
private class FakeDefaults(var value: String? = null) : DriverDefaults {
    override fun driver(): String? = value
    override fun set(path: String?) { value = path }
}

private class FakeDrivers(private val builtIn: File?) : DriverRepository {
    private val mutable = MutableStateFlow<List<Driver>>(
        builtIn?.let { listOf(Driver("Turnip_Gen8_V39", "Turnip Gen8 V39", "", "Mesa", it)) }
            ?: emptyList()
    )
    override val drivers: StateFlow<List<Driver>> = mutable
    override val releases: List<DriverRelease> = emptyList()
    override suspend fun refresh(): List<Driver> = mutable.value
    override suspend fun install(file: File): Result<Driver> = Result.failure(UnsupportedOperationException())
    override suspend fun download(release: DriverRelease, onProgress: (Float) -> Unit): Result<Driver> =
        Result.failure(UnsupportedOperationException())
    override suspend fun remove(id: String): Boolean = false
}
