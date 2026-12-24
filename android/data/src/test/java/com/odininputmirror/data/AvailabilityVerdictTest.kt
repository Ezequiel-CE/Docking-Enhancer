package com.odininputmirror.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvailabilityVerdictTest {
    private var now = 1_000L
    private var answers = false
    private var probes = 0
    private val verdict = AvailabilityVerdict(retryAfterMs = 5_000L, clock = { now })
    private fun ask() = verdict.get { probes++; answers }

    @Test
    fun aYesIsKept() {
        answers = true
        assertTrue(ask())
        now += 1_000_000L
        assertTrue(ask())
        assertEquals(1, probes)
    }

    // The service may only be starting (right after boot) or busy: a no holds for a while, not for good.
    @Test
    fun aNoIsAskedAgainLater() {
        assertFalse(ask())
        now += 4_999L
        assertFalse(ask())
        assertEquals(1, probes)
        answers = true
        now += 1L
        assertTrue(ask())
    }

    @Test
    fun forgettingAsksAtOnce() {
        assertFalse(ask())
        answers = true
        verdict.forget()
        assertTrue(ask())
    }
}
