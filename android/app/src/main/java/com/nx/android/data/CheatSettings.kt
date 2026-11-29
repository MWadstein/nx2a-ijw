package com.nx.android.data

/**
 * Cheat toggles (pure logic, JVM-testable): the master switch and the line passed to the host at startup.
 *
 * Individual cheats are not tracked by the app: the host stores them beside the downloaded file
 * (cheats/<build ID>.enabled), because only it knows the build number and entry names. The app handles only
 * "does the player want to use cheats"—when off, the host neither loads nor executes any cheats.
 */
object CheatKnobs {

    /**
     * The line passed to the host at startup: the cheat directory (the app's own cheats/, where downloaded files live),
     * included only when the master switch is on.
     * If the directory is empty (nothing downloaded yet), the line is omitted and the host loads nothing.
     */
    fun envLine(master: Boolean, cheatsDir: String?): Array<String> =
        if (master && !cheatsDir.isNullOrEmpty()) arrayOf("DM_CHEATS=$cheatsDir") else emptyArray()
}

/**
 * Cheat toggle for one game: a prefs wrapper (keyed by Title ID) that reads and writes the master switch.
 */
class CheatSettings(private val prefs: PrefsStore, private val titleId: String) {

    private val base = "cheats.${titleId.lowercase()}"

    /** Master switch: off by default (takes effect only when the player turns it on) */
    fun master(): Boolean = prefs.bool("$base.on")

    fun setMaster(on: Boolean) {
        prefs.put("$base.on", on)
    }

    fun envLine(cheatsDir: String?): Array<String> = CheatKnobs.envLine(master(), cheatsDir)
}
