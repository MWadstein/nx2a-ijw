package com.nx.android.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VideogameAsset
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nx.android.R
import com.nx.android.core.ui.PreviewSurface
import com.nx.android.core.ui.theme.NxPalette

/**
 * Empty state: a few empty slots on a shelf where games have not been placed yet.
 *
 * No state, no actions—just an illustration, a message, and a few format badges.
 */

/**
 * Empty-state illustration: a few empty slots on a shelf where games have not been placed yet.
 *
 * The middle card is an empty slot for a game (dashed outline + a ghosted gamepad icon); the two side cards are darker and slightly tilted,
 * and all three stand on one shelf board—without the board, they are just three dark shapes and do not read as a shelf.
 *
 * There is only one size for this illustration; the outer width is derived from the content (two side cards + one empty slot + two gaps),
 * so the cards are never flattened by the outer container: previously, when the container was narrower than the content, the right-hand card was squeezed into a thin sliver.
 */
@Composable
internal fun EmptyShelf() {
    val side = 62.dp
    val slot = 94.dp
    val gap = 12.dp
    // The row of cards is as wide as the shelf—the content determines the width, not the outer container.
    val rowWidth = side * 2 + slot + gap * 2
    val boardGap = 10.dp
    val boardHeight = 6.dp
    val halo = 168.dp

    Box(Modifier.size(rowWidth, slot + boardGap + boardHeight)) {
        // Glow: a very faint ring of brand-orange light falls on the empty slot, keeping the pure-black background from feeling flat.
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .offset(y = slot / 2 - halo / 2)
                .size(halo)
                .background(Brush.radialGradient(listOf(NxPalette.Brand.copy(alpha = 0.18f), Color.Transparent)))
        )
        // The cards stand on the shelf board: their bottom edges align (the tilted pair look casual through rotation).
        Row(
            Modifier.align(Alignment.TopStart),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            EmptyCard(side, -11f, 0.55f)
            EmptySlot(slot)
            EmptyCard(side, 11f, 0.55f)
        }
        // Shelf board: slightly brighter in the middle, as if light falls on it.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(boardHeight)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            NxPalette.Cream.copy(alpha = 0.05f),
                            NxPalette.Cream.copy(alpha = 0.18f),
                            NxPalette.Cream.copy(alpha = 0.05f),
                        )
                    )
                )
        )
    }
}

/** Preview: the empty-state illustration. */
@Preview(name = "Empty shelf", widthDp = 300, heightDp = 200, showBackground = true)
@Composable
private fun EmptyShelfPreview() {
    PreviewSurface {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyShelf()
        }
    }
}

/** Empty slot: a place reserved for a game—dashed outline (nothing placed yet) + a ghosted gamepad icon. */
@Composable
private fun EmptySlot(size: Dp) {
    val radius = size * 0.15f
    val shape = RoundedCornerShape(radius)
    Box(
        Modifier
            .size(size)
            .background(Brush.linearGradient(listOf(Color(0xFF232327), Color(0xFF141418))), shape)
            // Dashed outline: draw it ourselves (the background shape only handles the fill; the dashes need a separate outline).
            .drawBehind {
                drawRoundRect(
                    color = NxPalette.Unbuilt.copy(alpha = 0.55f),
                    topLeft = Offset.Zero,
                    size = this.size,
                    cornerRadius = CornerRadius(radius.toPx()),
                    style = Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(9f, 8f)),
                    ),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.VideogameAsset, null, Modifier.size(size * 0.36f),
            tint = NxPalette.Cream.copy(alpha = 0.32f))
    }
}

/** Empty-slot card: the same shape as a real game tile, but with no cover art—just a dark background and thin outline. */
@Composable
private fun EmptyCard(size: Dp, tilt: Float, alpha: Float) {
    // Corners follow the card: 14dp only suits a 94dp card; a 62dp card needs 9dp to avoid looking like a pebble.
    val shape = RoundedCornerShape(size * 0.15f)
    Box(
        Modifier
            .size(size)
            .rotate(tilt)
            .background(Brush.linearGradient(listOf(Color(0xFF26262A), Color(0xFF16161A))), shape, alpha)
            .border(1.dp, NxPalette.Unbuilt.copy(alpha = 0.40f), shape),
    )
}

/** Format badges in the empty state: file extensions are technical notation and are the same four entries in both languages. */
internal val EMPTY_FORMATS = listOf("NSP", "XCI", "NSZ", "XCZ", "NUP")

/**
 * Empty-state copy: one sentence plus the supported formats.
 *
 * Side by side, it sits to the right of the illustration (left-aligned—easier to read line by line than centered); stacked vertically, it sits below the illustration (centered).
 */
@Composable
internal fun EmptyCopy(align: Alignment.Horizontal, textAlign: TextAlign) {
    Column(horizontalAlignment = align) {
        Text(
            stringResource(R.string.lib_empty_title),
            style = MaterialTheme.typography.displaySmall,
            textAlign = textAlign,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.lib_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = textAlign,
            modifier = Modifier.widthIn(max = 340.dp),
        )
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (f in EMPTY_FORMATS) FormatChip(f)
        }
    }
}

@Composable
internal fun FormatChip(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.06f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

/** Preview: the format badges in the empty state. */
@Preview(name = "Format chips", widthDp = 260, heightDp = 70, showBackground = true)
@Composable
private fun FormatChipsPreview() {
    PreviewSurface {
        Row(Modifier.fillMaxSize().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for (f in EMPTY_FORMATS) FormatChip(f)
        }
    }
}
