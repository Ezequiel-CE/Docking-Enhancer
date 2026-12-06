package com.odininputmirror.domain.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ResolveGamepadProfileTest {
    private val target = Layout(keys = setOf(0x130, 0x131, 0x133, 0x134), axes = setOf(0, 1, 2, 5, 9, 10, 16, 17))
    private val real = Layout(keys = setOf(0x130, 0x131, 0x132, 0x133, 0x134), axes = setOf(0, 1, 3, 4, 16, 17))
    private val other = Layout(keys = setOf(0x130), axes = setOf(0, 1))
    private val dbMapping = SdlMapping.parseFields(listOf("a:b1", "b:b0"))
    private val userMapping = SdlMapping.parseFields(listOf("a:b2"))
    private val database = { "8BitDo" to dbMapping }
    private val noDatabase = { null }

    @Test
    fun firmwareTwinWinsOverUserAndDb() {
        val resolved = resolveGamepadProfile(
            read = target, real = real, target = target,
            users = listOf(UserProfile(userMapping, target)),
            database = { error("database must not be consulted") },
        )
        assertSame(ProfileSource.Firmware, resolved.source)
        assertNull(resolved.mapping)
    }

    @Test
    fun userProfileForThisLayout() {
        val resolved = resolveGamepadProfile(real, real, target, listOf(UserProfile(userMapping, other), UserProfile(userMapping, real)), database)
        assertSame(ProfileSource.User, resolved.source)
        assertEquals(userMapping, resolved.mapping)
        assertEquals(real, resolved.layout)
    }

    @Test
    fun profileCapturedBeforeRepublishIsStale() {
        // Captured on the real pad; now the console republishes it as a third layout.
        val stale = resolveGamepadProfile(other, real, target, listOf(UserProfile(userMapping, real)), database)
        assertSame(ProfileSource.StaleUser, stale.source)
        assertNull(stale.mapping)
        // ... and as a template twin: the firmware translates, nothing is applied twice.
        val firmware = resolveGamepadProfile(target, real, target, listOf(UserProfile(userMapping, real)), database)
        assertSame(ProfileSource.Firmware, firmware.source)
    }

    @Test
    fun databaseWhenTheReadNodeIsTheRealLayout() {
        val resolved = resolveGamepadProfile(real, real, target, emptyList(), database)
        assertEquals(ProfileSource.Database("8BitDo"), resolved.source)
        assertEquals(dbMapping, resolved.mapping)
    }

    @Test
    fun databaseHitOnAnotherLayoutIsNotApplied() {
        val resolved = resolveGamepadProfile(other, real, target, emptyList(), database)
        assertSame(ProfileSource.UnrecognisedLayout, resolved.source)
        assertNull(resolved.mapping)
    }

    @Test
    fun databaseHitWithUnreadableRealPadIsNotApplied() {
        assertSame(ProfileSource.UnrecognisedLayout, resolveGamepadProfile(real, null, target, emptyList(), database).source)
    }

    @Test
    fun nothingKnown() {
        assertSame(ProfileSource.Unknown, resolveGamepadProfile(real, real, target, emptyList(), noDatabase).source)
    }

    @Test
    fun aProfileForAnotherConnectionFallsBackToTheDatabase() {
        // Mapped over Bluetooth (layout `other`), now on USB where the database entry fits.
        val resolved = resolveGamepadProfile(real, real, target, listOf(UserProfile(userMapping, other)), database)
        assertEquals(ProfileSource.Database("8BitDo"), resolved.source)
        assertEquals(dbMapping, resolved.mapping)
    }
}
