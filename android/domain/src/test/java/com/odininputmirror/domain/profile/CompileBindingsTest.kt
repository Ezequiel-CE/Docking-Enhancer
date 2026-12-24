package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.Binding
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.TargetTraits
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.model.odinFallbackTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompileBindingsTest {
    private val slots = mappingSlots(odinFallbackTraits())

    @Test
    fun identityCompilesToNothing() {
        assertTrue(compileBindings(identitySources(slots), slots, Remaps()).isEmpty)
    }

    @Test
    fun stickExpandsToHalves() {
        // The pad's left stick X is axis 0x03 (an xpad-style RX), onto the target's ABS_X halves.
        val mapping = compileBindings(mapOf(GamepadRole.LEFTX to ControlRef.axis(0x03)), slots, Remaps())
        assertEquals(
            setOf(
                Binding(ControlRef.half(0x03, 1), ControlRef.half(0x00, 1)),
                Binding(ControlRef.half(0x03, -1), ControlRef.half(0x00, -1)),
            ),
            mapping.bindings.toSet(),
        )
    }

    @Test
    fun invertedAxisFlipsHalves() {
        val mapping = compileBindings(mapOf(GamepadRole.LEFTY to ControlRef.axis(0x01, -1)), slots, Remaps())
        assertEquals(
            setOf(
                Binding(ControlRef.half(0x01, -1), ControlRef.half(0x01, 1)),
                Binding(ControlRef.half(0x01, 1), ControlRef.half(0x01, -1)),
            ),
            mapping.bindings.toSet(),
        )
    }

    @Test
    fun swapFacePresetOnIdentity() {
        val mapping = compileBindings(identitySources(slots), slots, Remaps.swapFaceButtons())
        val byTarget = mapping.bindings.associate { it.target to it.source }
        // On the Odin layout file 0x130 is A, 0x131 B, 0x133 X, 0x134 Y.
        assertEquals(ControlRef.button(0x130), byTarget[ControlRef.button(0x131)])
        assertEquals(ControlRef.button(0x131), byTarget[ControlRef.button(0x130)])
        assertEquals(ControlRef.button(0x133), byTarget[ControlRef.button(0x134)])
        assertEquals(ControlRef.button(0x134), byTarget[ControlRef.button(0x133)])
        assertEquals(4, mapping.bindings.size)
    }

    @Test
    fun dpadAsLeftStickPreset() {
        val mapping = compileBindings(identitySources(slots), slots, Remaps.dpadAsLeftStick())
        assertTrue(Binding(ControlRef.half(0x11, -1), ControlRef.half(0x01, -1)) in mapping.bindings)
        assertTrue(Binding(ControlRef.half(0x10, 1), ControlRef.half(0x00, 1)) in mapping.bindings)
    }

    @Test
    fun remapToMissingRoleIsSkipped() {
        // A target without any right stick: a remap onto RIGHTX has nowhere to land, so A stays A.
        val noRightStick = odinFallbackTraits().let { TargetTraits(it.keys, it.axes - setOf(0x02, 0x05), it.keyLabels, it.axisLabels) }
        val small = mappingSlots(noRightStick)
        val remaps = Remaps(mapOf(GamepadRole.A to RoleTarget(GamepadRole.RIGHTX, 1)))
        val mapping = compileBindings(mapOf(GamepadRole.A to ControlRef.button(0x131)), small, remaps)
        assertEquals(listOf(Binding(ControlRef.button(0x131), ControlRef.button(0x130))), mapping.bindings)
    }

    @Test
    fun buttonOntoStickRoleDrivesPositiveHalf() {
        val remaps = Remaps(mapOf(GamepadRole.A to RoleTarget(GamepadRole.LEFTX, -1)))
        val mapping = compileBindings(mapOf(GamepadRole.A to ControlRef.button(0x130)), slots, remaps)
        assertEquals(listOf(Binding(ControlRef.button(0x130), ControlRef.half(0x00, -1))), mapping.bindings)
    }

    // The left stick keeps its own place, so its noise reaches the axis the D-pad now drives. Left out
    // of the table it is forwarded raw, and a tremor of the resting stick undoes a held D-pad.
    @Test
    fun aStickSharingItsAxisWithARemapStaysInTheTable() {
        val bindings = compileBindings(identitySources(slots), slots, Remaps.dpadAsLeftStick()).bindings
        for (code in listOf(0x00, 0x01)) for (direction in listOf(1, -1)) {
            assertTrue(Binding(ControlRef.half(code, direction), ControlRef.half(code, direction)) in bindings)
        }
        // The other stick shares its axes with nobody.
        assertTrue(bindings.none { it.target.code == 0x02 || it.target.code == 0x05 })
    }
}
