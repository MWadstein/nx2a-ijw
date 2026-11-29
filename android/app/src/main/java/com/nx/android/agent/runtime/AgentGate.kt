package com.nx.android.agent.runtime

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nx.android.data.PrefsStore
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether the assistant is on at all.
 *
 * This is the master switch: off hides every entry (the top bar, the game panel, the in-game handle)
 * and stops the engine. The files stay, so turning it back on is instant. Uninstalling is a different
 * act, and the settings page owns that.
 *
 * On by default: before the engine is installed there is nothing to show, and the install is what
 * makes the entries appear.
 */
@Singleton
class AgentGate @Inject constructor(
    private val prefs: PrefsStore,
) {

    var enabled by mutableStateOf(prefs.bool(PrefsStore.AGENT_ON, true))
        private set

    /** The app's own entry: the top bar icon and the game panel button. */
    var appVisible by mutableStateOf(prefs.bool(PrefsStore.AGENT_APP, true))
        private set

    fun set(on: Boolean) {
        prefs.put(PrefsStore.AGENT_ON, on)
        enabled = on
    }

    fun setInApp(on: Boolean) {
        prefs.put(PrefsStore.AGENT_APP, on)
        appVisible = on
    }
}
