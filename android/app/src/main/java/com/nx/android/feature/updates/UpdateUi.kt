package com.nx.android.feature.updates

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.Html
import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import com.nx.android.R
import com.nx.android.domain.UpdatePhase
import com.nx.android.feature.updates.UpdateViewModel
import com.nx.android.domain.UpdateVersion
import com.nx.android.core.ui.components.Hint
import com.nx.android.core.ui.components.QuietButton
import com.nx.android.core.ui.theme.NxPalette

/**
 * The release the app is told about: download the versioned APK in a browser. The App does not download or install it itself—doing so would require "Unknown sources"
 * permission and an entire download workflow; hand the page to a browser, where the player downloads and installs it.
 *
 * The page is the release's own, not /releases/latest: the repository also carries the nx2Arm line, whose newest
 * release is not this app's, and the latest page would send the player to it.
 */
fun openReleases(context: Context, tag: String = "") {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateVersion.releaseUrl(tag))))
    } catch (e: Exception) {
        // No browser: there is no other route to that page in the App, so skip quietly.
    }
}

/**
 * Repository home: source code, issues, and releases are all here. Both the version number and the open-source notice in Settings link here.
 */
fun openRepo(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateVersion.REPO_URL)))
    } catch (e: Exception) {
        // No browser: there is no other route to that page in the App, so skip quietly.
    }
}

/**
 * Repository issue page: the feedback outlet (players report game problems here).
 */
fun openIssues(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("${UpdateVersion.REPO_URL}/issues")))
    } catch (e: Exception) {
        // No browser: there is no other route to that page in the App, so skip quietly.
    }
}

/**
 * Dialog shown when a new version is available: the new version number, that release's own notes, and two buttons.
 *
 * It is the first thing the player sees after a cold start, so it must be clear: which version, what is new, and where to get it.
 * "Later" = do not ask again during this launch (it will ask on the next cold start); "Download" = open the release page in a browser.
 */
@Composable
fun UpdatePopup(viewModel: UpdateViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (state.phase != UpdatePhase.AVAILABLE || state.later) return
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = { viewModel.postpone() },
        // The platform's default dialog width is too narrow on small screens (all the body text wraps, so the dialog is laid out at that narrow width).
        // Let it fill the available width with 16dp margins on each side; cap it at 520dp on large screens.
        // Order matters: margins outside, cap in the middle, fill inside—this lets the dialog window shrink to its content (centered by the platform),
        // keeping the card itself within the margins and preventing it from exceeding 520dp on wide screens.
        //
        // usePlatformDefaultWidth = false is a prerequisite: the default true clamps the dialog window to the platform's narrow
        // default (only ~280dp of content on phones), so the chain above can expand only within the window's allowed range, which is not enough.
        // Disable it so the window follows the chain below.
        modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 520.dp).fillMaxWidth(),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = {
            Text(stringResource(R.string.update_available, state.latest), fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.mine.isNotEmpty()) {
                    Text(stringResource(R.string.update_your_version, state.mine),
                         style = MaterialTheme.typography.bodySmall,
                         color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.notes.isNotEmpty()) ReleaseNotes(state.notes)
            }
        },
        confirmButton = {
            TextButton(onClick = { openReleases(ctx, state.latest) }) {
                Text(stringResource(R.string.update_download), color = NxPalette.Building)
            }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.postpone() }) { Text(stringResource(R.string.update_later)) }
        },
    )
}

/**
 * That release's notes: the release page's own body (HTML rendered by GitHub).
 *
 * Draw it with the system TextView rather than parsing HTML ourselves: the body retains how the release author wrote it (headings, lists, code, links),
 * and the system's own reader understands those, so the App does not need to understand Markdown or HTML again.
 */
@Composable
private fun ReleaseNotes(html: String) {
    val color = MaterialTheme.colorScheme.onSurface.toArgb()
    val linkColor = NxPalette.Building.toArgb()
    // Long bodies must be scrollable: the dialog body can occupy at most half the screen, while both buttons below remain visible.
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.45f).dp
    val spanned = remember(html) {
        // The system does not recognize <code> (only <tt>); replacing it makes code blocks monospaced.
        Html.fromHtml(html.replace("<code>", "<tt>").replace("</code>", "</tt>"), Html.FROM_HTML_MODE_LEGACY)
    }
    Column(
        Modifier
            .heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState())
    ) {
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { ctx ->
                TextView(ctx).apply {
                    setTextColor(color)
                    setLinkTextColor(linkColor)
                    textSize = 14f
                    setLineSpacing(ctx.dp(2f), 1f)
                    // Links must be tappable: release notes often contain URLs pointing elsewhere.
                    movementMethod = LinkMovementMethod.getInstance()
                }
            },
            update = { it.text = spanned },
        )
    }
}

/** How many pixels one dp represents on this screen. */
private fun Context.dp(value: Float): Float = value * resources.displayMetrics.density

/**
 * The row in Settings: the player explicitly checks once, and the result appears immediately—up to date, a new version (with a link to get it),
 * or the check failed. When the player asks, give them a real answer.
 */
@Composable
fun UpdateCheckRow(viewModel: UpdateViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val checking = state.phase == UpdatePhase.CHECKING
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.update_check), style = MaterialTheme.typography.bodyMedium)
                Hint(stringResource(R.string.update_check_hint))
            }
            QuietButton(
                stringResource(if (checking) R.string.update_checking else R.string.update_check),
                { viewModel.checkNow() },
                enabled = !checking,
            )
        }
        when (state.phase) {
            UpdatePhase.UP_TO_DATE ->
                Text(stringResource(R.string.update_up_to_date), style = MaterialTheme.typography.bodySmall,
                     color = MaterialTheme.colorScheme.onSurfaceVariant)
            UpdatePhase.AVAILABLE ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.update_available, state.latest),
                         style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold,
                         modifier = Modifier.weight(1f))
                    QuietButton(stringResource(R.string.update_download), { openReleases(ctx, state.latest) })
                }
            UpdatePhase.FAILED ->
                Text(stringResource(R.string.update_failed), style = MaterialTheme.typography.bodySmall,
                     color = NxPalette.Danger)
            else -> {}
        }
    }
}
