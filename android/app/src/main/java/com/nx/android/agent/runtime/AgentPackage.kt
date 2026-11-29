package com.nx.android.agent.runtime

import org.json.JSONObject

/**
 * The engine package this build expects: the asset the app downloads, its digest and its version.
 *
 * The APK carries only this description (a few hundred bytes), not the engine. The build writes it
 * beside `profiles.json`; the release that carries this build's version carries the package itself.
 */
data class AgentPackage(
    val name: String,
    val version: String,
    val sha256: String,
    val size: Long,
) {
    companion object {
        fun read(text: String): AgentPackage? = runCatching {
            val o = JSONObject(text)
            val name = o.optString("name").trim()
            val version = o.optString("version").trim()
            val sha = o.optString("sha256").trim().lowercase()
            if (name.isEmpty() || version.isEmpty() || sha.isEmpty()) null
            else AgentPackage(name, version, sha, o.optLong("size", 0L))
        }.getOrNull()
    }
}
