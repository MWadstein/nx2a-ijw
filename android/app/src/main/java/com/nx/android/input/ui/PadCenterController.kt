package com.nx.android.input.ui

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.InputDevice
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nx.android.data.AppLog
import com.nx.android.input.GamepadScan
import com.nx.android.input.PadCalibration
import com.nx.android.input.PadMapping
import com.nx.android.input.PadProfileKey
import com.nx.android.input.PadProfileStore
import com.nx.android.input.PadTestInput
import com.nx.android.input.StickCenter
import kotlinx.coroutines.delay
import java.io.File

/**
 * Controller-center state: profiles and the controller currently being viewed.
 *
 * The center opens from the home top bar; the game process reads the same profiles (one per controller, stored in the App's own directory).
 * Temporary profiles without a persistent identity live only in the current App session and are passed to the game process with the intent when a game is launched from home.
 *
 * Face buttons are recognized by the four codes the four-point question taught (top, right, bottom, left), so no
 * switch and no detection is needed: whatever a controller's firmware reports, those four presses are its answer.
 * Per-key remapping is gone, as upstream's (#54).
 *
 * After a profile change, [onChanged] is called once: in-game, the new table must be pushed to the host (taking effect immediately without restarting the game);
 * from home, there is no host to push to, so simply save it (the game will read it the next time it starts).
 */
class PadCenterController(
    private val store: PadProfileStore,
    private val onChanged: (Map<String, PadProfileStore.Profile>) -> Unit = {},
    private val devices: () -> List<GamepadScan.Info> = { GamepadScan.devices.value },
) {

    // Ambiguous controllers have no durable identity. Old temporary profiles on disk must not become
    // another controller's answer after a restart; the current app session carries those in memory.
    private val loaded = store.load().let { result ->
        result.copy(profiles = result.profiles.filterValues {
            it.persistent && !PadProfileKey.isTemporaryKey(it.key)
        })
    }

    /** One profile per controller (key → profile). */
    var profiles by mutableStateOf(loaded.profiles)
        private set

    /** A profile was corrupted and recovered: the panel must mention this (the player's changes may be missing). */
    var recovered by mutableStateOf(loaded.recoveredFromCorruption)
        private set

    /** The controller currently being viewed in the panel. */
    var selectedId by mutableStateOf<Int?>(null)
        private set

    /** This controller's profile (the default one if none exists). */
    fun profile(info: GamepadScan.Info): PadProfileStore.Profile {
        // A prompt can outlive a peer change; resolve the same physical device's current identity.
        val current = devices().firstOrNull { it.id == info.id } ?: info
        return profiles[current.profileKey]
            ?: PadProfileStore.Profile(current.profileKey, persistent = current.profilePersistent)
    }

    /** Which controller the panel is viewing. */
    fun select(id: Int?) {
        selectedId = id
    }

    /**
     * Save the answer the four-point question gave: the four buttons' codes, in its order (top, right, bottom, left).
     *
     * From then on a code means the position it was pressed at, whichever way the controller names its buttons.
     */
    fun confirmLayout(info: GamepadScan.Info, face: List<Int>, faceKeys: List<Int>): Boolean {
        val profile = profile(info)
        if (profile.face == face && profile.faceKeys == faceKeys) return true
        val saved = save(profile.copy(face = face, faceKeys = faceKeys))
        if (saved) PadTestInput.clearPressed()   // The target key derived from the held key changed: redraw the highlighted cell in the panel.
        return saved
    }

    /** First play asks once per controller; a saved profile is the durable answer. */
    fun needsLayoutConfirmation(info: GamepadScan.Info): Boolean =
        !profile(info).layoutConfirmed

    /** Temporary answers travel to :play by Android device id; profile keys can change when peers change. */
    fun sessionProfiles(): Map<String, PadProfileStore.Profile> =
        devices().mapNotNull { info ->
            profiles[info.profileKey]?.takeIf { isSessionProfile(info.profileKey, it) }
                ?.let { info.id.toString() to it }
        }.toMap()

    /** The game process remaps the library's session answers onto its freshly scanned controllers. */
    fun restoreSessionProfiles(
        incoming: Map<String, PadProfileStore.Profile>,
        devices: List<GamepadScan.Info> = devices(),
    ) {
        val restored = devices.mapNotNull { info ->
            val profile = incoming[info.id.toString()]?.takeIf { isSessionProfile(it.key, it) }
                ?: return@mapNotNull null
            // It was confirmed without a durable identity; keep it session-only even if peers changed.
            info.profileKey to profile.copy(key = info.profileKey, persistent = false)
        }.toMap()
        if (restored.isNotEmpty()) profiles = profiles + restored
    }

    /** Calibration (dead zone and trigger thresholds). */
    fun setCalibration(info: GamepadScan.Info, calibration: PadCalibration) {
        val profile = profile(info)
        save(profile.copy(calibration = calibration))
    }

    /**
     * Controllers added or removed: an unplugged controller disappears from the panel.
     *
     * When the panel has no selection, it displays the first device—so select it here as well: state must follow what is displayed,
     * otherwise actions such as "detect reporting mode," which must target the **current** controller, would fail.
     */
    fun devicesChanged(devices: List<GamepadScan.Info>) {
        val ids = devices.mapTo(mutableSetOf()) { it.id }
        if (selectedId != null && selectedId !in ids) selectedId = null
        if (selectedId == null) selectedId = devices.firstOrNull()?.id
    }

    /**
     * Which game key this physical key (from deviceId) currently maps to: a code the question taught plays the
     * position it was pressed at, and everything else follows the standard table.
     */
    fun resolveTarget(deviceId: Int, scanCode: Int, keyCode: Int): String? {
        val info = device(deviceId)
        // This device is not in the list (it just reconnected and its device id changed): compute the profile key from the device itself.
        val key = info?.profileKey
            ?: InputDevice.getDevice(deviceId)?.let { PadProfileKey.forDevice(it).key }
            ?: return null
        val profile = profiles[key]
        return PadMapping.resolveButton(
            scanCode = scanCode,
            keyCode = keyCode,
            face = profile?.face ?: emptyList(),
            faceKeys = profile?.faceKeys ?: emptyList(),
        )
    }

    /** This controller's calibration (the factory one when the player never changed it). */
    fun calibrationOf(info: GamepadScan.Info): PadCalibration =
        profiles[info.profileKey]?.calibration ?: PadCalibration()

    /** This controller's dead zone (the oscilloscope shows the copy received by the game: offsets inside the dead zone count as 0). */
    fun deadzoneOf(info: GamepadScan.Info): Float = calibrationOf(info).deadzone

    /**
     * Where a stick rests: [read] gives its current raw value, sampled for about a second while the player lets go
     * of it; the middle of the readings is kept (noise on a still stick averages out).
     *
     * The result is taken off every value before the dead zone (the host does the same, `pad_map_stick`), so a stick
     * that no longer returns to the middle stops pushing the game on its own instead of only being numbed by a wide
     * dead zone. A stick that does sit in the middle clears its saved position.
     *
     * @param stick 0 for the left stick, 1 for the right one.
     */
    suspend fun centerStick(info: GamepadScan.Info, stick: Int, read: suspend () -> Pair<Float, Float>?): Boolean {
        val seen = mutableListOf<Pair<Float, Float>>()
        repeat(12) {
            read()?.let { seen.add(it) }
            delay(80)
        }
        if (seen.isEmpty()) return false
        val xs = seen.map { it.first }.sorted()
        val ys = seen.map { it.second }.sorted()
        val middle = StickCenter(xs[xs.size / 2], ys[ys.size / 2])
        val rest = middle.takeIf { it.moves }
        val calibration = calibrationOf(info)
        val next = if (stick == 0) calibration.copy(centerLeft = rest) else calibration.copy(centerRight = rest)
        AppLog.line("pad: stick ${stick + 1} rests at ${middle.x}, ${middle.y} (${seen.size} readings)")
        return save(profile(info).copy(calibration = next))
    }

    /**
     * Forget this controller's settings: the four face-button codes and the calibration go back to the factory ones,
     * and the first-play question is asked again the next time it is connected.
     */
    fun forget(info: GamepadScan.Info): Boolean {
        val key = info.profileKey
        val gone = profiles[key] ?: return true
        val next = profiles - key
        if (gone.persistent && !PadProfileKey.isTemporaryKey(key) &&
            !store.save(next.filterValues { it.persistent && !PadProfileKey.isTemporaryKey(it.key) })
        ) {
            AppLog.line("[RED] pad: could not save profile $key")
            return false
        }
        profiles = next
        PadTestInput.clearPressed()
        onChanged(profiles)
        return true
    }

    /** Save the profile: write persistent profiles to disk, keep session profiles only in memory; then notify the outside world (push the new table in-game). */
    private fun save(profile: PadProfileStore.Profile): Boolean {
        val next = profiles + (profile.key to profile)
        if (profile.persistent && !PadProfileKey.isTemporaryKey(profile.key) &&
            !store.save(next.filterValues { it.persistent && !PadProfileKey.isTemporaryKey(it.key) })
        ) {
            AppLog.line("[RED] pad: could not save profile ${profile.key}")
            return false
        }
        profiles = next
        onChanged(profiles)
        return true
    }

    /** Reload profiles from disk; do not lose temporary profiles for the current session when switching games. */
    fun reload() {
        val fresh = store.load()
        val session = profiles.filter { (key, profile) -> isSessionProfile(key, profile) }
        profiles = fresh.profiles.filterValues {
            it.persistent && !PadProfileKey.isTemporaryKey(it.key)
        } + session
        recovered = fresh.recoveredFromCorruption
    }

    private fun isSessionProfile(key: String, profile: PadProfileStore.Profile): Boolean =
        !profile.persistent || PadProfileKey.isTemporaryKey(key)

    private fun device(deviceId: Int): GamepadScan.Info? =
        devices().firstOrNull { it.id == deviceId }

    companion object {
        /** Controller profiles in this App (the game and home screen use the same file). */
        fun forContext(context: Context): PadCenterController = PadCenterController(
            PadProfileStore(File(context.filesDir, "pads/${PadProfileStore.FILE_NAME}")),
        )
    }
}

/** Measure vibration: prefer the controller's motor, with the phone itself as a fallback (Bluetooth controllers often have no motor). */
fun vibratePad(context: Context, info: GamepadScan.Info) {
    val manager = context.getSystemService(InputManager::class.java)
    val device = manager?.getInputDevice(info.id)
    val vibrator = if (Build.VERSION.SDK_INT >= 31) device?.vibratorManager?.defaultVibrator else device?.vibrator
    val effect = VibrationEffect.createOneShot(
        120, VibrationEffect.DEFAULT_AMPLITUDE,
    )
    if (vibrator?.hasVibrator() == true) {
        vibrator.vibrate(effect)
    } else {
        context.getSystemService(Vibrator::class.java)?.vibrate(effect)   // No motor: use the phone itself.
    }
}
