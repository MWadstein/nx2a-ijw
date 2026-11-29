package com.nx.android.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.nx.android.R
import com.nx.android.core.ui.PreviewSurface
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.data.library.GameProfile
import com.nx.android.domain.GameEntry
import com.nx.android.domain.GameStatus

/**
 * Bottom-left details: large title, Title ID · status, primary button (not ported ▶ Build / finished ▶ Run) and a
 * round secondary button.
 *
 * Stateless: this layer only draws; what the buttons do is supplied from outside ([onBuild] / [onRun] /
 * [onViewBuild] / [onConfigure]).
 */
@Composable
internal fun HeroDetails(
    entry: GameEntry,
    profile: GameProfile? = null,
    status: GameStatus,
    portProgress: Float,
    onBuild: () -> Unit,
    onRun: () -> Unit,
    onViewBuild: () -> Unit,
    onConfigure: () -> Unit,
) {
    val ported = entry.pack
    // Title ID: the game's identity (not yet available for a game never built)
    val titleId = entry.titleId
    // The primary button's three routes: building (go see the progress), finished (go run), anything else (go build)
    // The primary action has only this one implementation: the touch button, the gamepad's confirm key and the hint bar text all go through it
    val action = mainActionOf(status)
    val actionLabel = mainActionLabel(action)
    // For a finished port the config button reads "run configuration"; otherwise it is "port configuration"
    val running = status == GameStatus.DONE

    Column(Modifier.widthIn(max = 640.dp)) {
        Text(
            entry.label,
            style = MaterialTheme.typography.displaySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            (listOfNotNull(titleId, versionTag(ported), statusLabel(status) +
                if (status == GameStatus.PORTING) " ${(portProgress * 100).toInt()}%" else "",
                experimentalTag(ported)) + needsTags(profile, ported)).joinToString("  ·  "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            // Primary button: not ported ▶ Build (jump to the build page with the game and its config); while porting it becomes "View build",
            // with a pack ▶ Run (go straight into the game in the app; an outdated runtime is filled in by the game page's Loading)
            Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(NxPalette.Cream)
                        .clickable {
                            when (action) {
                                MainAction.VIEW_BUILD -> onViewBuild()
                                MainAction.RUN -> onRun()
                                MainAction.BUILD -> onBuild()
                            }
                        }
                        .padding(horizontal = 30.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp), tint = Color.Black)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        actionLabel,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.Black,
                    )
            }
            // Round config button
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.2f))
                    .clickable { onConfigure() }.padding(11.dp),
            ) {
                Icon(Icons.Filled.Tune, if (running) stringResource(R.string.lib_run_config) else stringResource(R.string.lib_port_config), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onBackground)
            }
        }
    }
}

/** Preview: a game that has not been built yet (the primary button is "Build") */
@Preview(name = "Details, not built", widthDp = 700, heightDp = 220, showBackground = true)
@Composable
private fun HeroDetailsNotBuiltPreview() {
    PreviewSurface {
        HeroDetails(
            entry = previewGames[2].entry,
            status = GameStatus.NOT_PORTED,
            portProgress = 0f,
            onBuild = {},
            onRun = {},
            onViewBuild = {},
            onConfigure = {},
        )
    }
}

/** Preview: a playable game (the primary button is "Run") */
@Preview(name = "Details, ready to run", widthDp = 700, heightDp = 220, showBackground = true)
@Composable
private fun HeroDetailsReadyPreview() {
    PreviewSurface {
        HeroDetails(
            entry = previewGames[0].entry,
            status = GameStatus.DONE,
            portProgress = 0f,
            onBuild = {},
            onRun = {},
            onViewBuild = {},
            onConfigure = {},
        )
    }
}

/** Preview: a pack with an outdated runtime (the primary button is also "Run": the game page's Loading fills the runtime in) */
@Preview(name = "Details, stale runtime", widthDp = 700, heightDp = 220, showBackground = true)
@Composable
private fun HeroDetailsStalePreview() {
    PreviewSurface {
        HeroDetails(
            entry = previewGames[3].entry,
            status = GameStatus.DONE,
            portProgress = 0f,
            onBuild = {},
            onRun = {},
            onViewBuild = {},
            onConfigure = {},
        )
    }
}
