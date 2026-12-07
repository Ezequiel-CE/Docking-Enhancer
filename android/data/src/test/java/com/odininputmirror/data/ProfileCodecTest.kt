package com.odininputmirror.data

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SdlMapping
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

    private val gcUser = UserProfile(SdlMapping.parseFields(listOf("a:b2")), Layout(setOf(0x130, 0x131, 0x132), emptySet()))

    @Test
    fun savedProfilesRoundTrip() {
        val record = ProfileRecord(remaps = Remaps.swapFaceButtons())
            .saveAs("GameCube")
            .withUser(gcUser)
            .saveAs("Wii")
        assertEquals(record, ProfileCodec.decode(ProfileCodec.encode(record)))
        assertEquals(listOf("GameCube", "Wii"), record.saved.map { it.name })
        assertEquals("Wii", record.active)
    }

    @Test
    fun usingAProfilePutsItInForceAndDefaultClearsWhatIsInForceOnly() {
        val record = ProfileRecord(remaps = Remaps.swapFaceButtons()).saveAs("GameCube")
        val default = record.use(null)
        assertEquals(Remaps(), default.remaps)
        assertEquals(null, default.active)
        assertEquals(listOf("GameCube"), default.saved.map { it.name })
        val back = default.use("GameCube")
        assertEquals(Remaps.swapFaceButtons(), back.remaps)
        assertEquals("GameCube", back.active)
    }

    @Test
    fun changesWhileAProfileIsActiveAreKeptInIt() {
        val record = ProfileRecord().saveAs("GameCube").withRemaps(Remaps.dpadAsLeftStick()).withUser(gcUser)
        val kept = record.use(null).use("GameCube")
        assertEquals(Remaps.dpadAsLeftStick(), kept.remaps)
        assertEquals(listOf(gcUser), kept.users)
    }

    @Test
    fun deletingTheActiveProfileGoesBackToDefault() {
        val record = ProfileRecord(remaps = Remaps.swapFaceButtons()).saveAs("GameCube").delete("GameCube")
        assertEquals(emptyList<String>(), record.saved.map { it.name })
        assertEquals(null, record.active)
        assertEquals(Remaps(), record.remaps)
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
