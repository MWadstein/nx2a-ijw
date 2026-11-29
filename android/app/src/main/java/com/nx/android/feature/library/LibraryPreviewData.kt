package com.nx.android.feature.library

import com.nx.android.domain.GameEntry
import com.nx.android.domain.PlayerApiRevision
import com.nx.android.domain.GameIdentity
import com.nx.android.domain.GameStatus
import com.nx.android.domain.Ported
import java.io.File

/**
 * Fake data for previews: four games, three states.
 *
 * There is no @Preview here—previews live in their respective component files (the IDE convention is to place a preview next to the component it previews),
 * and this file only contains data shared by them.
 */

/**
 * Fake host file: without it in the package, the package "cannot run."
 *
 * It must therefore be a file that actually exists (an empty one is fine)—this is the only place in the previews that touches disk.
 */
internal val previewHost: File by lazy {
    File.createTempFile("nx2a-preview", ".so").apply {
        writeBytes(ByteArray(0))
        deleteOnExit()
    }
}

/** A fake game: its package, cover, and profile status are all provided here */
internal fun previewEntry(
    titleId: String,
    name: String,
    withPack: Boolean = true,
    stale: Boolean = false,
    display: String = "",
    profileStatus: String = "playable",
): GameEntry = GameEntry(
    titleId = titleId,
    pack = if (withPack) Ported(
        pack = File("/data/ports/$name-data"),
        host = previewHost,
        icon = null,
        titleId = titleId,
        name = name,
        status = profileStatus,
        playerApiRevision = if (stale) 0 else PlayerApiRevision.CURRENT,
        display = display,
    ) else null,
    work = null,
    sourcePath = "/sdcard/Download/$name.nsp",
)

/** A game in the preview: its card and its status */
internal data class PreviewGame(val entry: GameEntry, val status: GameStatus)

/** Four games in the preview: playable, building, not built, and runtime out of date (the out-of-date one also counts as "running") */
internal val previewGames = listOf(
    PreviewGame(previewEntry("0100000000010000", "Hades II", display = "1.0.0"), GameStatus.DONE),
    PreviewGame(previewEntry("0100000000020000", "Super Mario Odyssey"), GameStatus.PORTING),
    PreviewGame(previewEntry("0100000000030000", "Metroid Dread", withPack = false), GameStatus.NOT_PORTED),
    PreviewGame(previewEntry("0100000000040000", "Dragon Ball Xenoverse 2", stale = true), GameStatus.DONE),
)

/** Status in the preview: looked up by title ID; if not found, the game has never been built */
internal val previewStatus: (GameEntry) -> GameStatus = { e ->
    previewGames.firstOrNull { it.entry.titleId == e.titleId }?.status ?: GameStatus.NOT_PORTED
}

/** Actions in the preview: taps do nothing */
internal fun previewActions() = LibraryActions(
    onSelect = {},
    onBuild = {},
    onRun = {},
    onViewBuild = {},
    onConfigure = {},
)
