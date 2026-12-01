package com.nx.android.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.nx.android.MainActivity
import com.nx.android.R
import com.nx.android.domain.Ported

/**
 * Desktop shortcut for a game (pin shortcut): the ID is stable (game-<lowercase title ID>), so repeated requests
 * update the same icon instead of creating duplicates; it carries only the title ID and resolves it again on click—moving
 * the package to a storage card, removing and reinserting the card, or rescanning the library does not affect it
 * (its identity is the title ID, not the path).
 * Clicks go to MainActivity's custom action, through the same door as library-page cards.
 */
object GameShortcuts {

    /** the shortcut's intent lands here (MainActivity handles this action in onCreate and onNewIntent) */
    const val ACTION = "com.nx.nx2a.ijw.action.LAUNCH_GAME"
    const val EXTRA_TITLE_ID = "shortcut_title_id"

    fun id(titleId: String): String = "game-${titleId.lowercase()}"

    /**
     * Sends a game to the home screen: true when the icon is out there, false when this device's launcher
     * does not support pinning (the caller says so — nothing fails silently). Sending again updates the
     * same icon (the stable id), never a second one.
     */
    fun request(activity: Activity, ported: Ported, name: String): Boolean {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(activity)) return false
        val label = name.ifBlank { ported.titleId }
        val bitmap = ported.icon?.absolutePath?.let { path -> runCatching { BitmapFactory.decodeFile(path) }.getOrNull() }
        val icon = if (bitmap != null) IconCompat.createWithBitmap(bitmap)
                   else IconCompat.createWithResource(activity, R.mipmap.ic_launcher)
        val intent = Intent(activity, MainActivity::class.java)
            .setAction(ACTION)
            .putExtra(EXTRA_TITLE_ID, ported.titleId)
        val info = ShortcutInfoCompat.Builder(activity, id(ported.titleId))
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(icon)
            .setIntent(intent)
            .build()
        return ShortcutManagerCompat.requestPinShortcut(activity, info, null)
    }

    /** The game is gone from the library: its home-screen icon greys out, and tapping it starts nothing. */
    fun disable(context: Context, titleId: String, message: String) {
        runCatching { ShortcutManagerCompat.disableShortcuts(context, listOf(id(titleId)), message) }
    }
}
