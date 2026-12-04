package com.odininputmirror

import com.odininputmirror.LiveSettingsWatch.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveSettingsWatchTest {

    @Test
    fun `a generation is pushed a few times before anything drastic`() {
        val watch = LiveSettingsWatch(maxPushes = 3)

        assertEquals(listOf(Action.Push, Action.Push, Action.Push), List(3) { watch.next(5L) })
    }

    @Test
    fun `a daemon that never adopts the generation is restarted once, then left alone`() {
        val watch = LiveSettingsWatch(maxPushes = 2)
        repeat(2) { watch.next(5L) }

        assertEquals(Action.Restart, watch.next(5L))
        // A second restart would flash the pad visible again for a change the first one already
        // delivered through the command-line flags.
        assertEquals(Action.Hold, watch.next(5L))
        assertEquals(Action.Hold, watch.next(5L))
    }

    @Test
    fun `a newer generation starts the count over`() {
        val watch = LiveSettingsWatch(maxPushes = 1)
        watch.next(5L)
        watch.next(5L)
        watch.next(5L)

        assertEquals(Action.Push, watch.next(6L))
        assertEquals(Action.Restart, watch.next(6L))
    }
}
