package com.nx.android.domain.environment

import java.io.File

/**
 * The rule of the environment's build.
 *
 * The app carries the environment in one archive, with a stamp. The phone's environment remembers the stamp it
 * was built with. When the two differ, the environment is built again.
 *
 * It is a rule of its own (no Android in it), so that it can be tested on the JVM: EnvPayloadTest.
 */
object EnvPayload {

    /**
     * Whether the environment has to be built again.
     *
     * @param want the stamp the app's archive carries (empty when the app carries no environment)
     * @param stored the stamp the phone's environment was built with
     * @param environmentThere whether the phone has an environment at all
     */
    fun stale(want: String, stored: String, environmentThere: Boolean): Boolean {
        // the app carries no environment (a build without the payload): the tree is left alone
        if (want.isEmpty()) return false
        if (want == stored) return false
        // a phone with no environment yet is not a rebuild: the first install is the guided setup's business
        return environmentThere
    }

    /**
     * The folders a rebuild replaces: the environment itself (the rootfs and the tool tree).
     *
     * The assistant is not part of it any more: the engine is installed by the player, in the assistant's
     * own folder, so a rebuild leaves it alone. The same goes for the player's data: the porter's folder
     * (the imported profiles, the build products) and the assistant's folder (engine, models,
     * conversations) are never in this list.
     */
    fun replaced(rootfs: File, tool: File): List<File> =
        listOf(rootfs, tool)

    /**
     * Where the archive's trees land on the phone: the first segment of a path says which one it is.
     *
     * The archive carries the environment only. The assistant's engine does not arrive with it; it is
     * installed into the assistant's own folder by the app.
     */
    fun roots(rootfs: File, tool: File): Map<String, File> =
        mapOf("rootfs" to rootfs, "tool" to tool)
}
