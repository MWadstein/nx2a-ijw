package com.nx.android.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.R
import com.nx.android.core.ui.LocalAppLocale
import com.nx.android.core.ui.theme.NxPalette

/**
 * The game that crashed: its title ID and name (the "last launch" read back from the ledger).
 */
data class CrashReport(val titleId: String, val name: String, val detail: String = "")

/**
 * Dialog shown after a game crashes: three routes, from lightest to heaviest.
 *
 * Rebuild (recompile the runtime and go back in) → Re-port (go to the build page) → Feedback (open a repo
 * issue). The dialog only lays out the routes; which one to take is the player's call.
 */
@Composable
fun CrashDialog(
    crash: CrashReport,
    canRebuild: Boolean,
    onRebuild: () -> Unit,
    onPortAgain: () -> Unit,
    onReport: () -> Unit,
    onClose: () -> Unit,
) {
    val locale = LocalAppLocale.current
    AlertDialog(
        onDismissRequest = onClose,
        // Small screens: the platform's default dialog width is too narrow, so let it span the available width with 16dp margins on both sides; cap it at 520dp on large screens
        modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 520.dp).fillMaxWidth(),
        title = {
            Text(locale.str(R.string.crash_title), fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(locale.str(R.string.crash_text, crash.name),
                     style = MaterialTheme.typography.bodyMedium)
                // The host's own last words, when it wrote them: a crash marker or a driver fallback.
                // The full backtrace stays in the pack's log — this is what the player needs to know now.
                if (crash.detail.isNotBlank()) {
                    Text(crash.detail, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                        color = NxPalette.Danger)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onRebuild, enabled = canRebuild) {
                    Text(locale.str(R.string.crash_rebuild), color = NxPalette.Building)
                }
                TextButton(onClick = onPortAgain) {
                    Text(locale.str(R.string.crash_port_again))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onReport) {
                Text(locale.str(R.string.crash_report))
            }
        },
    )
}
