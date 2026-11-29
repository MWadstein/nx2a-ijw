package com.nx.android.feature.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.R
import com.nx.android.core.ui.PreviewSurface
import com.nx.android.core.ui.components.StatusDot
import com.nx.android.core.ui.components.rememberGameIcon
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.domain.GameEntry
import com.nx.android.domain.GameStatus

/**
 * Two parts of the console-style row view: the selected game's fullscreen background and a horizontal tile row.
 *
 * Both are stateless: state and progress come from outside, and unreadable images fall back to a
 * gradient and the first letter.
 */

/** Fullscreen presentation of the selected game: completed games use the actual icon from the output APK; the rest use a name gradient and initial watermark. */
@Composable
internal fun HeroBackground(sel: GameEntry?, modifier: Modifier = Modifier) {
    if (sel == null) return
    val icon by rememberGameIcon(sel.pack?.icon?.absolutePath, 1280)

    Box(modifier.fillMaxSize()) {
        val bitmap = icon
        if (bitmap != null) {
            // Frosted glass: scale the small icon to fill the screen (zooming crops the blurry vignette) + Gaussian blur, with a dim layer to keep text readable.
            Image(
                bitmap, null,
                Modifier.fillMaxSize().scale(1.15f).blur(32.dp, BlurredEdgeTreatment.Unbounded),
                contentScale = ContentScale.Crop, alpha = 0.6f,
            )
        } else {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.linearGradient(coverColors(sel.label).map { it.copy(alpha = 0.45f) })
                )
            )
            Text(
                sel.label.take(1).ifEmpty { "?" },
                fontSize = 180.sp, fontWeight = FontWeight.Bold,
                color = Color.White.copy(alpha = 0.10f),
                modifier = Modifier.align(Alignment.Center),
            )
        }
        // Dim the background to keep the text readable.
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xEE0E0E0F), 0.65f to Color(0x220E0E0F))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to NxPalette.Background)))
    }
}

/** Preview: the selected game's fullscreen background. */
@Preview(name = "Background, the selected game", widthDp = 1280, heightDp = 800, showBackground = true)
@Composable
private fun HeroBackgroundPreview() {
    PreviewSurface {
        HeroBackground(previewGames[0].entry)
    }
}

/**
 * Horizontal tile row: the selected tile grows (88 → 128), and its status dot moves with it.
 *
 * [statusOf] and [portProgress] come from outside: this layer does not know where state comes from
 * and only draws it.
 */
@Composable
internal fun HeroRow(
    entries: List<GameEntry>,
    heroIndex: Int,
    statusOf: (GameEntry) -> GameStatus,
    portProgress: Float,
    onSelect: (Int) -> Unit,
) {
    val state = rememberLazyListState()
    // The row scrolls only after the selected tile moves past the third slot, keeping the tiles before and after it in view.
    LaunchedEffect(heroIndex) {
        if (entries.isNotEmpty()) state.animateScrollToItem((heroIndex - 2).coerceIn(0, entries.size - 1))
    }
    LazyRow(
        state = state,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Top,
        contentPadding = PaddingValues(end = 80.dp),
        modifier = Modifier.fillMaxWidth().height(132.dp),
    ) {
        itemsIndexed(entries, key = { _, e -> e.key }) { index, e ->
            val size by androidx.compose.animation.core.animateDpAsState(
                if (index == heroIndex) 128.dp else 88.dp, label = "tileSize"
            )
            HeroTile(e, statusOf(e), index == heroIndex, portProgress, Modifier.size(size)) { onSelect(index) }
        }
    }
}

/** Preview: the horizontal tile row (the selected tile is enlarged, with a block for each of the four states). */
@Preview(name = "Tiles, the four states", widthDp = 1280, heightDp = 190, showBackground = true)
@Composable
private fun HeroRowPreview() {
    PreviewSurface {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp)) {
            HeroRow(previewGames.map { it.entry }, 1, previewStatus, 0.42f) {}
        }
    }
}

/** One tile: cover (or gradient and initial), a thicker outline when selected, and a status dot in the top-right (plus a percentage while building). */
@Composable
private fun HeroTile(
    entry: GameEntry,
    status: GameStatus,
    selected: Boolean,
    portProgress: Float,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val icon by rememberGameIcon(entry.pack?.icon?.absolutePath, 256)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Brush.linearGradient(coverColors(entry.label)))
            .border(if (selected) 3.dp else 1.dp, if (selected) Color.White else NxPalette.Unbuilt.copy(alpha = 0.4f), shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = icon
        if (bitmap != null) {
            Image(
                bitmap, entry.label, Modifier.padding(2.dp).fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Text(
                entry.label.take(1).ifEmpty { "?" },
                fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.85f),
            )
        }
        Surface(shape = RoundedCornerShape(50), color = NxPalette.Background.copy(alpha = 0.6f),
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)) {
            Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusDot(statusColor(status), 6.dp)
                if (status == GameStatus.PORTING) {
                    Text("${(portProgress * 100).toInt()}%", fontSize = 10.sp, color = statusColor(status))
                }
            }
        }
        // Imported pack: mark in the corner that someone else imported it (packs made by the App have no such mark).
        if (entry.isImported) {
            Surface(shape = RoundedCornerShape(50), color = NxPalette.Background.copy(alpha = 0.6f),
                    modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)) {
                Text(stringResource(R.string.lib_pack_imported_badge), fontSize = 10.sp,
                     color = Color.White.copy(alpha = 0.85f),
                     modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
    }
}
