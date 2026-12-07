package com.odininputmirror.data

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SdlMapping
import com.odininputmirror.domain.profile.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileCodecEdgeCasesTest {
    @Test
    fun aCorruptLineCostsOnlyThatFact() {
        val text = listOf(
            "v1",
            "user\ta:b1\t130,zz\t0,1", // unreadable keys
            "user\tb:b0\t130,131\t0,1",
            "remap\ta\tnot-a-role\t0",
            "remap\tx\ty\tdown",
            "remap\tdpup\tlefty\t-1",
            "remap\tb", // truncated
            "lost\tmany",
            "something new\t1",
        ).joinToString("\n")
        val record = ProfileCodec.decode(text)
        assertEquals(listOf(Layout(setOf(0x130, 0x131), setOf(0, 1))), record.users.map { it.fingerprint })
        assertEquals("b:b0", record.users.single().mapping.format())
        assertEquals(Remaps(mapOf(GamepadRole.DPUP to RoleTarget(GamepadRole.LEFTY, -1))), record.remaps)
        assertEquals(0, record.lost)
    }

    @Test
    fun outOfRangeNumbersAreClampedNotTrusted() {
        val record = ProfileCodec.decode("v1\nremap\tdpup\tlefty\t-7\nlost\t-3")
        assertEquals(RoleTarget(GamepadRole.LEFTY, -1), record.remaps.targetOf(GamepadRole.DPUP))
        assertEquals(0, record.lost)
    }

    @Test
    fun anUnknownOrMissingHeaderFallsBackToDefault() {
        val body = "\nremap\ta\tb\t0"
        for (header in listOf("v2", "", "V1", " v1")) {
            assertEquals("header '$header'", ProfileRecord(), ProfileCodec.decode(header + body))
        }
        assertEquals(ProfileRecord(), ProfileCodec.decode(""))
    }

    @Test
    fun aProfileWithEmptyCapabilitiesRoundTrips() {
        val record = ProfileRecord(users = listOf(UserProfile(SdlMapping(emptyMap()), Layout(emptySet(), emptySet()))))
        assertEquals(record, ProfileCodec.decode(ProfileCodec.encode(record)))
    }

    @Test
    fun everyRemapTargetKindRoundTrips() {
        var remaps = Remaps.swapFaceButtons()
        Remaps.dpadAsLeftStick().map.forEach { (role, target) -> remaps = remaps.with(role, target) }
        remaps = remaps.with(GamepadRole.LEFTTRIGGER, RoleTarget(GamepadRole.RIGHTX, 1))
        val record = ProfileRecord(remaps = remaps)
        assertEquals(record, ProfileCodec.decode(ProfileCodec.encode(record)))
    }
}
