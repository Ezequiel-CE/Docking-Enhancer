package com.odininputmirror.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticsReportTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun masksMacAddressesButKeepsTheVendorPrefix() {
        val masked = DiagnosticsReport.maskAddresses("U: Uniq=e4:17:d8:12:34:56\nP: Phys=AA:BB:CC:01:02:03")

        assertFalse(masked.contains("12:34:56"))
        assertFalse(masked.contains("01:02:03"))
        assertTrue(masked.contains("Uniq=e4:17:d8:#"))
        assertTrue(masked.contains("Phys=AA:BB:CC:#"))
    }

    @Test
    fun theSameAddressMasksTheSameWayWhateverItsCase() {
        val masked = DiagnosticsReport.maskAddresses("e4:17:d8:12:34:56 E4:17:D8:12:34:56 e4:17:d8:12:34:57")
            .split(" ")

        assertEquals(masked[0].substringAfter('#'), masked[1].substringAfter('#'))
        assertTrue(masked[0].substringAfter('#') != masked[2].substringAfter('#'))
    }

    @Test
    fun leavesTextWithoutAddressesAlone() {
        val text = "I: Bus=0003 Vendor=2020 Product=0111 Version=0110\nB: KEY=7fdb000000000000 0 0 0 0"

        assertEquals(text, DiagnosticsReport.maskAddresses(text))
    }

    @Test
    fun appLogKeepsLinesAndForgetsThemOnClear() {
        AppLog.init(temp.newFolder("logs"))
        AppLog.i("Test", "first line")
        AppLog.w("Test", "second line", IllegalStateException("boom"))

        val text = AppLog.read()
        assertTrue(text.contains("I Test: first line"))
        assertTrue(text.contains("W Test: second line [IllegalStateException: boom]"))

        AppLog.clear()
        assertEquals("", AppLog.read())
    }

    // A USB serial names one pad as surely as a Bluetooth address does.
    @Test
    fun masksSerialsWhereverTheyAppear() {
        val masked = DiagnosticsReport.maskAddresses(
            "U: Uniq=E4AA8FA3BA\nid=2dc8:310a/sn/e4aa8fa3ba\nid=054c:09cc/sn/8c-41-f2-0c-05-f0\n" +
                "favoriteExternalId=uniq/e4aa8fa3ba, x\npad\tsdl:1-1#0\tE4AA8FA3BA\txbox",
        )
        assertFalse(masked, masked.contains("e4aa8fa3ba", ignoreCase = true))
        assertFalse(masked, masked.contains("05-f0"))
        // Still the same pad on every line.
        assertEquals(4, Regex("#[0-9a-f]{6}").findAll(masked).map { it.value }.groupingBy { it }.eachCount().values.max())
        assertTrue(masked.contains("2dc8:310a/sn/#"))
    }

    @Test
    fun anEmptyUniqStaysEmpty() {
        val text = "U: Uniq=\nB: PROP=0"
        assertEquals(text, DiagnosticsReport.maskAddresses(text))
    }

    @Test
    fun eachReportHasItsOwnMarks() {
        val text = "Uniq=e4:17:d8:12:34:56 /sn/e4aa8fa3ba"
        assertTrue(DiagnosticsReport.maskAddresses(text) != DiagnosticsReport.maskAddresses(text))
    }

    @Test
    fun masksAnAddressWrittenWithDashes() {
        val masked = DiagnosticsReport.maskAddresses("pad serial 8c-41-f2-0c-05-f0, Uniq=8C:41:F2:0C:05:F0")
        assertFalse(masked, masked.contains("0c-05-f0"))
        assertEquals(1, Regex("#[0-9a-f]{6}").findAll(masked).map { it.value }.toSet().size)
    }

    @Test
    fun masksAllOfASerialWithSpaces() {
        val masked = DiagnosticsReport.maskAddresses("U: Uniq=AB 12 secret\nH: Handlers=event3\nseen AB 12 secret again")
        assertFalse(masked, masked.contains("secret"))
        assertTrue(masked, masked.contains("H: Handlers=event3"))
    }
}
