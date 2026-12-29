package com.odininputmirror.ui

import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.ConsoleOptions
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.PadBattery
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.model.TriggerCheck
import com.odininputmirror.quickmenu.Level
import com.odininputmirror.quickmenu.MenuItem
import com.odininputmirror.quickmenu.QuickMenuPanel
import com.odininputmirror.quickmenu.QuickMenuState
import org.junit.Test
import org.robolectric.RuntimeEnvironment

open class HomeAndPanelsScreensTest : ScreenFitsTest() {
    private val builtIn = ControllerDevice("Built-in", "/dev/input/event7", "in", 0, isInternal = true)
    private val pad = ControllerDevice("8BitDo Ultimate 2C", "/dev/input/event9", "out", 1)
    private val options = ConsoleOptions(screenOff = true, chargingSeparation = false)

    private fun home(state: MirrorUiState) {
        val model = MirrorViewModel(RuntimeEnvironment.getApplication())
        show { HomeScreen(state, model, null, {}, {}, {}, {}, {}) }
    }

    @Test
    fun `home fits while mirroring, with every option`() {
        home(
            MirrorUiState(
                devices = listOf(builtIn, pad), localDevice = builtIn, externalDevice = pad, enabled = true, loading = false,
                hasCustomizations = true, battery = PadBattery(70, charging = false), console = options, quickMenu = true,
            ),
        )
        assertFits("home")
    }

    @Test
    fun `home fits with nothing connected and an error`() {
        home(MirrorUiState(loading = false, console = options, error = "The mirror could not be started. " + "Try again. ".repeat(8)))
        assertFits("home-error")
    }

    @Test
    fun `an unsupported console fits`() {
        show { UnsupportedScreen(serviceUnresponsive = true) }
        assertFits("unsupported")
    }

    private fun change(state: ComboCaptureState) =
        show { ChangeButtonsScreen(state, ComboTriggers.DEFAULT, onSave = {}, onRetry = {}, onCancel = {}) }

    @Test
    fun `changing a shortcut fits`() {
        change(ComboCaptureState.Listening(ComboAction.MENU, secondsLeft = 10))
        assertFits("change")
    }

    @Test
    fun `a shortcut that is taken fits`() {
        change(
            ComboCaptureState.Captured(
                ComboAction.MENU,
                ComboTrigger(ComboTriggers.DEFAULT.mouse.codes),
                TriggerCheck.UsedBy(ComboAction.MOUSE),
            ),
        )
        assertFits("change-taken")
    }

    @Test
    fun `the quick menu fits with every line`() {
        val menu = QuickMenuState(
            padName = "8BitDo Ultimate 2C Wireless Controller",
            padDetail = "Bluetooth, battery 70%",
            levels = mapOf(MenuItem.BRIGHTNESS to Level(60), MenuItem.VOLUME to Level(40), MenuItem.RUMBLE to Level(50)),
            switches = listOf(MenuItem.SCREEN_OFF, MenuItem.CHARGING, MenuItem.SWAP, MenuItem.TOUCHPAD).associateWith { true },
        )
        show(sheet = false) { QuickMenuPanel(menu, PadFamily.XBOX, {}, { _, _ -> }, {}) }
        assertFits("quick-menu")
    }
}
