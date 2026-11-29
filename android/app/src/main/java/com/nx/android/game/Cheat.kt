package com.nx.android.game

import org.json.JSONArray

/**
 * A cheat (a program on the host side that changes one value in the game's memory).
 *
 * The name comes from the community's Atmosphère-format file; why is the reason it cannot run (for example, it requires
 * changing the game's code); empty means it can run.
 */
data class Cheat(val name: String, val on: Boolean, val why: String) {
    /** It cannot run (this version only writes data; it does not modify the game's code) */
    val broken: Boolean get() = why.isNotEmpty()
}

/** Cheat list supplied by the host (JSON array), with each entry {name, on, why} */
fun parseCheats(json: String): List<Cheat> {
    if (json.isBlank()) return emptyList()
    return runCatching {
        val a = JSONArray(json)
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Cheat(o.optString("name"), o.optBoolean("on"), o.optString("why"))
        }
    }.getOrDefault(emptyList())
}

/** How far the download from the community repository has progressed */
enum class CheatDownload {
    NONE,        // Not attempted yet
    DOWNLOADING, // Downloading
    DONE,        // Downloaded
    NO_BUILD,    // The community repository has no file for this build
    NO_USABLE,   // The repository has a file for this build, but none of its entries are usable (they are all resolution-related)
    FAILED,      // Download failed (network)
}

/** Cheat-page state: what the app has for this game */
data class CheatStatus(
    /** The file is already on the phone (downloaded or imported) */
    val downloaded: Boolean = false,
    /** Download progress */
    val download: CheatDownload = CheatDownload.NONE,
    /** Source: from the community repository itself */
    val credit: String = "",
    /** Whether it can be downloaded: the game's title ID and this build's number must be known */
    val canDownload: Boolean = false,
)
