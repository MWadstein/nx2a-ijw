package com.nx.android.data.drivers

import com.nx.android.core.di.IoDispatcher
import com.nx.android.domain.drivers.Driver
import com.nx.android.domain.drivers.DriverDefaults
import com.nx.android.domain.drivers.DriverRelease
import com.nx.android.domain.drivers.DriverRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

@Singleton
class DriverRepositoryImpl @Inject constructor(
    private val store: DriverStore,
    @IoDispatcher private val io: CoroutineDispatcher,
) : DriverRepository {
    private val mutableDrivers = MutableStateFlow<List<Driver>>(emptyList())
    override val drivers: StateFlow<List<Driver>> = mutableDrivers.asStateFlow()
    private val mutationLock = Mutex()

    override val releases: List<DriverRelease> get() = DriverCatalog.RELEASES

    override suspend fun refresh(): List<Driver> = withContext(io) {
        store.list().also { mutableDrivers.value = it }
    }

    override suspend fun install(file: File): Result<Driver> = mutationLock.withLock {
        withContext(io) { store.install(file) }.also { refresh() }
    }

    override suspend fun download(
        release: DriverRelease,
        onProgress: (Float) -> Unit,
    ): Result<Driver> = mutationLock.withLock {
        withContext(io) { store.download(release) { onProgress(it) } }
            .also { refresh() }
    }

    override suspend fun remove(id: String): Boolean = mutationLock.withLock {
        withContext(io) { store.remove(id) }.also { refresh() }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DriverDataModule {
    @Binds
    @Singleton
    abstract fun bindDriverRepository(impl: DriverRepositoryImpl): DriverRepository

    @Binds
    @Singleton
    abstract fun bindDriverDefaults(impl: PrefsDriverDefaults): DriverDefaults
}
