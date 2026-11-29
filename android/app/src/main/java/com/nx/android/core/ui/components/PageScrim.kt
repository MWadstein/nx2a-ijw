package com.nx.android.core.ui.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/**
 * The tap catcher under a full-page cover.
 *
 * A cover is drawn beside the page it hides, not inside it: a tap that misses the cover's own
 * controls reaches the page underneath (the library's Run button, for one). This fills the cover
 * and takes those taps. The cover's own controls are drawn above it and still receive theirs; no
 * semantics are added, so a screen reader does not see an empty button.
 */
@Composable
fun PageScrim() {
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } })
}
