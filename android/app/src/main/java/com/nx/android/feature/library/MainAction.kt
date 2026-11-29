package com.nx.android.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nx.android.R
import com.nx.android.domain.GameStatus

/**
 * Primary action on the library page: run the game / go to the build / view build progress.
 *
 * There is only one implementation—the touchscreen primary button, the controller confirm button, and the text on the bottom hint bar all use it,
 * so controller and touchscreen behavior cannot diverge.
 */
internal enum class MainAction { RUN, BUILD, VIEW_BUILD }

/**
 * What this game's primary action is.
 *
 * @param status The game's current status (the running game also counts as PORTING in the status)
 *
 * Packages with an outdated or missing runtime also count as "run": after the gate allows it, the game page's Loading state installs the runtime itself (transparently to the player).
 * A card without a package counts as "build": it has nothing playable yet, and building is the step that changes that.
 */
internal fun mainActionOf(status: GameStatus): MainAction = when (status) {
    GameStatus.PORTING -> MainAction.VIEW_BUILD
    GameStatus.DONE -> MainAction.RUN
    GameStatus.NOT_PORTED -> MainAction.BUILD
}

/** Primary action label: exactly the same as the text on the lower-left primary button. */
@Composable
internal fun mainActionLabel(action: MainAction): String = when (action) {
    MainAction.VIEW_BUILD -> stringResource(R.string.lib_view_builds)
    MainAction.RUN -> stringResource(R.string.set_run_onboarding)
    MainAction.BUILD -> stringResource(R.string.common_build)
}
