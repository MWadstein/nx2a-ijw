package com.nx.android.agent.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nx.android.R
import com.nx.android.agent.runtime.AgentInstaller
import com.nx.android.agent.runtime.AgentModelProfile
import com.nx.android.core.ui.components.ActionRow
import com.nx.android.core.ui.components.InfoRow
import com.nx.android.core.ui.components.QuietButton
import com.nx.android.core.ui.components.SwitchRow
import com.nx.android.core.ui.theme.NxPalette

/**
 * The assistant's settings: the switch, where its entries are, the engine and the models.
 *
 * The engine is optional: this section is where it is installed (its own download) and removed. The
 * switches are titles only — "Assistant", "Show in the app", "In-game handle" — so the effects sit in
 * the top bar and the game screens, not in repeated notes. The models are the card and one row each.
 */
@Composable
fun AgentSettingsSection(viewModel: AgentSettingsViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<AgentModelProfile?>(null) }
    var deleting by remember { mutableStateOf<AgentModelProfile?>(null) }
    var confirmUninstall by remember { mutableStateOf(false) }

    if (!state.engineInstalled) {
        InstallSection(viewModel, state)
    } else {
        // the master: off hides every entry and stops the engine; the files stay
        SwitchRow(
            title = stringResource(R.string.agent_title),
            checked = state.enabled,
            onChange = { viewModel.setEnabled(it) },
        )
        SwitchRow(
            title = stringResource(R.string.agent_app_entry),
            checked = state.appVisible,
            enabled = state.enabled,
            onChange = { viewModel.setAppVisible(it) },
        )
        SwitchRow(
            title = stringResource(R.string.agent_badge_title),
            checked = state.badgeInGame,
            enabled = state.enabled,
            onChange = { viewModel.setBadgeInGame(it) },
        )

        EngineRow(state) { confirmUninstall = true }

        // the card at the top of the models: the providers we recommend, each one a link out to where the key is
        RecommendedModelsCard()

        // the models: one row each. The row picks the model; the pencil edits it.
        state.profiles.forEach { profile ->
            val active = profile.id == state.activeProfileId
            // the row's name: the player's own, or the model's when they gave none. The model's name
            // is the second column only when it says something the first one does not.
            val name = profile.label.ifBlank { profile.modelName }
            InfoRow(
                title = name,
                value = profile.modelName.takeIf { it != name }.orEmpty(),
                leading = {
                    Icon(
                        Icons.Filled.Check,
                        null,
                        Modifier.size(16.dp),
                        tint = if (active) NxPalette.Brand else Color.Transparent,
                    )
                },
                trailing = {
                    IconButton(onClick = { editing = profile }) {
                        Icon(
                            Icons.Filled.Edit,
                            stringResource(R.string.agent_models_edit),
                            Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                onClick = { viewModel.setActiveModel(profile.id) },
            )
        }
        InfoRow(
            title = stringResource(R.string.agent_models_add),
            value = "+",
            onClick = { adding = true },
        )
    }

    if (confirmUninstall) {
        AlertDialog(
            onDismissRequest = { confirmUninstall = false },
            title = { Text(stringResource(R.string.agent_uninstall_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.agent_uninstall_body, mb(state.installedBytes))) },
            confirmButton = {
                TextButton(onClick = {
                    confirmUninstall = false
                    viewModel.uninstall()
                }) { Text(stringResource(R.string.agent_uninstall), color = NxPalette.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmUninstall = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    if (adding) {
        AgentModelDialog(
            existing = null,
            error = state.modelError,
            engineReady = state.engineInstalled,
            listModels = { providerId, apiKey -> viewModel.listModels(providerId, apiKey) },
            onDismiss = { adding = false },
            onSave = {
                // If saving fails, leave it in the field: the player can see what went wrong without filling it in again.
                if (viewModel.saveModel(it)) adding = false
            },
        )
    }
    editing?.let { profile ->
        AgentModelDialog(
            existing = profile,
            error = state.modelError,
            engineReady = state.engineInstalled,
            listModels = { providerId, apiKey -> viewModel.listModels(providerId, apiKey) },
            onDismiss = { editing = null },
            onSave = {
                if (viewModel.saveModel(it)) editing = null
            },
            onDelete = {
                deleting = profile
                editing = null
            },
        )
    }

    // the delete asks once: a key that goes with the model cannot be read back
    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.agent_models_delete), fontWeight = FontWeight.Bold) },
            text = {
                Text(stringResource(R.string.agent_models_delete_confirm, profile.label.ifBlank { profile.modelName }))
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removeModel(profile.id)
                    deleting = null
                }) { Text(stringResource(R.string.common_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.agent_model_cancel)) }
            },
        )
    }
}

/**
 * The install side of the section: what the descriptor offers, what is happening, and why it stopped.
 * The engine is optional, so a build without the asset says so instead of offering a button that fails.
 */
@Composable
private fun InstallSection(viewModel: AgentSettingsViewModel, state: AgentSettingsViewModel.UiState) {
    // The release check happens as the page opens: the Install row is only usable when the
    // asset is actually there, so pressing it never turns into a failed download.
    LaunchedEffect(Unit) { viewModel.checkInstall() }
    when (val install = state.install) {
        is AgentInstaller.State.Downloading -> {
            InfoRow(
                title = stringResource(R.string.agent_engine_label),
                value = stringResource(R.string.agent_downloading, (install.progress * 100).toInt()),
            )
            LinearProgressIndicator(
                progress = { install.progress },
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            )
            QuietButton(
                text = stringResource(R.string.common_cancel),
                onClick = { viewModel.cancelInstall() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        is AgentInstaller.State.Failed -> {
            InfoRow(
                title = stringResource(R.string.agent_engine_label),
                value = stringResource(R.string.agent_engine_uninstalled),
            )
            Text(
                stringResource(R.string.agent_install_failed, install.reason),
                style = MaterialTheme.typography.bodySmall,
                color = NxPalette.Danger,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            QuietButton(
                text = stringResource(R.string.runtime_retry),
                onClick = { viewModel.install() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        AgentInstaller.State.Unavailable -> {
            InfoRow(
                title = stringResource(R.string.agent_engine_label),
                value = stringResource(R.string.agent_install_unavailable),
            )
        }
        AgentInstaller.State.Idle -> if (state.packageSize > 0) {
            val available = state.availability == AgentInstaller.Availability.Available
            ActionRow(
                title = stringResource(R.string.agent_engine_label),
                label = stringResource(R.string.agent_install, mb(state.packageSize)),
                enabled = available,
            ) { viewModel.install() }
            when (state.availability) {
                AgentInstaller.Availability.Unknown, AgentInstaller.Availability.Checking -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.agent_checking),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                AgentInstaller.Availability.Missing -> {
                    Text(
                        state.availabilityReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = NxPalette.Danger,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    QuietButton(
                        text = stringResource(R.string.agent_check_again),
                        onClick = { viewModel.checkInstall() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                AgentInstaller.Availability.Available -> Unit
            }
        } else {
            InfoRow(
                title = stringResource(R.string.agent_engine_label),
                value = stringResource(R.string.agent_install_unavailable),
            )
        }
    }
    Text(
        stringResource(R.string.agent_optional_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 7.dp),
    )
}

/** The engine row, which only reports: which version is in, how big it is, and the way to remove it. */
@Composable
private fun EngineRow(state: AgentSettingsViewModel.UiState, onUninstall: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.agent_engine_label), style = MaterialTheme.typography.bodyMedium)
            Text(
                if (state.engineVersion.isBlank()) {
                    stringResource(R.string.agent_engine_ready)
                } else {
                    stringResource(R.string.agent_engine_version_size, state.engineVersion, mb(state.installedBytes))
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onUninstall) {
            Text(stringResource(R.string.agent_uninstall), color = NxPalette.Danger)
        }
    }
}

/** Bytes as whole megabytes: the size the player sees in the install label and the uninstall dialog. */
private fun mb(bytes: Long): Int = if (bytes <= 0) 0 else ((bytes + 524_288) / 1_048_576).toInt()

/**
 * The picker's words: the preset's id is the stable thing, the label is the UI's to say — in the app's own
 * language.
 */
@StringRes
internal fun providerLabelRes(providerId: String): Int = when (providerId) {
    "glm" -> R.string.agent_provider_glm
    "deepseek" -> R.string.agent_provider_deepseek
    "doubao" -> R.string.agent_provider_doubao
    "kimi" -> R.string.agent_provider_kimi
    "minimax" -> R.string.agent_provider_minimax
    "siliconflow" -> R.string.agent_provider_siliconflow
    "qiniu" -> R.string.agent_provider_qiniu
    else -> R.string.agent_provider_custom
}

/** The capsule's model word: the endpoints' ids are long, the ends carry the meaning. */
internal fun shortModel(name: String): String =
    if (name.length <= 20) name else name.take(10) + "…" + name.takeLast(6)

/** The picker's per-provider hint under the fields: where the key comes from, in the app's own language. */
@StringRes
internal fun providerHintRes(providerId: String): Int = when (providerId) {
    "glm" -> R.string.agent_provider_hint_glm
    "deepseek" -> R.string.agent_provider_hint_deepseek
    "doubao" -> R.string.agent_provider_hint_doubao
    "kimi" -> R.string.agent_provider_hint_kimi
    "minimax" -> R.string.agent_provider_hint_minimax
    "siliconflow" -> R.string.agent_provider_hint_siliconflow
    "qiniu" -> R.string.agent_provider_hint_qiniu
    else -> R.string.agent_provider_hint_custom
}
