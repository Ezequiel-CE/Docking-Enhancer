package com.odininputmirror

/**
 * When the supervisor may launch the mirror daemon.
 *
 * Every launch opens a throttle window ([restartThrottleMs]) so a flapping device cannot make the
 * supervisor spawn daemons back to back. That window used to apply to everything, including a
 * daemon that died the moment it started — which is exactly what happens when a pad connects: the
 * firmware republishes it under its own vendor id and deletes the original node, and a launch that
 * lands on the node about to vanish loses its source within milliseconds. The user then waited the
 * whole window for a second attempt.
 *
 * So a daemon found dead inside the window earns a quick retry, up to [maxQuickRetries]. The budget
 * refills only once a mirror has stayed up for a full window (or on undock), so a daemon that keeps
 * dying falls back to the plain throttle instead of re-launching every tick.
 *
 * A launch the PServer service never received still backs off for [deliveryFailureBackoffMs]: that
 * is the service being unwell, and retrying quickly would not help it.
 *
 * Above all of that sits a circuit breaker: no more than [maxLaunchesPerWindow] launches in any
 * [launchWindowMs]. Quick retries and the resets a user action earns make each individual launch
 * cheaper to reach, so something has to bound the total — a pad that drops and returns every few
 * seconds, a dock that flickers, a daemon that dies for a reason no retry fixes. [reset] does not
 * clear it: it is the one limit that holds whatever the cause.
 *
 * Replacing a mirror that is still RUNNING has a tighter cap of its own, [maxSwapsPerWindow] in
 * [swapWindowMs]: a working mirror swapped for another every throttle window (two pads that both
 * match the pick, a list whose order follows the pad being mirrored) stays under the breaker, and
 * every swap restarts the pad and buzzes it. A swap the user asked for clears it ([reset]); a
 * mirror that died is started whatever it says.
 */
internal class MirrorStartGate(
    private val restartThrottleMs: Long,
    private val deliveryFailureBackoffMs: Long,
    private val maxQuickRetries: Int,
    private val maxLaunchesPerWindow: Int = 8,
    private val launchWindowMs: Long = 60_000L,
    private val maxSwapsPerWindow: Int = 3,
    private val swapWindowMs: Long = 300_000L,
) {
    private val recentSwaps = ArrayDeque<Long>()
    private var nextRestartAllowedAt = 0L
    private var nextDeliveryRetryAllowedAt = 0L
    private var lastLaunchAt: Long? = null
    private var quickRetriesUsed = 0
    private val recentLaunches = ArrayDeque<Long>()

    /** Whether a Start (nothing running) or Restart (something running) may be issued [now]. */
    fun isLaunchAllowed(now: Long, mirrorRunning: Boolean): Boolean {
        if (now < nextDeliveryRetryAllowedAt) {
            return false
        }
        forgetLaunchesBefore(now - launchWindowMs)
        if (recentLaunches.size >= maxLaunchesPerWindow) {
            return false
        }
        while (recentSwaps.isNotEmpty() && recentSwaps.first() <= now - swapWindowMs) {
            recentSwaps.removeFirst()
        }
        if (mirrorRunning && recentSwaps.size >= maxSwapsPerWindow) {
            return false
        }
        if (now >= nextRestartAllowedAt) {
            return true
        }
        // Inside the throttle window: only a launch that already died may be retried early. A
        // running mirror being swapped for another keeps the full throttle.
        return !mirrorRunning && lastLaunchAt != null && quickRetriesUsed < maxQuickRetries
    }

    /**
     * Record a launch made at [now]. [delivered] is whether PServer took the command;
     * [replacedRunning], whether it stopped a mirror that was still running to make room.
     */
    fun onLaunch(now: Long, delivered: Boolean, replacedRunning: Boolean = false) {
        if (replacedRunning) {
            recentSwaps.addLast(now)
        }
        if (now < nextRestartAllowedAt) {
            quickRetriesUsed++
        }
        lastLaunchAt = now
        recentLaunches.addLast(now)
        nextRestartAllowedAt = now + restartThrottleMs
        if (!delivered) {
            nextDeliveryRetryAllowedAt = now + deliveryFailureBackoffMs
        }
    }

    /** Called every tick. A mirror that survived a whole window has proved itself: refill. */
    fun observe(now: Long, mirrorRunning: Boolean) {
        val launchedAt = lastLaunchAt ?: return
        if (mirrorRunning && now - launchedAt >= restartThrottleMs) {
            quickRetriesUsed = 0
        }
    }

    /**
     * The user deliberately stopped the mirror or picked another pad: the next start is a fresh one,
     * not a retry. The delivery backoff and the circuit breaker both stay.
     */
    fun reset() {
        quickRetriesUsed = 0
        recentSwaps.clear()
        lastLaunchAt = null
        nextRestartAllowedAt = 0L
    }

    private fun forgetLaunchesBefore(cutoff: Long) {
        while (recentLaunches.isNotEmpty() && recentLaunches.first() <= cutoff) {
            recentLaunches.removeFirst()
        }
    }
}
