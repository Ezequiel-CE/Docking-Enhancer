package com.odininputmirror.ui

import android.view.KeyEvent

/**
 * Whether a key belongs to the mirror's shortcuts (Select + L3, Select + R3, Select + Start) and does
 * nothing in the app itself. Left unhandled, Android makes each of these a press of whatever has the
 * focus, so trying the menu's shortcut on its own tile switched the tile off.
 */
internal fun isShortcutKey(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_BUTTON_THUMBL ||
        keyCode == KeyEvent.KEYCODE_BUTTON_THUMBR ||
        keyCode == KeyEvent.KEYCODE_BUTTON_START
