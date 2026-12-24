package com.odininputmirror

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorStartGateTest {

    private fun gate() = MirrorStartGate(
        restartThrottleMs = THROTTLE_MS,
        deliveryFailureBackoffMs = BACKOFF_MS,
        maxQuickRetries = 2,
    )

    // Two pads both matching the pick swapped the mirror every throttle window (11 s apart, each
    // start buzzing the pad), under the overall breaker's 8 a minute. Replacing a RUNNING mirror is
    // bounded on its own: a few swaps, then the running one stays.
    @Test
    fun `a running mirror is swapped only a few times in a row`() {
        val gate = gate()
        var now = 0L
        repeat(3) {
            assertTrue(gate.isLaunchAllowed(now, mirrorRunning = true))
            gate.onLaunch(now, delivered = true, replacedRunning = true)
            now += THROTTLE_MS
        }

        assertFalse(gate.isLaunchAllowed(now, mirrorRunning = true))
        // A dead mirror is still started: the cap is on churn, not on recovery.
        assertTrue(gate.isLaunchAllowed(now, mirrorRunning = false))
        assertTrue(gate.isLaunchAllowed(now + 300_000L, mirrorRunning = true))
    }

    @Test
    fun `a user's own pick swaps the mirror whatever came before`() {
        val gate = gate()
        repeat(3) { gate.onLaunch(it * THROTTLE_MS, delivered = true, replacedRunning = true) }

        gate.reset()

        assertTrue(gate.isLaunchAllowed(3 * THROTTLE_MS, mirrorRunning = true))
    }

    // A pad SDL refuses to open (a GameSir in X-input mode was) killed every daemon on arrival, and
    // the supervisor relaunched it every throttle window for as long as the pad stayed plugged in.
    // Launches that never come up wait longer each time, up to five minutes.
    @Test
    fun `a daemon that never comes up is retried less and less often`() {
        val gate = gate()
        var now = 0L
        // The quick retries go first, as before.
        repeat(3) {
            assertTrue(gate.isLaunchAllowed(now, mirrorRunning = false))
            gate.onLaunch(now, delivered = true)
            now += 1_000L
        }
        val waits = mutableListOf<Long>()
        repeat(6) {
            val from = now
            while (!gate.isLaunchAllowed(now, mirrorRunning = false)) now += 1_000L
            waits += now - from
            gate.onLaunch(now, delivered = true)
        }

        assertTrue(waits.toString(), waits.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(waits.toString(), waits.last() >= 160_000L && waits.last() <= 300_000L)
    }

    @Test
    fun `a mirror that came up clears the back-off`() {
        val gate = gate()
        repeat(6) { gate.onLaunch(it * 400_000L, delivered = true) }
        gate.observe(2_400_000L, mirrorRunning = true)
        gate.onLaunch(2_401_000L, delivered = true)

        assertTrue(gate.isLaunchAllowed(2_401_000L + THROTTLE_MS, mirrorRunning = false))
    }

    @Test
    fun `a different set of pads clears the back-off`() {
        val gate = gate()
        repeat(6) { gate.onLaunch(it * 400_000L, delivered = true) }

        gate.onPadsChanged()

        assertTrue(gate.isLaunchAllowed(2_000_000L + 1_000L, mirrorRunning = false))
    }

    @Test
    fun `the first launch is allowed at once`() {
        assertTrue(gate().isLaunchAllowed(now = 0L, mirrorRunning = false))
    }

    @Test
    fun `a daemon that died on arrival is retried inside the throttle window`() {
        val gate = gate()
        gate.onLaunch(now = 1_000L, delivered = true)

        assertTrue(gate.isLaunchAllowed(now = 2_800L, mirrorRunning = false))
    }

    @Test
    fun `a running mirror keeps the full throttle before a restart`() {
        val gate = gate()
        gate.onLaunch(now = 1_000L, delivered = true)

        assertFalse(gate.isLaunchAllowed(now = 2_800L, mirrorRunning = true))
        assertTrue(gate.isLaunchAllowed(now = 1_000L + THROTTLE_MS, mirrorRunning = true))
    }

    @Test
    fun `quick retries run out and fall back to the throttle`() {
        val gate = gate()
        gate.onLaunch(now = 0L, delivered = true)
        gate.onLaunch(now = 2_000L, delivered = true)
        gate.onLaunch(now = 4_000L, delivered = true)

        assertFalse(gate.isLaunchAllowed(now = 6_000L, mirrorRunning = false))
        assertTrue(gate.isLaunchAllowed(now = 4_000L + THROTTLE_MS, mirrorRunning = false))
    }

    @Test
    fun `a launch that survives a whole window refills the quick retries`() {
        val gate = gate()
        gate.onLaunch(now = 0L, delivered = true)
        gate.onLaunch(now = 2_000L, delivered = true)
        gate.onLaunch(now = 4_000L, delivered = true)
        gate.observe(now = 4_000L + THROTTLE_MS, mirrorRunning = true)

        // The pad reconnects and the next daemon dies on arrival: it gets its quick retry again.
        gate.onLaunch(now = 20_000L, delivered = true)
        assertTrue(gate.isLaunchAllowed(now = 22_000L, mirrorRunning = false))
    }

    @Test
    fun `a launch PServer never received backs off even from quick retries`() {
        val gate = gate()
        gate.onLaunch(now = 0L, delivered = false)

        assertFalse(gate.isLaunchAllowed(now = 2_000L, mirrorRunning = false))
        assertFalse(gate.isLaunchAllowed(now = THROTTLE_MS, mirrorRunning = false))
        assertTrue(gate.isLaunchAllowed(now = BACKOFF_MS, mirrorRunning = false))
    }

    @Test
    fun `a user stop starts a fresh episode`() {
        val gate = gate()
        gate.onLaunch(now = 0L, delivered = true)
        gate.onLaunch(now = 2_000L, delivered = true)
        gate.onLaunch(now = 4_000L, delivered = true)
        gate.reset()

        assertTrue(gate.isLaunchAllowed(now = 5_000L, mirrorRunning = true))
    }

    @Test
    fun `the circuit breaker caps launches per window even across user resets`() {
        val gate = MirrorStartGate(
            restartThrottleMs = THROTTLE_MS,
            deliveryFailureBackoffMs = BACKOFF_MS,
            maxQuickRetries = 2,
            maxLaunchesPerWindow = 3,
            launchWindowMs = 60_000L,
        )
        gate.onLaunch(now = 0L, delivered = true)
        gate.reset()
        gate.onLaunch(now = 5_000L, delivered = true)
        gate.reset()
        gate.onLaunch(now = 10_000L, delivered = true)
        gate.reset()

        assertFalse(gate.isLaunchAllowed(now = 15_000L, mirrorRunning = false))
        // The oldest launch leaves the window and makes room again.
        assertTrue(gate.isLaunchAllowed(now = 60_001L, mirrorRunning = false))
    }

    private companion object {
        const val THROTTLE_MS = 10_000L
        const val BACKOFF_MS = 60_000L
    }

    // A daemon that opens its pad for seconds and then fails is seen alive on the way: that is not a
    // mirror that came up, and must not reset the growing wait.
    @Test
    fun `a daemon alive but never up still counts as failed`() {
        fun launchesInAnHour(aliveMs: Long): Int {
            val gate = gate()
            var now = 0L
            var launchedAt: Long? = null
            var launches = 0
            while (now < 3_600_000L) {
                val alive = launchedAt?.let { now - it <= aliveMs } ?: false
                gate.observe(now, alive, mirrorUp = false)
                if (!alive && gate.isLaunchAllowed(now, mirrorRunning = false)) {
                    gate.onLaunch(now, delivered = true)
                    launchedAt = now
                    launches++
                }
                now += 2_500L
            }
            return launches
        }
        assertTrue(launchesInAnHour(5_000L) <= launchesInAnHour(-1L) + 2)
    }
}
