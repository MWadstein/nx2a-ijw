package com.nx.android.game.input

/**
 * Hidden controls: the player long-presses a key in the layout editor to hide it; in a match it does not appear and
 * that touch area belongs to the game.
 *
 * A hidden key is still in the control table (just flagged hidden), so it can be brought back at any time: the
 * editor draws it as a translucent ghost, and one tap restores it.
 *
 * The list is stored in the app's own preferences (one per game, in the same file as "show gamepad" and "button
 * style"): that is about how the player plays this game on this device, and does not go into the pack's settings.txt.
 */
object PadHidden {

    /** Preference key prefix, followed by the title ID (one entry per game) */
    const val KEY_PREFIX = "pad.hidden"

    /** Per-game preference key: a game remembers which keys it hid */
    fun key(titleId: String?): String =
        if (titleId.isNullOrEmpty()) KEY_PREFIX else "$KEY_PREFIX.$titleId"

    /** Stored value (comma-separated control names) → list; never stored or corrupt data means an empty list */
    fun parse(value: String?): Set<String> {
        if (value.isNullOrEmpty()) return emptySet()
        return value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    /** List → stored value (an empty list stores an empty string) */
    fun format(names: Set<String>): String =
        names.filter { it.isNotEmpty() }.sorted().joinToString(",")
}
