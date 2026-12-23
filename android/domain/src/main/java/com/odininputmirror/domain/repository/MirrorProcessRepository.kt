package com.odininputmirror.domain.repository

import com.odininputmirror.domain.model.CaptureKind
import com.odininputmirror.domain.model.CaptureRead
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.DaemonHeartbeat
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest

interface MirrorProcessRepository {
    /**
     * Launch the mirror daemon. Throws when the privileged backend could not even deliver the
     * launch command (so callers can surface/back off a failed start); a delivered launch that
     * then dies is detected later via [isRunning].
     */
    fun start(request: MirrorStartRequest)

    /** Stop the mirror daemon. Throws when the backend could not deliver the stop command. */
    fun stop()
    fun isRunning(): Boolean

    /**
     * Whether the daemon of the latest [start] has itself reported in (a heartbeat written after the
     * launch). [isRunning] already says yes during the starting grace, before that daemon exists.
     */
    fun answeredSinceLaunch(): Boolean = isRunning()

    /**
     * Whether the daemon binary a running mirror was launched from is the one this build ships.
     * False after an app update that changed the daemon, while the previous version's daemon is still
     * the one running. Defaults to true for backends that cannot tell.
     */
    fun isRunningBinaryCurrent(): Boolean = true
    fun clearProcessFiles()

    /**
     * Restore any /dev/input node a crashed or killed daemon left hidden (unlinked but never
     * restored). A cheap no-op when there is nothing to heal; call it when the mirror is not running
     * so a lingering hidden node can't keep the external controller invisible.
     */
    fun healOrphanedHideNodes()

    /**
     * Hand the live options to a running daemon without restarting it — which matters because a
     * restart has to release the exclusive grab, leaving the controller visible to the whole system
     * for about a second. Returns whether the request was delivered; the daemon confirms that it
     * actually adopted them through [appliedConfigGeneration].
     */
    fun applyLiveSettings(settings: MirrorSettings, mapping: ControllerMapping): Boolean

    /**
     * Have the running daemon hide [nodes] as well, without a restart. Returns whether the request was
     * delivered. Defaults to false for backends that cannot.
     */
    fun hideNodes(nodes: List<String>): Boolean = false

    /**
     * Generation of the config the running daemon has adopted, or null when it cannot be read — no
     * fresh heartbeat, or a daemon predating the ack. Null is what sends callers back to the restart
     * path instead of leaving a toggle silently unapplied.
     */
    fun appliedConfigGeneration(): Long?

    /** The running daemon's last heartbeat report, or null when there is no fresh one. */
    fun readHeartbeat(): DaemonHeartbeat? = null

    /**
     * Open a capture step on the running daemon.
     *
     * The app cannot listen for these events itself: the mirror holds an exclusive grab on the
     * controller and has unlinked its /dev/input node, so nothing it does reaches the framework.
     * While a step is open the daemon forwards nothing, so pressing A to map it does not also press
     * A in whatever is on screen. Returns whether the request was delivered.
     */
    fun beginCapture(kind: CaptureKind): Boolean

    /**
     * Close capture and resume forwarding. The daemon does this on its own 30 seconds after the last
     * command, so a crashed wizard cannot leave the controller mute — but say so explicitly when the
     * wizard finishes or is cancelled.
     */
    fun endCapture(): Boolean

    /**
     * Ask the running daemon to echo every event it forwards into the capture log, for the live test
     * view. Expires 30 seconds after the last call, so call it again to keep it alive.
     */
    fun beginMonitor(): Boolean = false

    fun endMonitor(): Boolean = false

    /** Ask the running daemon to shake the controller once, at the strength it is running with. */
    fun testRumble(): Boolean = false

    /** Read whatever the daemon has appended to the capture log past [offset]. */
    fun readCaptures(offset: Long): CaptureRead

    /** Drop anything left in the capture log, so a new wizard run starts from a clean slate. */
    fun clearCaptures()
}
