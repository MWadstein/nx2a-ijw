package com.nx.android.input

/**
 * Lookup rules: physical key → game key.
 *
 * The game speaks the **NS diamond**: X on top, A on the right, B at the bottom, Y on the left. What a controller
 * prints on its buttons is only a sticker; which code each of those four positions sends is the controller's own
 * business, and it is the one thing here that is not universal.
 *
 * So the four points the gamepad centre asks are the model: the player presses top, right, bottom and left once and
 * the prompt records the four codes (`PadProfileStore.Profile.face`). From then on a code means the position it was
 * pressed at. That covers every firmware without a switch or a guess: a pad in its Switch mode reports its printed
 * letters (its A arrives right-hand as 304 and its B at the bottom as 305), a pad that reports by position sends 304
 * for the bottom button, and both come out right.
 *
 * Keys other than the face buttons (shoulders, triggers, plus/minus) report the same on every controller, and the
 * d-pad carries no scan code at all: those fall back to Android's key codes.
 *
 * The rules are the same on the host side (`nxnative/dm/android/pad_map.h`).
 */
object PadMapping {

    /** Android's keyCode (KeyEvent). */
    object Key {
        const val DPAD_UP = 19
        const val DPAD_DOWN = 20
        const val DPAD_LEFT = 21
        const val DPAD_RIGHT = 22
        const val BUTTON_A = 96
        const val BUTTON_B = 97
        const val BUTTON_X = 99
        const val BUTTON_Y = 100
        const val BUTTON_L1 = 102
        const val BUTTON_R1 = 103
        const val BUTTON_L2 = 104
        const val BUTTON_R2 = 105
        const val BUTTON_THUMBL = 106
        const val BUTTON_THUMBR = 107
        const val BUTTON_START = 108
        const val BUTTON_SELECT = 109
    }

    /** Scan codes from the Linux gamepad spec: BTN_SOUTH is the bottom button, BTN_EAST the right, BTN_NORTH the top, BTN_WEST the left. */
    object Scan {
        const val SOUTH = 304
        const val EAST = 305
        const val NORTH = 307
        const val WEST = 308
        const val L1 = 310
        const val R1 = 311
        const val L2 = 312
        const val R2 = 313
        const val SELECT = 314
        const val START = 315
        const val L3 = 317
        const val R3 = 318
    }

    /** The game key at each of the four positions, in the prompt's order: top, right, bottom, left. */
    val POSITION_TARGET = listOf("x", "a", "b", "y")

    /** Keys other than the face buttons: what a controller sends for them is the same everywhere. */
    private val TAIL: Map<Int, String> = mapOf(
        Scan.L1 to "l", Scan.R1 to "r", Scan.L2 to "zl", Scan.R2 to "zr",
        Scan.L3 to "ls", Scan.R3 to "rs",
        Scan.SELECT to "minus", Scan.START to "plus",
    )

    /** The standard Linux face-button mapping, for a controller the prompt has not taught yet. */
    private val FACE_POSITION: Map<Int, String> = mapOf(
        Scan.SOUTH to "b", Scan.EAST to "a", Scan.NORTH to "x", Scan.WEST to "y",
    )

    private val SCAN_POSITION = FACE_POSITION + TAIL

    /**
     * Fallback when there is no scan code: **Android's keyCode → game key**, the generic layout
     * (Generic.kl names them in numeric order, so BUTTON_A is the bottom button and BUTTON_X the top one).
     */
    private val KEY_POSITION: Map<Int, String> = mapOf(
        Key.BUTTON_A to "b", Key.BUTTON_B to "a", Key.BUTTON_X to "x", Key.BUTTON_Y to "y",
        Key.BUTTON_L1 to "l", Key.BUTTON_R1 to "r", Key.BUTTON_L2 to "zl", Key.BUTTON_R2 to "zr",
        Key.BUTTON_THUMBL to "ls", Key.BUTTON_THUMBR to "rs",
        Key.BUTTON_START to "plus", Key.BUTTON_SELECT to "minus",
        Key.DPAD_UP to "up", Key.DPAD_DOWN to "down", Key.DPAD_LEFT to "left", Key.DPAD_RIGHT to "right",
    )

    /**
     * Which game key this physical key is.
     *
     * @param scanCode this key's scan code (0: none)
     * @param keyCode the name Android gives it (used when the pad sends no scan code)
     * @param face this controller's four face-button codes, in the prompt's order (top, right, bottom, left);
     *   empty until the four-point prompt has taught it
     * @param faceKeys the same four by key code, for a pad whose face buttons carry no scan code
     */
    fun resolveButton(
        scanCode: Int,
        keyCode: Int,
        face: List<Int> = emptyList(),
        faceKeys: List<Int> = emptyList(),
    ): String? {
        if (scanCode > 0) {
            val taught = face.indexOf(scanCode)
            if (taught in POSITION_TARGET.indices) return POSITION_TARGET[taught]
            return SCAN_POSITION[scanCode]
        }
        val taught = faceKeys.indexOf(keyCode)
        if (taught in POSITION_TARGET.indices) return POSITION_TARGET[taught]
        return KEY_POSITION[keyCode]
    }

    /**
     * The face buttons' **positions**: where those four buttons sit on the pad.
     *
     * Linux scan codes describe position (BTN_NORTH is the top button), which is what the diamond is drawn from.
     */
    object Face {
        /** The top button. */
        const val TOP = Scan.NORTH
        /** The left button. */
        const val LEFT = Scan.WEST
        /** The right button. */
        const val RIGHT = Scan.EAST
        /** The bottom button. */
        const val BOTTOM = Scan.SOUTH

        /** The four positions in the prompt's order (and [POSITION_TARGET]'s). */
        val ORDER = intArrayOf(TOP, RIGHT, BOTTOM, LEFT)

        /** The standard scan codes of the four face buttons. */
        val CODES = intArrayOf(TOP, LEFT, RIGHT, BOTTOM)

        /** Whether this is a standard face-button scan code. */
        fun isFace(scanCode: Int): Boolean = scanCode in CODES

        /** Whether this key code is one of the four faces' Android names (a pad that sends no scan code). */
        fun isFaceKey(keyCode: Int): Boolean =
            keyCode == Key.BUTTON_A || keyCode == Key.BUTTON_B ||
                keyCode == Key.BUTTON_X || keyCode == Key.BUTTON_Y

        /** The game key a position plays: the diamond's own letter, the same for every controller. */
        fun targetForPosition(position: Int): String? {
            val i = ORDER.indexOf(position)
            return if (i < 0) null else POSITION_TARGET[i]
        }

        /**
         * What keyCode that button is usually called on the Android side (the generic key layout: scan code and keyCode
         * come in pairs).
         *
         * Only a fallback: the prompt's own record of the four codes is what counts, and each pad's key layout does not
         * necessarily match the generic table (Nintendo pads call the top button BUTTON_Y).
         */
        fun keyCodeOf(scanCode: Int): Int = when (scanCode) {
            Scan.SOUTH -> Key.BUTTON_A
            Scan.EAST -> Key.BUTTON_B
            Scan.NORTH -> Key.BUTTON_X
            Scan.WEST -> Key.BUTTON_Y
            Scan.L1 -> Key.BUTTON_L1
            Scan.R1 -> Key.BUTTON_R1
            Scan.L2 -> Key.BUTTON_L2
            Scan.R2 -> Key.BUTTON_R2
            Scan.SELECT -> Key.BUTTON_SELECT
            Scan.START -> Key.BUTTON_START
            Scan.L3 -> Key.BUTTON_THUMBL
            Scan.R3 -> Key.BUTTON_THUMBR
            else -> 0
        }
    }
}
