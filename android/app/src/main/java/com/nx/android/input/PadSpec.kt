package com.nx.android.input

/**
 * Mapping table sent to the host (line-oriented text, read by the host at nxnative/dm/android/pad_map.h).
 *
 * The host has no JSON parser, so the App stores JSON and sends text. One section per device:
 *
 * ```
 * v1
 * dev 3 labels=1 coded=1 keylabels=1 dz=0.15 dzr=0.2 cl=0.02,-0.01 cr=0.1,0 tr=0.55 player=1
 * ```
 *
 * `dz` is the left stick's dead zone, `dzr` the right stick's own (the left one's when it has none), and `cl`/`cr`
 * the sticks' measured rest positions (taken off before the dead zone); all three are written only when the player
 * has changed them.
 *
 * A device is identified by its Android input device ID: the host looks up the same table using the event's device, so two controllers of the same model are mapped independently.
 * player is the player number: 0 means player 1 (also the default when omitted), 1~3 mean players 2~4, and -1 means idle (its input is ignored).
 */
object PadSpec {

    /** One device's section on the host side. */
    data class Device(
        val deviceId: Int,
        val labels: Boolean,
        val printCoded: Boolean = false,  // It reports by printed label (the code name is the label): the host switches to a different face-button table.
        val keyLabels: Boolean = false,   // Its key codes carry the printed legend (a Nintendo pad): the host reads BUTTON_A as the game's A in both label modes.
        val player: Int = 0,
        val calibration: PadCalibration = PadCalibration(),
        val zTrig: Boolean = false,   // Its triggers are on Z/RZ (unidirectional): the host reads ZL/ZR from these two axes.
        val rxStick: Boolean = false, // Its right stick is on RX/RY: the host's right stick reads these two axes instead.
    )

    /** The entire table. */
    fun build(devices: List<Device>): String {
        val out = StringBuilder("v1\n")
        for (device in devices) {
            out.append("dev ").append(device.deviceId)
                .append(" labels=").append(if (device.labels) 1 else 0)
                .append(" coded=").append(if (device.printCoded) 1 else 0)
                .append(if (device.keyLabels) " keylabels=1" else "")
                .append(" player=").append(device.player)
                .append(" dz=").append(format(device.calibration.deadzone))
            val calibration = device.calibration
            if (calibration.deadzoneRight != calibration.deadzone) out.append(" dzr=").append(format(calibration.deadzoneRight))
            calibration.centerLeft?.let { out.append(" cl=").append(format(it.x)).append(',').append(format(it.y)) }
            calibration.centerRight?.let { out.append(" cr=").append(format(it.x)).append(',').append(format(it.y)) }
            out.append(" tr=").append(format(calibration.trigger))
            if (device.zTrig) out.append(" ztrig=1")
            if (device.rxStick) out.append(" rxstick=1")
            out.append('\n')
        }
        return out.toString()
    }

    /** Format decimals in a way the host understands (it uses atof, so commas are not accepted). */
    private fun format(value: Float): String {
        val text = value.toString()
        return if (text.endsWith(".0")) text.dropLast(2) else text
    }
}
