package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.ControlKind
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.model.odinFallbackTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemapsFromMappingTest {
    private val slots = mappingSlots(odinFallbackTraits())
    // A pad the console already translates reads exactly like the handheld's own.
    private val read = Layout(
        keys = slots.filter { it.target.kind == ControlKind.BUTTON }.map { it.target.code }.toSet(),
        axes = slots.filter { it.target.kind != ControlKind.BUTTON }.map { it.target.code }.toSet(),
    )

    private fun pressFor(role: GamepadRole): SdlSource {
        val code = slots.first { it.role == role }.target.code
        return SdlSource.Button(SdlJoystickIndex.buttonIndexOf(code, read.keys)!!)
    }

    @Test
    fun pressingBForAMakesBActAsA() {
        val mapping = SdlMapping(mapOf(GamepadRole.A to pressFor(GamepadRole.B), GamepadRole.B to pressFor(GamepadRole.A)))
        val remaps = remapsFromMapping(mapping, read, slots, Remaps())
        assertEquals(RoleTarget(GamepadRole.A), remaps.targetOf(GamepadRole.B))
        assertEquals(RoleTarget(GamepadRole.B), remaps.targetOf(GamepadRole.A))
    }

    @Test
    fun pressingTheSameControlClearsItsRemapAndLeavesTheRestAlone() {
        val before = Remaps.swapFaceButtons()
        val mapping = SdlMapping(mapOf(GamepadRole.A to pressFor(GamepadRole.A)))
        val remaps = remapsFromMapping(mapping, read, slots, before)
        assertEquals(RoleTarget(GamepadRole.A), remaps.targetOf(GamepadRole.A))
        assertEquals(before.targetOf(GamepadRole.X), remaps.targetOf(GamepadRole.X))
    }

    @Test
    fun nothingPressedChangesNothing() {
        assertTrue(remapsFromMapping(SdlMapping(emptyMap()), read, slots, Remaps()).isEmpty)
    }
}
