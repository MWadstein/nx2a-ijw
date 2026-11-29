package com.nx.android.agent.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.nx.android.R

/**
 * Confirmation before switching sessions: if the current session has running subtasks, explain the cost before asking.
 *
 * Subagents live with the session—switching away interrupts the running ones. State how many are running, warn that switching will interrupt them,
 * and offer two choices: switch anyway, or stay (and let those tasks keep running).
 */
@Composable
internal fun AgentSwitchConfirmDialog(
    ask: AgentSwitchAsk?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (ask == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.agent_switch_confirm_title),
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Text(
                stringResource(R.string.agent_switch_confirm_text, ask.running),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.agent_switch_confirm_go))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
