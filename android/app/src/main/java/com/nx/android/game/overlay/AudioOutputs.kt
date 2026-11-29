package com.nx.android.game.overlay

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Audio output devices: which one the game's sound goes to (Bluetooth headphones, USB sound card…).
 *
 * Devices come from the system (AudioManager), and switching takes effect immediately on the host side (Native.audioSet: the shared audio backend stops the playing streams
 * and restarts them on the new device), with no need to restart the game. 0 here is "follow the system" — 0 on the host side too (it specifies no device and lets the system choose).
 */

/** Follow the system: the system picks which device the sound goes to. */
const val AUDIO_FOLLOW_SYSTEM = 0

/** One output device: its system id (the host recognises this id), what kind it is, and the system-given name. */
data class AudioOutput(val id: Int, val kind: AudioOutputKind, val productName: String?)

/** The device's kind: the host only switches devices, the wording is the app's business. */
enum class AudioOutputKind { SPEAKER, WIRED, BLUETOOTH, EXTERNAL }

/**
 * What kind an output device is: unrecognised ones are not offered (so a device that would say nothing useful is not listed).
 * The upstream rule (AudioChoices.java): speaker, Bluetooth (with the product name), external (HDMI / USB).
 */
fun audioOutputKind(type: Int): AudioOutputKind? = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioOutputKind.SPEAKER
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_USB_HEADSET -> AudioOutputKind.WIRED
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER -> AudioOutputKind.BLUETOOTH
    AudioDeviceInfo.TYPE_HDMI,
    AudioDeviceInfo.TYPE_HDMI_ARC,
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_ACCESSORY -> AudioOutputKind.EXTERNAL
    else -> null
}

/** The output devices the system has right now (plugging in headphones adds one, so this is re-read every time the drawer opens). */
fun audioOutputDevices(context: Context): List<AudioOutput> {
    val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return emptyList()
    return manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .mapNotNull { d ->
            val kind = audioOutputKind(d.type) ?: return@mapNotNull null
            AudioOutput(d.id, kind, d.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() })
        }
        .distinctBy { it.id }
}
