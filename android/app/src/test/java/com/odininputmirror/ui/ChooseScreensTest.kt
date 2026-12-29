package com.odininputmirror.ui

import androidx.compose.ui.input.key.Key
import com.odininputmirror.domain.model.ControllerDevice
import org.junit.Assert.assertEquals
import org.junit.Test

open class ChooseScreensTest : ScreenFitsTest() {
    private fun pads(count: Int) = List(count) {
        ControllerDevice(name = "Controller ${it + 1}", path = "/dev/input/event${20 + it}", guid = "guid$it", controllerNumber = it)
    }

    private fun choose(count: Int, away: Boolean = false) = show {
        ChoosePadScreen(
            MirrorUiState(
                devices = pads(count),
                manualExternalGuid = "gone".takeIf { away },
                manualExternalName = "8BitDo Ultimate 2C".takeIf { away },
            ),
            onChoose = {},
            onClose = {},
        )
    }

    @Test
    fun `fits with none`() {
        choose(0)
        assertFits("choose-0")
    }

    @Test
    fun `fits with two, as designed`() {
        choose(2)
        assertFits("choose-2")
        assertDpadReachesAll()
    }

    @Test
    fun `fits with four and the last choice away`() {
        choose(4, away = true)
        assertFits("choose-4-away")
        assertDpadReachesAll()
    }

    @Test
    fun `fits with twelve`() {
        choose(12)
        assertFits("choose-12")
        assertDpadReachesAll()
    }

    @Test
    fun `the d-pad walks both columns`() {
        choose(12)
        assertEquals("Automatic, Uses the first controller that connects", focused())
        assertEquals("Controller 1, Connected", press(Key.DirectionRight))
        assertEquals("Controller 3, Connected", press(Key.DirectionDown))
        assertEquals("Controller 2, Connected", press(Key.DirectionLeft))
    }
}
