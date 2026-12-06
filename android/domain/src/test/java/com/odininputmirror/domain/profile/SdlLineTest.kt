package com.odininputmirror.domain.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SdlLineTest {
    private val id = ControllerIdentity(3, 0x2dc8, 0x3106, 0x0110, "8BitDo Ultimate")
    private val mapping = SdlMapping.parseFields(listOf("a:b1", "b:b0", "leftx:a0", "dpup:h0.1"))

    @Test
    fun exportImportRoundTrip() {
        val line = exportLine(id, mapping)
        assertEquals("${id.sdlGuid()},8BitDo Ultimate,a:b1,b:b0,dpup:h0.1,leftx:a0,platform:Linux,", line)
        assertEquals(mapping, importLine(line))
    }

    @Test
    fun importRejectsOtherPlatformsAndJunk() {
        assertNull(importLine("${id.sdlGuid()},Pad,a:b0,platform:Android,"))
        assertNull(importLine("hello"))
        assertNull(importLine("${id.sdlGuid()},Pad,platform:Linux,"))
    }

    @Test
    fun importAcceptsALineWithoutPlatformAndSurroundingSpace() {
        assertEquals("a:b0", importLine("  ${id.sdlGuid()},Pad,a:b0\n")!!.format())
    }

    @Test
    fun exportStripsCommasFromTheName() {
        val line = exportLine(id.copy(name = "Pad, Pro"), mapping)
        assertEquals("Pad Pro", line.split(',')[1])
    }
}
