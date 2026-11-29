package com.nx.android.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.nx.android.data.GameIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 *
 * Used for the library header image and the thumbnail in the "Storage" section.
 *
 * Retry if reading fails: reading the same path only once means that if it fails, it stays empty forever (the card is left with a one-character placeholder).
 * This happens while files are being replaced (data is being restored after an App reinstall, or a runtime update is rewriting the package), so retry a few times.
 */
@Composable
fun rememberGameIcon(path: String?, maxSize: Int): State<ImageBitmap?> =
    produceState<ImageBitmap?>(initialValue = null, path) {
        if (path.isNullOrEmpty()) return@produceState
        for (attempt in 0 until 3) {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching { GameIcon.decode(path, maxSize)?.asImageBitmap() }.getOrNull()
            }
            if (bitmap != null) {
                value = bitmap
                return@produceState
            }
            if (attempt < 2) delay(1000)   // the file may be on its way (a restore, a rewrite)
        }
    }
