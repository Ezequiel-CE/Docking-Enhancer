package com.odininputmirror.ui

import android.view.KeyEvent

/**
 * The keys that belong to the mirror's shortcuts (Select + R1, Select + R3, Select + Start) and do
 * nothing in the app itself. Left unhandled, Android makes a stick click or Start a press of whatever
 * has the focus, and a shoulder walks the bar of the Mapping screen.
 */
internal class ShortcutKeys {
    private var selectHeld = false

    /** Whether the key goes no further. The shoulders do, unless Select is held with them. */
    fun take(keyCode: Int, down: Boolean): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_SELECT -> {
            selectHeld = down
            false
        }
        KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_START -> true
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 -> selectHeld
        else -> false
    }

    /** The window lost or got the focus: a Select released meanwhile was never told to it. */
    fun forget() {
        selectHeld = false
    }
}
