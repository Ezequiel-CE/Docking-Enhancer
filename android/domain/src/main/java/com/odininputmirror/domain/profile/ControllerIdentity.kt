package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.MappingKey

/**
 * Who the REAL external controller is, as its `/proc/bus/input/devices` entry says: what SDL builds a
 * joystick GUID from, and therefore what a GameControllerDB entry is matched against.
 */
data class ControllerIdentity(
    val bus: Int,
    val vendor: Int,
    val product: Int,
    val version: Int,
    val name: String,
) {
    val key: MappingKey get() = MappingKey.of(vendor, product)

    /**
     * The GUID as SDL lays it out on Linux: little-endian u16s for bus, name CRC, vendor, 0, product,
     * 0, version, 0. Zeroing the CRC or the version gives the looser forms SDL falls back to.
     */
    fun sdlGuid(withCrc: Boolean = true, withVersion: Boolean = true): String = listOf(
        bus,
        if (withCrc) crc16(name) else 0,
        vendor, 0,
        product, 0,
        if (withVersion) version else 0, 0,
    ).joinToString("") { word -> String.format("%02x%02x", word and 0xff, (word shr 8) and 0xff) }

    companion object {
        /** SDL_crc16 over the name's UTF-8 bytes: CRC-16/ARC (reflected poly 0xA001, init 0). */
        fun crc16(name: String): Int {
            var crc = 0
            for (byte in name.toByteArray(Charsets.UTF_8)) {
                crc = crc xor (byte.toInt() and 0xff)
                repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
            }
            return crc and 0xffff
        }
    }
}
