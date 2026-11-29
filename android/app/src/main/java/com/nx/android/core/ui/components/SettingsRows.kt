package com.nx.android.core.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nx.android.R
import com.nx.android.core.ui.theme.NxPalette

/**
 * A settings-page row: one setting per row.
 *
 * These rows are the settings page's only source of form — each row is a "title + description (if any) + current value or action".
 * A row has no state of its own: the caller supplies where the value comes from and what a tap does
 * (settings state lives in the app's state object; see `appstate/`), so these rows work both in the settings page and elsewhere.
 *
 * The four editable forms map to four row types:
 *
 *  - [InfoRow]: a read-only row (status, path, version number). The whole row is clickable when [onClick] is provided.
 *  - [ChoiceRow]: cycles through a fixed set of values — left and right arrows, or tap the value directly.
 *  - [SwitchRow]: on/off.
 *  - [ActionRow]: tapping performs an action (opens a picker or another page).
 *
 * Two other rows are for layout rather than settings: [NoteRow] is a note, and [SubtitleRow] is a subheading.
 */

/**
 * A read-only row: title, its description (if any), and its current value (if any).
 *
 * [leading] holds a status dot or progress ring (far left of the row), and [trailing] holds this row's action (far right).
 * When [onClick] is provided, the whole row is clickable and the current value also looks clickable (brand color + underline).
 */
@Composable
fun InfoRow(
    title: String,
    value: String? = null,
    note: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (note != null) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (value != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                value,
                style = MaterialTheme.typography.bodySmall,
                color = if (onClick != null) NxPalette.Cream else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                // The clickable row: the underline tells the player it can be tapped.
                textDecoration = if (onClick != null) TextDecoration.Underline else null,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
    }
}

/**
 * A row that cycles through a fixed set of values: an arrow on the left, an arrow on the right, and the current value in the middle.
 *
 * Tapping the middle value is the same as tapping the right arrow (move one step forward). The caller supplies the values ([step] computes the next one).
 */
@Composable
fun ChoiceRow(
    title: String,
    value: String,
    note: String? = null,
    onPrev: () -> Unit = {},
    onNext: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (note != null) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Step(Icons.AutoMirrored.Filled.KeyboardArrowLeft, onPrev)
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            color = NxPalette.Cream,
            modifier = Modifier
                .widthIn(min = 80.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable { onNext() }
                .padding(horizontal = 8.dp, vertical = 6.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Step(Icons.AutoMirrored.Filled.KeyboardArrowRight, onNext)
    }
}

/** An on/off row: the right side shows the current state, and tapping toggles it. */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    note: String? = null,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp).alpha(if (enabled) 1f else 0.45f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (note != null) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(
            if (checked) androidx.compose.ui.res.stringResource(R.string.common_on)
            else androidx.compose.ui.res.stringResource(R.string.common_off),
            style = MaterialTheme.typography.titleMedium,
            color = if (checked) NxPalette.Cream else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .clip(RoundedCornerShape(50.dp))
                .clickable(enabled = enabled) { onChange(!checked) }
                .padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

/** An action row: the title names the action, and a button on the right performs it (the button contains a verb). */
@Composable
fun ActionRow(
    title: String,
    label: String,
    note: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (note != null) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(10.dp))
        QuietButton(label, onClick, enabled = enabled)
    }
}

/** A note row: explains how to use this section (not a setting itself). */
@Composable
fun NoteRow(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

/** A subheading: used to divide a section into smaller groups. */
@Composable
fun SubtitleRow(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = NxPalette.Cream,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
    )
}

/** One step in a cycle: one step left / one step right, wrapping around at either end. */
@Composable
private fun Step(icon: ImageVector, onClick: () -> Unit) {
    Icon(
        icon,
        null,
        Modifier
            .size(24.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(3.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * Move one step through a set of values: [delta] is either -1 (backward) or +1 (forward).
 *
 * If the current value is not in [options] (it was removed or changed), start at the first one.
 */
fun <T> step(options: List<T>, current: T, delta: Int): T {
    val i = options.indexOf(current)
    return options[((if (i < 0) 0 else i) + delta).mod(options.size)]
}
