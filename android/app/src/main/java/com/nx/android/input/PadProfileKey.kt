package com.nx.android.input

import android.view.InputDevice
import java.security.MessageDigest

/**
 * A device's identity: descriptor + vendor/model + an axis-capability signature, hashed with SHA-256 to form its profile key.
 *
 * The same controller remains the same controller on another phone (the fingerprint is phone-independent); if two controllers
 * of the same model are connected at once and cannot be distinguished, fall back to the session-level
 * `temporary:<deviceId>` (this session's configuration is not saved).
 */
data class PadProfileIdentity(
    val key: String,
    val persistent: Boolean,
    val capabilitySignature: String,
    val modelTemplateKey: String?,
    val requiresConfirmation: Boolean,
)

internal data class PadAxisCapability(
    val axis: Int,
    val source: Int,
    val min: Float,
    val max: Float,
    val flat: Float,
    val fuzz: Float,
)

object PadProfileKey {

    const val TEMPORARY_PREFIX = "temporary:"

    /** Temporary keys are session identities even if an older file marked them persistent. */
    fun isTemporaryKey(key: String): Boolean = key.startsWith(TEMPORARY_PREFIX)

    /** This device's fingerprint (peers are other connected controllers: identical models must be counted among them). */
    fun forDevice(device: InputDevice, peers: Collection<InputDevice>? = null): PadProfileIdentity {
        val connected = peers ?: InputDevice.getDeviceIds().asSequence()
            .mapNotNull { InputDevice.getDevice(it) }
            .toList()
        val gamepads = connected.filter { candidate ->
            !candidate.isVirtual &&
                (candidate.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
                    candidate.sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK)
        }
        val capabilities = device.motionRanges
            .filter { it.isFromSource(InputDevice.SOURCE_JOYSTICK) }
            .map {
                PadAxisCapability(
                    axis = it.axis,
                    source = it.source,
                    min = it.min,
                    max = it.max,
                    flat = it.flat,
                    fuzz = it.fuzz,
                )
            }
        val signature = capabilitySignature(device.sources, capabilities)
        return resolve(
            device.descriptor,
            device.vendorId,
            device.productId,
            capabilities.map { it.axis },
            device.id,
            ambiguous = device.descriptor.isBlank() || gamepads.count { it.descriptor == device.descriptor } > 1,
            signature,
        )
    }

    /** The fingerprint algorithm itself (pure function: unit tests feed it directly). */
    fun resolve(
        descriptor: String?,
        vendorId: Int,
        productId: Int,
        axes: Collection<Int>,
        deviceId: Int,
        ambiguous: Boolean,
        capabilitySignature: String = axes.distinct().sorted().joinToString(","),
    ): PadProfileIdentity {
        val templateKey = if (vendorId != 0 && productId != 0) {
            "model:${vendorId.toString(16)}:${productId.toString(16)}:$capabilitySignature"
        } else {
            null
        }
        val requiresConfirmation = descriptor.isNullOrBlank() || ambiguous
        if (descriptor.isNullOrBlank() || ambiguous) {
            return PadProfileIdentity(
                key = PadProfileKey.TEMPORARY_PREFIX + deviceId,
                persistent = false,
                capabilitySignature = capabilitySignature,
                modelTemplateKey = templateKey,
                requiresConfirmation = requiresConfirmation,
            )
        }
        val material = buildString {
            append(descriptor.trim())
            append('|').append(vendorId).append('|').append(productId).append('|')
            append(capabilitySignature)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
        return PadProfileIdentity(
            key = "device:" + digest.take(16)
                .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') },
            persistent = true,
            capabilitySignature = capabilitySignature,
            modelTemplateKey = templateKey,
            requiresConfirmation = false,
        )
    }

    /** Axis-capability signature (axis types and ranges): controllers of the same model but with different axes are not the same device. */
    internal fun capabilitySignature(sources: Int, axes: Collection<PadAxisCapability>): String {
        val canonical = buildString {
            append(sources.toUInt().toString(16))
            axes.sortedWith(compareBy(PadAxisCapability::axis, PadAxisCapability::source)).forEach { axis ->
                append('|').append(axis.axis).append(':').append(axis.source.toUInt().toString(16))
                append(':').append(axis.min.toRawBits().toUInt().toString(16))
                append(':').append(axis.max.toRawBits().toUInt().toString(16))
                append(':').append(axis.flat.toRawBits().toUInt().toString(16))
                append(':').append(axis.fuzz.toRawBits().toUInt().toString(16))
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }
}
