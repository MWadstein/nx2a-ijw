package com.nx.android.feature.faq

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.R
import com.nx.android.core.ui.LocalAppLocale
import com.nx.android.core.ui.components.CloseIcon
import com.nx.android.core.ui.components.Hint
import com.nx.android.core.ui.components.PageScrim
import com.nx.android.core.ui.components.rememberPageScroll
import com.nx.android.core.ui.nav.NavKey
import com.nx.android.core.ui.nav.OnNavKey
import com.nx.android.core.ui.theme.GlassPanel
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.feature.updates.openRepo

/**
 * FAQ page.
 *
 * It is a page, not an overlay: it covers both the top bar and the page below (like Settings).
 * The GitHub card at the top links to the repository and feedback; below it are grouped questions
 * that expand to show their answers.
 *
 * The content is file-backed data (`assets/nx2a/agent/workspace/knowledge/faq_*.json`, also read by
 * the assistant), selected according to the App's UI language: changing the language requires a
 * reload. Answers only say "where to find it"; they do not repeat instructions from other pages
 * (those pages explain themselves), and they name no sources for games or keys—that is the
 * player's own machine.
 */
@Composable
fun FaqScreen(onClose: () -> Unit, navActive: Boolean = false) {
    val scroll = rememberPageScroll()
    BackHandler { onClose() }
    // Controller Back: follow the same path as system Back (this page only needs to be closable).
    OnNavKey(enabled = navActive) { key ->
        if (key == NavKey.Back) onClose() }
    // Which question is expanded (group key + index): only one at a time.
    var open by remember { mutableStateOf<String?>(null) }

    val ctx = LocalContext.current
    val locale = LocalAppLocale.current
    val cfg = LocalConfiguration.current
    // The content is file-backed: reload when the UI language changes (when following the system, a phone language change counts too).
    val groups = remember(locale.mode, cfg) {
        FaqContent.load(ctx, FaqContent.fileFor(locale.mode, cfg.locales[0].language))
    }

    // It is a page, not an overlay: cover everything, with no rounded border either.
    Box(Modifier.fillMaxSize().background(NxPalette.Surface)) {
        // A tap that misses the page's own controls stops here, not on the page underneath.
        PageScrim()
        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Page header: this page's name and its way out.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.faq_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                CloseIcon(onClose)
            }
            Column(
                Modifier.weight(1f).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                GitHubCard()
                if (groups.isEmpty()) {
                    // Content failed to load: the page stays open anyway (the card at the top still works).
                    Hint(stringResource(R.string.faq_empty))
                } else {
                    for (group in groups) {
                        FaqGroupSection(group, open) { open = if (open == it) null else it }
                    }
                }
            }
        }
    }
}

/**
 * The card at the top: links to the repository and feedback.
 *
 * The whole card is clickable: if the device has no app that can handle web addresses, do nothing
 * (openRepo handles that), without reporting an error or blocking the page.
 */
@Composable
private fun GitHubCard() {
    val ctx = LocalContext.current
    GlassPanel(modifier = Modifier.fillMaxWidth().clickable { openRepo(ctx) }) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Image(painterResource(R.drawable.ic_launcher_mark), null, Modifier.size(28.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.faq_github_name),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Hint(stringResource(R.string.faq_github_hint))
            }
            Text(
                stringResource(R.string.faq_github_action),
                color = NxPalette.Brand,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
            )
            Icon(
                Icons.AutoMirrored.Filled.OpenInNew,
                null,
                Modifier.size(16.dp),
                tint = NxPalette.Brand,
            )
        }
    }
}

/** One Q&A group: the group title and its questions (questions appear below the title). */
@Composable
private fun FaqGroupSection(group: FaqGroup, open: String?, onToggle: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            group.title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Bold,
        )
        GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = 0.dp) {
            group.entries.forEachIndexed { i, entry ->
                if (i > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
                val id = "${group.key}/$i"
                FaqRow(entry, open == id) { onToggle(id) }
            }
        }
    }
}

/** One Q&A: the question is the title, and the answer is the text shown after expansion. */
@Composable
private fun FaqRow(entry: FaqEntry, expanded: Boolean, onToggle: () -> Unit) {
    // The arrow rotates in the direction of expansion.
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "faq-arrow")
    Column(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                entry.question,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.Filled.KeyboardArrowDown,
                null,
                Modifier.size(20.dp).rotate(rotation),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(expanded) {
            Text(
                entry.answer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            )
        }
    }
}
