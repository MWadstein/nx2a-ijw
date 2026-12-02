package com.nx.android.feature.gamedetail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import com.nx.android.data.drivers.DriverProbe
import com.nx.android.data.saves.SaveIo
import com.nx.android.domain.saves.SaveRepository
import com.nx.android.domain.playback.RunOptionsRepository
import com.nx.android.domain.playback.RunOptionsSnapshot
import javax.inject.Inject
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Only the small, restorable identity of the open detail panel belongs in its ViewModel. */
data class GameDetailUiState(
    val titleId: String? = null,
    val runOptions: RunOptionsSnapshot? = null,
    val runOptionsFailure: Throwable? = null,
    /** The row named a driver that no longer exists; the app put the device driver back and owes a toast. */
    val driverResetNotice: Boolean = false,
    /** A picked driver did not load in the probe; the game keeps the driver it had and owes a toast. */
    val driverProbeFailed: Boolean = false,
)

@HiltViewModel
class GameDetailViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    val saveRepository: SaveRepository,
    val saveIo: SaveIo,
    private val runOptionsRepository: RunOptionsRepository,
    private val driverProbe: DriverProbe,
) : ViewModel() {
    private val mutableUiState = MutableStateFlow(
        GameDetailUiState(savedStateHandle[KEY_TITLE_ID]),
    )
    val uiState: StateFlow<GameDetailUiState> = mutableUiState
    private var activePack: File? = null
    private var runOptionsJob: Job? = null

    fun open(titleId: String, pack: File?) {
        val changed = mutableUiState.value.titleId != titleId
        savedStateHandle[KEY_TITLE_ID] = titleId
        activePack = pack
        if (changed) mutableUiState.value = GameDetailUiState(titleId)
        if (pack != null) {
            runOptionsJob?.cancel()
            runOptionsJob = viewModelScope.launch {
                runCatching { runOptionsRepository.read(pack) }.fold(
                    onSuccess = { snapshot ->
                        if (mutableUiState.value.titleId == titleId) mutableUiState.value =
                            mutableUiState.value.copy(runOptions = snapshot, runOptionsFailure = null,
                                driverResetNotice = snapshot.driverResetToSystem)
                    },
                    onFailure = { failure ->
                        if (failure is CancellationException) throw failure
                        if (mutableUiState.value.titleId == titleId) mutableUiState.value =
                            mutableUiState.value.copy(runOptionsFailure = failure)
                    },
                )
            }
        }
    }

    /** The panel has shown the "switched to device driver" toast; do not repeat it on recomposition. */
    fun acknowledgeDriverReset() {
        mutableUiState.value = mutableUiState.value.copy(driverResetNotice = false)
    }

    /** The panel has shown the "driver did not load" toast; do not repeat it on recomposition. */
    fun acknowledgeDriverProbeFailed() {
        mutableUiState.value = mutableUiState.value.copy(driverProbeFailed = false)
    }

    fun selectLanguage(language: String?) {
        updateRunOptions(language, mutableUiState.value.runOptions?.driver)
    }

    /**
     * A driver is not written into the game's options until it has proved it loads. The probe runs in its own
     * process (a driver that crashes costs that one), and one that fails leaves the game on the driver it had
     * and says so, rather than breaking every launch from then on.
     */
    fun selectDriver(driver: String?) {
        val current = mutableUiState.value.runOptions?.driver
        // Only an installed driver (an absolute path this app keeps) has to prove it loads: the device's own driver
        // (an empty row) is always there, and a driver the pack carries (a bare name) is the pack's own file.
        if (driver.isNullOrBlank() || !File(driver).isAbsolute || driver == current) {
            updateRunOptions(mutableUiState.value.runOptions?.language, driver)
            return
        }
        val titleId = mutableUiState.value.titleId ?: return
        runOptionsJob?.cancel()
        runOptionsJob = viewModelScope.launch {
            val outcome = driverProbe.probe(File(driver))
            if (mutableUiState.value.titleId != titleId) return@launch
            if (outcome != DriverProbe.Outcome.OK) {
                mutableUiState.value = mutableUiState.value.copy(driverProbeFailed = true)
                return@launch
            }
            writeRunOptions(mutableUiState.value.runOptions?.language, driver)
        }
    }

    private fun updateRunOptions(language: String?, driver: String?) {
        runOptionsJob?.cancel()
        writeRunOptions(language, driver)
    }

    private fun writeRunOptions(language: String?, driver: String?) {
        val pack = activePack ?: return
        val titleId = mutableUiState.value.titleId ?: return
        runOptionsJob = viewModelScope.launch {
            runCatching { runOptionsRepository.update(pack, language, driver) }.fold(
                onSuccess = { snapshot ->
                    if (mutableUiState.value.titleId == titleId) mutableUiState.value =
                        mutableUiState.value.copy(runOptions = snapshot, runOptionsFailure = null,
                            driverResetNotice = snapshot.driverResetToSystem)
                },
                onFailure = { failure ->
                    if (failure is CancellationException) throw failure
                    if (mutableUiState.value.titleId == titleId) mutableUiState.value =
                        mutableUiState.value.copy(runOptionsFailure = failure)
                },
            )
        }
    }

    fun close(titleId: String) {
        if (mutableUiState.value.titleId != titleId) return
        runOptionsJob?.cancel()
        runOptionsJob = null
        activePack = null
        savedStateHandle[KEY_TITLE_ID] = null
        mutableUiState.value = GameDetailUiState()
    }

    private companion object {
        const val KEY_TITLE_ID = "gameDetailTitleId"
    }
}
