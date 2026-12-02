package com.nx.android.data.playback

import com.nx.android.core.di.IoDispatcher
import com.nx.android.domain.drivers.DriverDefaults
import com.nx.android.domain.drivers.DriverRepository
import com.nx.android.domain.playback.RunOptionsRepository
import com.nx.android.domain.playback.RunOptionsSnapshot
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class RunOptionsRepositoryImpl @Inject constructor(
    @IoDispatcher private val io: CoroutineDispatcher,
    private val driverRepository: DriverRepository,
    private val defaults: DriverDefaults,
) : RunOptionsRepository {
    private val locks = ConcurrentHashMap<String, Mutex>()

    override suspend fun read(pack: File): RunOptionsSnapshot = withContext(io) {
        lock(pack).withLock { snapshot(pack) }
    }

    override suspend fun update(pack: File, language: String?, driver: String?): RunOptionsSnapshot = withContext(io) {
        lock(pack).withLock {
            // A driver that is no longer installed must not be written into env.txt: the host would fall back
            // to the device driver with only a log line. Put the device's own driver in the row and say so.
            val invalid = !driver.isNullOrEmpty() && !driverAvailable(pack, driver)
            PackEnvStore.set(pack, language, if (invalid) "" else driver)
            snapshot(pack).copy(driverResetToSystem = invalid)
        }
    }

    private fun lock(pack: File): Mutex = locks.computeIfAbsent(pack.canonicalPath) { Mutex() }

    /**
     * The row as the player left it. A game whose driver was never picked has no row: the host then runs on the
     * device's own driver, and the launch window says so. The player's own choice is what the row says, the
     * device's own driver included (an empty row).
     */
    private suspend fun snapshot(pack: File): RunOptionsSnapshot {
        val current = PackEnvStore.current(pack)
        val stale = !current.second.isNullOrEmpty() && !driverAvailable(pack, current.second!!)
        if (stale) PackEnvStore.set(pack, current.first, "")   // a deleted driver's path must not survive
        return RunOptionsSnapshot(
            languages = PackEnvStore.languages(pack),
            packDrivers = PackEnvStore.drivers(pack),
            language = current.first,
            driver = if (stale) "" else current.second,
            driverResetToSystem = stale,
            // what a game with no row of its own will actually run on
            defaultDriver = defaults.driver(),
        )
    }

    /**
     * The row is either a bare name the pack carries, or an absolute path of one of the app's installed
     * drivers. Anything else would silently fall back at launch; refuse it at the point of selection.
     */
    private fun driverAvailable(pack: File, value: String): Boolean =
        if (File(value).isAbsolute || value.contains('/') || value.contains('\\')) driverRepository.drivers.value.any { installed ->
            installed.library.absolutePath == value ||
                runCatching { installed.library.canonicalPath == File(value).canonicalPath }.getOrDefault(false)
        }
        else PackEnvStore.drivers(pack).contains(value)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RunOptionsDataModule {
    @Binds
    @Singleton
    abstract fun bindRunOptionsRepository(impl: RunOptionsRepositoryImpl): RunOptionsRepository
}
