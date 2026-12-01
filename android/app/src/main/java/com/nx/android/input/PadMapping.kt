package com.nx.android.input

/**
 * Lookup rules: physical key → game key.
 *
 * How a hand's keys are recognised is built from **three dimensions**:
 *
 * - **Reporting style** (decided by the pad's firmware): positional reporting (the top button reports 307) or label reporting
 *   (the button printed Y reports 308 — the code name is the printed label). Both firmwares exist, and both are common in games.
 * - **Mode** (chosen by the player in the gamepad centre): positional (physical up/down/left/right → the NS X/Y/A/B) or
 *   by label (the label printed on the pad → the game key of the same name).
 * - **Key names** (decided by the pad's key layout): whether Android's key codes follow the printed legend (a Nintendo pad
 *   calls the button printed A `BUTTON_A`, the one printed B `BUTTON_B`) or the generic layout (the bottom button is
 *   `BUTTON_A`, the right one `BUTTON_B`). The prompt learns this at the right-hand step; a legend pad's key codes then
 *   mean exactly what they say in both modes.
 *
 * The reporting style and the mode give four face-button tables (see the four below); the key-name dimension adds one
 * table for the pads whose key codes carry no scan code and print their legend. Keys other than the face buttons
 * (shoulders, triggers, plus/minus) report the same either way and need no separate tables.
 *
 * The A/B/X/Y a game talks about means **the four positions on an NS pad**: X on top, Y on the left, A on the right, B on the bottom.
 * The labels printed on a pad are just stickers — players who want "the label decides" choose "by label" in the gamepad centre.
 *
 * Keys with no scan code (the d-pad) fall back to Android's keyCode, where there is no ambiguity.
 *
 * This rule set is the same one as on the host side (nxnative/dm/android/pad_map.h): the host looks up the same table by the event's device.
 */
object PadMapping {

    /** Android's keyCode (KeyEvent): the factory dictionary uses these. */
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

    /** Keys other than the face buttons: neither reporting style nor mode affects them. */
    private val TAIL: Map<Int, String> = mapOf(
        Scan.L1 to "l", Scan.R1 to "r", Scan.L2 to "zl", Scan.R2 to "zr",
        Scan.L3 to "ls", Scan.R3 to "rs",
        Scan.SELECT to "minus", Scan.START to "plus",
    )

    /**
     * Face buttons: positional reporting · positional. The top button (307) is the NS X, the left (308) is Y.
     *
     * That is how most pads are (Xbox's xpad driver, Switch Pro…).
     */
    private val FACE_POSITIONAL_POSITION: Map<Int, String> = mapOf(
        Scan.SOUTH to "b", Scan.EAST to "a", Scan.NORTH to "x", Scan.WEST to "y",
    )

    /**
     * Face buttons: positional reporting · by label. The top button is printed Y on an Xbox-layout pad, so it is the game's Y.
     */
    private val FACE_POSITIONAL_LABEL: Map<Int, String> = mapOf(
        Scan.SOUTH to "a", Scan.EAST to "b", Scan.NORTH to "y", Scan.WEST to "x",
    )

    /**
     * Face buttons: label reporting · positional.
     *
     * This firmware encodes "which label" directly in the code (X prints 307, Y prints 308),
     * so the left and right buttons must be swapped to the Xbox layout: the one printed X is on the left, and the NS's left is Y.
     */
    private val FACE_CODED_POSITION: Map<Int, String> = mapOf(
        Scan.SOUTH to "b", Scan.EAST to "a", Scan.NORTH to "y", Scan.WEST to "x",
    )

    /**
     * Face buttons: label reporting · by label. The code name is the label, so trust it: the one printed X reports 307 → the game's X.
     */
    private val FACE_CODED_LABEL: Map<Int, String> = mapOf(
        Scan.SOUTH to "a", Scan.EAST to "b", Scan.NORTH to "x", Scan.WEST to "y",
    )

    /**
     * Face buttons: a pad whose codes follow its printed legend (a controller in its Switch mode), whichever mode the
     * player chose. It swaps A and B *together with their codes*: the button printed A (on the right) reports 304 and
     * the printed B (at the bottom) 305. So the code names the letter and the letter is the game key.
     */
    private val FACE_LEGEND: Map<Int, String> = mapOf(
        Scan.SOUTH to "a", Scan.EAST to "b", Scan.NORTH to "x", Scan.WEST to "y",
    )

    /** The four tables (face buttons + the other keys). */
    private val SCAN_POSITIONAL_POSITION = FACE_POSITIONAL_POSITION + TAIL
    private val SCAN_POSITIONAL_LABEL = FACE_POSITIONAL_LABEL + TAIL
    private val SCAN_CODED_POSITION = FACE_CODED_POSITION + TAIL
    private val SCAN_CODED_LABEL = FACE_CODED_LABEL + TAIL
    private val SCAN_LEGEND = FACE_LEGEND + TAIL

    /**
     * Fallback when there is no scan code: **Android's keyCode → game key** (positional reporting · positional).
     *
     * The generic key layout (Generic.kl) names them in numeric order: 304→BUTTON_A, 307→BUTTON_X, 308→BUTTON_Y,
     * so BUTTON_X is the top button and BUTTON_Y is the left one.
     */
    private val KEY_POSITIONAL_POSITION: Map<Int, String> = mapOf(
        Key.BUTTON_A to "b", Key.BUTTON_B to "a", Key.BUTTON_X to "x", Key.BUTTON_Y to "y",
        Key.BUTTON_L1 to "l", Key.BUTTON_R1 to "r", Key.BUTTON_L2 to "zl", Key.BUTTON_R2 to "zr",
        Key.BUTTON_THUMBL to "ls", Key.BUTTON_THUMBR to "rs",
        Key.BUTTON_START to "plus", Key.BUTTON_SELECT to "minus",
        Key.DPAD_UP to "up", Key.DPAD_DOWN to "down", Key.DPAD_LEFT to "left", Key.DPAD_RIGHT to "right",
    )

    /** Fallback · positional reporting · by label. */
    private val KEY_POSITIONAL_LABEL: Map<Int, String> = KEY_POSITIONAL_POSITION + mapOf(
        Key.BUTTON_A to "a", Key.BUTTON_B to "b", Key.BUTTON_X to "y", Key.BUTTON_Y to "x",
    )

    /** Fallback · label reporting · positional: the name is the label, swapped to the Xbox layout. */
    private val KEY_CODED_POSITION: Map<Int, String> = KEY_POSITIONAL_POSITION + mapOf(
        Key.BUTTON_X to "y", Key.BUTTON_Y to "x",
    )

    /** Fallback · label reporting · by label: the name is the label, so trust it. */
    private val KEY_CODED_LABEL: Map<Int, String> = KEY_POSITIONAL_LABEL + mapOf(
        Key.BUTTON_X to "x", Key.BUTTON_Y to "y",
    )

    /**
     * Fallback · a pad whose key codes carry the printed legend (a Nintendo pad: `BUTTON_A` is the button printed A,
     * which is the right-hand one). The name is then the legend, so it is the game key in both modes: a Switch-style
     * game wants A on the right, and so does "by label".
     */
    private val KEY_LABELS: Map<Int, String> = KEY_POSITIONAL_POSITION + mapOf(
        Key.BUTTON_A to "a", Key.BUTTON_B to "b", Key.BUTTON_X to "x", Key.BUTTON_Y to "y",
    )

    /**
     * The factory dictionary: which game key this physical key is (null if it is not a pad key).
     *
     * @param scanCode this key's scan code (0: none)
     * @param keyCode the name Android gives it (fallback only when there is no scan code)
     * @param labels face buttons by label (true) or by position (false)
     * @param printCoded whether this hand reports by label (true: the code name is the label) or by position (false)
     * @param keyLabels whether this hand's key codes carry the printed legend (a Nintendo pad)
     */
    fun defaultTarget(
        scanCode: Int,
        keyCode: Int,
        labels: Boolean = false,
        printCoded: Boolean = false,
        keyLabels: Boolean = false,
    ): String? {
        if (scanCode > 0) {
            val byScan = if (keyLabels) {
                SCAN_LEGEND
            } else if (labels) {
                if (printCoded) SCAN_CODED_LABEL else SCAN_POSITIONAL_LABEL
            } else {
                if (printCoded) SCAN_CODED_POSITION else SCAN_POSITIONAL_POSITION
            }
            val target = byScan[scanCode]
            if (target != null) return target
        }
        val byKey = if (keyLabels) {
            KEY_LABELS
        } else if (labels) {
            if (printCoded) KEY_CODED_LABEL else KEY_POSITIONAL_LABEL
        } else {
            if (printCoded) KEY_CODED_POSITION else KEY_POSITIONAL_POSITION
        }
        return byKey[keyCode]
    }

    /** Which game key this physical key is (factory dictionary + this hand's conventions). */
    fun resolveButton(
        labels: Boolean,
        printCoded: Boolean,
        scanCode: Int,
        keyCode: Int,
        keyLabels: Boolean = false,
    ): String? = defaultTarget(scanCode, keyCode, labels, printCoded, keyLabels)

    /**
     * The face buttons' **positions**: where those four buttons sit on the pad.
     *
     * Linux scan codes describe position (BTN_NORTH is the top button), Android keyCodes describe what it is called there
     * (BTN_NORTH is called BUTTON_X on the Android side). Position is the scan code's business, so the diamond in the panel is drawn from it.
     */
    object Face {
        /** The top button (the one printed Y on an Xbox-layout pad). */
        const val TOP = Scan.NORTH
        /** The left button. */
        const val LEFT = Scan.WEST
        /** The right button. */
        const val RIGHT = Scan.EAST
        /** The bottom button. */
        const val BOTTOM = Scan.SOUTH

        /** The scan codes of the four face buttons. */
        val CODES = intArrayOf(TOP, LEFT, RIGHT, BOTTOM)

        /** Whether this is a face button. */
        fun isFace(scanCode: Int): Boolean = scanCode in CODES

        /**
         * The code a physical position reports under this controller's conventions: a legend pad reports the letters
         * themselves (its printed A sits at the right, so its 304 is A and its 305 B).
         */
        fun scanCodeForPosition(position: Int, printCoded: Boolean, keyLabels: Boolean = false): Int = when {
            keyLabels -> when (position) {
                TOP -> Scan.NORTH
                LEFT -> Scan.WEST
                RIGHT -> Scan.SOUTH
                else -> Scan.EAST
            }
            position == TOP -> if (printCoded) Scan.WEST else Scan.NORTH
            position == LEFT -> if (printCoded) Scan.NORTH else Scan.WEST
            else -> position
        }

        /**
         * The preview label at a physical position: Switch X/Y/A/B or Xbox Y/X/B/A.
         *
         * The positional-report tables are used because the preview draws physical positions. A controller that
         * reports by its print changes the code the app receives, not the button's place on the diamond. The label
         * is also the game target at that position, so the lit cell still follows the pressed button.
         */
        fun labelForPosition(scanCode: Int, labels: Boolean): String? =
            (if (labels) FACE_POSITIONAL_LABEL else FACE_POSITIONAL_POSITION)[scanCode]

        /**
         * The keyCode a **position** carries on this pad: the generic layout's name, or the printed legend's when the
         * pad's key codes follow their print (`keyLabels`: the right-hand button is printed A and is `BUTTON_A`).
         *
         * The prompt compares a scan-less press against this to tell which physical button it was.
         */
        fun keyCodeForPosition(position: Int, keyLabels: Boolean): Int = if (keyLabels) {
            when (position) {
                TOP -> Key.BUTTON_X
                RIGHT -> Key.BUTTON_A
                BOTTOM -> Key.BUTTON_B
                LEFT -> Key.BUTTON_Y
                else -> keyCodeOf(position)
            }
        } else {
            keyCodeOf(position)
        }

        /**
         * What keyCode that button is usually called on the Android side (the generic key layout: scan code and keyCode come in pairs).
         *
         * Only a fallback: position (scan code) is what counts, and each pad's key layout does not necessarily match the generic table
         * (Nintendo pads call the top button BUTTON_Y).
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
