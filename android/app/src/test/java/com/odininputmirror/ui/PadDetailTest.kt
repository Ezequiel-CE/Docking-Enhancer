package com.odininputmirror.ui

import com.odininputmirror.domain.model.PadBattery
import org.junit.Assert.assertEquals
import org.junit.Test

class PadDetailTest {
    @Test
    fun `the battery follows the connection when the pad says it`() {
        assertEquals("Bluetooth · 62%", padDetail("Bluetooth", PadBattery(62, charging = false)))
        assertEquals("USB", padDetail("USB", null))
    }
}
