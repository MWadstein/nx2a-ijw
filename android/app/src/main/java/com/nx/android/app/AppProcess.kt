package com.nx.android.app

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build

internal object AppProcess {
    /**
     * The moment this app process started.
     *
     * Anything older than this was left by the previous process: when that process died, whatever it was
     * writing stopped at that moment. Subagent transcripts are like that — a run that was in progress when
     * the app was killed never writes another line, and never gets a closing record (records are written when
     * the engine finishes).
     */
    @Volatile var startedAt: Long = System.currentTimeMillis()
        private set

    /** The app has started: this moment is "where this process starts counting from". */
    fun markStarted() {
        startedAt = System.currentTimeMillis()
    }

    fun isMainProcess(packageName: String, processName: String): Boolean =
        packageName == processName

    fun isMainProcess(context: Context): Boolean {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            ActivityManager.RunningAppProcessInfo().let { info ->
                ActivityManager.getMyMemoryState(info)
                info.processName ?: context.packageName
            }
        }
        return isMainProcess(context.packageName, processName)
    }
}
