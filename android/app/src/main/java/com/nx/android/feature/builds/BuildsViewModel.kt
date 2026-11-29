package com.nx.android.feature.builds

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.snapshotFlow
import com.nx.android.appstate.LibraryState
import com.nx.android.appstate.PortState
import com.nx.android.appstate.EnvCheckState
import com.nx.android.core.storage.AppPaths
import com.nx.android.data.ProfilesPack
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import com.nx.android.domain.porting.PortPhase
import com.nx.android.domain.BuildOptions
import com.nx.android.domain.GameConfig
import com.nx.android.domain.GameInfo
import com.nx.android.domain.GameInspector
import com.nx.android.data.PrefsStore
import com.nx.android.data.porting.BuildSessionRepository
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BuildsUiState(
    val target: String? = null,
    val phase: PortPhase = PortPhase.IDLE,
    val progress: Float = 0f,
    val gameFile: String = "",
    val startedAt: Long = 0L,
    val stageOf: Int = 0,
    val stages: Int = 0,
    val stageName: String = "",
    val stageStep: String = "",
    val stageTitle: String = "",
    val stageCount: String = "",
    val log: List<String> = emptyList(),
    val history: List<PortState.Record> = emptyList(),
    val running: Boolean = false,
)

/** What the page has to say out loud by itself. */
enum class BuildsNotice {
    /** The game has no profile for Android: the experimental port is ticked and the player is told why. */
    EXPERIMENTAL_AUTO,
}

@HiltViewModel
class BuildsViewModel @Inject constructor(
    val library: LibraryState,
    val port: PortState,
    private val sessions: BuildSessionRepository,
    inspector: GameInspector,
    private val prefs: PrefsStore,
    private val envCheck: EnvCheckState,
    @ApplicationContext app: Context,
    paths: AppPaths,
) : ViewModel() {
    /** The game profiles the player imported (the app does not carry them) */
    val profilesCount: Int get() = envCheck.profilesCount

    /** The imported profiles that are ported to Android (the rest are upstream's iOS ones) */
    val profilesPorted: Int get() = envCheck.profilesPorted

    /** The game profiles package of this build against the player's own layer */
    private val pack = ProfilesPack.of(app, File(paths.nxHome, "profiles"))

    /**
     * This version's profile package includes the game, but the player's copy does not: the player's profile package is older than the game, so the porter cannot find its profile.
     * This is only a notice (below the identification card) and does not block the build.
     */
    var packStale by mutableStateOf(false)
        private set

    /** Reads the imported profiles again: a package may have been imported since the page was last on screen */
    fun refreshProfiles() = envCheck.refreshProfiles()
    var selectedBuildId by mutableStateOf("")
        private set
    var preparedConfig by mutableStateOf<GameConfig?>(null)
        private set
    var preparedConfigWasMissing by mutableStateOf(false)
        private set
    var preparing by mutableStateOf(false)
        private set

    /** What the selected game file holds (the porter's own reading of it) */
    val gameInfo = GameInfoReader(inspector, viewModelScope)

    /** A message for the screen: the counter gives every notice its own, so the same one can come twice. */
    var noticeSeq by mutableStateOf(0)
        private set
    var notice by mutableStateOf<BuildsNotice?>(null)
        private set

    // Eagerly: keep following a copy of the state even when this page is not visible (so the first frame after returning shows the selected game, not an empty page).
    val uiState: StateFlow<BuildsUiState> = snapshotFlow {
        BuildsUiState(
            target = library.buildsTarget?.absolutePath,
            phase = port.phase,
            progress = port.progress,
            gameFile = port.gameFile,
            startedAt = port.startedAt,
            stageOf = port.stageOf,
            stages = port.stages,
            stageName = port.stageName,
            stageStep = port.stageStep,
            stageTitle = port.stageTitle,
            stageCount = port.stageCount.orEmpty(),
            log = port.log,
            history = port.history,
            running = port.running,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, BuildsUiState())

    init {
        // Make a decision based on each completed game-info read (the answer belongs to the currently selected file).
        viewModelScope.launch {
            snapshotFlow { gameInfo.reads }.collect { applyProfile(gameInfo.info) }
        }
        // Profile-package freshness (parallel to the item above; do not change it): recalculate when the game changes or after the player imports a profile package.
        viewModelScope.launch {
            snapshotFlow { Pair(gameInfo.reads, envCheck.profilesRead) }.collect { checkPack() }
        }
    }

    /** Included in this version's profile package but missing from the player's copy. */
    private fun checkPack() {
        packStale = pack.stale(gameInfo.info?.titleId.orEmpty())
    }

    fun setTarget(file: File?, config: GameConfig? = null, savedConfigMissing: Boolean = false) {
        selectedBuildId = ""
        preparedConfig = config
        preparedConfigWasMissing = savedConfigMissing
        preparing = file != null
        library.buildsTarget = file
        if (file == null) gameInfo.clear() else gameInfo.read(file, prefs.keys)
    }

    fun buildStarted() { preparing = false }

    fun openBuild(id: String) { selectedBuildId = id }
    fun closeBuild() { selectedBuildId = "" }
    fun logTail(id: String): List<String> = if (id == port.buildId) port.log else sessions.tail(id)
    fun fullLog(id: String): String = runCatching {
        val file = sessions.logFile(id) ?: return ""
        file.readText(Charsets.UTF_8)
    }.getOrDefault("")

    fun clearLog() = port.clearLog()

    /** The screen has said the notice out loud. */
    fun clearNotice() { notice = null }

    /**
     * The game the porter has no profile for: the port can only run as an experimental one, so the option is
     * ticked for the player and the reason is given. The choice is written to the game's own options, so the
     * library's panel and the next build say the same.
     */
    private fun applyProfile(info: GameInfo?) {
        if (info == null) return
        val file = library.buildsTarget ?: return
        val config = preparedConfig ?: library.configOf(file)
        val updated = BuildOptions.withExperimental(config, info) ?: return
        library.setConfig(file, updated)
        preparedConfig = updated
        notice = BuildsNotice.EXPERIMENTAL_AUTO
        noticeSeq++
    }
}
