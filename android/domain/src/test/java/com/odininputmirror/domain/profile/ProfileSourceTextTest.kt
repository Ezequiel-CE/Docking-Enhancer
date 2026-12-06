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
}
