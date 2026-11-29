package com.nx.android.input

/**
 * Who plays whom: which controller is which player in this game.
 *
 * Stores the controller's **fingerprint** (the [PadProfileKey] key), not its device id: unplugging
 * and reconnecting it leaves the fingerprint unchanged, so it is still the same player.
 *
 * Player 1 is always the phone: touchscreen virtual buttons and the phone's motion sensors belong
 * to it, and it may also have a controller. Its controller defaults to "automatic"—**every
 * unassigned controller counts as player 1** (as today: either of two controllers works in a
 * single-player game); it can also lock to one controller (a third controller then stays out).
 * Players 2–4 each have one controller, or none.
 *
 * A controller can belong to only one player: assigning it to someone moves it away from its
 * previous player.
 */
data class PadAssignment(
    /** Player 1's controller: "" means automatic (all unassigned controllers count as player 1); otherwise it is that controller's fingerprint. */
    val p1: String = "",
    val p2: String = "",
    val p3: String = "",
    val p4: String = "",
) {

    /** Fingerprint of the controller held by a player (0 is player 1). */
    fun padOf(player: Int): String = when (player) {
        0 -> p1
        1 -> p2
        2 -> p3
        3 -> p4
        else -> ""
    }

    /**
     * Which player this controller (fingerprint) is: 0–3 mean players 1–4; **-1 means idle**
     * (it belongs to nobody, and its input is ignored).
     *
     * When player 1 is automatic, every unassigned controller belongs to player 1; after locking to
     * one controller, all other controllers are idle.
     */
    fun playerOf(key: String): Int {
        if (key.isEmpty()) return -1
        for (p in 1..3) if (padOf(p) == key) return p
        if (p1.isEmpty()) return 0   // Automatic: all unassigned controllers count as player 1.
        return if (p1 == key) 0 else -1
    }

    /**
     * Is player 1 occupied by these controllers? (Touchscreen virtual buttons are player 1's and
     * give way when it is occupied.)
     *
     * The fingerprints of controllers in use are supplied. In automatic mode, every unassigned
     * controller counts as player 1, so player 1 is occupied while any controller is unassigned;
     * assigning it to player 2 frees player 1, and the virtual buttons return (for two-player play).
     */
    fun player1Taken(keys: Collection<String>): Boolean = keys.any { playerOf(it) == 0 }

    /** Assign a controller to a player (moving it from its previous player; "" means "no controller"). */
    fun assign(player: Int, key: String): PadAssignment {
        if (player !in 0..3) return this
        val slots = arrayOf(p1, p2, p3, p4)
        for (i in slots.indices) if (i != player && slots[i] == key) slots[i] = ""
        slots[player] = key
        return PadAssignment(slots[0], slots[1], slots[2], slots[3])
    }
}
