package com.nx.android.input

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.view.InputDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Gamepads attached to the phone: enumeration and hot-plug.
 *
 * Criteria: not a virtual device, and the source is a gamepad or joystick (`SOURCE_GAMEPAD` / `SOURCE_JOYSTICK`).
 * Virtual devices must be excluded — Xiaomi phones always have a `uinput-xiaomi` virtual input device, and counting
 * it as a gamepad would mean the virtual gamepad never appears.
 *
 * Each one also carries a profile key (PadProfileKey): the same physical gamepad is still the same one after
 * switching phones.
 */
object GamepadScan {

    /** One gamepad. */
    data class Info(
        val id: Int,
        val name: String,
        val vibration: Boolean,
        val descriptor: String,
        val vendorId: Int,
        val productId: Int,
        val axes: Set<Int>,
        val profileKey: String,
        val profilePersistent: Boolean,
        val capabilitySignature: String,
        val modelTemplateKey: String?,
        val requiresProfileConfirmation: Boolean,
        val roles: PadAxes.Roles = PadAxes.Roles(),
    )

    private val mutableDevices = MutableStateFlow<List<Info>>(emptyList())
    val devices: StateFlow<List<Info>> = mutableDevices.asStateFlow()
    private var inputManager: InputManager? = null
    private var listener: InputManager.InputDeviceListener? = null

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(id: Int) = refresh()
        override fun onInputDeviceRemoved(id: Int) = refresh()
        override fun onInputDeviceChanged(id: Int) = refresh()
    }

    /** Start watching (started once in the game's process). */
    @Synchronized
    fun start(ctx: Context) {
        if (listener != null) return
        val manager = ctx.applicationContext.getSystemService(InputManager::class.java) ?: return
        inputManager = manager
        listener = deviceListener
        manager.registerInputDeviceListener(deviceListener, null)
        refresh()
    }

    @Synchronized
    fun stop() {
        val manager = inputManager
        val activeListener = listener
        if (manager != null && activeListener != null) {
            manager.unregisterInputDeviceListener(activeListener)
        }
        inputManager = null
        listener = null
        mutableDevices.value = emptyList()
    }

    @Synchronized
    private fun refresh() {
        val manager = inputManager ?: return
        mutableDevices.value = scan(manager)
    }

    /**
     * The list can lag behind the system (after a gamepad reconnects its device id changes and the hot-plug callback
     * misses it): if an event's device is not in the list, rescan and emit the new list.
     */
    @Synchronized
    fun refreshNow(ctx: Context) {
        val manager = inputManager
            ?: ctx.applicationContext.getSystemService(InputManager::class.java)
            ?: return
        inputManager = manager
        mutableDevices.value = scan(manager)
    }

    /** Gamepads attached now (a direct scan, not relying on listeners). */
    fun scan(ctx: Context): List<Info> {
        val im = ctx.getSystemService(InputManager::class.java) ?: return emptyList()
        return scan(im)
    }

    private fun scan(im: InputManager): List<Info> {
        val gamepads = im.inputDeviceIds.toList().mapNotNull { id ->
            InputDevice.getDevice(id)?.takeIf { isGamepad(it) }
        }
        return gamepads.map { d ->
            val axes = d.motionRanges.filter { it.isFromSource(InputDevice.SOURCE_JOYSTICK) }
                .mapTo(linkedSetOf()) { it.axis }
            val identity = PadProfileKey.forDevice(d, gamepads)
            Info(
                id = d.id,
                name = d.name,
                vibration = hasVibration(d),
                descriptor = d.descriptor,
                vendorId = d.vendorId,
                productId = d.productId,
                axes = axes,
                profileKey = identity.key,
                profilePersistent = identity.persistent,
                capabilitySignature = identity.capabilitySignature,
                modelTemplateKey = identity.modelTemplateKey,
                requiresProfileConfirmation = identity.requiresConfirmation,
                roles = PadAxes.rolesOf(d),
            )
        }
    }

    /** Whether this device is a gamepad (not virtual, source is gamepad or joystick). */
    fun isGamepad(device: InputDevice): Boolean =
        !device.isVirtual &&
            (device.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
                device.sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK)

    /** Whether the system has given this device a vibrator (Bluetooth gamepads often have none; the body is the fallback). */
    fun hasVibration(d: InputDevice): Boolean = try {
        if (Build.VERSION.SDK_INT >= 31) {
            d.vibratorManager.defaultVibrator.hasVibrator()
        } else {
            @Suppress("DEPRECATION")
            d.vibrator?.hasVibrator() == true
        }
    } catch (_: Exception) {
        false
    }
}
