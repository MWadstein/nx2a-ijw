package com.nx.android.core.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.R
import com.nx.android.core.ui.theme.NxPalette

/**
 * The firmware row: one whole-device firmware package (optional).
 *
 * Status dot + current firmware (the imported zip's name; no text when none is imported—the dot's
 * color already says so) + Import / Reimport.
 * Importing is device-wide: the environment list, the environment section in settings, onboarding,
 * and the build page all point to this row. The imported files live in the App's private directory
 * and are included when porting.
 *
 * @param onClear Action for the clear button; omitted (null) to hide the button.
 */
@Composable
fun FirmwareRow(
    imported: String,
    onImport: () -> Unit,
    onClear: (() -> Unit)? = null,
) {
    InfoRow(
        title = stringResource(R.string.fw_title),
        // When firmware is not imported, do not write "not imported": the status dot already says so with color, and repeating it is just noise.
        value = imported.takeIf { it.isNotBlank() },
        leading = { StatusDot(if (imported.isNotBlank()) NxPalette.Ready else NxPalette.Unbuilt, 8.dp) },
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                QuietButton(
                    if (imported.isNotBlank()) stringResource(R.string.fw_reimport) else stringResource(R.string.fw_import),
                    onClick = onImport,
                )
                if (imported.isNotBlank() && onClear != null) {
                    QuietButton(stringResource(R.string.builds_clear), onClick = onClear)
                }
            }
        },
    )
}

/** A sentence below the firmware row: it is optional, and when it is needed. */
@Composable
fun FirmwareHint() {
    Text(
        stringResource(R.string.fw_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 11.sp,
    )
}
