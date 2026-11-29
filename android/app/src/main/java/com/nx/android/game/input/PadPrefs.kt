package com.nx.android.game.input

import android.content.Context
import android.content.SharedPreferences

/**
 * Gamepad settings (visibility, opacity, button style): stored in a separate preferences file.
 *
 * Why separate: only the game page writes these keys, and it runs in the `:play` process; the library and ports (main process) write `nx2a`.
 * SharedPreferences is not multiprocess-safe—each process keeps its own in-memory table, and whichever process writes last overwrites the whole file with its stale table.
 * If they share a file, a main-process write (library scan, port history, etc.) can erase a button-style change just made in-game, restoring the default next time.
 * With a gamepad-only file touched only by the game page, there is no second writer.
 *
 * Older versions stored these keys in `nx2a`: migrate them the first time a game is encountered (see PadView's init).
 */
class PadPrefs(ctx: Context) {

    companion object {
        /** The gamepad's own preferences file. */
        const val FILE = "nx2a.pad"
    }

    private val prefs: SharedPreferences = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun str(key: String, def: String = ""): String = prefs.getString(key, def) ?: def

    fun bool(key: String, def: Boolean = false): Boolean = prefs.getBoolean(key, def)

    fun contains(key: String): Boolean = prefs.contains(key)

    fun put(key: String, value: String?) = prefs.edit().putString(key, value).apply()

    fun put(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()
}
