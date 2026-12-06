package com.odininputmirror.data

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.profile.ControllerIdentity
import com.odininputmirror.domain.profile.SdlSource
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameControllerDbLookupTest {
    private val usb = ControllerIdentity(bus = 3, vendor = 0x2dc8, product = 0x3106, version = 0x0110, name = "8BitDo Ultimate")
    private val bluetooth = usb.copy(bus = 5, version = 0x0001)

    private fun line(guid: String, name: String, a: String, platform: String = "Linux") =
        "$guid,$name,a:$a,b:b1,platform:$platform,"

    @Test
    fun prefersEntryForOwnBus() {
        val db = GameControllerDb(
            sequenceOf(
                line("03000000c82d00000631000010010000", "USB", "b0"),
                line("05000000c82d00000631000000000000", "BT", "b4"),
            ),
        )
        val entry = db.lookup(bluetooth)!!
        assertEquals("BT", entry.name)
        assertEquals(SdlSource.Button(4), entry.mapping.entries[GamepadRole.A])
        assertEquals(DbMatch.NO_VERSION, entry.match)
    }

    @Test
    fun exactBeatsEarlierLooseLine() {
        val db = GameControllerDb(
            sequenceOf(
                line("03000000c82d00000631000000000000", "loose", "b9"),
                line("03000000c82d00000631000010010000", "exact", "b0"),
            ),
        )
        val entry = db.lookup(usb)!!
        assertEquals("exact", entry.name)
        assertEquals(DbMatch.NO_CRC, entry.match)
    }

    @Test
    fun crcInTheLineMustMatchTheName() {
        val crc = ControllerIdentity.crc16(usb.name)
        val withCrc = String.format("0300%02x%02xc82d00000631000010010000", crc and 0xff, crc shr 8)
        val db = GameControllerDb(
            sequenceOf(
                line("0300ffffc82d00000631000010010000", "other name", "b9"),
                line(withCrc, "this name", "b0"),
            ),
        )
        assertEquals(DbMatch.EXACT, db.lookup(usb)!!.match)
        assertEquals("this name", db.lookup(usb)!!.name)
    }

    @Test
    fun fallsBackToVendorProductOnAnyBus() {
        val db = GameControllerDb(sequenceOf(line("03000000c82d00000631000010010000", "USB", "b0")))
        assertEquals(DbMatch.VID_PID_ANY_BUS, db.lookup(bluetooth)!!.match)
    }

    @Test
    fun skipsAndroidEntries() {
        val db = GameControllerDb(sequenceOf(line("03000000c82d00000631000010010000", "android", "b0", platform = "Android")))
        assertNull(db.lookup(usb))
    }

    @Test
    fun bundledFileIsLinuxOnly() {
        val asset = listOf(File("src/main/assets/gamecontrollerdb.txt"), File("/root/work/de/android/data/src/main/assets/gamecontrollerdb.txt"))
            .firstOrNull { it.exists() }
        assertNotNull("bundled database not found", asset)
        val entries = asset!!.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertTrue(entries.isNotEmpty())
        assertTrue(entries.all { "platform:Linux" in it })
    }
}
