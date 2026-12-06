package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.MappingKey
import org.junit.Assert.assertEquals
import org.junit.Test

class ControllerIdentityTest {
    private val ultimate = ControllerIdentity(bus = 3, vendor = 0x2dc8, product = 0x3106, version = 0x0111, name = "8BitDo Ultimate 2C")

    @Test
    fun guidMatchesSdlLayout() {
        assertEquals("03000000c82d00000631000011010000", ultimate.sdlGuid(withCrc = false))
        assertEquals("03000000c82d00000631000000000000", ultimate.sdlGuid(withCrc = false, withVersion = false))
    }

    @Test
    fun guidCarriesNameCrcLittleEndian() {
        val crc = ControllerIdentity.crc16(ultimate.name)
        val expected = String.format("0300%02x%02xc82d00000631000011010000", crc and 0xff, crc shr 8)
        assertEquals(expected, ultimate.sdlGuid())
    }

    @Test
    fun crc16KnownVector() {
        // CRC-16/ARC check value, which is what SDL_crc16 computes.
        assertEquals(0xBB3D, ControllerIdentity.crc16("123456789"))
    }

    @Test
    fun keyIsVendorProduct() {
        assertEquals(MappingKey("2dc8:3106"), ultimate.key)
    }
}
