package com.odininputmirror

import com.odininputmirror.domain.model.PadBattery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatteryWatchTest {
    private val watch = BatteryWatch()
    private var now = 1_000_000L

    /** Holds a level for well past the confirmation time, a tick at a time; every warning it caused. */
    private fun hold(percent: Int, charging: Boolean = false, pad: String? = "pad-a", ticks: Int = 11): List<Int> =
        (1..ticks).mapNotNull {
            now += 2_500L
            watch.next(now, running = true, padId = pad, battery = PadBattery(percent, charging))
        }

    @Test
    fun `each level is announced once on the way down`() {
        assertEquals(emptyList<Int>(), hold(60))
        assertEquals(emptyList<Int>(), hold(21))
        assertEquals(listOf(20), hold(20))
        assertEquals(emptyList<Int>(), hold(15))
        assertEquals(listOf(10), hold(10))
        assertEquals(emptyList<Int>(), hold(5))
    }

    // A pad that counts in tens goes from 25 to 15: the warning says what the screen says.
    @Test
    fun `the warning carries the charge read, not the level it crossed`() {
        assertEquals(emptyList<Int>(), hold(25))
        assertEquals(listOf(15), hold(15))
        assertEquals(listOf(5), hold(5))
    }

    @Test
    fun `starting below ten warns once`() {
        assertEquals(listOf(8), hold(8))
        assertEquals(emptyList<Int>(), hold(15))
    }

    @Test
    fun `a level that wobbles is not announced again`() {
        assertEquals(listOf(20), hold(20))
        hold(25)
        assertEquals(emptyList<Int>(), hold(19))
    }

    // Five minutes at each level: long enough to have been read more than once.
    @Test
    fun `a pad charged while playing warns again when it runs down again`() {
        assertEquals(listOf(20), hold(20))
        assertEquals(listOf(10), hold(10))
        assertEquals(emptyList<Int>(), hold(15, charging = true, ticks = 120))
        assertEquals(emptyList<Int>(), hold(80, charging = true, ticks = 120))
        assertEquals(emptyList<Int>(), hold(60, ticks = 120))
        assertEquals(listOf(20), hold(20, ticks = 120))
        assertEquals(listOf(10), hold(10, ticks = 120))
    }

    @Test
    fun `plugging in for a moment is not a recharge`() {
        assertEquals(listOf(10), hold(10))
        assertEquals(emptyList<Int>(), hold(12, charging = true, ticks = 120))
        assertEquals(emptyList<Int>(), hold(10, ticks = 120))
    }

    @Test
    fun `going back and forth at the limit is not a recharge`() {
        assertEquals(listOf(20), hold(20))
        repeat(5) {
            assertEquals(emptyList<Int>(), hold(25, ticks = 120))
            assertEquals(emptyList<Int>(), hold(20, ticks = 120))
        }
    }

    // The daemon reads once a minute, so a wrong reading stays that long.
    @Test
    fun `a wrong high reading is not a recharge`() {
        assertEquals(listOf(8), hold(8))
        assertEquals(emptyList<Int>(), hold(100, ticks = 26))
        assertEquals(emptyList<Int>(), hold(8))
    }

    @Test
    fun `charged under one of its names, it warns once under the other`() {
        assertEquals(listOf(8), hold(8, pad = "uniq/aa:bb:cc:00:11:22"))
        hold(90, charging = true, pad = "054c:09cc/sn/AA-BB-CC-00-11-22", ticks = 120)
        assertEquals(listOf(8), hold(8, pad = "uniq/aa:bb:cc:00:11:22"))
        assertEquals(emptyList<Int>(), hold(8, pad = "054c:09cc/sn/AA-BB-CC-00-11-22"))
    }

    @Test
    fun `nothing is said while charging`() {
        assertEquals(emptyList<Int>(), hold(5, charging = true))
        assertEquals(listOf(5), hold(5))
    }

    @Test
    fun `a single low reading is not believed`() {
        assertEquals(emptyList<Int>(), hold(60))
        assertNull(watch.next(now + 2_500, true, "pad-a", PadBattery(5, false)))
        assertNull(watch.next(now + 7_500, true, "pad-a", PadBattery(5, false)))
        assertNull(watch.next(now + 10_000, true, "pad-a", PadBattery(60, false)))
        assertNull(watch.next(now + 20_000, true, "pad-a", PadBattery(5, false)))
    }

    // Down to 5 for a moment while already at 18: the lower level needs its own confirmation.
    @Test
    fun `each level is confirmed on its own`() {
        assertEquals(listOf(18), hold(18))
        assertNull(watch.next(now + 2_500, true, "pad-a", PadBattery(5, false)))
        assertNull(watch.next(now + 5_000, true, "pad-a", PadBattery(18, false)))
    }

    @Test
    fun `a pad that does not say, or an older daemon, is silent`() {
        repeat(10) {
            now += 2_500
            assertNull(watch.next(now, running = true, padId = "pad-a", battery = null))
        }
    }

    // The heartbeat is unreadable for a tick or two around a daemon restart.
    @Test
    fun `a daemon restarted under a running mirror repeats nothing`() {
        assertEquals(listOf(18), hold(18))
        now += 2_500
        assertNull(watch.next(now, running = true, padId = "pad-a", battery = null))
        assertEquals(emptyList<Int>(), hold(18))
    }

    @Test
    fun `a new mirror session warns again`() {
        assertEquals(listOf(8), hold(8))
        now += 2_500
        assertNull(watch.next(now, running = false, padId = null, battery = null))
        assertEquals(listOf(8), hold(8))
    }

    @Test
    fun `another pad is another session`() {
        assertEquals(listOf(8), hold(8, pad = "pad-a"))
        // Not listed for a moment is not another pad.
        assertEquals(emptyList<Int>(), hold(8, pad = null))
        assertEquals(emptyList<Int>(), hold(8, pad = "pad-a"))
        assertEquals(listOf(8), hold(8, pad = "pad-b"))
    }

    // The kernel's list has a pad first and SDL's a little later: the mirror moves over, same pad.
    @Test
    fun `the same pad under its other name is not another session`() {
        assertEquals(listOf(8), hold(8, pad = "uniq/aa:bb:cc:00:11:22"))
        assertEquals(emptyList<Int>(), hold(8, pad = "054c:09cc/sn/AA-BB-CC-00-11-22"))
        assertEquals(listOf(8), hold(8, pad = "054c:09cc/sn/AA-BB-CC-00-11-23"))
        assertEquals(listOf(8), hold(8, pad = "2dc8:3106/usb/1-1.2"))
        assertEquals(emptyList<Int>(), hold(8, pad = "2dc8:3106/port/1-1.2:1.0"))
    }
}
