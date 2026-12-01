package com.nx.android.input

/**
 * Mapping table sent to the host (line-oriented text, read by the host at nxnative/dm/android/pad_map.h).
 *
 * The host has no JSON parser, so the App stores JSON and sends text. One section per device:
 *
 * ```
 * v1
 * dev 3 face=307,304,305,308 dz=0.15 dzr=0.2 cl=0.02,-0.01 cr=0.1,0 tr=0.55 player=1
 * ```
 *
 * `face` is the four face buttons' codes as the four-point question saw them, in its order (top, right, bottom,
 * left): the host maps each one to the position it was pressed at. `facekey` is the same four by key code, for a pad
 * whose face buttons carry no scan code.
 *
 * `dz` is the left stick's dead zone, `dzr` the right stick's own (the left one's when it has none), and `cl`/`cr`
 * the sticks' measured rest positions (taken off before the dead zone); all three are written only when the player
 * has changed them.
 *
 * A device is identified by its Android input device ID: the host looks up the same table using the event's device, so two controllers of the same model are mapped independently.
 * player is the player number: 0 means player 1 (also the default when omitted), 1~3 mean players 2~4, and -1 means idle (its input is ignored).
 *
 * Changing a key's name or meaning here needs a PLAYER_API_REVISION bump (porter/revision.py): an installed runtime
 * is reused while the revision matches, and one built for the older line silently ignores the new key - a pad then
 * plays by the standard table, which is exactly the stale-runtime failure that is hardest to see in the app.
 */
object PadSpec {

    /** One device's section on the host side. */
    data class Device(
        val deviceId: Int,
        val face: List<Int> = emptyList(),     // The four face buttons' codes, in the question's order: top, right, bottom, left.
        val faceKeys: List<Int> = emptyList(), // The same four by key code, for a pad that sends no scan code.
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
                .append(if (device.face.size == 4) " face=" + device.face.joinToString(",") else "")
                .append(if (device.faceKeys.size == 4) " facekey=" + device.faceKeys.joinToString(",") else "")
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
