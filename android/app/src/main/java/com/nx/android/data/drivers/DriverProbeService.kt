package com.nx.android.data.drivers

import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.ResultReceiver
import com.nx.android.data.AppLog

/**
 * The driver probe's own process (`android:process=":probe"`): it loads a driver the way the host will, and
 * answers with [DriverProbe.Outcome]'s ordinal. Nothing else runs here, so a driver that crashes while
 * loading costs this process - not the app, and not the game.
 */
class DriverProbeService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The app's log is set up by the activities: this process has none, and a refused driver is worth a line
        AppLog.init(this)
        val answer = intent?.resultReceiver()
        val library = intent?.getStringExtra(EXTRA_LIBRARY)
        val hooks = intent?.getStringExtra(EXTRA_HOOKS)
        val outcome = if (library == null || hooks == null) DriverProbe.Outcome.NOT_LOADED
        else DriverProbe.Outcome.entries.getOrElse(
            runCatching { NativeDriverProbe.probe(library, hooks, traceFile().path) }.getOrDefault(-1),
        ) { DriverProbe.Outcome.NOT_LOADED }
        // In the app's own log as well as the answer: a driver that fails to load is a support question, and the
        // log bundle carries this file (logcat is not always readable on a player's device).
        AppLog.line("driver probe: ${library?.substringAfterLast('/') ?: "(no driver)"} > $outcome")
        answer?.send(outcome.ordinal, null)
        stopSelf(startId)
        return START_NOT_STICKY
    }

    /** Where libvkprobe.so writes why it refused a driver; the app's log shows only the outcome. */
    private fun traceFile() = java.io.File(filesDir, "nx2a/probe-trace.txt").apply {
        parentFile?.mkdirs()
        if (length() > 64 * 1024) delete()   // a handful of probes is enough to read; it only ever grows otherwise
    }

    private fun Intent.resultReceiver(): ResultReceiver? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(EXTRA_RESULT, ResultReceiver::class.java)
        } else {
            @Suppress("DEPRECATION") getParcelableExtra(EXTRA_RESULT)
        }

    companion object {
        const val EXTRA_LIBRARY = "library"
        const val EXTRA_HOOKS = "hooks"
        const val EXTRA_RESULT = "result"
    }
}
