package com.nx.android.domain.playback

import java.io.File

data class RunOptionsSnapshot(
    val languages: List<Pair<String, String>> = emptyList(),
    val packDrivers: List<String> = emptyList(),
    val language: String? = null,
    val driver: String? = null,
    /** The row named a driver that is gone, so the app put the device's own driver back. */
    val driverResetToSystem: Boolean = false,
    /** The app's default driver ([driver] null only): a game with no row of its own runs on this one. */
    val defaultDriver: String? = null,
) {
    fun driverChoices(installed: List<Pair<String, String>>): List<Pair<String, String?>> =
        listOf("" to null) + installed + packDrivers.map { it to it }
}

interface RunOptionsRepository {
    suspend fun read(pack: File): RunOptionsSnapshot
    suspend fun update(pack: File, language: String?, driver: String?): RunOptionsSnapshot
}
