package com.odininputmirror.domain.profile

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileSourceTextTest {
    @Test
    fun cardLines() {
        assertEquals("Translated by the console", describeProfileSource(ProfileSource.Firmware))
        assertEquals("Your profile", describeProfileSource(ProfileSource.User))
        assertEquals("Database: 8BitDo Ultimate", describeProfileSource(ProfileSource.Database("8BitDo Ultimate")))
        assertEquals("Your profile was made for another layout — map again", describeProfileSource(ProfileSource.StaleUser))
        assertEquals("Unrecognised layout — map it", describeProfileSource(ProfileSource.UnrecognisedLayout))
        assertEquals("Unknown controller — map it", describeProfileSource(ProfileSource.Unknown))
    }

    @Test
    fun onlyAProfileInForceOrARemapCountsAsCustom() {
        val swap = Remaps.swapFaceButtons()
        assertEquals(true, isCustomized(ProfileSource.User, Remaps()))
        assertEquals(true, isCustomized(ProfileSource.Firmware, swap))
        // A saved profile that cannot apply here is not what the pad is doing: no CUSTOM badge.
        assertEquals(false, isCustomized(ProfileSource.Firmware, Remaps()))
        assertEquals(false, isCustomized(ProfileSource.StaleUser, Remaps()))
        assertEquals(false, isCustomized(null, Remaps()))
    }

    @Test
    fun aFirmwareTranslatedPadCannotTakeAProfile() {
        assertEquals(false, acceptsProfiles(ProfileSource.Firmware))
        assertEquals(true, acceptsProfiles(ProfileSource.Database("x")))
        assertEquals(true, acceptsProfiles(null))
    }

    @Test
    fun sdlPadShowsTheLayoutHint() {
        assertEquals("Uses SDL's layout. Change a button to override it.", describeProfileSource(ProfileSource.Sdl))
    }
}
