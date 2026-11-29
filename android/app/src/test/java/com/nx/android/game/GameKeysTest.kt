package com.nx.android.game

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Volume keys belong to Android: game audio uses the media volume group (AAUDIO_USAGE_GAME), so the system volume bar controls the game's volume.
 * If the App consumes the volume keys, the system never receives them—the volume bar does not appear, and the game's volume does not change at all.
 */
class GameKeysTest {

    @Test
    fun `the volume keys stay with Android`() {
        assertFalse(forwardsKeyToGame(KeyEvent.KEYCODE_VOLUME_UP))
        assertFalse(forwardsKeyToGame(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertFalse(forwardsKeyToGame(KeyEvent.KEYCODE_VOLUME_MUTE))
    }

    @Test
    fun `every other key keeps going to the game`() {
        assertTrue(forwardsKeyToGame(KeyEvent.KEYCODE_BACK))
        assertTrue(forwardsKeyToGame(KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(forwardsKeyToGame(KeyEvent.KEYCODE_BUTTON_A))
        assertTrue(forwardsKeyToGame(KeyEvent.KEYCODE_A))
        assertTrue(forwardsKeyToGame(KeyEvent.KEYCODE_SPACE))
        assertTrue(forwardsKeyToGame(KeyEvent.KEYCODE_ESCAPE))
    }
}
