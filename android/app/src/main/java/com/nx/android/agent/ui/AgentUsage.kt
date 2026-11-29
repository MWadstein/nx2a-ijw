package com.nx.android.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nx.android.R
import com.nx.android.agent.AgentTokenUsage

/**
 * Usage for this run: how much context, main-session usage, and subagent usage.
 *
 * The two halves are shown separately, without a total—combining figures measured on different bases
 * would make them conflict (the engine ledger and the sum of individual runs include different things).
 *
 * All figures come from the engine: the main-session half comes from its ledger (`get_session_stats`),
 * and the subagent half is the sum of `usage` from each run's responses.
 */
@Composable
internal fun AgentUsageDialog(
    contextTokens: Long,
    contextWindow: Long,
    session: AgentTokenUsage,
    subagents: AgentTokenUsage,
    subagentRuns: Int,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.agent_usage_title),
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                UsageLine(
                    label = stringResource(R.string.agent_usage_context),
                    value = if (contextWindow > 0) {
                        formatUsageTokens(contextTokens) + " / " + formatUsageTokens(contextWindow) +
                            " " + usagePct(contextTokens, contextWindow)
                    } else {
                        formatUsageTokens(contextTokens)
                    },
                )
                UsageBlock(
                    label = stringResource(R.string.agent_usage_session),
                    usage = session,
                )
                UsageBlock(
                    label = stringResource(R.string.agent_usage_subagents, subagentRuns),
                    usage = subagents,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_close))
            }
        },
    )
}

/** One row: what it is on the left, how much on the right. */
@Composable
private fun UsageLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = AgentPalette.Ink2,
            // A long label (the English "Sub-agents (5 runs)") must not squeeze out the figure on the right
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = AgentPalette.Ink,
        )
    }
}

/**
 * One usage block: the title is either "Main session" or "Subagents", with totals, cost, and breakdowns below.
 *
 * A model with no pricing has a cost of 0—in that case, omit the cost section rather than showing "$0.00".
 */
@Composable
private fun UsageBlock(label: String, usage: AgentTokenUsage) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        UsageLine(
            label = label,
            value = if (usage.cost > 0.0) {
                stringResource(
                    R.string.agent_usage_tokens_cost,
                    formatUsageTokens(usage.total),
                    usage.cost,
                )
            } else {
                stringResource(R.string.agent_usage_tokens, formatUsageTokens(usage.total))
            },
        )
        val split = usageSplit(usage)
        if (split.isNotBlank()) {
            Text(
                split,
                style = MaterialTheme.typography.bodySmall,
                color = AgentPalette.Ink2,
            )
        }
    }
}

/**
 * The breakdown row: input, output, and cache reads (cache writes are shown only when present).
 *
 * Leave it empty when there is nothing—a run that spent nothing gets no breakdown.
 */
@Composable
private fun usageSplit(usage: AgentTokenUsage): String {
    if (usage.total <= 0L) return ""
    val read = stringResource(
        R.string.agent_usage_split,
        formatUsageTokens(usage.input),
        formatUsageTokens(usage.output),
        formatUsageTokens(usage.cacheRead),
    )
    if (usage.cacheWrite <= 0L) return read
    return read + stringResource(R.string.agent_usage_split_write, formatUsageTokens(usage.cacheWrite))
}

/** Usage-panel formatting: M for millions, k for thousands. */
internal fun formatUsageTokens(tokens: Long): String = when {
    tokens < 1_000 -> "$tokens"
    tokens < 1_000_000 -> "%.1fk".format(tokens / 1_000.0)
    else -> "%.1fM".format(tokens / 1_000_000.0)
}
