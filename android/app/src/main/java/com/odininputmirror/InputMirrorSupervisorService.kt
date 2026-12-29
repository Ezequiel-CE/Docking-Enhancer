package com.odininputmirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.odininputmirror.data.AppLog
import com.odininputmirror.data.InputMirrorGraph
import com.odininputmirror.domain.model.ConsoleOptions
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.MirrorStatus
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.usecase.AutoMirrorDecision
import com.odininputmirror.quickmenu.OverlayQuickMenu
import com.odininputmirror.quickmenu.QuickMenuHost

class InputMirrorSupervisorService : Service() {
    @Volatile
    private var running = false
    private var worker: Thread? = null
    private lateinit var graph: InputMirrorGraph
    private lateinit var notificationManager: NotificationManager
    private var supervisorState = SupervisorState.WaitingForDock
    private val eventHandler = Handler(Looper.getMainLooper())
    private var displayManager: DisplayManager? = null
    private var inputManager: InputManager? = null
    private var quickMenu: QuickMenuHost? = null
    // The mirror notice currently on screen; touched only on the main thread.
    private var shownToast: Toast? = null

    // What the log last said, so it records changes rather than every tick. Worker thread only.
    private var loggedDock: Boolean? = null
    private var loggedDevices: String? = null
    private var loggedDecision: String? = null

    // The console's own dock options as last read; only read while the screen shows them. Worker only.
    private var consoleOptions = ConsoleOptions()

    // Polling alone meant a dock or a freshly connected pad waited out the current sleep — up to 8s
    // for the dock and 6s more for the pad — before the supervisor even looked. These listeners wake
    // it the moment the system reports either, and the intervals below remain only as a fallback.
    // Last dock verdict a display event produced; touched only on the main thread.
    private var lastDockSeen: Boolean? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = wakeAfterDisplaySettles()
        override fun onDisplayRemoved(displayId: Int) = wakeAfterDisplaySettles()
        // Changes arrive for things that are not docking at all (brightness, refresh rate), so only
        // wake when the dock verdict itself flipped. It is read from DisplayManager alone, no PServer.
        override fun onDisplayChanged(displayId: Int) {
            val docked = runCatching { graph.dockStateRepository.isDockActive() }.getOrNull()
            if (docked == null || docked != lastDockSeen) {
                lastDockSeen = docked
                wakeAfterDisplaySettles()
            }
        }
    }

    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = wakeAfterDeviceSettles()
        override fun onInputDeviceRemoved(deviceId: Int) = wakeAfterDeviceSettles()
        override fun onInputDeviceChanged(deviceId: Int) = wakeAfterDeviceSettles()
    }

    private val wakeRunnable = Runnable { MirrorStateStore.wake() }
    private val displayWakeRunnable = Runnable { MirrorStateStore.wake() }

    override fun onCreate() {
        super.onCreate()
        graph = InputMirrorGraph.of(this, forceDockMode = BuildConfig.FORCE_DOCK_MODE_FOR_DEV)
        notificationManager = getSystemService(NotificationManager::class.java)
        ensureNotificationChannel()
        // Guarded because this is a hard crash otherwise: a foreground start the framework refuses
        // (ForegroundServiceStartNotAllowedException) throws right here, and the runCatching around
        // startForegroundService in MainApplication is on the caller's side of the binder — it never
        // sees this. Taking the process down over a notification we could not post is the worse
        // outcome of the two, since everything the supervisor does still works without it.
        runCatching { startForeground(NOTIFICATION_ID, buildNotification(supervisorState)) }
            .onFailure { AppLog.w(TAG, "Could not enter the foreground", it) }
        registerSystemListeners()
        quickMenu = QuickMenuHost(this, graph, OverlayQuickMenu(this) { externalFamily() })
    }

    private fun externalFamily(): PadFamily = MirrorStateStore.snapshot.value?.let { snapshot ->
        snapshot.devices.firstOrNull { it.path == snapshot.status.source }?.family
    } ?: PadFamily.XBOX

    private fun registerSystemListeners() {
        displayManager = getSystemService(DisplayManager::class.java)?.also { manager ->
            runCatching { manager.registerDisplayListener(displayListener, eventHandler) }
                .onFailure { AppLog.w(TAG, "Could not listen for display changes", it) }
        }
        inputManager = getSystemService(InputManager::class.java)?.also { manager ->
            runCatching { manager.registerInputDeviceListener(inputDeviceListener, eventHandler) }
                .onFailure { AppLog.w(TAG, "Could not listen for controller changes", it) }
        }
    }

    private fun unregisterSystemListeners() {
        eventHandler.removeCallbacks(wakeRunnable)
        eventHandler.removeCallbacks(displayWakeRunnable)
        displayManager?.let { runCatching { it.unregisterDisplayListener(displayListener) } }
        inputManager?.let { runCatching { it.unregisterInputDeviceListener(inputDeviceListener) } }
        displayManager = null
        inputManager = null
    }

    /**
     * Wake the supervisor once the dock has settled. An HDMI link can drop and return within a
     * fraction of a second (a loose cable, the TV renegotiating); acting on each edge would stop and
     * restart the mirror — releasing the grab, showing the pad to the system — for a blink nobody
     * noticed. The tick runs [DISPLAY_SETTLE_MS] after the last display event and sees whatever
     * state stuck.
     */
    private fun wakeAfterDisplaySettles() {
        eventHandler.removeCallbacks(displayWakeRunnable)
        eventHandler.postDelayed(displayWakeRunnable, DISPLAY_SETTLE_MS)
    }

    /**
     * Wake the supervisor once the burst of input events a connect produces has died down.
     *
     * A pad connecting is not one event: the firmware republishes it under its own vendor id and
     * deletes the original node, so the framework reports an add, another add and a remove in quick
     * succession. Deciding on the first one can launch the daemon on the node about to vanish.
     * Every event pushes the wake back, so the tick runs [DEVICE_SETTLE_MS] after the last one.
     */
    private fun wakeAfterDeviceSettles() {
        eventHandler.removeCallbacks(wakeRunnable)
        eventHandler.postDelayed(wakeRunnable, DEVICE_SETTLE_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running) {
            running = true
            worker = Thread({ superviseMirror() }, "input-mirror-supervisor").also { it.start() }
        } else {
            // Already supervising: a start request now means the app changed something the
            // supervisor acts on (the automatic mirror switched on, say). Run the next tick at once
            // instead of finishing an idle sleep of up to 8s first.
            MirrorStateStore.wake()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterSystemListeners()
        quickMenu?.destroy()
        quickMenu = null
        running = false
        worker?.interrupt()
        worker = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun superviseMirror() {
        try {
            superviseUntilStopped()
        } catch (_: InterruptedException) {
            // onDestroy, while waiting for the firmware's service.
        } finally {
            // However the worker leaves — the unsupported return below, an interrupt, an unexpected
            // throw — the flag must stop claiming there is a supervisor behind it. Left true, the
            // service would sit in the foreground forever with onStartCommand refusing to start a
            // replacement because it believed one was already running.
            running = false
        }
    }

    /**
     * Whether the device can be driven, asked a few times before taking no for an answer: started at
     * boot, this can run before the firmware has its service up.
     */
    private fun awaitSupportedDevice(): Boolean {
        repeat(SUPPORT_TRIES) { attempt ->
            if (graph.isSupportedDevice) return true
            if (!running) return false
            if (attempt < SUPPORT_TRIES - 1) Thread.sleep(SUPPORT_RETRY_MS)
        }
        return false
    }

    private fun superviseUntilStopped() {
        // Without the PServerBinder service there is nothing to drive. Established HERE, on the
        // worker, because the probe blocks on a binder transact — the startup paths used to ask on
        // the main thread before starting us at all.
        if (!awaitSupportedDevice()) {
            // Stand down completely rather than idling. A stopped worker behind a live foreground
            // service would pin an ongoing notification the user cannot swipe away, saying only that
            // their device will never work. The screen surfaces that verdict on its own.
            AppLog.i(TAG, "PServerBinder is unavailable; the supervisor has nothing to drive")
            stopSelf()
            return
        }

        val startGate = MirrorStartGate(
            restartThrottleMs = RESTART_THROTTLE_MS,
            deliveryFailureBackoffMs = START_RETRY_BACKOFF_MS,
            maxQuickRetries = MAX_QUICK_START_RETRIES,
        )
        val announcer = MirrorStartAnnouncer()
        val padGoneWatch = PadGoneWatch()
        val batteryWatch = BatteryWatch()
        val liveSettingsWatch = LiveSettingsWatch()
        var heldGeneration: Long? = null
        var sleepMs = SUPERVISOR_INTERVAL_MS
        AppLog.i(TAG, "Supervisor started")

        while (running) {
            try {
                // Never the wall clock: setting the time back an hour would hold every launch an hour.
                val now = SystemClock.elapsedRealtime()
                val settings = graph.settingsRepository.getSettings()
                val dockActive = graph.dockStateRepository.isDockActive()
                // Enumerate controllers only when the result is actually consumed: docked (the
                // auto-mirror decision below reads the list) or the UI is on-screen (it renders the
                // list for setup). Undocked with the UI hidden, this is the one privileged PServer
                // call per tick that nobody reads — skip it so a pocketed handheld isn't spawning a
                // subprocess every idle tick. The undocked decision uses an empty list regardless.
                val (allDevices, mirrorRunning) = readWithMirrorState(graph.processRepository::isRunning) {
                    if (dockActive || MirrorStateStore.uiVisible) {
                        graph.inputDeviceRepository.getConnectedControllers()
                    } else {
                        emptyList()
                    }
                }
                startGate.observe(now, mirrorRunning, mirrorUp = mirrorRunning && graph.processRepository.answeredSinceLaunch())
                // Apart from the mirror's own work: a console option that fails must not cost the mirror.
                val reallyDocked = graph.realDockStateRepository.isDockActive()
                runCatching {
                    graph.consoleOptionsRepository.followDock(reallyDocked)
                    if (MirrorStateStore.uiVisible) {
                        consoleOptions = graph.consoleOptionsRepository.options(reallyDocked)
                    }
                }.onFailure { AppLog.w(TAG, "Could not update the console options", it) }
                // While nothing is running, heal any node a crashed daemon left hidden so a stuck,
                // invisible external controller can recover on its own (no-op unless there's a
                // hidden-state record to restore).
                if (!mirrorRunning) {
                    runCatching { graph.processRepository.healOrphanedHideNodes() }
                }
                publishSnapshot(settings, dockActive, allDevices, mirrorRunning)
                logChanges(dockActive, allDevices, dockActive || MirrorStateStore.uiVisible)
                if (dockActive) {
                    val pads = allDevices.filterNot { it.isInternal }.map { it.stableId ?: it.path }.sorted()
                    if (pads != launchedForPads) {
                        launchedForPads = pads
                        startGate.onPadsChanged()
                    }
                }

                if (!settings.autoMirrorEnabled) {
                    logDecision("AutoMirrorDisabled")
                    var runningNow = mirrorRunning
                    if (mirrorRunning || settings.expectedRunning) {
                        runCatching { graph.stopMirror() }
                        runningNow = graph.processRepository.isRunning()
                        publishSnapshot(
                            graph.settingsRepository.getSettings(),
                            dockActive,
                            allDevices,
                            runningNow,
                        )
                    }
                    announce(announcer.next(runningNow))
                    batteryWatch.next(now, runningNow, padId = null, battery = null)
                    // Switched off by the user: switching back on is a deliberate fresh start, not a
                    // flapping device, so it must not inherit the previous launch's throttle.
                    startGate.reset()
                    updateSupervisorState(SupervisorState.Disabled)
                    sleepMs = SUPERVISOR_IDLE_INTERVAL_MS
                    MirrorStateStore.awaitNextTick(sleepMs)
                    continue
                }
                val devices = if (dockActive) allDevices else emptyList()
                val decision = graph.resolveAutoMirrorDecision(
                    dockActive = dockActive,
                    devices = devices,
                    settings = settings,
                    mirrorRunning = mirrorRunning,
                    restartAllowed = startGate.isLaunchAllowed(now, mirrorRunning),
                    appliedGeneration = if (mirrorRunning) {
                        graph.processRepository.appliedConfigGeneration()
                    } else {
                        null
                    },
                    runningBinaryCurrent = !mirrorRunning ||
                        graph.processRepository.isRunningBinaryCurrent(),
                )

                logDecision(
                    when (decision) {
                        // Only these carry anything; the rest are objects whose toString is a hash.
                        is AutoMirrorDecision.Start, is AutoMirrorDecision.Restart -> decision.toString()
                        else -> decision.javaClass.simpleName
                    },
                )

                when (decision) {
                    AutoMirrorDecision.StopForDock -> {
                        if (mirrorRunning || settings.expectedRunning) {
                            runCatching { graph.stopMirror() }
                        }
                        // No gate reset here: a dock that flickers would otherwise earn a fresh,
                        // unthrottled start on every blink. A real redock still starts at once —
                        // a dead mirror is exactly what the quick retries are for.
                        updateSupervisorState(SupervisorState.WaitingForDock)
                        sleepMs = SUPERVISOR_IDLE_INTERVAL_MS
                    }
                    AutoMirrorDecision.WaitingForInternalController -> {
                        updateSupervisorState(SupervisorState.WaitingForInternalController)
                        sleepMs = SUPERVISOR_WAITING_FOR_DEVICE_INTERVAL_MS
                    }
                    AutoMirrorDecision.WaitingForExternalController -> {
                        updateSupervisorState(SupervisorState.WaitingForExternalController)
                        sleepMs = SUPERVISOR_WAITING_FOR_DEVICE_INTERVAL_MS
                    }
                    AutoMirrorDecision.StopForSourceChange -> {
                        runCatching { graph.stopMirror() }
                        // The user picked another pad; starting on it is not a retry of the old one.
                        startGate.reset()
                        // Stopped, so the next tick sees no mirror and simply waits for the pick.
                        updateSupervisorState(SupervisorState.WaitingForExternalController)
                        sleepMs = SUPERVISOR_WAITING_FOR_DEVICE_INTERVAL_MS
                    }
                    AutoMirrorDecision.WaitingForRestartThrottle -> {
                        if (supervisorState != SupervisorState.MirrorStartFailed) {
                            updateSupervisorState(SupervisorState.Restarting)
                        }
                        sleepMs = SUPERVISOR_INTERVAL_MS
                    }
                    AutoMirrorDecision.Running -> {
                        updateSupervisorState(SupervisorState.Active)
                        sleepMs = SUPERVISOR_INTERVAL_MS
                    }
                    is AutoMirrorDecision.HideNodes -> {
                        if (!runCatching { graph.hideLateNodes(decision.nodes) }.getOrDefault(false)) {
                            // Deaf on its control channel, as below: the next tick starts a clean one.
                            AppLog.w(TAG, "Could not have the daemon hide ${decision.nodes}; restarting it")
                            runCatching { graph.stopMirror() }
                        }
                        updateSupervisorState(SupervisorState.Active)
                        sleepMs = SUPERVISOR_INTERVAL_MS
                    }
                    AutoMirrorDecision.ApplyLiveSettings -> {
                        when (liveSettingsWatch.next(settings.configGeneration)) {
                            LiveSettingsWatch.Action.Push -> {
                                val delivered = runCatching {
                                    graph.processRepository.applyLiveSettings(
                                        settings,
                                        mappingFor(devices, settings.source),
                                    )
                                }.getOrDefault(false)
                                if (!delivered) {
                                    // The daemon is alive but deaf on its control channel. Stopping it
                                    // hands the next tick a clean start carrying the new options — the
                                    // restart path is still here, it is just the fallback now rather
                                    // than the mechanism.
                                    AppLog.w(TAG, "Could not deliver settings to the daemon; restarting it")
                                    runCatching { graph.stopMirror() }
                                }
                            }
                            LiveSettingsWatch.Action.Restart -> {
                                // Delivered, but never adopted: the daemon is rejecting the document.
                                // A fresh one also gets the options as flags, so the change still lands.
                                AppLog.w(
                                    TAG,
                                    "The daemon never adopted config generation ${settings.configGeneration}; restarting it",
                                )
                                runCatching { graph.stopMirror() }
                            }
                            LiveSettingsWatch.Action.Hold -> {
                                // Said once per generation: this branch runs every tick while held.
                                if (heldGeneration != settings.configGeneration) {
                                    heldGeneration = settings.configGeneration
                                    AppLog.w(
                                        TAG,
                                        "Config generation ${settings.configGeneration} still not adopted after a restart; no more pushes",
                                    )
                                }
                            }
                        }
                        updateSupervisorState(SupervisorState.Active)
                        sleepMs = SUPERVISOR_INTERVAL_MS
                    }
                    is AutoMirrorDecision.Start -> {
                        val request = decision.request.copy(mapping = mappingFor(devices, decision.request.source))
                        updateSupervisorState(SupervisorState.Starting)
                        val delivered = startMirror(request)
                        if (delivered) {
                            updateSupervisorState(SupervisorState.Active)
                        }
                        startGate.onLaunch(now, delivered)
                        announcer.onLaunch(delivered)
                        sleepMs = if (delivered) (POST_LAUNCH_CHECK_MS - awaitDaemonAnswer()).coerceAtLeast(100L) else SUPERVISOR_INTERVAL_MS
                    }
                    is AutoMirrorDecision.Restart -> {
                        val request = decision.request.copy(mapping = mappingFor(devices, decision.request.source))
                        updateSupervisorState(SupervisorState.Restarting)
                        AppLog.i(TAG, "Restart because: ${restartReason(settings, request)}")
                        runCatching { graph.stopMirror() }
                        val delivered = startMirror(request)
                        if (delivered) {
                            updateSupervisorState(SupervisorState.Active)
                        }
                        startGate.onLaunch(now, delivered, replacedRunning = true)
                        announcer.onLaunch(delivered)
                        sleepMs = if (delivered) (POST_LAUNCH_CHECK_MS - awaitDaemonAnswer()).coerceAtLeast(100L) else SUPERVISOR_INTERVAL_MS
                    }
                }
                var runningNow = mirrorRunning
                if (decision.changesMirror()) {
                    // The snapshot above was taken before this tick acted. Publish the outcome now so
                    // the screen shows the mirror started or stopped without waiting a whole tick.
                    // isRunning() is file-based (heartbeat, starting grace), no PServer call.
                    runningNow = graph.processRepository.isRunning()
                    publishSnapshot(
                        graph.settingsRepository.getSettings(),
                        dockActive,
                        allDevices,
                        runningNow,
                    )
                }
                // Leaving the dock takes a USB pad along with the screen: look at the dock again, so that
                // reads as leaving the dock.
                val padGone = padGoneWatch.next(decision, settings) && graph.dockStateRepository.isDockActive()
                announce(announcer.next(runningNow, graph.processRepository.answeredSinceLaunch(), padGone))
                val source = graph.settingsRepository.getSettings().source
                batteryWatch.next(
                    now,
                    runningNow,
                    padId = allDevices.firstOrNull { it.path == source }?.let { it.stableId ?: it.guid },
                    battery = if (runningNow) graph.processRepository.readHeartbeat()?.battery else null,
                )?.let(::announceBattery)
            } catch (interrupted: InterruptedException) {
                // onDestroy interrupted us mid-tick (e.g. during shell IO); exit without publishing
                // a stale Error notification for a service that is already gone.
                break
            } catch (failure: Exception) {
                // Keep the supervisor alive; transient root/device failures are expected during reconnects.
                AppLog.w(TAG, "Supervisor tick failed", failure)
                updateSupervisorState(SupervisorState.Error)
                sleepMs = SUPERVISOR_ERROR_INTERVAL_MS
            }

            try {
                MirrorStateStore.awaitNextTick(sleepMs)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    /**
     * Record what the supervisor saw, only when it changed.
     *
     * The device list is the line a "my controller is not detected" report turns on: it says what the
     * app kept, what it called internal and which node it would mirror. Skipped when this tick did not
     * enumerate (undocked, screen hidden), where an empty list means "did not look", not "none".
     */
    // The external pads as of the last tick, by identity: a pad's node vanishing when the mirror
    // hides it is no change.
    private var launchedForPads: List<String>? = null

    private fun logChanges(dockActive: Boolean, devices: List<ControllerDevice>, enumerated: Boolean) {
        if (dockActive != loggedDock) {
            loggedDock = dockActive
            AppLog.i(TAG, if (dockActive) "Dock: active" else "Dock: inactive")
        }
        if (!enumerated) return
        val summary = if (devices.isEmpty()) {
            "  (none)"
        } else {
            devices.joinToString("\n") { device ->
                "  ${if (device.isInternal) "internal" else "external"} \"${device.name}\" ${device.path} " +
                    "guid=${device.guid}" +
                    (if (device.isKnownInternal) " known" else "") +
                    (device.hideNodePath?.let { " hide=$it" } ?: "") +
                    (device.mappingKey?.let { " key=$it" } ?: "") +
                    (device.stableId?.let { " id=$it" } ?: "")
            }
        }
        if (summary != loggedDevices) {
            loggedDevices = summary
            AppLog.i(TAG, "Controllers:\n$summary")
        }
    }

    private fun logDecision(decision: String) {
        if (decision != loggedDecision) {
            loggedDecision = decision
            AppLog.i(TAG, "Decision: $decision")
        }
    }

    private fun AutoMirrorDecision.changesMirror(): Boolean = when (this) {
        is AutoMirrorDecision.Start,
        is AutoMirrorDecision.Restart,
        AutoMirrorDecision.StopForDock,
        AutoMirrorDecision.StopForSourceChange -> true
        else -> false
    }

    private fun publishSnapshot(
        settings: MirrorSettings,
        dockActive: Boolean,
        devices: List<ControllerDevice>,
        mirrorRunning: Boolean,
    ) {
        val heartbeat = if (mirrorRunning) {
            runCatching { graph.processRepository.readHeartbeat() }.getOrNull()
        } else {
            null
        }
        MirrorStateStore.publish(
            devices = devices,
            status = MirrorStatus(
                running = mirrorRunning,
                expectedRunning = settings.expectedRunning,
                source = settings.source,
                target = settings.target,
                sourceGuid = settings.sourceGuid,
                targetGuid = settings.targetGuid,
                homeAsBack = settings.homeAsBack,
                comboHoldKillApp = settings.comboHoldKillApp,
                virtualMouse = settings.virtualMouse,
                autoMirrorEnabled = settings.autoMirrorEnabled,
                docked = dockActive,
                manualInternalGuid = settings.manualInternalGuid,
                manualExternalGuid = settings.manualExternalGuid,
                manualExternalName = settings.manualExternalName,
                manualExternalId = settings.manualExternalId,
                favoriteExternalId = settings.favoriteExternalId,
                favoriteExternalName = settings.favoriteExternalName,
                rumble = settings.rumble,
                rumbleStrength = settings.rumbleStrength,
                touchpadMouse = settings.touchpadMouse,
                quickMenu = settings.quickMenu,
                comboTriggers = settings.comboTriggers,
                console = consoleOptions,
                rumbleState = heartbeat?.rumble,
                battery = heartbeat?.battery,
                padExtras = heartbeat?.extras,
            ),
        )
    }

    /**
     * The binding table for whichever controller is about to be mirrored.
     *
     * Keyed from the device list, because a profile belongs to the REAL controller and only the
     * device list knows which real device is behind the source path — the source itself is the
     * firmware's twin, whose identity every external pad shares. Resolved fresh on every push.
     */
    private fun mappingFor(devices: List<ControllerDevice>, sourcePath: String?): ControllerMapping {
        if (sourcePath == null) return ControllerMapping()
        val device = devices.firstOrNull { it.path == sourcePath }
        val key = device?.mappingKey ?: return ControllerMapping()
        return graph.bindingsFor(key, sourcePath, device.extrasKey)
    }

    /**
     * Wait, briefly, for the daemon just launched to write its first heartbeat, which it does moments
     * before buzzing the controller. The "on" notice is decided right after this, so it lands with
     * the buzz instead of a tick later. Returns how long it waited; never more than the post-launch
     * check would have slept anyway.
     */
    private fun awaitDaemonAnswer(): Long {
        val started = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - started < POST_LAUNCH_CHECK_MS) {
            if (graph.processRepository.answeredSinceLaunch()) {
                break
            }
            Thread.sleep(DAEMON_ANSWER_POLL_MS)
        }
        return (SystemClock.elapsedRealtime() - started).coerceAtMost(POST_LAUNCH_CHECK_MS)
    }

    private fun startMirror(request: MirrorStartRequest): Boolean {
        return runCatching {
            graph.startMirror(request)
            true
        }.getOrElse { failure ->
            AppLog.w(TAG, "Mirror start failed for ${request.source} -> ${request.target}", failure)
            updateSupervisorState(SupervisorState.MirrorStartFailed)
            false
        }
    }

    /**
     * A plain text toast, on purpose: it needs no permission, is allowed from a background service,
     * and on Android 12+ the system draws it with the app's icon next to the text. A custom-view
     * toast is blocked from the background, and a heads-up notification is exactly what game modes
     * suppress mid-game.
     *
     * A new notice replaces ours still on screen instead of queueing behind it: Android shows toasts
     * one after another, so a quick off-then-on would otherwise surface seconds late, out of step
     * with the mirror.
     */
    private fun announce(notice: MirrorStartAnnouncer.Notice?) {
        val text = when (notice) {
            MirrorStartAnnouncer.Notice.On -> R.string.mirror_on_notice
            MirrorStartAnnouncer.Notice.Off -> R.string.mirror_off_notice
            MirrorStartAnnouncer.Notice.Disconnected -> R.string.pad_disconnected_notice
            null -> return
        }
        AppLog.i(TAG, "Mirror notice: $notice")
        showToast(getString(text), Toast.LENGTH_SHORT)
    }

    private fun announceBattery(percent: Int) {
        AppLog.i(TAG, "Battery notice: $percent%")
        showToast(getString(R.string.pad_battery_notice, percent), Toast.LENGTH_LONG)
    }

    private fun showToast(text: String, length: Int) {
        if (!graph.settingsRepository.getSettings().popupMessages) {
            return
        }
        eventHandler.post {
            if (running) {
                runCatching {
                    shownToast?.cancel()
                    shownToast = Toast.makeText(applicationContext, text, length)
                        .also { it.show() }
                }.onFailure { AppLog.w(TAG, "Could not show the mirror notice", it) }
            }
        }
    }

    private fun updateSupervisorState(state: SupervisorState) {
        // An interrupt does not abort a binder transact already in flight, so a tick that was mid-call
        // when onDestroy ran finishes and arrives here afterwards. Posting then re-creates an ongoing
        // notification for a service the framework has already torn down — and ongoing means the user
        // cannot swipe it away.
        if (!running || supervisorState == state) {
            return
        }
        supervisorState = state
        notificationManager.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager.createNotificationChannel(
                NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "Mirror supervisor",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    private fun buildNotification(state: SupervisorState): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntentFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getActivity(this, 0, launchIntent, pendingIntentFlags)

        return builder
            .setContentTitle("Docking Enhancer")
            .setContentText(state.notificationText)
            .setSmallIcon(R.drawable.ic_stat_mirror)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private enum class SupervisorState(val notificationText: String) {
        WaitingForDock("Waiting for external display"),
        Disabled("Automatic mirror disabled"),
        // Device-neutral wording: support is gated on the PServerBinder service existing, not on a
        // model list, so naming one handheld here would be wrong on any other that qualifies.
        WaitingForInternalController("Waiting for built-in controller"),
        WaitingForExternalController("Waiting for external controller"),
        Starting("Starting dock mirror"),
        Active("Dock mirror active"),
        Restarting("Restarting dock mirror"),
        MirrorStartFailed("Could not start the mirror"),
        Error("Mirror supervisor error"),
    }

    companion object {
        private const val TAG = "InputMirrorSupervisor"
        private const val NOTIFICATION_ID = 1001
        const val NOTIFICATION_CHANNEL_ID = "input_mirror_supervisor"
        // Longer than a no is remembered (PServerExec), so that each try really asks.
        private const val SUPPORT_RETRY_MS = 6000L
        private const val SUPPORT_TRIES = 5
        private const val SUPERVISOR_INTERVAL_MS = 2500L
        private const val SUPERVISOR_IDLE_INTERVAL_MS = 8000L
        private const val SUPERVISOR_WAITING_FOR_DEVICE_INTERVAL_MS = 6000L
        private const val SUPERVISOR_ERROR_INTERVAL_MS = 15000L
        private const val RESTART_THROTTLE_MS = 10000L
        private const val START_RETRY_BACKOFF_MS = 60000L
        // Launches allowed inside the throttle window when the previous daemon died on arrival.
        private const val MAX_QUICK_START_RETRIES = 2
        // Look again just after the starting grace (1.5s) runs out: that is the first tick that can
        // tell a daemon that died on arrival from one still coming up, and so the earliest a quick
        // retry can fire.
        private const val POST_LAUNCH_CHECK_MS = 1800L
        private const val DAEMON_ANSWER_POLL_MS = 50L
        // Quiet period after the last controller event before the supervisor decides.
        private const val DEVICE_SETTLE_MS = 250L
        // Quiet period after the last display event: long enough to ride out an HDMI blink, short
        // enough that docking still feels immediate.
        private const val DISPLAY_SETTLE_MS = 500L
    }
}
