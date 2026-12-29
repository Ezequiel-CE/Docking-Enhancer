package com.odininputmirror.ui

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutKeysTest {
    private val keys = ShortcutKeys()

    // Android turns these into a press of whatever has the focus when an app leaves them unhandled, so
    // the menu's shortcut, then Select + L3, switched the tile it was tried on off.
    @Test
    fun theButtonsOfAShortcutPressNothing() {
        listOf(KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_START)
            .forEach { assertTrue("key $it", keys.take(it, down = true)) }
    }

    @Test
    fun theButtonsThatDriveTheScreenStillDo() {
        listOf(
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ENTER,
        ).forEach { assertFalse("key $it", keys.take(it, down = true)) }
    }

    // The menu's Select + R1 also walked the bar of the Mapping screen.
    @Test
    fun theShouldersWalkNothingWhileSelectIsHeld() {
        keys.take(KeyEvent.KEYCODE_BUTTON_SELECT, down = true)
        assertTrue(keys.take(KeyEvent.KEYCODE_BUTTON_R1, down = true))
        assertTrue(keys.take(KeyEvent.KEYCODE_BUTTON_L1, down = true))
        assertFalse(keys.take(KeyEvent.KEYCODE_DPAD_DOWN, down = true))
        keys.take(KeyEvent.KEYCODE_BUTTON_SELECT, down = false)
        assertFalse(keys.take(KeyEvent.KEYCODE_BUTTON_R1, down = true))
    }

    // Select may be let go of in another window, and its release never comes here.
    @Test
    fun aSelectReleasedElsewhereIsForgotten() {
        keys.take(KeyEvent.KEYCODE_BUTTON_SELECT, down = true)
        keys.forget()
        assertFalse(keys.take(KeyEvent.KEYCODE_BUTTON_R1, down = true))
    }
}
