package com.nx.android.agent.runtime

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nx.android.data.PrefsStore
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The assistant's own state: the engine that is installed.
 *
 * Installing the engine is the act of turning the assistant on; the player can then switch it off with
 * [AgentGate], which hides every entry and stops it without taking the files away. The engine, the
 * models and the conversations live in the assistant's own folder, so the environment's reset does not
 * take them away. The introduction is an offer, made once in the app's life: "later" is never asked
 * again.
 */
@Singleton
class AgentSetup @Inject constructor(
    private val prefs: PrefsStore,
    private val engine: AgentEngineStore,
    private val gate: AgentGate,
) {

    private companion object {
        const val KEY_INTRO_SHOWN = "agent.intro.shown"
    }

    /** The engine that is installed (the binary is there). */
    var engineInstalled by mutableStateOf(engine.installed)
        private set

    /** Whether the one offer has been made: kept as state so the dialog closes the moment it is answered. */
    private var introduced by mutableStateOf(
        prefs.bool(KEY_INTRO_SHOWN, false) || prefs.str("agent.intro.shownFor").isNotEmpty()
    )

    /** The assistant is ready: the engine is there. A model is added later, in the settings. */
    val ready: Boolean get() = engineInstalled

    /** Reads the fact again: an install (or the one-time move) moves it. */
    fun refresh() {
        engineInstalled = engine.installed
    }

    /**
     * Whether the introduction should be shown: the engine is not there yet and it has never been
     * offered. "Later" counts as an answer - the offer is made once in the app's life, not once a
     * version.
     */
    val shouldIntroduce: Boolean
        get() = gate.enabled && !ready && !introduced

    /** The introduction has been shown (or put aside): it is not offered again. */
    fun markIntroduced() {
        prefs.put(KEY_INTRO_SHOWN, true)
        introduced = true
    }
}
