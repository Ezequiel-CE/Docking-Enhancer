package com.odininputmirror.domain.usecase

import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.selectExternalController

class ResolveAutoMirrorDecisionUseCase {
    operator fun invoke(
        dockActive: Boolean,
        devices: List<ControllerDevice>,
        settings: MirrorSettings,
        mirrorRunning: Boolean,
        restartAllowed: Boolean = true,
        // Generation of the config the running daemon reports it has adopted; null when it hasn't
        // said yet (it has only just started) or cannot say (a daemon predating the ack).
        appliedGeneration: Long? = null,
        // False when the running daemon is an older build than the one the app now ships (the app
        // was updated under a running mirror). Only meaningful while [mirrorRunning].
        runningBinaryCurrent: Boolean = true,
    ): AutoMirrorDecision {
        if (!dockActive) {
            return AutoMirrorDecision.StopForDock
        }

        val local = devices.firstOrNull { it.isInternal }
            ?: return AutoMirrorDecision.WaitingForInternalController
        val external = devices.selectExternalController(
            local,
            settings.manualExternalGuid,
            settings.manualExternalName,
            settings.favoriteExternalId,
            settings.manualExternalId,
            currentPath = settings.source,
            currentGuid = settings.sourceGuid,
        )
            ?: return if (
                mirrorRunning &&
                (!settings.manualExternalGuid.isNullOrBlank() || !settings.favoriteExternalId.isNullOrBlank())
            ) {
                // The picked pad is absent, so whatever the daemon is reading is not it: a pad being
                // mirrored is hidden but re-materialised from /proc, and stays listed until it really
                // disconnects. Waiting with it still running would keep mirroring the device the
                // user just picked away from, e.g. the RP5's virtual mouse. Automatic mode keeps
                // plain waiting: there the old source vanishing already ends the mirror, and a
                // stop here would turn every gap in enumeration into a restart.
                AutoMirrorDecision.StopForSourceChange
            } else {
                AutoMirrorDecision.WaitingForExternalController
            }

        // Hiding the external's framework-visible Odin node is the mirror's default behaviour.
        val request = MirrorStartRequest(
            source = external.path,
            target = local.path,
            sourceGuid = external.guid,
            targetGuid = local.guid,
            homeAsBack = settings.homeAsBack,
            comboHoldKillApp = settings.comboHoldKillApp,
            virtualMouse = settings.virtualMouse,
            touchpadMouse = settings.touchpadMouse,
            quickMenu = settings.quickMenu,
            rumble = settings.rumble,
            rumbleStrength = settings.rumbleStrength,
            comboTriggers = settings.comboTriggers,
            nintendoLayout = local.nintendoLayout,
            hideNodes = listOfNotNull(external.hideNodePath),
            configGeneration = settings.configGeneration,
        )

        val sameMirror = settings.sourceGuid == external.guid &&
            settings.targetGuid == local.guid &&
            settings.source == external.path &&
            settings.target == local.path
        // A daemon left over from before an app update is the right mirror running the wrong code:
        // whatever the update fixed in it would only arrive at the next dock. Restarting costs the
        // second of visible controller a restart always does, once per update.
        if (mirrorRunning && sameMirror && runningBinaryCurrent) {
            // The firmware publishes its twin of a pad seconds after the pad, often once the mirror is
            // already reading it. The daemon hides it live: a restart would cut the game off. The
            // reverse, a hidden node no longer asked for, is usually that very node, now out of /dev.
            // A daemon that has not reported yet may not be listening, so it waits a tick.
            val late = request.hideNodes.filterNot { it in settings.startedHideNodes }
            if (late.isNotEmpty() && appliedGeneration != null) {
                return AutoMirrorDecision.HideNodes(late)
            }
            // The daemon re-reads its options on demand now, so a changed toggle needs a push, not a
            // restart — which is what spares the user the second of visible controller that
            // releasing the exclusive grab costs.
            return when (appliedGeneration) {
                settings.configGeneration -> AutoMirrorDecision.Running
                // Silence is not staleness: a daemon that has not reported yet is one we have
                // nothing to correct. Pushing here would fire on every tick of the startup window.
                null -> AutoMirrorDecision.Running
                else -> AutoMirrorDecision.ApplyLiveSettings
            }
        }
        if (!restartAllowed) {
            return AutoMirrorDecision.WaitingForRestartThrottle
        }

        return if (mirrorRunning) {
            AutoMirrorDecision.Restart(request)
        } else {
            AutoMirrorDecision.Start(request)
        }
    }
}

/** Logged by toString, so each is a data class or object: that keeps its name in a release build. */
sealed class AutoMirrorDecision {
    data object StopForDock : AutoMirrorDecision()
    data object WaitingForInternalController : AutoMirrorDecision()
    data object WaitingForExternalController : AutoMirrorDecision()

    /** A mirror is running, but the manually picked external controller is not present. */
    data object StopForSourceChange : AutoMirrorDecision()
    data object WaitingForRestartThrottle : AutoMirrorDecision()
    data object Running : AutoMirrorDecision()

    /**
     * The right mirror is running, but with options the user has since changed. Hand it the new
     * config instead of restarting it.
     */
    data object ApplyLiveSettings : AutoMirrorDecision()

    /** The right mirror is running, and these nodes of its pad appeared after it started. */
    data class HideNodes(val nodes: List<String>) : AutoMirrorDecision()
    data class Start(val request: MirrorStartRequest) : AutoMirrorDecision()
    data class Restart(val request: MirrorStartRequest) : AutoMirrorDecision()
}
