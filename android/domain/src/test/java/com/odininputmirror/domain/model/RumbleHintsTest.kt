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
    fun unknownPadHasNoHint() {
        assertNull(RumbleHints.hintFor(0x054c, 0x09cc))
    }

    @Test
    fun hintReadsTheRealPadsKey() {
        assertEquals(RumbleHints.hintFor(0x3537, 0x1093), RumbleHints.hintFor(MappingKey.of(0x3537, 0x1093)))
        assertNull(RumbleHints.hintFor(null))
    }
}
