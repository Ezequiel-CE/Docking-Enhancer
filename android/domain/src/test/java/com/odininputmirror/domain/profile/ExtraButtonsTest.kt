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

    // The 8BitDo Ultimate 2C through the kernel: its paddles arrive as BTN_C and BTN_Z.
    private val kernelNames = mapOf(0x135 to "R4", 0x132 to "L4")

    private fun kernelArrival(result: CaptureResult) =
        ExtraButtons.arrival(result, PadButtons(identity, kernelNames))

    @Test
    fun onAKernelPadAnyButtonNotMappedIsAnExtra() {
        assertEquals(Arrival.Extra(0x132), kernelArrival(CaptureResult.Button(0x132)))
        // One no database line names is found all the same.
        assertEquals(Arrival.Extra(0x2c0), kernelArrival(CaptureResult.Button(0x2c0)))
        assertEquals(Arrival.Copy(RoleTarget(GamepadRole.A)), kernelArrival(CaptureResult.Button(0x130)))
        assertEquals(Arrival.Other("Home"), kernelArrival(CaptureResult.Button(0x13c)))
    }

    // A trigger or a d-pad that is an axis often presses a button along with it.
    @Test
    fun theButtonBehindATriggerOrTheDpadIsNoExtra() {
        assertEquals(Arrival.Copy(RoleTarget(GamepadRole.LEFTTRIGGER)), kernelArrival(CaptureResult.Button(0x138)))
        assertEquals(Arrival.Copy(RoleTarget(GamepadRole.RIGHTTRIGGER)), kernelArrival(CaptureResult.Button(0x139)))
        assertEquals(Arrival.Copy(RoleTarget(GamepadRole.DPUP)), kernelArrival(CaptureResult.Button(0x220)))
    }

    @Test
    fun aDatabaseLineSaysWhichButtonsAreExtra() {
        val mapping = SdlMapping.parseFields("a:b0,paddle1:b5,paddle2:b2,misc1:b15,touchpad:b13,misc2:b9".split(','))
        assertEquals(
            mapOf("paddle1" to 5, "paddle2" to 2, "misc1" to 15, "touchpad" to 13)
                .mapKeys { (name, _) -> ExtraRole.fromSdl(name)!! }.mapValues { SdlSource.Button(it.value) },
            mapping.extras,
        )
        assertEquals("a:b0", mapping.format())
    }

    // The one place that says which side is which: names and targets follow it.
    @Test
    fun theSidesAreNamedAsTheirButtonIsSent() {
        assertEquals("L4", ButtonNames.label(SideButton.L4.code))
        assertEquals("R4", ButtonNames.label(SideButton.R4.code))
        assertEquals(0x132, SideButton.L4.code)
        assertEquals(0x135, SideButton.R4.code)
        assertEquals("R4", ExtraRole.PADDLE1.label)
        assertEquals("L4", ExtraRole.PADDLE2.label)
    }

    @Test
    fun anExtraCanArriveAsL4() {
        val extras = Extras().with(paddle, SideButton.L4)
        assertEquals(
            listOf(Binding(ControlRef.button(paddle), ControlRef.button(SideButton.L4.code))),
            compileBindings(identity, slots, Remaps(), extras).bindings,
        )
        // Already sent as that: nothing to translate, and nothing to keep from the game either.
        assertTrue(compileBindings(identity, slots, Remaps(), Extras().with(SideButton.L4.code, SideButton.L4)).isEmpty)
    }

    @Test
    fun aShortcutIsNoBindingAndTakesTheButton() {
        val sources = identity + (GamepadRole.X to ControlRef.button(ExtraButtons.CAPTURE))
        val extras = Extras().with(ExtraButtons.CAPTURE, Shortcut.HOME)
        val mapping = compileBindings(sources, slots, Remaps(), extras)
        assertEquals(mapOf(ExtraButtons.CAPTURE to Shortcut.HOME), mapping.shortcuts)
        assertFalse(mapping.isEmpty)
        assertTrue(mapping.bindings.none { it.source == ControlRef.button(ExtraButtons.CAPTURE) })
    }

    @Test
    fun pressingAnExtraConfirmsIt() {
        assertFalse(Extras().isConfirmed(paddle))
        assertTrue(Extras().withFound(paddle).isConfirmed(paddle))
        assertTrue(Extras().withFound(paddle).with(paddle, SideButton.R4).cleared().isConfirmed(paddle))
    }

    @Test
    fun aHiddenExtraIsForgottenUntilItIsPressedOrEverythingIsReset() {
        val hidden = Extras().withFound(paddle).with(paddle, Shortcut.BACK).hide(paddle)
        assertEquals(setOf(paddle), hidden.hidden)
        assertTrue(hidden.map.isEmpty())
        assertFalse(hidden.isConfirmed(paddle))
        assertEquals(emptySet<Int>(), hidden.withFound(paddle).hidden)
        assertEquals(emptySet<Int>(), hidden.cleared().hidden)
    }

    @Test
    fun everyExtraHasAName() {
        assertEquals("R4", ButtonNames.label(paddle))
        assertEquals("L4", ButtonNames.label(0x2c6))
        assertEquals("Touchpad press", ButtonNames.label(ExtraButtons.TOUCHPAD))
        ExtraButtons.ALL.forEach { assertFalse(ButtonNames.label(it).startsWith("Button ")) }
    }

    @Test
    fun theWizardDoesNotTakeAPaddle() {
        val wizard = MappingWizard(wizardSteps(slots), SDL_LAYOUT)
        assertEquals(WizardVerdict.REFUSED, wizard.accept(wizard.start(), CaptureResult.Button(paddle)).verdict)
    }
}
