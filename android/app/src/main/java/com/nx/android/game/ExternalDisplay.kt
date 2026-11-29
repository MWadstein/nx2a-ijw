package com.nx.android.game

import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.core.view.WindowCompat

/**
 * External display: the app opens a presentation on a connected display (a tablet's USB-C DP output, a dock),
 * and hands its surface to the host — the game draws to that screen and the phone (tablet) becomes the controller.
 *
 * Ported from the upstream engine's org.nx2a.ExternalDisplay (nxnative/dm/android/java/org/nx2a/ExternalDisplay.java):
 * only public Android APIs are used (DisplayManager listeners, Presentation, SurfaceView). The upstream's hand-drawn
 * virtual gamepad and menu grid are not carried over: the app already has its own gamepad and drawer.
 *
 * All callbacks are on the main thread.
 */
class ExternalDisplay(private val activity: Activity, private val listener: Listener) :
    DisplayManager.DisplayListener {

    interface Listener {
        /** The screen's surface is here: the host draws the game to it */
        fun surfaceChanged(surface: Surface, width: Int, height: Int)

        /** That screen is gone (unplugged, screen off): the host puts the game back on the phone's own display */
        fun surfaceLost()
    }

    private val displays: DisplayManager? =
        activity.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private var presentation: Presentation? = null
    private var displayId = Display.INVALID_DISPLAY
    private var active = false
    private var surfaceLive = false

    /** Whether there is a usable external display right now (is it plugged in): do not open one without */
    fun available(): Boolean =
        displays?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.isNotEmpty() == true

    /** Start looking for an external display: when one is found, hand its surface to the host */
    fun start() {
        if (active || displays == null) return
        active = true
        displays.registerDisplayListener(this, Handler(Looper.getMainLooper()))
        update()
    }

    /** Stop looking for an external display: give that screen's surface back (the host puts the game back on the phone) */
    fun stop() {
        if (!active) return
        active = false
        displays?.unregisterDisplayListener(this)
        dismiss()
    }

    private fun dismiss() {
        val old = presentation
        presentation = null
        displayId = Display.INVALID_DISPLAY
        if (surfaceLive) {
            surfaceLive = false
            listener.surfaceLost()
        }
        old?.dismiss()
    }

    private fun update() {
        if (!active) return
        val candidates = displays?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION) ?: return
        val selected = candidates.firstOrNull()
        if (selected == null) {
            dismiss()
            return
        }
        if (presentation != null && selected.displayId == displayId) return
        dismiss()
        val next = Presentation(activity, selected)
        val view = SurfaceView(next.context)
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (presentation !== next || !active) return
                surfaceLive = true
                listener.surfaceChanged(holder.surface, width, height)
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (presentation !== next || !surfaceLive) return
                surfaceLive = false
                listener.surfaceLost()
            }
        })
        next.setContentView(view)
        // Leave only the picture on that screen: give the system's status bar and taskbar to the game
        next.window?.let { w ->
            WindowCompat.setDecorFitsSystemWindows(w, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) w.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        presentation = next
        displayId = selected.displayId
        try {
            next.show()
        } catch (e: RuntimeException) {
            dismiss()
        }
    }

    override fun onDisplayAdded(displayId: Int) { update() }
    override fun onDisplayRemoved(displayId: Int) { update() }
    override fun onDisplayChanged(displayId: Int) { update() }
}
