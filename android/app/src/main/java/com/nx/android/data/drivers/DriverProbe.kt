package com.nx.android.data.drivers

import java.io.File

/**
 * Whether an installed Vulkan driver actually loads on this device.
 *
 * The app cannot dlopen a driver in its own process: a broken, cut-short or wrong-GPU driver can crash
 * whoever opens it. The probe therefore runs in the app's own `:probe` process (DriverProbeService) and only
 * reports a code back - a driver that takes that process down never answers, which is a refusal too.
 */
interface DriverProbe {
    /** The order is the native probe's return value (packaging/android-apk/vkprobe.c). */
    enum class Outcome { OK, NO_LOADER, NOT_LOADED, NO_ENTRY, NO_VULKAN_13, NO_ANSWER }

    /**
     * Load [library] the way the host does (through adrenotools) and require a Vulkan 1.3 GPU.
     *
     * Adrenotools answers with a working loader even when the custom driver would not load: it loads the
     * system's in its place. A driver whose GPU answers exactly as the system's does is therefore
     * [Outcome.NOT_LOADED], not [Outcome.OK].
     */
    suspend fun probe(library: File): Outcome
}
