package com.odininputmirror

import com.odininputmirror.MirrorStartAnnouncer.Notice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MirrorStartAnnouncerTest {

    private fun announcer() = MirrorStartAnnouncer(
        confirmAfterMs = CONFIRM_MS,
        offSettleMs = SETTLE_MS,
        minGapMs = GAP_MS,
    )

    /** An announcer that has already said "on" for a launch at time 0. */
    private fun announcedOn() = announcer().also {
        it.onLaunch(now = 0L, delivered = true)
        assertEquals(Notice.On, it.next(now = CONFIRM_MS, mirrorRunning = true))
    }

    @Test
    fun `a mirror found running without a launch is not announced`() {
        assertNull(announcer().next(now = 10_000L, mirrorRunning = true))
    }

    @Test
    fun `a confirmed launch is announced exactly once`() {
        val announcer = announcedOn()

        assertNull(announcer.next(now = CONFIRM_MS + 2_500L, mirrorRunning = true))
    }

    @Test
    fun `the start grace is not taken as proof the daemon is alive`() {
        val announcer = announcer()
        announcer.onLaunch(now = 0L, delivered = true)

        assertNull(announcer.next(now = CONFIRM_MS - 1L, mirrorRunning = true))
        assertEquals(Notice.On, announcer.next(now = CONFIRM_MS, mirrorRunning = true))
    }

    @Test
    fun `a daemon that died on arrival announces once for the retry that held`() {
        val announcer = announcer()
        announcer.onLaunch(now = 0L, delivered = true)
        assertNull(announcer.next(now = CONFIRM_MS, mirrorRunning = false))

        announcer.onLaunch(now = 2_000L, delivered = true)
        assertEquals(Notice.On, announcer.next(now = 2_000L + CONFIRM_MS, mirrorRunning = true))
    }

    @Test
    fun `an undelivered launch arms nothing`() {
        val announcer = announcer()
        announcer.onLaunch(now = 0L, delivered = false)

        assertNull(announcer.next(now = CONFIRM_MS, mirrorRunning = true))
    }

    @Test
    fun `a deliberate stop is announced at once`() {
        val announcer = announcedOn()
        announcer.onDeliberateStop()

        assertEquals(Notice.Off, announcer.next(now = 20_000L, mirrorRunning = false))
        assertNull(announcer.next(now = 30_000L, mirrorRunning = false))
    }

    @Test
    fun `nothing is announced off before it was announced on`() {
        val announcer = announcer()
        announcer.onDeliberateStop()

        assertNull(announcer.next(now = 20_000L, mirrorRunning = false))
    }

    @Test
    fun `a daemon that died on its own is announced off only once it stays down`() {
        val announcer = announcedOn()

        assertNull(announcer.next(now = 20_000L, mirrorRunning = false))
        assertEquals(Notice.Off, announcer.next(now = 20_000L + SETTLE_MS, mirrorRunning = false))
    }

    @Test
    fun `a daemon brought back inside the settle time is announced neither off nor on`() {
        val announcer = announcedOn()

        assertNull(announcer.next(now = 20_000L, mirrorRunning = false))
        announcer.onLaunch(now = 21_000L, delivered = true)
        assertNull(announcer.next(now = 21_000L + CONFIRM_MS, mirrorRunning = true))
        // And the swallowed relaunch does not resurface later.
        assertNull(announcer.next(now = 40_000L, mirrorRunning = true))
    }

    @Test
    fun `a flapping dock is held to the gap and ends on the true state`() {
        val announcer = announcedOn()

        announcer.onDeliberateStop()
        assertNull(announcer.next(now = CONFIRM_MS + 1_000L, mirrorRunning = false))
        // Held back, not lost: shown once the gap has passed.
        assertEquals(Notice.Off, announcer.next(now = CONFIRM_MS + GAP_MS, mirrorRunning = false))

        announcer.onLaunch(now = CONFIRM_MS + GAP_MS + 1_000L, delivered = true)
        assertNull(announcer.next(now = CONFIRM_MS + GAP_MS + 1_000L + CONFIRM_MS, mirrorRunning = true))
        assertEquals(Notice.On, announcer.next(now = CONFIRM_MS + 2 * GAP_MS, mirrorRunning = true))
    }

    private companion object {
        const val CONFIRM_MS = 1_800L
        const val SETTLE_MS = 4_000L
        const val GAP_MS = 10_000L
    }
}
