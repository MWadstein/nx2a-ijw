package com.nx.android.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.nx.android.R
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.data.library.GameProfile
import com.nx.android.domain.GameStatus
import com.nx.android.domain.Ported

/**
 * Small labels and colors for the library page: status names and colors, several card badges, and two cover colors.
 *
 * All are pure functions (except those that read strings), so previews can use them directly without touching state objects.
 */

/** Status color: green when playable, yellow while building, gray otherwise */
internal fun statusColor(s: GameStatus) = when (s) {
    GameStatus.NOT_PORTED -> NxPalette.Unbuilt
    GameStatus.PORTING -> NxPalette.Building
    GameStatus.DONE -> NxPalette.Ready
}

@Composable
internal fun statusLabel(s: GameStatus): String = when (s) {
    GameStatus.NOT_PORTED -> stringResource(R.string.common_not_ported)
    GameStatus.PORTING -> stringResource(R.string.common_porting)
    GameStatus.DONE -> stringResource(R.string.common_done)
}

/**
 * What this game needs: graphics API (OpenGL ES games draw themselves; Vulkan games use replay), whether it supports
 * LAN multiplayer, and how far its compatibility profile has been brought up. (Profile requires are no longer surfaced:
 * the app bundles the Turnip driver, so whether the player installs it is their own choice.)
 *
 * Ported games read this from the data-pack manifest; unported games read the app's bundled profile; if neither has it,
 * nothing is shown.
 */
/** What this game needs: pure logic (test it), with labels for the UI (map them) */
internal enum class GameNeed { GL, LAN, WIP, BOOTS, EXPERIMENTAL }

internal fun needsOf(profile: GameProfile?, ported: Ported?): List<GameNeed> {
    if (profile == null) return emptyList()
    // Ported games read the profile from the data-pack manifest (the one used when it was ported); the profile fills in anything missing
    val graphics = ported?.graphics?.takeIf { it.isNotEmpty() } ?: profile.graphics
    val lan = ported?.lan ?: profile.lan
    val out = mutableListOf<GameNeed>()
    if (graphics == "gl") out += GameNeed.GL
    if (lan) out += GameNeed.LAN
    // How far the profile has been brought up: "Experimental port" already says this for ported games; this adds the other statuses
    if (ported == null) {
        when (profile.status) {
            "wip" -> out += GameNeed.WIP
            "boots" -> out += GameNeed.BOOTS
            "experimental" -> out += GameNeed.EXPERIMENTAL
        }
    }
    return out
}

@Composable
internal fun needsTags(profile: GameProfile?, ported: Ported?): List<String> =
    needsOf(profile, ported).map {
        when (it) {
            GameNeed.GL -> stringResource(R.string.lib_needs_gl)
            GameNeed.LAN -> stringResource(R.string.lib_needs_lan)
            GameNeed.WIP -> stringResource(R.string.lib_needs_status_wip)
            GameNeed.BOOTS -> stringResource(R.string.lib_needs_status_boots)
            GameNeed.EXPERIMENTAL -> stringResource(R.string.lib_needs_status_experimental)
        }
    }

/**
 * Experimental-port badge: the profile has not yet been brought up on Android (manifest status is experimental), so the player
 * should know the game may get stuck on an untested path at any time—not assume it is broken.
 */
@Composable
internal fun experimentalTag(ported: Ported?): String? =
    if (ported?.status == "experimental") stringResource(R.string.lib_experimental) else null

/** Display version from the manifest (the game's own version number, such as 1.1.1): omitted for older data packs that lack it */
internal fun versionTag(ported: Ported?): String? =
    ported?.display?.trim()?.takeIf { it.isNotEmpty() }

/** The cover's two colors, picked by the name so one game always wears the same coat */
internal fun coverColors(name: String): List<Color> {
    val h = name.hashCode()
    fun c(off: Int) = Color(
        red = 0.18f + ((h shr off) and 0x3) * 0.05f,
        green = 0.18f + ((h shr (off + 2)) and 0x3) * 0.05f,
        blue = 0.24f + ((h shr (off + 4)) and 0x3) * 0.06f,
        alpha = 1f,
    )
    return listOf(c(0), c(8))
}
