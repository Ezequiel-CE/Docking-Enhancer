package com.odininputmirror

import com.odininputmirror.domain.model.PadBattery
import com.odininputmirror.domain.model.isSamePad

/**
 * Decides when to warn that the external controller is running out.
 *
 * Each level is said once per mirror session, a session being one pad mirrored without a break: the
 * supervisor evaluates this at the end of a tick, so a daemon replaced within it changes nothing. A
 * level counts only once it has held for [CONFIRM_MS], because a pad can report nonsense for a moment;
 * the daemon reads again 5 s after a level first turns low, so by then a second reading agrees.
 *
 * A pad charged while it plays starts over, once it has held [RECHARGED] for [RECHARGED_MS]. That is
 * well over the first level, so going back and forth around it says nothing twice.
 */
class BatteryWatch {
    // The lowest level already said; levels only go down within a session.
    private var said = Int.MAX_VALUE
    private var padId: String? = null
    private var pending: Int? = null
    private var pendingSince = 0L
    private var rechargedSince: Long? = null

    /** The charge to announce now, as read, if a level was crossed. [padId] is null when the mirrored pad was not listed. */
    fun next(now: Long, running: Boolean, padId: String?, battery: PadBattery?): Int? {
        if (!running) {
            reset(null)
            return null
        }
        if (padId != null && padId != this.padId) {
            // The kernel's list and SDL's name one pad differently, and the mirror can move from one to the other.
            if (this.padId?.let { isSamePad(it, padId) } == false) reset(padId)
            this.padId = padId
        }
        forgetIfRecharged(now, battery)
        val percent = battery?.takeUnless { it.charging }?.percent
        val level = percent?.let { LEVELS.firstOrNull { level -> it <= level } }
        if (level == null || level >= said) {
            pending = null
            return null
        }
        if (level != pending) {
            pending = level
            pendingSince = now
            return null
        }
        if (now - pendingSince < CONFIRM_MS) {
            return null
        }
        pending = null
        said = level
        return percent
    }

    private fun forgetIfRecharged(now: Long, battery: PadBattery?) {
        if (battery == null || battery.percent < RECHARGED) {
            rechargedSince = null
            return
        }
        val since = rechargedSince ?: now.also { rechargedSince = it }
        if (now - since >= RECHARGED_MS) said = Int.MAX_VALUE
    }

    private fun reset(padId: String?) {
        this.padId = padId
        said = Int.MAX_VALUE
        pending = null
        rechargedSince = null
    }

    private companion object {
        val LEVELS = listOf(10, 20)
        const val CONFIRM_MS = 15_000L
        const val RECHARGED = 30

        // The daemon reads a level that is not low once a minute: two readings, so that a wrong one is not enough.
        const val RECHARGED_MS = 130_000L
    }
}
