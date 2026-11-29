package com.nx.android.appstate

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nx.android.data.AppVersion
import com.nx.android.data.UpdateChecker
import com.nx.android.domain.UpdateFeed
import com.nx.android.domain.UpdateVersion
import com.nx.android.domain.UpdateController
import com.nx.android.domain.UpdatePhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether a new version exists.
 *
 * A quiet check on cold start; if it finds nothing it passes quietly. The player can check again from the settings page, and that one shows every result.
 * If the version found is newer than the app's current version, record it, together with that release's own notes (the release body).
 * The player tapping "Later" = not again this launch; the next cold start asks again (that is the player's choice, not a permanent refusal).
 */
@Singleton
class UpdateState @Inject constructor(@ApplicationContext private val context: Context) : UpdateController {

    /** The result of the last check */
    override var phase by mutableStateOf(UpdatePhase.IDLE); private set

    /** The new version's number (canonical form: 0.3.0-alpha02); empty when there is no new version */
    override var latest by mutableStateOf(""); private set

    /** The app's own version number (0.3.0-alpha02) — tells the player in the dialog where they are now */
    override var mine by mutableStateOf(""); private set

    /** The new version's release notes: that release's body (HTML, rendered by GitHub itself) */
    override var notes by mutableStateOf(""); private set

    /** The player said "Later": no dialog again this launch */
    override var later by mutableStateOf(false); private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The automatic check runs only once (once per process) */
    private var checked = false

    /** The cold-start one: silent when it finds nothing */
    fun checkQuietly() {
        if (checked) return
        checked = true
        scope.launch { run(manual = false) }
    }

    /** The one the player triggers from the settings page: every result is shown */
    override fun checkNow() {
        scope.launch { run(manual = true) }
    }

    /** The player said "Later": not asked again this launch */
    override fun postpone() {
        later = true
    }

    private suspend fun run(manual: Boolean) {
        phase = UpdatePhase.CHECKING
        val tag = UpdateChecker.latestTag().getOrElse {
            // The automatic one passes quietly; the one the player asked for tells them the check failed
            phase = if (manual) UpdatePhase.FAILED else UpdatePhase.IDLE
            return
        }
        val release = UpdateVersion.parse(tag)
        val ownText = AppVersion.of(context)
        val own = UpdateVersion.parseOwn(ownText)
        if (release == null || own == null || release <= own) {
            phase = UpdatePhase.UP_TO_DATE
            latest = ""
            notes = ""
            return
        }
        latest = release.toString()
        mine = ownText
        notes = ""
        later = false
        phase = UpdatePhase.AVAILABLE
        // The release notes arrive later: the dialog does not wait for them (on a slow network the player sees the version number first and the notes fill in)
        scope.launch {
            val said = notesOf(tag)
            // Another check happened meanwhile and the version changed? Old notes do not belong to the new version, drop them
            if (latest == release.toString()) notes = said
        }
    }

    /**
     * That release's own notes: the body of its entry in the feed. Empty if it cannot be fetched — the dialog still shows, just without notes
     * (notes are nice, not required).
     */
    private suspend fun notesOf(tag: String): String {
        val feed = UpdateChecker.releaseFeed().getOrNull() ?: return ""
        return UpdateFeed.notes(feed, tag) ?: ""
    }
}
