package com.nx.android.domain.drivers

import java.io.File
import kotlinx.coroutines.flow.StateFlow

/** Shared driver catalog and installed-driver operations. */
interface DriverRepository {
    val drivers: StateFlow<List<Driver>>
    val releases: List<DriverRelease>

    suspend fun refresh(): List<Driver>
    suspend fun install(file: File): Result<Driver>
    suspend fun download(release: DriverRelease, onProgress: (Float) -> Unit): Result<Driver>
    suspend fun remove(id: String): Boolean
}
