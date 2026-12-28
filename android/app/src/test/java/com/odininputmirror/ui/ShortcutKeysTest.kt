package com.odininputmirror.ui

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutKeysTest {
    // Android turns these into a press of whatever has the focus when an app leaves them unhandled, so
    // the menu's own Select + L3 switched the tile it was tried on off.
    @Test
    fun theButtonsOfAShortcutPressNothing() {
        listOf(KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_START)
            .forEach { assertTrue("key $it", isShortcutKey(it)) }
    }

    @Test
    fun theButtonsThatDriveTheScreenStillDo() {
        listOf(
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ENTER,
        ).forEach { assertFalse("key $it", isShortcutKey(it)) }
    }
}
