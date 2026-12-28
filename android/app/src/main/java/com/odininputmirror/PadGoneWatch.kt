package com.odininputmirror

import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.usecase.AutoMirrorDecision

/**
 * Tells a controller that went away (asleep, out of range, unplugged) from one the user let go of.
 *
 * With a picked or favourite pad both read as the same decision, [AutoMirrorDecision.StopForSourceChange]:
 * the chosen pad is absent. What differs is the choice itself, compared with the one in force the last
 * time the mirror was on the right pad. Not with the one it was launched under: starring the pad in use
 * restarts nothing, and its going to sleep an hour later is no change of mind.
 */
class PadGoneWatch {
    private data class Choice(val guid: String?, val name: String?, val id: String?, val favorite: String?)

    private var served: Choice? = null

    /** Whether this tick's decision says the mirrored pad is gone. Call it once per tick. */
    fun next(decision: AutoMirrorDecision, settings: MirrorSettings): Boolean {
        val choice = Choice(
            settings.manualExternalGuid,
            settings.manualExternalName,
            settings.manualExternalId,
            settings.favoriteExternalId,
        )
        return when (decision) {
            AutoMirrorDecision.WaitingForExternalController,
            AutoMirrorDecision.StopForSourceChange -> choice == served
            AutoMirrorDecision.Running,
            AutoMirrorDecision.ApplyLiveSettings,
            is AutoMirrorDecision.HideNodes,
            is AutoMirrorDecision.Start,
            is AutoMirrorDecision.Restart -> {
                served = choice
                false
            }
            else -> false
        }
    }
}
