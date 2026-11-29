package com.nx.android.core.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * The bus between the gamepad and the UI.
 *
 * The activity layer (`MainActivity`) turns physical buttons into [NavKey] events and sends them here; pages subscribe.
 * Events are dropped when there are no subscribers: they only matter to the currently visible UI.
 */
object UiInput {

    private val _keys = MutableSharedFlow<NavKey>(extraBufferCapacity = 16)
    val keys: SharedFlow<NavKey> = _keys.asSharedFlow()

    /** Send a navigation action. */
    fun emit(key: NavKey): Boolean = _keys.tryEmit(key)
}

/**
 * Receive gamepad navigation actions.
 *
 * Nothing is received when [enabled] is false: when an upper overlay is open, the page below turns this off—
 * the topmost layer gets the gamepad (this check happens once at the page root; see `MainScreen`).
 */
@Composable
fun OnNavKey(enabled: Boolean = true, handler: (NavKey) -> Unit) {
    val current = rememberUpdatedState(handler)
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        UiInput.keys.collect { current.value(it) }
    }
}
