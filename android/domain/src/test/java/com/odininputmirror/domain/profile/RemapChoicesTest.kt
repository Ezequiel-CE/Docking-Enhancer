package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.model.odinFallbackTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemapChoicesTest {
    private val slots = mappingSlots(odinFallbackTraits())

    @Test
    fun choicesAreButtonRolesAndStickHalves() {
        val choices = remapChoices(slots)
        assertTrue(RoleTarget(GamepadRole.A) in choices)
        assertTrue(RoleTarget(GamepadRole.LEFTX, -1) in choices)
        assertTrue(RoleTarget(GamepadRole.LEFTX) !in choices)
        assertEquals(24, choices.size)
    }

    @Test
    fun pickingItselfRemovesTheRemap() {
        val remaps = Remaps().with(GamepadRole.A, RoleTarget(GamepadRole.B))
        assertEquals(mapOf(GamepadRole.A to RoleTarget(GamepadRole.B)), remaps.map)
        assertTrue(remaps.with(GamepadRole.A, RoleTarget(GamepadRole.A)).isEmpty)
    }

    @Test
    fun choiceLabels() {
        assertEquals("B", describeChoice(RoleTarget(GamepadRole.B)))
        assertEquals("Left stick left", describeChoice(RoleTarget(GamepadRole.LEFTX, -1)))
        assertEquals("Right stick down", describeChoice(RoleTarget(GamepadRole.RIGHTY, 1)))
    }
}
