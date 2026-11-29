package com.nx.android.data

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import com.nx.android.domain.Ported
import com.nx.android.game.GameActivity
import com.nx.android.input.PadProfileStore

/**
 * The player's launcher: a game runs in the app's own ":play" process (the host is loaded there from the
 * app's private runtimes folder — sdcard is noexec, the shared storage's files cannot be loaded in place).
 * Running a game hands the pack to the GameActivity, whose own prepare brings the runtime in. One game at
 * a time; the process ends with the game, and the ledger watches the process to know whether one is playing.
 */
object Player {

    /** The ":play" process's name suffix (the manifest's android:process) */
    const val PROCESS_SUFFIX = ":play"

    /** the ":play" process's presence: a game is playing (or hanging in the background) while it is there */
    fun playProcessAlive(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return am.runningAppProcesses?.any { it.processName.endsWith(PROCESS_SUFFIX) } == true
    }

    /**
     * Runs a finished port: the GameActivity comes up and its own prepare brings the host in (the
     * fingerprint is checked there, a stale runtime is rebuilt there, the promotion copy of an old pack
     * happens there — this side only hands the pack over, whatever state its runtime is in).
     *
     * No process handling here: whether it is occupied or another game is running is answered at the
     * gate by the ledger (PlayerState)—this code only hands the pack to the game page.
     *
     * @param rebuild Rebuild the runtime before launching (the player's "rebuild" choice after a game
     * crashes): do not make do with the copy in the directory if it does not match.
     */
    fun run(
        activity: Activity,
        port: Ported,
        name: String,
        rebuild: Boolean = false,
        sessionPads: Map<String, PadProfileStore.Profile> = emptyMap(),
        onReady: (Boolean) -> Unit,
    ) {
        val i = Intent(activity, GameActivity::class.java)
            .putExtra(GameActivity.EXTRA_PACK, port.pack.absolutePath)
            .putExtra(GameActivity.EXTRA_TITLE_ID, port.titleId)
            .putExtra(GameActivity.EXTRA_NAME, name)
        if (rebuild) i.putExtra(GameActivity.EXTRA_REBUILD, true)
        if (sessionPads.isNotEmpty()) {
            i.putExtra(GameActivity.EXTRA_SESSION_PADS, PadProfileStore.encodeProfiles(sessionPads))
        }
        activity.startActivity(i)
        onReady(true)
    }

}
