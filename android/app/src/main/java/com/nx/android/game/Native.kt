package com.nx.android.game

import android.content.Context
import android.view.Surface

/**
 * The game's JNI surface (one libdmplay.so per game: the host statically linked with its entry, see
 * nxnative/dm/android/jni_android.c). Loaded with System.load of the copy in the app's private folder
 * (sdcard is noexec), started once per process — the host ends the process with the game, a second
 * start in one process is refused on the native side.
 */
object Native {
    /** Capability bit: player frontend (the app draws the virtual controller; the host does not draw its own overlay) */
    const val FRONT_CAPS_PLAYER = 1
    /** Capability bit: the host counts frames for the app's performance HUD (older hosts still draw their own FPS counter) */
    const val FRONT_CAPS_PERF = 2
    /** Capability bit: the host can accept a second window (game on an external display, phone used as a controller) */
    const val FRONT_CAPS_EXTERNAL = 4

    @JvmStatic external fun start(pack: String, internal: String, titleId: String?, dpi: Int, env: Array<String>, ctx: Context): Boolean
    @JvmStatic external fun setSurface(surface: Surface?)

    /** done in the high 32 bits, total in the low 32; -2 before replay starts, -1 when no warm-up is needed. */
    @JvmStatic external fun prewarmStatus(): Long

    /**
     * External-display video: the app opens a presentation on a connected display (USB-C DP output or a dock)
     * and hands its surface to the host—the game draws there, and the phone (or tablet) becomes a controller.
     * Passing null means that display is gone: the game returns to the phone's own display.
     */
    @JvmStatic external fun externalSurface(surface: Surface?)

    /**
     * Android game mode (the system's GameManager): 2 = performance, 1 = standard, 0 = unknown.
     * The host (perf_android.c) changes its pacing strategy accordingly: in performance mode, the game's own timing takes
     * precedence and system intervention steps back (the native policy from upstream #294).
     */
    @JvmStatic external fun perfGameMode(mode: Int)
    @JvmStatic external fun motion(source: Int, device: Int, action: Int, ids: IntArray, xs: FloatArray, ys: FloatArray, axis: FloatArray): Boolean
    @JvmStatic external fun key(device: Int, source: Int, code: Int, action: Int, meta: Int, repeat: Int): Boolean

    /**
     * Key event with its physical scan code (the controller center uses it to identify keys).
     * Hosts from older runtimes do not have this entry point (they only have [key]), so the app checks for the new entry points
     * first and uses this only when available—old packages keep working and input is not interrupted.
     */
    @JvmStatic external fun keyScan(device: Int, source: Int, code: Int, scan: Int, action: Int, meta: Int, repeat: Int): Boolean
    @JvmStatic external fun lifecycle(ev: Int)

    /**
     * Physical-controller mapping table: row-oriented text pushed from the controller center to the host (pad_map.h reads it).
     * One section per device: face-button labels, its calibration (dz, tr) and its axis roles, in the line format pad_map.h reads.
     * Pushed at game startup, when a controller comes or goes, and whenever the player changes the profile in the gamepad center.
     */
    @JvmStatic external fun padMapping(spec: String)

    /** Release all controller buttons (input is muted while the controller center is open: held keys must not remain stuck in the game) */
    @JvmStatic external fun padReleaseAll()

    /** Frame generation from the runtime drawer: sent immediately (DM_CTL's env path cannot cross JNI, so this goes directly to the host); "<state> <reason>" is defined in dm_framegen.h */
    @JvmStatic external fun frameGenSet(on: Boolean, mult: Int, target: Int, flow: Int)
    @JvmStatic external fun frameGenStatus(): String

    /**
     * FPS level from the runtime drawer: 0 follows the game (adaptive up/down), while 60/40/30 pin that level.
     * On the host, this is perf_android.c's fps_pin; it rereads the environment variable every 30 frames, so changes apply immediately.
     */
    @JvmStatic external fun perfPinSet(fps: Int)

    /** The host's current level (it reads DM_FPS_PIN; 0 = free adaptation) */
    @JvmStatic external fun perfPinGet(): Int

    /**
     * Motion-control switch from the runtime drawer: device rotation drives the game's six-axis sensor (the bow in The Legend of Zelda: Tears of the Kingdom).
     * Sent immediately: the host rereads the environment variable every 250 ms (front_player.c's motion poll), so changes apply at once.
     */
    @JvmStatic external fun motionSet(on: Boolean, raw: Boolean)

    /** The host's current motion-control switch: bit 1 = motion enabled, bit 2 = preserve swing direction */
    @JvmStatic external fun motionGet(): Int

    /**
     * Audio output from the runtime drawer: which device the game's audio uses (Bluetooth headphones, USB sound card, etc.).
     * The host switches immediately (hle_audio.c stops playing streams and restarts them on the new device), without restarting the game.
     * 0 = let the system choose.
     */
    @JvmStatic external fun audioSet(id: Int)

    /** The host's current audio output device (0 = follow the system) */
    @JvmStatic external fun audioGet(): Int

    /**
     * GPU boost from the runtime drawer: "0" off (use the governor's own frequencies), "1" always run at maximum frequency,
     * "auto" boost only when frames are dropped. The host rereads this environment variable every 60 frames, so changes apply immediately.
     */
    @JvmStatic external fun gpuTurboSet(mode: String)

    /** The host's current GPU boost level: "0" / "1" / "auto" */
    @JvmStatic external fun gpuTurboGet(): String

    /**
     * Switch 2 (NVN2) DLSS upscaler mode from the drawer's Quality tab: "sgsr2" (temporal),
     * "sgsr1" (spatial), or "bilinear". Takes effect immediately on the next frame.
     */
    @JvmStatic external fun dlssModeSet(mode: String)

    /** The host's current DLSS upscaler mode: "sgsr2" / "sgsr1" / "bilinear" */
    @JvmStatic external fun dlssModeGet(): String

    /** Switch 2 (NVN2) DLSS upscaler sharpness (0..100, default 50). Takes effect immediately. */
    @JvmStatic external fun dlssSharpSet(pct: Int)

    /** The host's current DLSS upscaler sharpness (0..100) */
    @JvmStatic external fun dlssSharpGet(): Int

    /** True once the running game has initialized or evaluated NVN2 DLSS. */
    @JvmStatic external fun dlssActive(): Boolean

    /** Host-menu rows from the runtime drawer (display and controls/saves): what 0 overlay 1 opacity 2 rumble 4 docked */
    @JvmStatic external fun menuGet(what: Int): Int
    @JvmStatic external fun menuSet(what: Int, v: Double)
    @JvmStatic external fun menuState(): String
    @JvmStatic external fun menuEditOpen()
    @JvmStatic external fun menuSaves(): String
    @JvmStatic external fun menuExport()
    @JvmStatic external fun menuImport(name: String): Boolean
    @JvmStatic external fun menuExportNote(): String

    /**
     * Performance-HUD counters (gfx_vk_present.c's dm_present_sample): 0 game frame count, 1 frame-generation frame count,
     * 2 sum of frame intervals (nanoseconds), 3 number of frame intervals, 4 display refresh period (nanoseconds),
     * 5 cumulative GPU busy time (nanoseconds). The app reads twice, one second apart, and calculates FPS, frame time, and GPU usage itself.
     * Older hosts return only the first five; when the sixth is missing, the HUD falls back to the system counter.
     */
    @JvmStatic external fun perfSample(): LongArray

    /** Virtual controller (app drawing layer): layout (JSON, see front_player.c's dm_pad_layout_json) with control positions and sizes */
    @JvmStatic external fun padLayout(): String

    /**
     * Virtual-controller input: the app determines which control each finger lands on and tells the host—buttons, two sticks,
     * and touch points belonging to the game's touchscreen (window coordinates, which the host scales into the rendered image).
     */
    @JvmStatic external fun padInput(buttons: Long, lx: Int, ly: Int, rx: Int, ry: Int,
                                     ids: IntArray, xs: FloatArray, ys: FloatArray)

    /** Layout editing (the app's editor): new control positions and size factors, reset to defaults, and save to the data pack's settings.txt */
    @JvmStatic external fun padLayoutSet(ctl: Int, x: Float, y: Float, size: Float)
    @JvmStatic external fun padLayoutReset()
    @JvmStatic external fun padLayoutSave()

    /** The app's own panel is open (layout editor): the game waits */
    @JvmStatic external fun hold(on: Boolean)

    /**
     * Controller visibility and opacity: the app's preferences are the source of truth, and the host keeps only a runtime copy
     * (settings.txt no longer stores these two values).
     */
    @JvmStatic external fun padPrefs(shown: Boolean, opacity: Int)

    /** Number of physical controllers in use (reported by the app after monitoring system input devices; the host no longer polls the device list itself) */
    @JvmStatic external fun padDevices(count: Int)

    /**
     * The game's text input: the host suspends the game's thread and notifies the app; the app asks the player using the system
     * input method, then returns the text to the host (textResult wakes the game's thread). textRequest is the prompt content
     * (JSON: title/text/max).
     */
    @JvmStatic external fun textRequest(): String
    @JvmStatic external fun textResult(ok: Boolean, text: String)

    /**
     * Host frontend version (capability bits): hosts built with older frontends do not have this entry point (calling it throws
     * UnsatisfiedLinkError), so the app uses that to recognize "this data pack was built with an older frontend" and asks the
     * player to port it again. Bits: 1 = player frontend (the app draws the controller; the host draws no overlay).
     */
    @JvmStatic external fun frontCaps(): Int

    /**
     * Cheats: this game's cheats on the host, as a JSON array (each entry: name, whether enabled via on, and why it cannot run).
     * Older hosts do not have this entry point (calling it throws UnsatisfiedLinkError), so the app hides this page.
     */
    @JvmStatic external fun cheatsList(): String

    /**
     * This build's number (used to name cheat files: the first 16 hexadecimal digits of main's build ID, uppercase).
     * The app uses it to select this build's file from the community repository (one file per build; using the wrong build
     * can corrupt the game).
     */
    @JvmStatic external fun cheatsBuild(): String

    /** Toggle one cheat: 1 = success, -1 = this cheat cannot run (for example, it requires changing the game's code), 0 = no such cheat */
    @JvmStatic external fun cheatsSet(index: Int, on: Boolean): Int

    /** Load cheats (when the master switch is on): directory = the app's own cheat directory (where downloaded files live); returns the entry count (0 = no cheats for this build) */
    @JvmStatic external fun cheatsOpen(dir: String): Int

    /** Disable cheats: the host no longer loads or executes them */
    @JvmStatic external fun cheatsClose()
}
