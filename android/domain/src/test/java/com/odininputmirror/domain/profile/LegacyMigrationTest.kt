package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.Binding
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.model.odinFallbackTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyMigrationTest {
    private val traits = odinFallbackTraits()
    private val slots = mappingSlots(traits)
    private val target = Layout(traits.keys, traits.axes)
    // A Switch-mode pad as its own node reports it: no 0x132, a hat, xpad sticks.
    private val read = Layout(keys = setOf(0x130, 0x131, 0x133, 0x134, 0x136, 0x137), axes = setOf(0x00, 0x01, 0x03, 0x04, 0x10, 0x11))

    @Test
    fun seededLegacyIsDropped() {
        val old = ControllerMapping(listOf(Binding(ControlRef.button(0x131), ControlRef.button(0x130))))
        assertNull(migrateLegacy(old, seeded = true, slots = slots, read = read, target = target))
    }

    @Test
    fun handMadeHardwareFixBecomesProfile() {
        val old = ControllerMapping(
            listOf(
                Binding(ControlRef.button(0x131), ControlRef.button(0x130)),
                Binding(ControlRef.button(0x130), ControlRef.button(0x131)),
                Binding(ControlRef.half(0x03, 1), ControlRef.half(0x02, 1)),
                Binding(ControlRef.half(0x03, -1), ControlRef.half(0x02, -1)),
            ),
        )
        val migrated = migrateLegacy(old, seeded = false, slots = slots, read = read, target = target)!!
        assertEquals("a:b1,b:b0,rightx:a2", migrated.profile!!.mapping.format())
        assertEquals(read, migrated.profile!!.fingerprint)
        assertTrue(migrated.remaps.isEmpty)
        assertEquals(0, migrated.lost)
    }

    @Test
    fun invertedStickKeepsItsOrientation() {
        val old = ControllerMapping(
            listOf(
                Binding(ControlRef.half(0x04, -1), ControlRef.half(0x05, 1)),
                Binding(ControlRef.half(0x04, 1), ControlRef.half(0x05, -1)),
            ),
        )
        assertEquals("righty:a3~", migrateLegacy(old, false, slots, read, target)!!.profile!!.mapping.format())
    }

    @Test
    fun hatHalfBecomesHatDirection() {
        val old = ControllerMapping(listOf(Binding(ControlRef.half(0x11, -1), ControlRef.half(0x10, 1))))
        assertEquals("dpright:h0.1", migrateLegacy(old, false, slots, read, target)!!.profile!!.mapping.format())
    }

    @Test
    fun crossRoleBindingOnTemplateTwinBecomesRemap() {
        // The read node IS the internal layout: nothing needed fixing, so the user was expressing a
        // preference. 0x130 (A) onto B's slot means "A acts as B".
        val old = ControllerMapping(listOf(Binding(ControlRef.button(0x130), ControlRef.button(0x131))))
        val migrated = migrateLegacy(old, false, slots, read = target, target = target)!!
        assertNull(migrated.profile)
        assertEquals(mapOf(GamepadRole.A to RoleTarget(GamepadRole.B)), migrated.remaps.map)
    }

    @Test
    fun lonelyStickHalfIsCountedAsLost() {
        val old = ControllerMapping(listOf(Binding(ControlRef.half(0x03, 1), ControlRef.half(0x02, 1))))
        val migrated = migrateLegacy(old, false, slots, read, target)!!
        assertEquals(1, migrated.lost)
        assertNull(migrated.profile)
    }

    @Test
    fun identityRowOnTemplateTwinIsNoRemap() {
        // The old seeder wrote rows like 0x130 -> A's slot too; they mean "A is A".
        val old = ControllerMapping(listOf(Binding(ControlRef.button(0x130), ControlRef.button(0x130))))
        assertTrue(migrateLegacy(old, false, slots, read = target, target = target)!!.remaps.isEmpty)
    }
}
