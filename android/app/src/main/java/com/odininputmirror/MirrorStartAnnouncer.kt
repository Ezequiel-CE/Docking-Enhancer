package com.odininputmirror

/**
 * Decides when the supervisor tells the user the mirror went on or off.
 *
 * The ongoing notification's text did change on every start, but that notification lives on a
 * low-importance channel and an update to it never alerts, and the firmware's "connected" toast for
 * the daemon's touch helper (since silenced, see mouse.c) only showed some of the time. This gate
 * drives a separate notice, evaluated once per tick AFTER the tick has acted:
 *
 * - "On" when a launch this supervisor made leaves the mirror running. A daemon found already
 *   running (the app was updated, the process was recycled) is not a new connection.
 * - "Off" when the mirror is not running at the end of a tick and "on" was the last thing said.
 *   A daemon that died on its own and was relaunched in the same tick never reads as off.
 * - "Disconnected" instead of "off" when what ended it is the controller having gone. That one is said
 *   of a daemon found already running too: the pad went all the same.
 * - Every change is said at once. An earlier version held notices back (a settle time, a minimum
 *   gap) to guard against flapping, and that is exactly what made them feel random: a quick
 *   off-then-on swallowed both. Spam is bounded elsewhere — the start gate caps relaunches, the
 *   caller replaces the toast on screen rather than queueing, and Android rate-limits toasts.
 */
class MirrorStartAnnouncer {
    enum class Notice { On, Off, Disconnected }

    private var launched = false
    private var shownOn = false

    // The mirror has worked since it was last down: a launch still in its starting grace has not.
    private var wasUp = false

    fun onLaunch(delivered: Boolean) {
        if (delivered) {
            launched = true
        }
    }

    /** The notice to show now, if any, given whether the mirror is running at the end of a tick. */
    fun next(
        mirrorRunning: Boolean,
        daemonAnswered: Boolean = mirrorRunning,
        padGone: Boolean = false,
    ): Notice? {
        if (mirrorRunning) {
            wasUp = wasUp || daemonAnswered
            // Running only by the starting grace: wait for the daemon's own heartbeat, which it
            // writes moments before it buzzes the controller, so the notice and the buzz coincide.
            if (launched && !shownOn && !daemonAnswered) {
                return null
            }
            val announce = launched && !shownOn
            launched = false
            if (!announce) {
                return null
            }
            shownOn = true
            return Notice.On
        }
        launched = false
        val notice = when {
            wasUp && padGone -> Notice.Disconnected
            shownOn -> Notice.Off
            else -> null
        }
        shownOn = false
        wasUp = false
        return notice
    }
}
