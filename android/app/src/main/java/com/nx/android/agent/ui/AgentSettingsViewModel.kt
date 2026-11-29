package com.nx.android.agent.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nx.android.R
import com.nx.android.agent.runtime.AgentEngineStore
import com.nx.android.agent.runtime.AgentGate
import com.nx.android.agent.runtime.AgentInstaller
import com.nx.android.agent.runtime.AgentModelProfile
import com.nx.android.agent.runtime.AgentModelStore
import com.nx.android.agent.runtime.AgentSetup
import com.nx.android.agent.env.PiModelList
import com.nx.android.data.PrefsStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * The assistant's settings: the engine and the models.
 *
 * The facts live in [AgentSetup] and [AgentModelStore]; this holds them for the screen and does the
 * work the screen asks for (a model saved or thrown away).
 */
@HiltViewModel
class AgentSettingsViewModel @Inject constructor(
    private val setup: AgentSetup,
    private val engine: AgentEngineStore,
    private val models: AgentModelStore,
    private val modelList: PiModelList,
    private val prefs: PrefsStore,
    private val gate: AgentGate,
    private val conversation: AgentConversationState,
    private val installer: AgentInstaller,
    @ApplicationContext private val ctx: Context,
) : ViewModel() {

    /** What the section draws. */
    data class UiState(
        val engineInstalled: Boolean = false,
        val engineVersion: String = "",
        val profiles: List<AgentModelProfile> = emptyList(),
        val activeProfileId: String = "",

        /** The assistant's entry on the game screen: the slim handle on the right edge. */
        val badgeInGame: Boolean = true,

        /** The master switch: off hides every entry and stops the engine. */
        val enabled: Boolean = true,

        /** The app's own entry: the top bar icon and the game panel button. */
        val appVisible: Boolean = true,

        /** The engine's download, when one is going on. */
        val install: AgentInstaller.State = AgentInstaller.State.Idle,

        /** What this build expects to download (0 when it carries no descriptor). */
        val packageSize: Long = 0L,

        /** What the installed engine takes on disk. */
        val installedBytes: Long = 0L,

        /** Whether the release carries the engine, checked before the install row is usable. */
        val availability: AgentInstaller.Availability = AgentInstaller.Availability.Unknown,

        /** Why the release check failed (empty when it has not). */
        val availabilityReason: String = "",

        /** What went wrong with the model the player was editing (empty when nothing did). */
        val modelError: String = "",
    )

    private val initial = models.current()
    private var profiles by mutableStateOf(initial.profiles)
    private var activeProfileId by mutableStateOf(initial.activeId)
    private var modelError by mutableStateOf("")
    // the in-game entry: on unless the player turned it off (the game's screen is the game's)
    private var badgeShown by mutableStateOf(prefs.bool(PrefsStore.AGENT_BADGE, true))

    val uiState: StateFlow<UiState> = snapshotFlow {
        UiState(
            // the engine's presence is read fresh: an install or an uninstall moves it
            setup.engineInstalled, engine.installedVersion(), profiles, activeProfileId,
            badgeShown, gate.enabled, gate.appVisible, installer.state,
            installer.packageInfo?.size ?: 0L, installer.installedSize,
            installer.availability, installer.availabilityReason, modelError,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    /** Shows or hides the assistant everywhere; off stops the engine and leaves the files in place. */
    fun setEnabled(on: Boolean) {
        gate.set(on)
        if (!on) conversation.shutdown()
    }

    /** Shows or hides the app's own entry (the top bar icon and the game panel button). */
    fun setAppVisible(on: Boolean) {
        gate.setInApp(on)
    }

    /** Downloads the engine this build expects; the row shows the progress. */
    fun install() {
        installer.install()
    }

    /** Asks the release whether it carries the engine, so the row can say so before an attempt. */
    fun checkInstall() {
        installer.checkAvailability()
    }

    /** Calls the download off; the row goes back to Install. */
    fun cancelInstall() {
        installer.cancel()
    }

    /**
     * Removes the assistant completely: the engine, the models and their keys, the conversations,
     * the memory and the planted material. The gate goes back to on, so a later install starts clean.
     */
    fun uninstall() {
        conversation.shutdown(clear = true)
        installer.remove()
        gate.set(true)
        gate.setInApp(true)
        badgeShown = true
    }

    /** Shows or hides the assistant's handle on the game screen. */
    fun setBadgeInGame(on: Boolean) {
        prefs.put(PrefsStore.AGENT_BADGE, on)
        badgeShown = on
    }

    /** Saves a model (a new one or an edited one) and makes it the default when it is the only one. */
    fun saveModel(profile: AgentModelProfile): Boolean {
        val saved = models.save(profile)
        return saved.onSuccess {
            modelError = ""
            refreshModels()
        }.onFailure {
            // the keystore said no: say so in the box, keep it open, do not crash
            modelError = ctx.getString(R.string.agent_models_failed, it.message.orEmpty())
        }.isSuccess
    }

    /** Throws a model away; the default goes to another one. */
    fun removeModel(id: String) {
        models.remove(id)
        refreshModels()
    }

    /** Makes a model the default one. */
    fun setActiveModel(id: String) {
        models.setActive(id)
        refreshModels()
    }

    /**
     * Asks the engine which models a provider has.
     *
     * The engine knows the providers it carries — the endpoint and the model list are its business.
     */
    suspend fun listModels(providerId: String, apiKey: String): Result<PiModelList.Listing> =
        modelList.list(providerId, apiKey)

    private fun refreshModels() {
        val content = models.current()
        profiles = content.profiles
        activeProfileId = content.activeId
        setup.refresh()
    }
}
