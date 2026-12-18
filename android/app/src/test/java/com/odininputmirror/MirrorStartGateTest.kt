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
}
