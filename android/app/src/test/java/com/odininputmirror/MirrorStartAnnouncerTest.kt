package com.odininputmirror

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorStartAnnouncerTest {

    private fun announcer() = MirrorStartAnnouncer(confirmAfterMs = CONFIRM_MS, cooldownMs = COOLDOWN_MS)

    @Test
    fun `a mirror found running without a launch is not announced`() {
        assertFalse(announcer().shouldAnnounce(now = 10_000L, mirrorRunning = true))
    }

    @Test
    fun `a confirmed launch is announced exactly once`() {
        val announcer = announcer()
        announcer.onLaunch(now = 0L, delivered = true)

        assertTrue(announcer.shouldAnnounce(now = CONFIRM_MS, mirrorRunning = true))
        assertFalse(announcer.shouldAnnounce(now = CONFIRM_MS + 2_500L, mirrorRunning = true))
    }

    @Test
    fun `the start grace is not taken as proof the daemon is alive`() {
        val announcer = announcer()
        announcer.onLaunch(now = 0L, delivered = true)

        assertFalse(announcer.shouldAnnounce(now = CONFIRM_MS - 1L, mirrorRunning = true))
        assertTrue(announcer.shouldAnnounce(now = CONFIRM_MS, mirrorRunning = true))
    }

    @Test
    fun `a daemon that died on arrival announces once for the retry that held`() {
        val announcer = announcer()
        announcer.onLaunch(now = 0L, delivered = true)
        assertFalse(announcer.shouldAnnounce(now = CONFIRM_MS, mirrorRunning = false))

        announcer.onLaunch(now = 2_000L, delivered = true)
        assertTrue(announcer.shouldAnnounce(now = 2_000L + CONFIRM_MS, mirrorRunning = true))
    }

    @Test
    fun `an undelivered launch arms nothing`() {
        val announcer = announcer()
        announcer.onLaunch(now = 0L, delivered = false)

        assertFalse(announcer.shouldAnnounce(now = CONFIRM_MS, mirrorRunning = true))
    }

    @Test
    fun `a flapping dock is announced at most once per cooldown`() {
        val announcer = announcer()
        announcer.onLaunch(now = 0L, delivered = true)
        assertTrue(announcer.shouldAnnounce(now = CONFIRM_MS, mirrorRunning = true))

        announcer.onLaunch(now = 5_000L, delivered = true)
        assertFalse(announcer.shouldAnnounce(now = 5_000L + CONFIRM_MS, mirrorRunning = true))

        announcer.onLaunch(now = COOLDOWN_MS + 5_000L, delivered = true)
        assertTrue(announcer.shouldAnnounce(now = COOLDOWN_MS + 5_000L + CONFIRM_MS, mirrorRunning = true))
    }

    private companion object {
        const val CONFIRM_MS = 1_800L
        const val COOLDOWN_MS = 30_000L
    }
}
