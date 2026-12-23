package com.odininputmirror.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class PadFamilyTest {
    @Test
    fun followsTheModeSdlReports() {
        assertEquals(PadFamily.PLAYSTATION, PadFamily.of("ps4", "3537:1001"))
        assertEquals(PadFamily.NINTENDO, PadFamily.of("switchpro", "057e:2009"))
        assertEquals(PadFamily.XBOX, PadFamily.of("xbox360", "2dc8:310a"))
    }

    @Test
    fun fallsBackToTheVendorAndThenToXbox() {
        assertEquals(PadFamily.PLAYSTATION, PadFamily.of(null, "054c:09cc"))
        assertEquals(PadFamily.NINTENDO, PadFamily.of("standard", "057e:2017"))
        assertEquals(PadFamily.XBOX, PadFamily.of("gamecube", "0079:1846"))
        assertEquals(PadFamily.XBOX, PadFamily.of(null, null))
    }
}
