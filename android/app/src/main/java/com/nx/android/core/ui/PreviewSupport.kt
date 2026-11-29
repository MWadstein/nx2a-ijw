package com.nx.android.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.core.ui.theme.NxTheme

/**
 * Base for previews: the app's theme and its dark background.
 *
 * Component previews use this wrapper—the screen looks like this (dark, with the app's own typography).
 * This file is used only for previews; it does nothing on a real device.
 */
@Composable
fun PreviewSurface(content: @Composable () -> Unit) {
    NxTheme {
        Box(Modifier.fillMaxSize().background(NxPalette.Background)) { content() }
    }
}
