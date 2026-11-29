package com.nx.android.core.ui.nav

import android.view.KeyEvent
import kotlin.math.abs

/**
 * Actions a controller can perform within the app's own UI.
 *
 * These meanings are defined here once: pages subscribe to them rather than interpreting buttons themselves.
 *
 * Interpret buttons by **position** (the bottom face button confirms, the right one goes back)—this matches the default controller-mapping convention in games
 * (see controller-center D14: the factory profile determines buttons by position), and the hint bar draws these same positions.
 *
 * It **does not** read the button-mapping profile the player changed in "Controller Center": that path is "controller → game", whereas this is "controller → UI".
 * The directions differ; do not connect them incorrectly.
 */
enum class NavKey {
    Up, Down, Left, Right,

    /** Bottom face button: confirm (the primary action at the current level) */
    Confirm,

    /** Right face button: back */
    Back,

    /** Start button: open details for the current selection */
    Menu,

    /** Left shoulder button: previous tab */
    TabLeft,

    /** Right shoulder button: next tab */
    TabRight,
}

/**
 * Conversion from key codes and joystick input to [NavKey].
 *
 * Pure functions with no Android UI dependencies: directly testable on the JVM.
 */
object NavKeys {

    /** A direction registers only when the joystick is fully deflected (one mapping each for the D-pad hat and left stick; the hat takes priority). */
    const val STICK_THRESHOLD = 0.6f

    /** Throttling for key repeat while held: fire immediately on the first press, then once every [REPEAT_EVERY] repeats. */
    const val REPEAT_EVERY = 3

    /**
     * Linux controller-specification scancodes (**position**).
     *
     * The same values as `PadMapping.Scan` (platform facts, stored separately so the UI layer does not depend on the game side).
     */
    object Scan {
        const val SOUTH = 304   // Bottom face button
        const val EAST = 305    // Right face button
        const val TL = 310      // Left shoulder button
        const val TR = 311      // Right shoulder button
        const val START = 315   // Start button
    }

    /** Key code → navigation action. Keys not used for navigation return null. */
    fun fromKeyCode(keyCode: Int): NavKey? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> NavKey.Up
        KeyEvent.KEYCODE_DPAD_DOWN -> NavKey.Down
        KeyEvent.KEYCODE_DPAD_LEFT -> NavKey.Left
        KeyEvent.KEYCODE_DPAD_RIGHT -> NavKey.Right
        KeyEvent.KEYCODE_DPAD_CENTER -> NavKey.Confirm
        KeyEvent.KEYCODE_BUTTON_A -> NavKey.Confirm   // Bottom face button
        KeyEvent.KEYCODE_BUTTON_B -> NavKey.Back       // Right-side face button
        KeyEvent.KEYCODE_BUTTON_START -> NavKey.Menu   // Start
        KeyEvent.KEYCODE_BUTTON_L1 -> NavKey.TabLeft   // Left shoulder button
        KeyEvent.KEYCODE_BUTTON_R1 -> NavKey.TabRight  // Right shoulder button
        KeyEvent.KEYCODE_BACK -> NavKey.Back           // The controller's own back button (Home button, etc.)
        else -> null
    }

    /**
     * Keys that can arrive through the debug injection entry point (`adb shell input keyevent`).
     *
     * Only D-pad, face, Start, and shoulder buttons are accepted: **do not** include the system back button, and do not swallow soft-keyboard keys—
     * the soft keyboard is still needed for debugging (the PhantomFix dialog requires code entry).
     */
    fun fromInjectedKeyCode(keyCode: Int): NavKey? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
        KeyEvent.KEYCODE_BUTTON_START,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 -> fromKeyCode(keyCode)
        else -> null
    }

    /**
     * Linux scancodes (**position**): bottom 304, right 305, left shoulder 310, right shoulder 311, Start 315.
     *
     * The system-provided keyCode is translated according to the **letters printed** on the controller, which vary by vendor: the Xbox layout calls the bottom button
     * `BUTTON_A`, while the Nintendo layout (Switch Pro) calls the bottom button `BUTTON_B` and the right button `BUTTON_A`.
     * Scancodes describe **where** the button is, which is the same for every vendor—the game side has long recognized them this way
     * (see `PadMapping`'s factory profile); the UI side does the same so the two agree.
     */
    fun fromScanCode(scanCode: Int): NavKey? = when (scanCode) {
        Scan.SOUTH -> NavKey.Confirm   // Bottom one
        Scan.EAST -> NavKey.Back       // Right one
        Scan.TL -> NavKey.TabLeft       // Left shoulder button
        Scan.TR -> NavKey.TabRight      // Right shoulder button
        Scan.START -> NavKey.Menu       // Start
        else -> null
    }

    /**
     * One key event → navigation action.
     *
     * D-pad buttons use keyCode (`DPAD_*` is the same across vendor layouts); everything else uses **scancodes** (position),
     * falling back to keyCode only when no scancode is available.
     */
    fun fromKeyEvent(scanCode: Int, keyCode: Int): NavKey? {
        val byKey = fromKeyCode(keyCode)
        if (byKey == NavKey.Up || byKey == NavKey.Down || byKey == NavKey.Left || byKey == NavKey.Right) return byKey
        return fromScanCode(scanCode) ?: byKey
    }

    /**
     * Joystick direction at full deflection.
     *
     * Positive x points right and positive y points down (Android coordinates work this way: up is negative, down is positive).
     * When both axes are fully deflected, choose the one with the greater magnitude.
     */
    fun fromAxis(x: Float, y: Float, threshold: Float = STICK_THRESHOLD): NavKey? {
        val ax = abs(x)
        val ay = abs(y)
        return when {
            ax < threshold && ay < threshold -> null
            ax >= ay -> if (x > 0f) NavKey.Right else NavKey.Left
            else -> if (y > 0f) NavKey.Down else NavKey.Up
        }
    }

    /** Whether to emit while held: immediately on the first press, then at the cadence specified by [every]. */
    fun repeatAllowed(repeatCount: Int, every: Int = REPEAT_EVERY): Boolean =
        repeatCount == 0 || repeatCount % every == 0
}

/**
 * Joystick edge triggering: full deflection emits once; the joystick must return to center before another step.
 *
 * Without this, one push sends navigation all the way to the end (a joystick does not "press"; it stays deflected).
 */
class NavEdge(private val threshold: Float = NavKeys.STICK_THRESHOLD) {

    private var last: NavKey? = null

    /** Direction indicated by the joystick's current position (only when it should emit; null after returning to center). */
    fun onAxis(x: Float, y: Float): NavKey? {
        val dir = NavKeys.fromAxis(x, y, threshold)
        if (dir == null) {
            last = null
            return null
        }
        if (dir == last) return null
        last = dir
        return dir
    }
}
