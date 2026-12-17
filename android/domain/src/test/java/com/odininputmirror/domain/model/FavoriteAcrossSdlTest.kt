package com.odininputmirror.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Favourites saved from the kernel's list must still find their pad once SDL lists it.
class FavoriteAcrossSdlTest {
    private fun pad(path: String, stableId: String) =
        ControllerDevice(name = "Pad", path = path, guid = path, controllerNumber = 0, stableId = stableId)

    @Test
    fun aFavouriteSavedByUsbPortStillMatches() {
        val sdl = pad("sdl:1-1.2.1:1.0#0", "045e:028e/port/1-1.2.1:1.0")
        assertTrue(sdl.isFavorite("045e:028e/usb/1-1.2.1"))
        // Another port, or another model on that port, is another pad.
        assertFalse(sdl.isFavorite("045e:028e/usb/1-1.2.2"))
        assertFalse(sdl.isFavorite("2dc8:310a/usb/1-1.2.1"))
        // And the other way round: a favourite saved from SDL's list finds the usb: entry.
        assertTrue(pad("usb:001:007:0", "045e:028e/usb/1-1.2.1").isFavorite("045e:028e/port/1-1.2.1:1.0"))
    }

    @Test
    fun aFavouriteSavedBySerialMatchesTheSdlSerial() {
        // The kernel lowercases a MAC with colons; SDL reports it as the pad does.
        assertTrue(pad("sdl:/dev/hidraw2#0", "054c:09cc/sn/8C-41-F2-0C-05-F0").isFavorite("uniq/8c:41:f2:0c:05:f0"))
        assertTrue(pad("sdl:1-1.2.3:1.0#0", "2dc8:310a/sn/E4AA8FA3BA").isFavorite("uniq/e4aa8fa3ba"))
        assertTrue(pad("/dev/input/event9", "uniq/e4aa8fa3ba").isFavorite("2dc8:310a/sn/E4AA8FA3BA"))
        assertFalse(pad("sdl:1-1.2.3:1.0#0", "2dc8:310a/sn/E4AA8FA3BB").isFavorite("uniq/e4aa8fa3ba"))
    }

    @Test
    fun twoSamePadsKeepTheirOwnFavourite() {
        val slot0 = pad("sdl:1-1.2.1:1.0#0", "057e:0337/port/1-1.2.1:1.0")
        val slot1 = pad("sdl:1-1.2.1:1.0#1", "057e:0337/port/1-1.2.1:1.0#1")
        val devices = listOf(slot0, slot1)

        assertEquals(slot1, devices.selectExternalController(local = null, manualGuid = null, favoriteId = slot1.stableId))
        assertEquals(slot0, devices.selectExternalController(local = null, manualGuid = null, favoriteId = slot0.stableId))
        assertFalse(slot0.isFavorite("057e:0337/port/1-1.2.1:1.0#1"))

        val left = pad("sdl:1-1.2.1:1.0#0", "045e:028e/port/1-1.2.1:1.0")
        val right = pad("sdl:1-1.2.2:1.0#0", "045e:028e/port/1-1.2.2:1.0")
        assertEquals(right, listOf(left, right).selectExternalController(local = null, manualGuid = null, favoriteId = "045e:028e/usb/1-1.2.2"))
    }
}
