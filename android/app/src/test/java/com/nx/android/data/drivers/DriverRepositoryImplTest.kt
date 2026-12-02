package com.nx.android.data.drivers

import com.nx.android.domain.drivers.Driver
import com.nx.android.domain.drivers.DriverRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DriverRepositoryImplTest {
    @Test
    fun `imported driver updates shared state`() = runBlocking {
        val store = FakeDriverStore()
        val repository = DriverRepositoryImpl(store, Dispatchers.Unconfined)
        val settingsConsumer = repository
        val driverPageConsumer = repository

        repository.refresh()
        assertTrue(settingsConsumer.drivers.value.isEmpty())
        assertSame(settingsConsumer.drivers, driverPageConsumer.drivers)

        assertTrue(settingsConsumer.install(File("imported.zip")).isSuccess)
        assertEquals(listOf(imported), driverPageConsumer.drivers.value)
        assertTrue(settingsConsumer.remove(imported.id))
        assertTrue(driverPageConsumer.drivers.value.isEmpty())
    }

    @Test
    fun `failed import leaves the current driver list available`() = runBlocking {
        val store = FakeDriverStore().apply { installed += imported; failInstall = true }
        val repository = DriverRepositoryImpl(store, Dispatchers.Unconfined)
        repository.refresh()

        val result = repository.install(File("invalid.zip"))

        assertTrue(result.isFailure)
        assertEquals(listOf(imported), repository.drivers.value)
        assertFalse(repository.remove("missing"))
        assertEquals(listOf(imported), repository.drivers.value)
    }

    private class FakeDriverStore : DriverStore {
        val installed = mutableListOf<Driver>()
        var failInstall = false
        override fun list(): List<Driver> = installed.toList()
        override suspend fun install(file: File): Result<Driver> = if (failInstall) {
            Result.failure(IllegalArgumentException("invalid driver"))
        } else {
            Result.success(imported.also { installed.removeAll { old -> old.id == it.id }; installed += it })
        }
        override suspend fun download(release: DriverRelease, onProgress: (Float) -> Unit): Result<Driver> =
            Result.success(imported)
        override fun remove(id: String): Boolean = installed.removeAll { it.id == id }
    }

    private companion object {
        val imported = Driver("imported", "Imported", "2", "Mesa", File("/drivers/imported.so"))
    }
}
