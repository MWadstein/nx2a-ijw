package com.nx.android.data.drivers

import android.content.Context
import android.os.Build
import com.nx.android.domain.drivers.Driver
import com.nx.android.domain.drivers.DriverRelease
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import java.io.File

/** Platform file and network boundary used by the repository. */
interface DriverStore {
    fun list(): List<Driver>
    fun ensureShipped(): Boolean

    /** Install a driver, then prove it loads: a driver the probe refuses is removed again and reported as failed. */
    suspend fun install(file: File): Result<Driver>
    suspend fun download(release: DriverRelease, onProgress: (Float) -> Unit): Result<Driver>
    fun remove(id: String): Boolean
    fun shippedArchivePresent(): Boolean
}

@Singleton
class ContextDriverStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val probe: DriverProbe,
) : DriverStore {
    override fun list(): List<Driver> = Drivers.list(context)
    override fun ensureShipped(): Boolean = Drivers.ensureShipped(context)
    override suspend fun install(file: File): Result<Driver> =
        Drivers.install(context, file, Build.SUPPORTED_ABIS).verified()
    override suspend fun download(
        release: DriverRelease,
        onProgress: (Float) -> Unit,
    ): Result<Driver> = DriverCatalog.download(context, release, onProgress, Build.SUPPORTED_ABIS).verified()
    override fun remove(id: String): Boolean = Drivers.remove(context, id)
    override fun shippedArchivePresent(): Boolean = Drivers.shippedArchivePresent(context)

    /**
     * An installed driver is only a candidate: the file check in [Drivers.install] proves it is an ELF for this
     * CPU, not that it loads. One the probe refuses is deleted again - a driver the app keeps and offers, only
     * to fail at every launch, is worse than the import being refused here.
     */
    private suspend fun Result<Driver>.verified(): Result<Driver> {
        val driver = getOrNull() ?: return this
        if (probe.probe(driver.library) == DriverProbe.Outcome.OK) return this
        Drivers.remove(context, driver.id)
        return Result.failure(Drivers.Refused(Drivers.Refusal.NOT_LOADABLE))
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DriverStoreModule {
    @Binds
    @Singleton
    abstract fun bindDriverStore(impl: ContextDriverStore): DriverStore

    @Binds
    @Singleton
    abstract fun bindDriverProbe(impl: DeviceDriverProbe): DriverProbe
}
