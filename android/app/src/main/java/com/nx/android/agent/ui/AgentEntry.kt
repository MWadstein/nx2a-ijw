package com.nx.android.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nx.android.R

/**
 * The assistant's edge badge: a slim tab hugging the right edge of the game screen. Tap it and
 * the drawer slides out of that edge.
 *
 * It is a badge, not a ball: the game screen belongs to the game, so the way in stays out of the
 * way — a thin strip against the edge, and out of sight while the drawer is open. The app's own
 * pages carry the entry in the top bar instead.
 */
@Composable
fun AgentEdgeBadge(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .width(26.dp)
            .height(58.dp)
            .clip(RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp))
            .background(Color(0xD91A1C20))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.SmartToy,
            stringResource(R.string.agent_entry),
            modifier = Modifier.size(18.dp),
            tint = Color(0xFFD8DADE),
        )
    }
}
