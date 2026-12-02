package com.nx.android.data.drivers

/**
 * libvkprobe.so (packaging/android-apk/vkprobe.c): the host's driver load path
 * (nxnative/dm/android/gfx_vk_core.c, vk_init_once), cut down to "does it load, and does it offer a
 * Vulkan 1.3 GPU".
 *
 * Loaded only in the `:probe` process (DriverProbeService): a driver that crashes while loading takes
 * that process down, never the app.
 */
internal object NativeDriverProbe {
    init {
        System.loadLibrary("vkprobe")
    }

    /** [DriverProbe.Outcome]'s ordinal, or -1 when the probe itself could not run. */
    @JvmStatic
    external fun probe(library: String, hookDir: String, trace: String): Int
}
