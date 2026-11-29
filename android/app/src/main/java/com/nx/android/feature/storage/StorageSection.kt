package com.nx.android.feature.storage

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nx.android.R
import com.nx.android.app.AppActions
import com.nx.android.domain.StorageUsage
import com.nx.android.feature.filepicker.PickerMode
import com.nx.android.feature.filepicker.PickerRequest
import com.nx.android.feature.storage.StorageViewModel
import com.nx.android.core.ui.LocalAppLocale
import com.nx.android.core.ui.components.ActionRow
import com.nx.android.core.ui.components.InfoRow
import com.nx.android.core.ui.components.NoteRow
import com.nx.android.core.ui.components.QuietButton
import com.nx.android.core.ui.components.rememberGameIcon
import com.nx.android.core.ui.components.sizeText
import com.nx.android.core.ui.theme.NxPalette
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Storage: how much each game in the library takes (build workspace + pack), and the total.
 *
 * This page only reports numbers (clearing build caches and deleting games still happen in the library). The
 * measurement is **deliberately** a file walk, so it has three rules:
 *
 * - **Gate**: leaving this section after it has been visible for less than [StorageUsage.SCAN_GATE_MS] ⇒ not a
 *   single walk happened (the gate hangs on the coroutine's suspension point; cancelled means nothing is done);
 * - **Cancellable**: leaving this section, switching sections, closing the settings page or the app going to the
 *   background ⇒ the walk stops immediately at the next cancellation point (`ensureActive()` in
 *   `domain/StorageUsage`); the part already measured stays as a lower bound, marked "partial";
 * - **Reuse within the day**: measured today and the measurement covers the current content ⇒ use the persisted
 *   copy and do not walk again.
 *
 * Numbers appear row by row: a segment's number shows as soon as it is measured and the rest fill in after; a
 * blank total does not block the whole page.
 *
 * Layout: a summary line in large text, then one row per game with thumbnail + name + breakdown, with a share bar
 * underneath — which is bigger is plain at a glance, without comparing numbers.
 */
@Composable
fun StorageSection(viewModel: StorageViewModel, actions: AppActions, onRequest: (PickerRequest) -> Unit) {
    val locale = LocalAppLocale.current

    // App goes to the background: this section no longer counts, so measurement stops at once (coroutine cancelled ⇒ walk stops at the next cancellation point)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) viewModel.setForeground(true)
            if (event == Lifecycle.Event.ON_STOP) viewModel.setForeground(false)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); viewModel.setVisible(false) }
    }
    DisposableEffect(viewModel) {
        viewModel.setVisible(true)
        onDispose { viewModel.setVisible(false) }
    }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snapshot = uiState.snapshot
    val items = snapshot.items
    val biggest = items.maxOfOrNull { it.bytes } ?: 0L
    // The total is computed here: it uses the same list as the rows below, so within one frame it always matches
    // (the total and the rows used to be computed separately, so they disagreed while a measurement was in progress).
    val total = items.sumOf { it.bytes }
    val lowerBound = items.any { it.partial }

    SummaryRow(total, lowerBound)
    // Measurement in progress: how many items are done is visible at a glance
    if (snapshot.scanning) {
        val measured = items.count { item ->
            item.parts.none { it.state == StorageUsage.State.PENDING || it.state == StorageUsage.State.RUNNING }
        }
        NoteRow(stringResource(R.string.storage_measuring_progress, measured, items.size))
    }
    for (item in items) StorageItemRow(item, biggest)

    ActionRow(
        title = stringResource(R.string.storage_measure_title),
        label = stringResource(R.string.storage_measure_action),
        enabled = !snapshot.scanning,
    ) {
        viewModel.measureNow()
    }
    InfoRow(title = stringResource(R.string.storage_measured_at), value = measuredAtText(snapshot.scannedAt))
    NoteRow(stringResource(R.string.storage_note_scope))
    NoteRow(stringResource(R.string.storage_note_rules))

    // Save root: pick it once and games and the library share it; no fallback, no copying; reset returns to the default location
    val saveRoot = actions.saveRoot()
    InfoRow(
        title = stringResource(R.string.save_root_title),
        value = saveRoot.ifEmpty { stringResource(R.string.save_root_internal) },
        trailing = {
            QuietButton(stringResource(R.string.common_modify), onClick = {
                onRequest(PickerRequest(PickerMode.DIR, emptySet(),
                    saveRoot.takeIf { it.isNotBlank() }?.let { File(it) },
                    locale.str(R.string.save_root_pick),
                    onPicked = { folder -> actions.onSetSaveRoot(folder.path) }))
            })
        },
    )
    QuietButton(stringResource(R.string.save_root_reset), enabled = saveRoot.isNotBlank(),
        onClick = { actions.onResetSaveRoot() })
    NoteRow(stringResource(R.string.save_root_note))
}

/** Summary: the total (large text + brand color) */
@Composable
private fun SummaryRow(total: Long, lowerBound: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.storage_total), style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f))
        Text(
            if (lowerBound) stringResource(R.string.storage_partial_value, sizeText(total))
            else sizeText(total),
            style = MaterialTheme.typography.titleMedium, color = NxPalette.Cream,
        )
    }
}

/** One row per game: thumbnail, name, breakdown and path, usage; the bar underneath is its share */
@Composable
private fun StorageItemRow(item: StorageUsage.Item, biggest: Long) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Thumb(item)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                itemName(item),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val breakdown = breakdownText(item)
            if (breakdown.isNotEmpty()) {
                Text(breakdown, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val paths = pathText(item)
            if (paths.isNotEmpty()) {
                Text(paths, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(valueText(item), style = MaterialTheme.typography.titleMedium, color = valueColor(item))
    }
    // Share bar: relative to the largest item, so which is bigger is obvious at a glance
    if (item.bytes > 0L && biggest > 0L) {
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp)
            .clip(RoundedCornerShape(2.dp)).background(NxPalette.Background)) {
            Box(Modifier.fillMaxWidth(item.bytes.toFloat() / biggest.toFloat())
                .fillMaxHeight().background(NxPalette.Cream))
        }
    }
}

/** Thumbnail: the cover in the pack, or the name's initial if there is none; the catch-all entry uses a folder icon */
@Composable
private fun Thumb(item: StorageUsage.Item) {
    val icon by rememberGameIcon(item.icon.takeIf { it.isNotEmpty() }, 128)
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(NxPalette.Background),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = icon
        if (bitmap != null) {
            Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (item.id == StorageUsage.ORPHAN_ID) {
            Icon(Icons.Filled.Folder, null, Modifier.size(20.dp), tint = NxPalette.Cream)
        } else {
            Text(
                item.name.take(1).uppercase(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** What this item is called: the game name; the catch-all entry is "Unregistered packs and leftovers" */
@Composable
private fun itemName(item: StorageUsage.Item): String =
    if (item.id == StorageUsage.ORPHAN_ID) stringResource(R.string.storage_orphan)
    else item.name

/** This item's number: how much was measured; if it cannot be measured, say so plainly */
@Composable
private fun valueText(item: StorageUsage.Item): String {
    if (item.parts.isEmpty()) return sizeText(0L)
    val unknown = item.parts.any { it.role != StorageUsage.Role.OUTSIDE && it.state == StorageUsage.State.UNKNOWN }
    val failed = item.parts.any { it.role != StorageUsage.Role.OUTSIDE && it.state == StorageUsage.State.FAILED }
    val measured = item.parts.any { it.state == StorageUsage.State.DONE || it.state == StorageUsage.State.PARTIAL }
    // Nothing measured at all and something unreachable: that is "size unknown", not 0
    if (unknown && !measured) return stringResource(R.string.storage_unreachable)
    // A segment was only half measured / unreachable / failed: the number given is a lower bound
    if (unknown || failed || item.partial) return stringResource(R.string.storage_partial_value, sizeText(item.bytes))
    return sizeText(item.bytes)
}

/** Color of the number: lower bounds and unmeasurable values must be noticeable */
@Composable
private fun valueColor(item: StorageUsage.Item) = when {
    item.parts.any { it.role != StorageUsage.Role.OUTSIDE && it.state == StorageUsage.State.UNKNOWN } -> MaterialTheme.colorScheme.onSurfaceVariant
    item.partial -> NxPalette.Building
    else -> MaterialTheme.colorScheme.onSurface
}

/** Breakdown: how much workspace, how much pack */
@Composable
private fun breakdownText(item: StorageUsage.Item): String {
    val bits = ArrayList<String>()
    for (p in item.parts) {
        val role = stringResource(
            when (p.role) {
                StorageUsage.Role.WORKSPACE -> R.string.storage_role_workspace
                StorageUsage.Role.OUTSIDE -> R.string.storage_role_outside
                else -> R.string.storage_role_pack
            })
        bits += when (p.state) {
            StorageUsage.State.DONE -> "$role ${sizeText(p.bytes)}"
            StorageUsage.State.PARTIAL -> "$role ${stringResource(R.string.storage_partial_value, sizeText(p.bytes))}"
            StorageUsage.State.PENDING -> "$role ${stringResource(R.string.storage_not_measured)}"
            StorageUsage.State.RUNNING -> "$role ${stringResource(R.string.storage_measuring)}"
            StorageUsage.State.FAILED -> "$role ${stringResource(R.string.storage_failed)}"
            // Files outside the app: not counted in the total, only shown where they are
            StorageUsage.State.UNKNOWN -> if (p.role == StorageUsage.Role.OUTSIDE) "$role ${stringResource(R.string.storage_outside_not_counted)}"
                else "$role ${stringResource(R.string.storage_unreachable)}"
        }
    }
    return bits.joinToString(" · ")
}

/** Path: where the measured directories are (the panel must let you check) */
@Composable
private fun pathText(item: StorageUsage.Item): String {
    val paths = ArrayList<String>()
    for (p in item.parts) paths += p.path
    return paths.joinToString(" · ")
}

/** When it was measured: today shows just the time, other days include the date */
@Composable
private fun measuredAtText(scannedAt: Long): String {
    if (scannedAt <= 0L) return stringResource(R.string.storage_not_measured)
    val loc = LocalAppLocale.current.locale ?: LocalConfiguration.current.locales[0]
    val date = Date(scannedAt)
    return if (StorageUsage.isToday(scannedAt)) SimpleDateFormat("HH:mm", loc).format(date)
    else SimpleDateFormat("yyyy-MM-dd HH:mm", loc).format(date)
}
