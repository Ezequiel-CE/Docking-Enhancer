package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.model.odinFallbackTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MappingWizardTest {
    private val slots = mappingSlots(odinFallbackTraits())
    // A pad read through its own node: xpad sticks, a hat, triggers on Z/RZ.
    private val read = Layout(
        keys = setOf(0x130, 0x131, 0x133, 0x134, 0x136, 0x137, 0x13a, 0x13b, 0x13d, 0x13e),
        axes = setOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x10, 0x11),
    )
    private val wizard = MappingWizard(wizardSteps(slots), read)

    @Test
    fun stepsFollowThePadOrderAndOnlyTargetRoles() {
        val roles = wizardSteps(slots).map { it.role }
        assertEquals(listOf(GamepadRole.A, GamepadRole.B, GamepadRole.X, GamepadRole.Y), roles.take(4))
        assertEquals(GamepadRole.RIGHTSTICK, roles.last())
        assertEquals(20, roles.size)
        assertEquals("Push the left stick right", wizardSteps(slots).first { it.role == GamepadRole.LEFTX }.prompt)
    }

    @Test
    fun pressAdvances() {
        val after = wizard.accept(wizard.start(), CaptureResult.Button(0x131))
        assertEquals(WizardVerdict.ACCEPTED, after.verdict)
        assertEquals(1, after.state.index)
        assertEquals(SdlSource.Button(1), after.state.captured[GamepadRole.A])
    }

    @Test
    fun duplicateIsRefusedWithOwner() {
        val first = wizard.accept(wizard.start(), CaptureResult.Button(0x131)).state
        val again = wizard.accept(first, CaptureResult.Button(0x131))
        assertEquals(WizardVerdict.REFUSED, again.verdict)
        assertEquals("That control is already A", again.state.notice)
        assertEquals(1, again.state.index)
    }

    @Test
    fun skipLeavesRoleOut() {
        val skipped = wizard.skip(wizard.start())
        assertEquals(1, skipped.index)
        assertNull(skipped.captured[GamepadRole.A])
    }

    @Test
    fun backReopensPreviousAndANewPressReplaces() {
        val first = wizard.accept(wizard.start(), CaptureResult.Button(0x131)).state
        val back = wizard.back(first)
        assertEquals(0, back.index)
        val replaced = wizard.accept(back, CaptureResult.Button(0x130)).state
        assertEquals(SdlSource.Button(0), replaced.captured[GamepadRole.A])
    }

    @Test
    fun stickStepStoresWholeAxisWithSign() {
        val atLeftX = wizard.start().copy(index = wizardSteps(slots).indexOfFirst { it.role == GamepadRole.LEFTX })
        // Pushed right, the axis went NEGATIVE: an inverted axis.
        val result = wizard.accept(atLeftX, CaptureResult.AxisButton(0x00, -1)).state
        assertEquals(SdlSource.Axis(0, inverted = true), result.captured[GamepadRole.LEFTX])
    }

    @Test
    fun triggerAxisStoresItsHalfAndHatStoresDirection() {
        val steps = wizardSteps(slots)
        val atTrigger = wizard.start().copy(index = steps.indexOfFirst { it.role == GamepadRole.LEFTTRIGGER })
        assertEquals(SdlSource.Axis(2, half = 1), wizard.accept(atTrigger, CaptureResult.AxisButton(0x02, 1)).state.captured[GamepadRole.LEFTTRIGGER])
        val atUp = wizard.start().copy(index = steps.indexOfFirst { it.role == GamepadRole.DPUP })
        assertEquals(SdlSource.Hat(0, 1), wizard.accept(atUp, CaptureResult.AxisButton(0x11, -1)).state.captured[GamepadRole.DPUP])
    }

    @Test
    fun controlOutsideTheLayoutIsRefused() {
        val result = wizard.accept(wizard.start(), CaptureResult.Button(0x2c0))
        assertEquals(WizardVerdict.REFUSED, result.verdict)
        assertFalse(GamepadRole.A in result.state.captured)
    }

    @Test
    fun startFromPrefillsAndFinishProducesTheMapping() {
        val prefilled = MappingWizard(wizardSteps(slots), read, SdlMapping.parseFields(listOf("a:b1", "b:b0", "guide:b9")))
        val state = prefilled.start()
        assertEquals(SdlSource.Button(1), state.captured[GamepadRole.A])
        assertEquals("a:b1,b:b0", prefilled.finish(state).format())
    }

    @Test
    fun doneAfterTheLastStep() {
        var state = wizard.start()
        repeat(wizardSteps(slots).size) { state = wizard.skip(state) }
        assertTrue(state.done)
    }

    @Test
    fun aPrefilledSwapCanBeFixedByPressingEachButton() {
        // The database had A and B swapped. Pressing the real A at step A takes it from B's
        // pre-filled entry instead of being refused, and B is then free for the real B.
        val prefilled = MappingWizard(wizardSteps(slots), read, SdlMapping.parseFields(listOf("a:b1", "b:b0")))
        val atA = wizard.accept(prefilled.start(), CaptureResult.Button(0x130))
        val fixedA = prefilled.accept(prefilled.start(), CaptureResult.Button(0x130))
        assertEquals(WizardVerdict.ACCEPTED, fixedA.verdict)
        assertEquals(SdlSource.Button(0), fixedA.state.captured[GamepadRole.A])
        assertNull(fixedA.state.captured[GamepadRole.B])
        val fixedB = prefilled.accept(fixedA.state, CaptureResult.Button(0x131))
        assertEquals(WizardVerdict.ACCEPTED, fixedB.verdict)
        assertEquals("a:b0,b:b1", prefilled.finish(fixedB.state).format())
        assertEquals(WizardVerdict.ACCEPTED, atA.verdict)
    }

    @Test
    fun aControlPressedThisSessionIsStillRefused() {
        val prefilled = MappingWizard(wizardSteps(slots), read, SdlMapping.parseFields(listOf("a:b1")))
        val first = prefilled.accept(prefilled.start(), CaptureResult.Button(0x130)).state
        assertEquals(WizardVerdict.REFUSED, prefilled.accept(first, CaptureResult.Button(0x130)).verdict)
    }

    @Test
    fun aRepeatedPressSaysWhichRoleHasIt() {
        // The screen uses this to treat a repeat as "skip": the external pad has no other way to.
        val wizard = MappingWizard(wizardSteps(slots), read, null)
        val first = wizard.accept(wizard.start(), CaptureResult.Button(0x130)).state
        assertEquals(GamepadRole.A, wizard.accept(first, CaptureResult.Button(0x130)).repeatOf)
    }

    @Test
    fun nothingPressedMeansNothingChanged() {
        val prefilled = MappingWizard(wizardSteps(slots), read, SdlMapping.parseFields(listOf("a:b1")))
        var state = prefilled.start()
        assertFalse(state.changed)
        state = prefilled.skip(state)
        assertFalse(state.changed)
        assertTrue(prefilled.accept(state, CaptureResult.Button(0x133)).state.changed)
    }
}
