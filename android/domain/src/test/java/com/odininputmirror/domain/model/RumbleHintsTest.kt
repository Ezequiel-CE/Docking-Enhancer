package com.odininputmirror.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RumbleHintsTest {
    @Test
    fun gamesirHint() {
        for (product in listOf(0x1093, 0x1094)) {
            val hint = RumbleHints.hintFor(0x3537, product)
            assertTrue(hint!!.contains("Home + B"))
        }
    }

    @Test
    fun eightBitDoHintPointsAtTheDongle() {
        for (product in listOf(0x301c, 0x301b)) {
            assertEquals(
                "For rumble, use its 2.4G dongle in X-input mode: hold X while turning it on.",
                RumbleHints.hintFor(0x2dc8, product),
            )
        }
    }

    @Test
    fun unknownPadHasNoHint() {
        assertNull(RumbleHints.hintFor(0x054c, 0x09cc))
    }

    @Test
    fun hintReadsTheRealPadsKey() {
        assertEquals(RumbleHints.hintFor(0x3537, 0x1093), RumbleHints.hintFor(MappingKey.of(0x3537, 0x1093)))
        assertNull(RumbleHints.hintFor(null))
    }
}
