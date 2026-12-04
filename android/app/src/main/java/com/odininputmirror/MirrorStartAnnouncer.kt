package com.odininputmirror

/**
 * Decides when the supervisor tells the user the mirror went on or off.
 *
 * The ongoing notification's text did change on every start, but that notification lives on a
 * low-importance channel and an update to it never alerts, and the firmware's "connected" toast for
 * the daemon's touch helper (since silenced, see mouse.c) only showed some of the time. This gate
 * drives a separate notice and
 * keeps it truthful and quiet:
 *
 * - Only a launch this supervisor made can announce "on". A daemon found already running (the app
 *   was updated, the process was recycled) is not a new connection.
 * - "On" waits until the daemon is confirmed alive, so one that dies on arrival and is retried
 *   announces once, for the retry that held.
 * - "Off" is announced only after an "on" was, and so is every later "on": the notices alternate
 *   and the last one shown always matches the mirror.
 * - A stop the supervisor chose (undocked, switched off) is announced at once. A daemon that died
 *   on its own is given [offSettleMs] first, because the supervisor usually has it back by then and
 *   a quick "off, on" would only be noise.
 * - Two notices are at least [minGapMs] apart, so a dock or pad flapping in a loop cannot spam. A
 *   notice held back by the gap is not lost: it shows on the first tick after the gap if the mirror
 *   is still in that state.
 */
class MirrorStartAnnouncer(
    private val confirmAfterMs: Long,
    private val offSettleMs: Long,
    private val minGapMs: Long,
) {
    enum class Notice { On, Off }

    private var launchedAt: Long? = null
    private var shownOn = false
    private var offSince: Long? = null
    private var stopRequested = false
    private var lastShownAt: Long? = null

    fun onLaunch(now: Long, delivered: Boolean) {
        if (delivered) {
            launchedAt = now
            stopRequested = false
        }
    }

    /** The supervisor stopped the mirror on purpose; its "off" needs no settle time. */
    fun onDeliberateStop() {
        stopRequested = true
    }

    /** The notice to show now, if any, given whether the mirror is running at the end of a tick. */
    fun next(now: Long, mirrorRunning: Boolean): Notice? {
        if (mirrorRunning) {
            offSince = null
            stopRequested = false
            val launched = launchedAt ?: return null
            if (now - launched < confirmAfterMs) {
                return null
            }
            if (shownOn) {
                // Came back before an "off" was shown: from the user's side nothing changed.
                launchedAt = null
                return null
            }
            if (!gapElapsed(now)) {
                return null
            }
            launchedAt = null
            return show(now, Notice.On)
        }

        val since = offSince ?: now.also { offSince = it }
        if (!shownOn) {
            return null
        }
        if (!stopRequested && now - since < offSettleMs) {
            return null
        }
        if (!gapElapsed(now)) {
            return null
        }
        stopRequested = false
        return show(now, Notice.Off)
    }

    private fun gapElapsed(now: Long): Boolean {
        val last = lastShownAt ?: return true
        return now - last >= minGapMs
    }

    private fun show(now: Long, notice: Notice): Notice {
        shownOn = notice == Notice.On
        lastShownAt = now
        return notice
    }
}
