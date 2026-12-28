package com.odininputmirror

import com.odininputmirror.MirrorStartAnnouncer.Notice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MirrorStartAnnouncerTest {

    /** An announcer that has already said "on". */
    private fun announcedOn() = MirrorStartAnnouncer().also {
        it.onLaunch(delivered = true)
        assertEquals(Notice.On, it.next(mirrorRunning = true))
    }

    @Test
    fun `a mirror found running without a launch is not announced`() {
        assertNull(MirrorStartAnnouncer().next(mirrorRunning = true))
    }

    // The starting grace calls a just-launched mirror "running" before its daemon exists. Saying "on"
    // then put the toast up to a second or two ahead of the controller's buzz.
    @Test
    fun `a launch waits for the daemon to answer`() {
        val announcer = MirrorStartAnnouncer()
        announcer.onLaunch(delivered = true)

        assertNull(announcer.next(mirrorRunning = true, daemonAnswered = false))
        assertEquals(Notice.On, announcer.next(mirrorRunning = true, daemonAnswered = true))
        assertNull(announcer.next(mirrorRunning = true, daemonAnswered = true))
    }

    @Test
    fun `a launch whose daemon never answers is never announced`() {
        val announcer = MirrorStartAnnouncer()
        announcer.onLaunch(delivered = true)

        assertNull(announcer.next(mirrorRunning = true, daemonAnswered = false))
        assertNull(announcer.next(mirrorRunning = false, daemonAnswered = false))
        assertNull(announcer.next(mirrorRunning = true, daemonAnswered = true))
    }

    @Test
    fun `a launch is announced in the tick that made it, once`() {
        val announcer = announcedOn()

        assertNull(announcer.next(mirrorRunning = true))
    }

    @Test
    fun `an undelivered launch arms nothing`() {
        val announcer = MirrorStartAnnouncer()
        announcer.onLaunch(delivered = false)

        assertNull(announcer.next(mirrorRunning = true))
    }

    @Test
    fun `a stop is announced in the tick that sees it`() {
        val announcer = announcedOn()

        assertEquals(Notice.Off, announcer.next(mirrorRunning = false))
        assertNull(announcer.next(mirrorRunning = false))
    }

    @Test
    fun `a pad that went is announced as disconnected, once`() {
        val announcer = announcedOn()

        assertEquals(Notice.Disconnected, announcer.next(mirrorRunning = false, padGone = true))
        assertNull(announcer.next(mirrorRunning = false, padGone = true))
    }

    // The pad is off the list a tick before its daemon ends: nothing has stopped yet.
    @Test
    fun `a pad gone under a daemon still running waits for it to end`() {
        val announcer = announcedOn()

        assertNull(announcer.next(mirrorRunning = true, padGone = true))
        assertEquals(Notice.Disconnected, announcer.next(mirrorRunning = false, padGone = true))
    }

    @Test
    fun `a mirror this supervisor found running still says its pad went`() {
        val announcer = MirrorStartAnnouncer()
        assertNull(announcer.next(mirrorRunning = true))

        assertEquals(Notice.Disconnected, announcer.next(mirrorRunning = false, padGone = true))
    }

    @Test
    fun `a pad that left before its daemon ever answered was not mirrored`() {
        val announcer = MirrorStartAnnouncer()
        announcer.onLaunch(delivered = true)
        assertNull(announcer.next(mirrorRunning = true, daemonAnswered = false))

        assertNull(announcer.next(mirrorRunning = false, daemonAnswered = false, padGone = true))
    }

    @Test
    fun `a disconnected pad that comes back is announced on again`() {
        val announcer = announcedOn()
        announcer.next(mirrorRunning = false, padGone = true)
        announcer.onLaunch(delivered = true)

        assertEquals(Notice.On, announcer.next(mirrorRunning = true))
    }

    @Test
    fun `nothing is announced off before it was announced on`() {
        assertNull(MirrorStartAnnouncer().next(mirrorRunning = false))
    }

    @Test
    fun `a daemon relaunched in the same tick it died is announced neither off nor on`() {
        val announcer = announcedOn()

        announcer.onLaunch(delivered = true)
        assertNull(announcer.next(mirrorRunning = true))
    }

    @Test
    fun `quick off then on is announced as both`() {
        val announcer = announcedOn()

        assertEquals(Notice.Off, announcer.next(mirrorRunning = false))
        announcer.onLaunch(delivered = true)
        assertEquals(Notice.On, announcer.next(mirrorRunning = true))
    }

    @Test
    fun `a launch that did not leave the mirror running is forgotten`() {
        val announcer = MirrorStartAnnouncer()
        announcer.onLaunch(delivered = true)
        assertNull(announcer.next(mirrorRunning = false))

        // Found running later without a new launch: not this supervisor's start to announce.
        assertNull(announcer.next(mirrorRunning = true))
    }
}
