package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.GamepadRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SdlMappingTest {
    private fun parse(line: String) = SdlMapping.parseFields(line.split(','))

    @Test
    fun parsesAndFormatsRoundTrip() {
        val mapping = parse("righttrigger:+a5,lefty:a1~,leftx:a0,dpup:h0.1,b:b1,a:b0")
        assertEquals("a:b0,b:b1,dpup:h0.1,leftx:a0,lefty:a1~,righttrigger:+a5", mapping.format())
        assertEquals(mapping, parse(mapping.format()))
    }

    @Test
    fun ignoresPlatformAndUnknownFields() {
        val mapping = parse("a:b0,guide:b8,misc1:b9,platform:Linux,crc:1234,hint:!SDL_X:=1,,junk")
        assertEquals(mapOf(GamepadRole.A to SdlSource.Button(0)), mapping.entries)
    }

    @Test
    fun resolveWalksCapabilities() {
        // Index 2 is the THIRD declared button: 0x132 is not declared, so b2 is 0x133.
        val layout = Layout(keys = setOf(0x130, 0x131, 0x133), axes = emptySet())
        val sources = parse("a:b0,x:b2,y:b3").resolve(layout)
        assertEquals(ControlRef.button(0x130), sources[GamepadRole.A])
        assertEquals(ControlRef.button(0x133), sources[GamepadRole.X])
        // Out of range: dropped, not guessed.
        assertNull(sources[GamepadRole.Y])
    }

    @Test
    fun resolveHalfAndInverted() {
        // Hat range skipped, so a4/a5 are 0x09/0x0a even though the hat sits before them.
        val layout = Layout(keys = emptySet(), axes = setOf(0x00, 0x01, 0x02, 0x05, 0x09, 0x0a, 0x10, 0x11))
        val sources = parse("lefty:a1~,leftx:a0,righttrigger:a5,lefttrigger:-a4,dpup:h0.1,dpright:h0.2").resolve(layout)
        assertEquals(ControlRef.axis(0x01, -1), sources[GamepadRole.LEFTY])
        assertEquals(ControlRef.axis(0x00, 1), sources[GamepadRole.LEFTX])
        assertEquals(ControlRef.half(0x0a, 1), sources[GamepadRole.RIGHTTRIGGER])
        assertEquals(ControlRef.half(0x09, -1), sources[GamepadRole.LEFTTRIGGER])
        assertEquals(ControlRef.half(0x11, -1), sources[GamepadRole.DPUP])
        assertEquals(ControlRef.half(0x10, 1), sources[GamepadRole.DPRIGHT])
    }

    @Test
    fun indexOfIsInverseOfWalk() {
        val keys = setOf(0x130, 0x131, 0x133, 0x134, 0x136, 0x137, 0x13a, 0x13b, 0x13c, 0x13d, 0x13e, 0x9e)
        SdlJoystickIndex.buttonCodes(keys).forEachIndexed { index, code ->
            assertEquals(index, SdlJoystickIndex.buttonIndexOf(code, keys))
        }
        val axes = setOf(0x00, 0x01, 0x02, 0x05, 0x09, 0x0a, 0x10, 0x11)
        SdlJoystickIndex.axisCodes(axes).forEachIndexed { index, code ->
            assertEquals(index, SdlJoystickIndex.axisIndexOf(code, axes))
        }
        assertNull(SdlJoystickIndex.buttonIndexOf(0x132, keys))
        assertNull(SdlJoystickIndex.axisIndexOf(0x10, axes))
    }

    @Test
    fun buttonWalkStartsAtGamepadRangeAndWrapsToLowCodes() {
        val keys = setOf(0x130, 0x131, 0x133, 0x134, 0x13a, 0x9e)
        assertEquals(listOf(0x130, 0x131, 0x133, 0x134, 0x13a, 0x9e), SdlJoystickIndex.buttonCodes(keys))
    }

    @Test
    fun axisWalkSkipsTheHatRange() {
        val axes = setOf(0x00, 0x01, 0x02, 0x05, 0x09, 0x0a, 0x10, 0x11)
        assertEquals(listOf(0x00, 0x01, 0x02, 0x05, 0x09, 0x0a), SdlJoystickIndex.axisCodes(axes))
    }
}
