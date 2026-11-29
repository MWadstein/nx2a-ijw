package com.nx.android.feature.environment

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.R
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.domain.EnvCheck

/**
 * The top bar's environment state: a dot, and a badge when something needs a look.
 *
 * The words are gone: a green dot is the normal state, an amber or red badge with an exclamation
 * mark says something needs the player's attention, and the spinners say the check or the build is
 * running. The touch target is the same 42dp as the icon buttons, so it sits on the bar's rhythm.
 */
@Composable
fun EnvChip(chip: EnvCheck.Chip, onClick: () -> Unit) {
    val description = stringResource(
        when (chip) {
            EnvCheck.Chip.CHECKING -> R.string.env_chip_checking
            EnvCheck.Chip.READY -> R.string.env_chip_ready
            EnvCheck.Chip.HINT, EnvCheck.Chip.NOT_READY -> R.string.env_chip_not_ready
            EnvCheck.Chip.PREPARING -> R.string.env_chip_preparing
        }
    )
    Box(
        Modifier
            .size(42.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = description
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        when (chip) {
            EnvCheck.Chip.CHECKING -> CircularProgressIndicator(
                modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = NxPalette.Unbuilt,
            )
            EnvCheck.Chip.PREPARING -> CircularProgressIndicator(
                modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = NxPalette.Building,
            )
            EnvCheck.Chip.READY -> Dot(NxPalette.Ready)
            EnvCheck.Chip.HINT -> AlertBadge(NxPalette.Building)
            EnvCheck.Chip.NOT_READY -> AlertBadge(NxPalette.Danger)
        }
    }
}

@Composable
private fun Dot(color: Color) {
    Box(Modifier.size(18.dp).clip(CircleShape).background(color))
}

@Composable
private fun AlertBadge(color: Color) {
    Box(
        Modifier.size(18.dp).clip(CircleShape).background(color),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "!",
            color = Color(0xFF141416),
            fontSize = 11.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.ExtraBold,
        )
    }
}
