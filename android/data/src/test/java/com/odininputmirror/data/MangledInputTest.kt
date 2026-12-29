package com.odininputmirror.data

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What is stored, and what the daemon and the kernel write, mangled at random: a reader may give up on a
 * line, never throw. The number in a failure is the seed that replays it.
 */
class MangledInputTest {
    private val repository = AndroidInputDeviceRepository(pathExists = { true })

    @Test
    fun storedProfilesNeverThrowAndSettle() = mangled(
        "v1\nuser\ta:b1,b:b0,leftx:a0,dpup:h0.1\t130,131\t0,1,10,11\nremap\ta\tb\t0\nlost\t2\nextra\t2c4\ta\t0\n" +
            "extra\t2c6\t=L4\t0\nextra\t2c8\t!HOME\t0\nconfirmed\t2c4,2c6\nhidden\t2c5",
    ) { text ->
        val once = ProfileCodec.encode(ProfileCodec.decode(text))
        assertEquals(once, ProfileCodec.encode(ProfileCodec.decode(once)))
    }

    @Test
    fun storedMappingsNeverThrow() = mangled("m 0 304 0 0 305 0\nm 2 2 1 0 311 0\nm 1 0 1 1 3 -1") { text ->
        parseMapping(text).bindings.forEach { assertTrue(it.source.code >= 0 && it.target.code >= 0) }
    }

    @Test
    fun storedCombosAreAlwaysUsable() = mangled("314,315") { text ->
        comboTriggersFromPrefs { text }.killApp.codes.let { assertTrue("$it", it.size == 2) }
    }

    @Test
    fun theDaemonsFilesNeverThrow() = mangled(
        "1234\ngeneration 7\nrumble ok\nstate running\nbattery 62 charging\nextras 708 710\n" +
            "pad\tsdl:/dev/hidraw0#0\t054c:09cc\t0300\tserial\tps4\t1\t/sys\tname\nstick 0 1 1 -1\nchord 314 315\nout 1 304 1\nrange 0 0 255 128",
    ) { text ->
        parseHeartbeat(text.lines()).battery?.let { assertTrue(it.percent in 0..100) }
        text.lines().forEach { parseCaptureLine(it); parseSdlPadLine(it) }
    }

    @Test
    fun theKernelsListNeverThrows() = mangled(
        "I: Bus=0003 Vendor=2020 Product=0112 Version=0000\nN: Name=\"Xbox Wireless Controller\"\nP: Phys=usb-1/input0\n" +
            "S: Sysfs=/devices/virtual/input/input55\nU: Uniq=\nH: Handlers=event7 js0\nB: KEY=7fdb000000000000 0 0 0 0\nB: ABS=3003f",
        "1-1.2:1.0|1|5|045e|028e|0|xpad|Controller",
    ) { text ->
        repository.parseProcInputBlock(text)
        repository.parseUsbXInputScan(text)
        DiagnosticsReport.maskAddresses(text)
    }

    private fun mangled(vararg good: String, check: (String) -> Unit) {
        for (seed in 1L..3000L) {
            val dice = Random(seed)
            val text = StringBuilder(good[dice.nextInt(good.size)])
            repeat(dice.nextInt(8)) {
                val at = dice.nextInt(text.length + 1)
                text.delete(at, minOf(text.length, at + if (dice.nextBoolean()) dice.nextInt(12) else 0))
                text.insert(at, PIECES[dice.nextInt(PIECES.size)].repeat(if (dice.nextInt(30) == 0) 300 else 1))
            }
            if (dice.nextInt(6) == 0) text.setLength(dice.nextInt(text.length + 1))
            runCatching { check(text.toString()) }.onFailure { throw AssertionError("seed $seed: $text", it) }
        }
    }

    private companion object {
        val PIECES = listOf(
            "", "0", "-1", "99999999999999999999", "2147483648", "ffffffffff", "\n", "\t", " ", ",", ":", "|", "=", "\"", "'",
            "\\", "$", "#", "%s", "\u0000", "\uD83C", "ñ", "!", "-", "+", "~", ".", "h0.", "v1\n", "m ", "I: Bus=", "Uniq=",
        )
    }
}
