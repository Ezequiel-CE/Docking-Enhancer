package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.model.odinFallbackTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardedTrackerTest {
    private val tracker = ForwardedTracker(mappingSlots(odinFallbackTraits()))

    @Test
    fun buttonLightsWhileHeld() {
        tracker.feed(EV_KEY, 0x130, 1)
        assertEquals(setOf(SlotIcon.A), tracker.lit())
        tracker.feed(EV_KEY, 0x130, 0)
        assertTrue(tracker.lit().isEmpty())
    }

    @Test
    fun hatLightsItsDirection() {
        tracker.feed(EV_ABS, 0x11, -1)
        assertEquals(setOf(SlotIcon.DPAD_UP), tracker.lit())
        tracker.feed(EV_ABS, 0x11, 0)
        assertTrue(tracker.lit().isEmpty())
    }

    @Test
    fun stickLightsPastAThirdOfTheTravelSeen() {
        tracker.feed(EV_ABS, 0x00, 128)   // rest, first seen
        tracker.feed(EV_ABS, 0x00, 255)   // full right
        assertEquals(setOf(SlotIcon.LEFT_STICK_RIGHT), tracker.lit())
        tracker.feed(EV_ABS, 0x00, 0)     // full left
        assertEquals(setOf(SlotIcon.LEFT_STICK_LEFT), tracker.lit())
        tracker.feed(EV_ABS, 0x00, 130)   // back near rest
        assertTrue(tracker.lit().isEmpty())
    }

    @Test
    fun sticksFollowTheExactPositionOnceTheRangesAreKnown() {
        assertEquals(null, tracker.sticks())
        STICK_AXES.forEach { tracker.range(CaptureResult.AxisRange(it, -32768, 32767, 0)) }
        assertEquals(StickPositions(0f, 0f, 0f, 0f), tracker.sticks())
        tracker.feed(EV_ABS, 0x00, 8192)
        tracker.feed(EV_ABS, 0x01, -32768)
        val sticks = tracker.sticks()!!
        assertEquals(0.25f, sticks.leftX, 0.001f)
        assertEquals(-1f, sticks.leftY, 0.001f)
        assertEquals(setOf(SlotIcon.LEFT_STICK_UP), tracker.lit())
    }

    @Test
    fun anUnevenRangeStillReachesBothEnds() {
        STICK_AXES.forEach { tracker.range(CaptureResult.AxisRange(it, 0, 255, 128)) }
        tracker.feed(EV_ABS, 0x00, 0)
        assertEquals(-1f, tracker.sticks()!!.leftX, 0.001f)
        tracker.feed(EV_ABS, 0x00, 255)
        assertEquals(1f, tracker.sticks()!!.leftX, 0.001f)
    }

    private companion object {
        val STICK_AXES = listOf(0x00, 0x01, 0x02, 0x05)
        const val EV_KEY = 1
        const val EV_ABS = 3
    }
}
