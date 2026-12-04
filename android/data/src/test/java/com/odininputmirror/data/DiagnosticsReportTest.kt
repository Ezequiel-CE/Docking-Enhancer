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
}
