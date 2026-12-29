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
 */
class BatteryWatch {
    // The lowest level already said; levels only go down within a session.
    private var said = Int.MAX_VALUE
    private var padId: String? = null
    private var pending: Int? = null
    private var pendingSince = 0L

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

    private fun reset(padId: String?) {
        this.padId = padId
        said = Int.MAX_VALUE
        pending = null
    }

    private companion object {
        val LEVELS = listOf(10, 20)
        const val CONFIRM_MS = 15_000L
    }
}
