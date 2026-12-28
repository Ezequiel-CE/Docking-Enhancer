package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.Binding
import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.model.odinFallbackTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtraButtonsTest {
    private val slots = mappingSlots(odinFallbackTraits())
    private val identity = identitySources(slots)
    private val paddle = 0x2c4

    @Test
    fun anExtraDoesNothingUntilItIsAssigned() {
        val found = Extras().withFound(paddle)
        assertEquals(setOf(paddle), found.map.keys)
        assertNull(found.targetOf(paddle))
        assertTrue(compileBindings(identity, slots, Remaps(), found).isEmpty)
        // Found again, it keeps what it does.
        val assigned = found.with(paddle, RoleTarget(GamepadRole.A))
        assertEquals(assigned, assigned.withFound(paddle))
    }

    @Test
    fun anAssignedExtraIsOneMoreRow() {
        val extras = Extras().with(paddle, RoleTarget(GamepadRole.A))
        assertEquals(
            listOf(Binding(ControlRef.button(paddle), ControlRef.button(0x130))),
            compileBindings(identity, slots, Remaps(), extras).bindings,
        )
    }

    // A resting stick's noise must not write over the button holding it.
    @Test
    fun anExtraOnAStickBringsTheStickIntoTheTable() {
        val extras = Extras().with(paddle, RoleTarget(GamepadRole.LEFTX, 1))
        val rows = compileBindings(identity, slots, Remaps(), extras).bindings
        assertTrue(Binding(ControlRef.button(paddle), ControlRef.half(0, 1)) in rows)
        assertTrue(Binding(ControlRef.half(0, 1), ControlRef.half(0, 1)) in rows)
    }

    // "Map all buttons" can have used Capture as another button before it was given one here.
    @Test
    fun anAssignmentReplacesTheMappingOfThatButton() {
        val sources = identity + (GamepadRole.X to ControlRef.button(ExtraButtons.CAPTURE))
        val extras = Extras().with(ExtraButtons.CAPTURE, RoleTarget(GamepadRole.B))
        val rows = compileBindings(sources, slots, Remaps(), extras).bindings
            .filter { it.source == ControlRef.button(ExtraButtons.CAPTURE) }
        assertEquals(listOf(ControlRef.button(0x131)), rows.map { it.target })
    }

    @Test
    fun aResetKeepsTheListAndForgetsWhatTheyDo() {
        val cleared = Extras().with(paddle, RoleTarget(GamepadRole.A)).withFound(ExtraButtons.CAPTURE).cleared()
        assertEquals(setOf(paddle, ExtraButtons.CAPTURE), cleared.map.keys)
        assertTrue(cleared.assigned.isEmpty())
    }

    @Test
    fun onlyAnAssignedExtraCountsAsACustomisation() {
        assertFalse(isCustomized(ProfileSource.Sdl, Remaps(), Extras().withFound(paddle)))
        assertTrue(isCustomized(ProfileSource.Sdl, Remaps(), Extras().with(paddle, RoleTarget(GamepadRole.A))))
    }

    @Test
    fun whatArrivedIsAnExtraOrTheButtonItCopies() {
        assertEquals(Arrival.Extra(paddle), ExtraButtons.arrival(CaptureResult.Button(paddle)))
        assertEquals(Arrival.Copy(RoleTarget(GamepadRole.A)), ExtraButtons.arrival(CaptureResult.Button(0x130)))
        assertEquals(Arrival.Copy(RoleTarget(GamepadRole.LEFTTRIGGER)), ExtraButtons.arrival(CaptureResult.AxisButton(2, 1)))
        assertEquals(Arrival.Copy(RoleTarget(GamepadRole.DPUP)), ExtraButtons.arrival(CaptureResult.AxisButton(0x11, -1)))
        assertEquals(Arrival.Other("Home"), ExtraButtons.arrival(CaptureResult.Button(0x13c)))
        assertNull(ExtraButtons.arrival(CaptureResult.Forwarded(1, 0x130, 1)))
    }

    @Test
    fun everyExtraHasAName() {
        assertEquals("Right paddle 1", ButtonNames.label(paddle))
        assertEquals("Touchpad", ButtonNames.label(ExtraButtons.TOUCHPAD))
        ExtraButtons.ALL.forEach { assertFalse(ButtonNames.label(it).startsWith("Button ")) }
    }

    @Test
    fun theWizardDoesNotTakeAPaddle() {
        val wizard = MappingWizard(wizardSteps(slots), SDL_LAYOUT)
        assertEquals(WizardVerdict.REFUSED, wizard.accept(wizard.start(), CaptureResult.Button(paddle)).verdict)
    }
}
