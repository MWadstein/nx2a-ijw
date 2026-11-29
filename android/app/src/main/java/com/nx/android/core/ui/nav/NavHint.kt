package com.nx.android.core.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.core.ui.theme.NxPalette

/** An item in the hint bar: a keycap + what that key does. */
data class NavHint(val cap: String, val label: String)

/**
 * Button hint bar: tell the player what they can press right now.
 *
 * List only keys that **actually work at the current level**—listing keys that do nothing is worse than omitting them.
 * Keycaps show the button's **position** (Ⓐ at the bottom, Ⓑ on the right), following the same convention as the default controller mapping in games.
 */
@Composable
fun NavHintBar(hints: List<NavHint>, modifier: Modifier = Modifier) {
    if (hints.isEmpty()) return
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .clip(shape)
            .background(NxPalette.Surface.copy(alpha = 0.72f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        HintItems(hints)
    }
}

@Composable
private fun HintItems(hints: List<NavHint>) {
    for (h in hints) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KeyCap(h.cap)
            Text(
                h.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Keycap: a small rounded square containing the positional glyph for the button. */
@Composable
fun KeyCap(label: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(5.dp))
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(5.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}
