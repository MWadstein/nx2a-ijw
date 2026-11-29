package com.nx.android.feature.library

import com.nx.android.domain.GameStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Primary action on the library page: the touchscreen primary button, controller confirm button, and hint-bar text all use it,
 * so it is defined here and all three stay consistent.
 *
 * One action per state: a package is present → "Run" (an outdated runtime is the same—the game page's Loading state rebuilds it),
 * currently building → "View build," no package → "Build." There is no longer an "Update runtime" action.
 */
class MainActionTest {

    @Test
    fun `a finished port runs`() {
        assertEquals(MainAction.RUN, mainActionOf(GameStatus.DONE))
    }

    @Test
    fun `a game that is being ported shows its build`() {
        assertEquals(MainAction.VIEW_BUILD, mainActionOf(GameStatus.PORTING))
    }

    @Test
    fun `a game that was never ported is built`() {
        assertEquals(MainAction.BUILD, mainActionOf(GameStatus.NOT_PORTED))
    }
}
