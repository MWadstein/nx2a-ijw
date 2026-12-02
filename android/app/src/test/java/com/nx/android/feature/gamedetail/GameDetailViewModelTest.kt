package com.nx.android.feature.gamedetail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import android.net.Uri
import com.nx.android.data.drivers.DriverProbe
import com.nx.android.data.saves.SaveIo
import com.nx.android.domain.playback.RunOptionsRepository
import com.nx.android.domain.playback.RunOptionsSnapshot
import com.nx.android.domain.saves.SaveRepository
import com.nx.android.domain.saves.SaveSource
import com.nx.android.domain.saves.SaveTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GameDetailViewModelTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `title keyed details keep per game options separate and clear on close`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val options = FakeRunOptionsRepository()
        val store = ViewModelStore()
        try {
            val probe = FakeDriverProbe()
            val first = GameDetailViewModel(SavedStateHandle(), FakeSaveRepository(), FakeSaveIo(), options, probe)
            val second = GameDetailViewModel(SavedStateHandle(), FakeSaveRepository(), FakeSaveIo(), options, probe)
            store.put("detail-one", first)
            store.put("detail-two", second)
            val firstPack = File("/games/one")
            val secondPack = File("/games/two")

            first.open(TITLE_ONE, firstPack)
            second.open(TITLE_TWO, secondPack)
            advanceUntilIdle()

            assertEquals(TITLE_ONE, first.uiState.value.titleId)
            assertEquals("/games/one", options.readPacks[0].path)
            assertEquals(TITLE_TWO, second.uiState.value.titleId)
            assertEquals("/games/two", options.readPacks[1].path)

            first.selectLanguage("ja")
            advanceUntilIdle()
            assertEquals("ja", first.uiState.value.runOptions?.language)
            assertNull(second.uiState.value.runOptions?.language)

            first.close(TITLE_ONE)
            assertNull(first.uiState.value.titleId)
            assertEquals(TITLE_TWO, second.uiState.value.titleId)
        } finally {
            store.clear()
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a driver is written only after the probe accepts it`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val options = FakeRunOptionsRepository()
        val probe = FakeDriverProbe()
        try {
            val viewModel = GameDetailViewModel(SavedStateHandle(), FakeSaveRepository(), FakeSaveIo(), options, probe)
            viewModel.open(TITLE_ONE, File("/games/one"))
            advanceUntilIdle()

            probe.outcome = DriverProbe.Outcome.NO_VULKAN_13
            viewModel.selectDriver("/drivers/bad.so")
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.runOptions?.driver)
            assertTrue(viewModel.uiState.value.driverProbeFailed)
            assertEquals(listOf(File("/drivers/bad.so")), probe.probed)

            viewModel.acknowledgeDriverProbeFailed()
            probe.outcome = DriverProbe.Outcome.OK
            viewModel.selectDriver("/drivers/good.so")
            advanceUntilIdle()
            assertEquals("/drivers/good.so", viewModel.uiState.value.runOptions?.driver)
            assertFalse(viewModel.uiState.value.driverProbeFailed)

            // The device's own driver (an empty row) and a driver the pack carries (a bare name) need no probe
            probe.probed.clear()
            probe.outcome = DriverProbe.Outcome.NO_VULKAN_13
            viewModel.selectDriver("")
            advanceUntilIdle()
            assertEquals("", viewModel.uiState.value.runOptions?.driver)
            assertFalse(viewModel.uiState.value.driverProbeFailed)
            viewModel.selectDriver("included.so")
            advanceUntilIdle()
            assertEquals("included.so", viewModel.uiState.value.runOptions?.driver)
            assertTrue(probe.probed.isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class FakeDriverProbe : DriverProbe {
        var outcome = DriverProbe.Outcome.OK
        val probed = mutableListOf<File>()
        override suspend fun probe(library: File): DriverProbe.Outcome {
            probed += library
            return outcome
        }
    }

    private class FakeRunOptionsRepository : RunOptionsRepository {
        val readPacks = mutableListOf<File>()
        private val values = mutableMapOf<String, RunOptionsSnapshot>()
        override suspend fun read(pack: File): RunOptionsSnapshot {
            readPacks += pack
            return values.getOrPut(pack.path) { RunOptionsSnapshot(language = null, driver = null) }
        }
        override suspend fun update(pack: File, language: String?, driver: String?): RunOptionsSnapshot =
            RunOptionsSnapshot(language = language, driver = driver).also { values[pack.path] = it }
    }

    private class FakeSaveRepository : SaveRepository {
        override fun titleIdInPackage(name: String): String? = null
        override fun suggestedPackageName(titleId: String, gameName: String): String = "save.zip"
        override suspend fun export(titleId: String, gameName: String, target: SaveTarget): Result<Unit> =
            Result.failure(UnsupportedOperationException())
        override suspend fun import(titleId: String, source: SaveSource): Result<Unit> =
            Result.failure(UnsupportedOperationException())
        override suspend fun erase(titleId: String): Result<Boolean> =
            Result.failure(UnsupportedOperationException())
    }

    private class FakeSaveIo : SaveIo {
        override fun target(uri: Uri): SaveTarget = throw UnsupportedOperationException()
        override fun source(uri: Uri): SaveSource = throw UnsupportedOperationException()
    }

    private companion object {
        const val TITLE_ONE = "0100000000010000"
        const val TITLE_TWO = "0100000000018000"
    }
}
