package com.odininputmirror.data

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SdlMapping
import com.odininputmirror.domain.profile.Shortcut
import com.odininputmirror.domain.profile.SideButton
import com.odininputmirror.domain.profile.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileCodecTest {
    @Test
    fun roundTrip() {
        val record = ProfileRecord(
            users = listOf(
                UserProfile(SdlMapping.parseFields(listOf("a:b1", "lefty:a1~", "dpup:h0.1")), Layout(setOf(0x130, 0x131), setOf(0, 1, 0x10, 0x11))),
                UserProfile(SdlMapping.parseFields(listOf("a:b0")), Layout(setOf(0x130), emptySet())),
            ),
            remaps = Remaps(mapOf(GamepadRole.A to RoleTarget(GamepadRole.B), GamepadRole.DPUP to RoleTarget(GamepadRole.LEFTY, -1))),
        )
        assertEquals(record, ProfileCodec.decode(ProfileCodec.encode(record)))
    }

    @Test
    fun lostCountSurvivesAndAnyNewWorkClearsIt() {
        val record = ProfileRecord(lost = 2)
        assertEquals(record, ProfileCodec.decode(ProfileCodec.encode(record)))
        assertEquals(0, record.withUser(UserProfile(SdlMapping.parseFields(listOf("a:b0")), Layout(setOf(0x130), emptySet()))).lost)
        assertEquals(0, record.withRemaps(Remaps.swapFaceButtons()).lost)
    }

    @Test
    fun whatAnExtraDoesBesidesPressingAButtonSurvivesToo() {
        val uses = SideButton.entries + Shortcut.entries
        val record = ProfileRecord(
            extras = Extras(uses.withIndex().associate { (i, use) -> 0x2c0 + i to use }, setOf(0x2c1, 0x2c2), setOf(0xa7)),
        )
        assertEquals(record, ProfileCodec.decode(ProfileCodec.encode(record)))
        assertEquals(Extras(), ProfileCodec.decode("v1\nextra\t2c4\t!fly\t0\nconfirmed\tx\nhidden\t300").extras)
    }

    @Test
    fun extrasRoundTripAndOldRecordsHaveNone() {
        val record = ProfileRecord(
            remaps = Remaps.swapFaceButtons(),
            extras = Extras(mapOf(0x2c4 to RoleTarget(GamepadRole.LEFTX, -1), 0xa7 to null)),
        )
        assertEquals(record, ProfileCodec.decode(ProfileCodec.encode(record)))
        assertEquals(Extras(), ProfileCodec.decode("v1\nremap\ta\tb\t0").extras)
        // Neither a number no button has nor a role nobody knows.
        assertEquals(Extras(), ProfileCodec.decode("v1\nextra\t300\ta\t0\nextra\t2c4\tnope\t0").extras)
    }

    @Test
    fun garbageDecodesToEmpty() {
        assertEquals(ProfileRecord(), ProfileCodec.decode("not a record"))
        assertEquals(ProfileRecord(), ProfileCodec.decode(null))
    }

    @Test
    fun replacingAUserProfileKeepsOtherLayouts() {
        val usb = Layout(setOf(0x130), emptySet())
        val bt = Layout(setOf(0x131), emptySet())
        val record = ProfileRecord(users = listOf(UserProfile(SdlMapping.parseFields(listOf("a:b0")), usb)))
            .withUser(UserProfile(SdlMapping.parseFields(listOf("b:b0")), bt))
            .withUser(UserProfile(SdlMapping.parseFields(listOf("x:b0")), usb))
        assertEquals(2, record.users.size)
        assertEquals("x:b0", record.users.first { it.fingerprint == usb }.mapping.format())
    }
}
