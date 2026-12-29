package com.odininputmirror.ui

import android.Manifest
import androidx.compose.ui.input.key.Key
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.PadFamily
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

open class SettingsPageTest : ScreenFitsTest() {
    private fun settings(state: SettingsUiState = SettingsUiState(rumbleStrength = 70)) =
        show { SettingsPage(state, ComboTriggers.DEFAULT, PadFamily.XBOX) }

    @Test
    fun `fits on the Odin`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        settings()
        assertFits("settings")
    }

    @Test
    fun `fits with a rumble problem and a saved report`() {
        settings(
            SettingsUiState(
                rumbleTestProblem = "The controller did not answer. Try again.",
                result = "Saved to Downloads/DockingEnhancer/docking-enhancer-report-20261229-051001.txt",
            ),
        )
        assertFits("settings-messages")
    }

    @Test
    fun `fits with an error of three lines`() {
        settings(SettingsUiState(result = "Could not save the report: " + "a long reason ".repeat(10), resultIsError = true))
        assertFits("settings-error")
    }

    @Test
    fun `the d-pad reaches everything, in order`() {
        settings()
        fun down(times: Int) = List(times) { press(Key.DirectionDown) }

        assertEquals("Change", focused())
        assertEquals(listOf("Change", "Change", "Change", "Restore defaults", "Test", "Rumble strength"), down(6))
        assertEquals(
            listOf("Test", "Restore defaults", "Change", "Change", "Change", "Change"),
            List(6) { press(Key.DirectionUp) },
        )
        assertEquals("Touchpad as mouse", press(Key.DirectionRight))
        assertEquals(listOf("Allow", "Pop-up messages"), down(2))
        assertEquals("Clear logs", down(1).single())
        assertEquals(listOf("Save to Downloads", "Share"), List(2) { press(Key.DirectionLeft) })
    }
}
