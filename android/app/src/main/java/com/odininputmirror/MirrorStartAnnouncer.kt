package com.odininputmirror

/**
 * Decides when the supervisor tells the user the mirror came up.
 *
 * The ongoing notification's text did change to "active" on every start, but that notification
 * lives on a low-importance channel and an update to it never alerts: it only showed for whoever
 * happened to pull the shade at the right moment. This gate drives a separate, visible notice and
 * keeps it to one per real start:
 *
 * - Only a launch this supervisor made arms it. A daemon found already running (the app was
 *   updated, the process was recycled) is not a new connection.
 * - It fires once the daemon is confirmed alive, not when the launch is delivered: one that dies on
 *   arrival and is retried announces once, for the retry that held.
 * - A cooldown caps it for a dock or pad flapping in a loop, which would otherwise say "on" every
 *   few seconds.
 */
class MirrorStartAnnouncer(
    private val confirmAfterMs: Long,
    private val cooldownMs: Long,
) {
    private var launchedAt: Long? = null
    private var lastAnnouncedAt: Long? = null

    fun onLaunch(now: Long, delivered: Boolean) {
        if (delivered) {
            launchedAt = now
        }
    }

    /** True exactly when the caller should show the notice now. */
    fun shouldAnnounce(now: Long, mirrorRunning: Boolean): Boolean {
        val launched = launchedAt ?: return false
        if (!mirrorRunning || now - launched < confirmAfterMs) {
            return false
        }
        launchedAt = null
        val last = lastAnnouncedAt
        if (last != null && now - last < cooldownMs) {
            return false
        }
        lastAnnouncedAt = now
        return true
    }
}
