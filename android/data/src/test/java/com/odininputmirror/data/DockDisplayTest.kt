package com.odininputmirror.data

import android.view.Display
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DockDisplayTest {
    private fun dock(id: Int = 2, state: Int = Display.STATE_ON, flags: Int = 0, type: Int? = 2) =
        isDockDisplay(id, state, flags, type)

    @Test
    fun anExternalScreenIsADock() {
        assertTrue(dock())
        // A state not reported yet, or a type this Android does not tell, must not cost a real dock.
        assertTrue(dock(state = Display.STATE_UNKNOWN))
        assertTrue(dock(type = null))
        assertTrue(dock(type = 3))
    }

    @Test
    fun theHandheldsOwnScreenOrOneSwitchedOffIsNot() {
        assertFalse(dock(id = Display.DEFAULT_DISPLAY))
        assertFalse(dock(state = Display.STATE_OFF))
    }

    // A screen recorder or a streaming app makes displays nobody docked to.
    @Test
    fun aDisplayAnAppMadeIsNot() {
        assertFalse(dock(type = 5))
        assertFalse(dock(type = 4))
        assertFalse(dock(flags = Display.FLAG_PRIVATE, type = null))
    }
}
