package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.Binding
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

/** Edge cases of remaps, compilation and the wizard that the per-feature tests leave out. */
class BindingEdgeCasesTest {
    private val slots = mappingSlots(odinFallbackTraits())
    private val identity = identitySources(slots)

    private fun targetOf(role: GamepadRole) = slots.first { it.role == role }.target

    // ---- remaps -------------------------------------------------------------------------------

    @Test
    fun aSwapAppliedTwiceStaysASwapRatherThanUndoingItself() {
        val once = Remaps.swapFaceButtons()
        var twice = once
        for ((role, target) in Remaps.swapFaceButtons().map) twice = twice.with(role, target)
        assertEquals(once, twice)
        val bindings = compileBindings(identity, slots, twice).bindings
        assertTrue(Binding(targetOf(GamepadRole.A), targetOf(GamepadRole.B)) in bindings)
        assertTrue(Binding(targetOf(GamepadRole.B), targetOf(GamepadRole.A)) in bindings)
    }

    @Test
    fun aRemapChainIsNotFollowedTransitively() {
        // A acts as B, and B acts as X: pressing A must give B, not X.
        val remaps = Remaps().with(GamepadRole.A, RoleTarget(GamepadRole.B)).with(GamepadRole.B, RoleTarget(GamepadRole.X))
        val bindings = compileBindings(identity, slots, remaps).bindings
        assertEquals(
            listOf(targetOf(GamepadRole.B)),
            bindings.filter { it.source == targetOf(GamepadRole.A) }.map { it.target },
        )
        assertEquals(
            listOf(targetOf(GamepadRole.X)),
            bindings.filter { it.source == targetOf(GamepadRole.B) }.map { it.target },
        )
    }

    @Test
    fun aRemapOntoItselfIsNoRemapAndCompilesToNothing() {
        val remaps = Remaps().with(GamepadRole.Y, RoleTarget(GamepadRole.Y))
        assertTrue(remaps.isEmpty)
        assertTrue(compileBindings(identity, slots, remaps).isEmpty)
    }

    @Test
    fun clearingOneRemapLeavesTheOthersInPlace() {
        val cleared = Remaps.swapFaceButtons().with(GamepadRole.A, RoleTarget(GamepadRole.A))
        assertEquals(setOf(GamepadRole.B, GamepadRole.X, GamepadRole.Y), cleared.map.keys)
        assertEquals(RoleTarget(GamepadRole.A), cleared.targetOf(GamepadRole.A))
        assertEquals(RoleTarget(GamepadRole.A), cleared.targetOf(GamepadRole.B))
    }

    @Test
    fun twoRolesRemappedOntoOneTargetBothDriveIt() {
        val remaps = Remaps().with(GamepadRole.X, RoleTarget(GamepadRole.A)).with(GamepadRole.Y, RoleTarget(GamepadRole.A))
        val ontoA = compileBindings(identity, slots, remaps).bindings.filter { it.target == targetOf(GamepadRole.A) }
        assertEquals(setOf(targetOf(GamepadRole.X), targetOf(GamepadRole.Y)), ontoA.map { it.source }.toSet())
    }

    @Test
    fun anAnalogTriggerRemappedOntoAStickHalfKeepsItsHalf() {
        val remaps = Remaps().with(GamepadRole.LEFTTRIGGER, RoleTarget(GamepadRole.LEFTX, 1))
        val bindings = compileBindings(identity, slots, remaps).bindings
        assertEquals(
            listOf(Binding(targetOf(GamepadRole.LEFTTRIGGER), ControlRef.half(0x00, 1))),
            bindings.filter { it.source == targetOf(GamepadRole.LEFTTRIGGER) },
        )
    }

    // ---- compiling a full profile ---------------------------------------------------------------

    @Test
    fun everyRoleOfAFullProfileReachesItsSlot() {
        // A pad whose every control sits somewhere other than the Odin's, so no binding is identity.
        val read = Layout(keys = (0x120..0x12b).toSet(), axes = setOf(0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x12, 0x13))
        val mapping = SdlMapping.parseFields(
            ("a:b0,b:b1,x:b2,y:b3,back:b4,start:b5,leftstick:b6,rightstick:b7,leftshoulder:b8,rightshoulder:b9," +
                "dpup:h1.1,dpdown:h1.4,dpleft:h1.8,dpright:h1.2," +
                "leftx:a0,lefty:a1,rightx:a3,righty:a5,lefttrigger:a4,righttrigger:a2").split(','),
        )
        assertEquals(GamepadRole.entries.toSet(), mapping.entries.keys)

        val bindings = compileBindings(mapping.resolve(read), slots, Remaps()).bindings
        assertEquals(slots.map { it.target }.toSet(), bindings.map { it.target }.toSet())
        assertEquals(slots.size, bindings.size)
        // Spot-check orientation: the hat's up lands on the d-pad's up, the stick's left on its left.
        assertTrue(Binding(ControlRef.half(0x13, -1), targetOf(GamepadRole.DPUP)) in bindings)
        assertTrue(Binding(ControlRef.half(0x03, -1), ControlRef.half(0x00, -1)) in bindings)
    }

    // ---- the wizard -----------------------------------------------------------------------------

    private val axisPad = Layout(keys = setOf(0x130, 0x131), axes = setOf(0x00, 0x01, 0x02, 0x05, 0x06, 0x07))

    private fun wizardAt(role: GamepadRole, read: Layout): Pair<MappingWizard, WizardState> {
        val wizard = MappingWizard(wizardSteps(slots), read)
        val index = wizard.steps.indexOfFirst { it.role == role }
        return wizard to wizard.start().copy(index = index)
    }

    @Test
    fun aDpadReportedOnOnePlainAxisMapsBothDirections() {
        // Many generic pads report the d-pad as a plain axis per direction pair (`dpup:-a5,dpdown:+a5`
        // in the database). Up and down are two different controls there.
        val (wizard, start) = wizardAt(GamepadRole.DPUP, axisPad)
        val up = wizard.accept(start, CaptureResult.AxisButton(0x07, -1))
        assertEquals(WizardVerdict.ACCEPTED, up.verdict)
        val down = wizard.accept(up.state, CaptureResult.AxisButton(0x07, 1))
        assertEquals(WizardVerdict.ACCEPTED, down.verdict)
        assertEquals(SdlSource.Axis(5, half = -1), down.state.captured[GamepadRole.DPUP])
        assertEquals(SdlSource.Axis(5, half = 1), down.state.captured[GamepadRole.DPDOWN])
    }

    @Test
    fun triggersSharingOneAxisMapBothTriggers() {
        val (wizard, start) = wizardAt(GamepadRole.LEFTTRIGGER, axisPad)
        val left = wizard.accept(start, CaptureResult.AxisButton(0x02, 1))
        val right = wizard.accept(left.state, CaptureResult.AxisButton(0x02, -1))
        assertEquals(WizardVerdict.ACCEPTED, right.verdict)
        assertEquals(SdlSource.Axis(2, half = -1), right.state.captured[GamepadRole.RIGHTTRIGGER])
    }

    @Test
    fun theSameHalfPressedForASecondRoleIsStillARepeat() {
        val (wizard, start) = wizardAt(GamepadRole.DPUP, axisPad)
        val up = wizard.accept(start, CaptureResult.AxisButton(0x07, -1))
        val again = wizard.accept(up.state, CaptureResult.AxisButton(0x07, -1))
        assertEquals(WizardVerdict.REFUSED, again.verdict)
        assertEquals(GamepadRole.DPUP, again.repeatOf)
    }

    @Test
    fun aHalfOfAnAxisAStickAlreadyUsesIsARepeat() {
        val (wizard, start) = wizardAt(GamepadRole.LEFTX, axisPad)
        val stick = wizard.accept(start, CaptureResult.AxisButton(0x00, 1))
        val dpad = wizard.accept(stick.state.copy(index = wizard.steps.indexOfFirst { it.role == GamepadRole.DPUP }), CaptureResult.AxisButton(0x00, -1))
        assertEquals(WizardVerdict.REFUSED, dpad.verdict)
        assertEquals(GamepadRole.LEFTX, dpad.repeatOf)
    }

    @Test
    fun aStickAxisIsStillOneControlWhicheverWayItIsPushed() {
        // A whole axis covers both halves: a stick step must not take an axis already used.
        val (wizard, start) = wizardAt(GamepadRole.LEFTX, axisPad)
        val x = wizard.accept(start, CaptureResult.AxisButton(0x00, 1))
        val again = wizard.accept(x.state, CaptureResult.AxisButton(0x00, -1))
        assertEquals(WizardVerdict.REFUSED, again.verdict)
        assertEquals(GamepadRole.LEFTX, again.repeatOf)
    }

    @Test
    fun aSecondHatMapsToItsOwnHatIndex() {
        val read = Layout(keys = setOf(0x130), axes = setOf(0x00, 0x01, 0x10, 0x11, 0x12, 0x13))
        val (wizard, start) = wizardAt(GamepadRole.DPUP, read)
        val outcome = wizard.accept(start, CaptureResult.AxisButton(0x13, -1))
        assertEquals(SdlSource.Hat(1, 1), outcome.state.captured[GamepadRole.DPUP])
        // And it resolves back to the same evdev half.
        assertEquals(ControlRef.half(0x13, -1), wizard.finish(outcome.state).resolve(read)[GamepadRole.DPUP])
    }

    @Test
    fun monitorEchoesAndStickGesturesAreIgnoredWithoutANotice() {
        val (wizard, start) = wizardAt(GamepadRole.A, axisPad)
        for (result in listOf(CaptureResult.Forwarded(1, 0x130, 1), CaptureResult.Stick(0, 1, 1, 1))) {
            val outcome = wizard.accept(start, result)
            assertEquals(WizardVerdict.IGNORED, outcome.verdict)
            assertEquals(start, outcome.state)
        }
    }

    @Test
    fun backAndSkipStopAtTheEnds() {
        val wizard = MappingWizard(wizardSteps(slots), axisPad)
        val first = wizard.start()
        assertEquals(0, wizard.back(first).index)
        val end = first.copy(index = wizard.steps.size)
        assertTrue(wizard.skip(end).done)
        assertEquals(wizard.steps.size, wizard.skip(end).index)
        assertEquals(WizardVerdict.IGNORED, wizard.accept(end, CaptureResult.Button(0x130)).verdict)
    }

    // ---- GameControllerDB lines ------------------------------------------------------------------

    @Test
    fun everySourceKindSurvivesExportAndImport() {
        val mapping = SdlMapping(
            mapOf(
                GamepadRole.A to SdlSource.Button(12),
                GamepadRole.DPLEFT to SdlSource.Hat(2, 8),
                GamepadRole.LEFTX to SdlSource.Axis(0),
                GamepadRole.LEFTY to SdlSource.Axis(1, inverted = true),
                GamepadRole.LEFTTRIGGER to SdlSource.Axis(2, half = 1),
                GamepadRole.RIGHTTRIGGER to SdlSource.Axis(2, half = -1, inverted = true),
            ),
        )
        val line = exportLine(ControllerIdentity(3, 0x045e, 0x028e, 0x0114, "Pad, with a comma"), mapping)
        assertEquals(mapping, importLine(line))
    }

    @Test
    fun malformedFieldsAreSkippedAndTheRestKept() {
        val mapping = SdlMapping.parseFields(
            listOf("a:", "b:bX", "x:h0.3", "y:b-1", ":b1", "dpup:h0", "back:z4", "start:b9", "leftx:-a0~"),
        )
        assertEquals(
            mapOf(GamepadRole.START to SdlSource.Button(9), GamepadRole.LEFTX to SdlSource.Axis(0, half = -1, inverted = true)),
            mapping.entries,
        )
    }

    @Test
    fun indicesPastTheLayoutDropOnlyTheirRole() {
        val read = Layout(keys = setOf(0x130, 0x131), axes = setOf(0x00, 0x10, 0x11))
        val resolved = SdlMapping.parseFields(listOf("a:b0", "b:b5", "dpup:h4.1", "dpdown:h0.4", "leftx:a3")).resolve(read)
        assertEquals(setOf(GamepadRole.A, GamepadRole.DPDOWN), resolved.keys)
    }

    @Test
    fun importRejectsMalformedGuidsAndLinesWithNoMapping() {
        assertNull(importLine("030000005e0400008e02000014010000,Pad,platform:Linux,"))
        assertNull(importLine("030000005e0400008e0200001401000,Pad,a:b0,platform:Linux,"))
        assertNull(importLine("030000005e0400008e02000014010zz0,Pad,a:b0,platform:Linux,"))
        assertNull(importLine("030000005e0400008e02000014010000,Pad,guide:b8,platform:Linux,"))
    }

    // ---- where the profile comes from ---------------------------------------------------------

    @Test
    fun onlyAFirmwareTranslatedPadRefusesProfiles() {
        val sources = listOf(
            null, ProfileSource.User, ProfileSource.Database("x"), ProfileSource.StaleUser,
            ProfileSource.UnrecognisedLayout, ProfileSource.Unknown,
        )
        sources.forEach { assertTrue("$it should accept profiles", acceptsProfiles(it)) }
        assertFalse(acceptsProfiles(ProfileSource.Firmware))
    }

    @Test
    fun aSetAsideProfileIsNotCustomizationButARemapIs() {
        assertFalse(isCustomized(ProfileSource.StaleUser, Remaps()))
        assertFalse(isCustomized(null, Remaps()))
        assertTrue(isCustomized(ProfileSource.Firmware, Remaps.dpadAsLeftStick()))
    }
}
