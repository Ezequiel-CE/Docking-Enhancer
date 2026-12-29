package com.odininputmirror.domain.usecase

import com.odininputmirror.domain.model.CaptureKind
import com.odininputmirror.domain.model.CaptureRead
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.findSavedControllerDevice
import com.odininputmirror.domain.repository.DockStateRepository
import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorUseCaseTest {
    /**
     * The start records WHICH mirror runs, never the option flags: those are the user's settings,
     * and the request carries the values from the start of the tick. Writing them back undid a
     * toggle flipped while the launch was in flight (the request still said the old value).
     */
    @Test
    fun startMirrorStartsProcessThenPersistsWhichMirrorStarted() {
        val process = FakeMirrorProcessRepository()
        // The user has since turned both options off; the request still carries them on.
        val settings = FakeMirrorSettingsRepository(MirrorSettings(homeAsBack = false, comboHoldKillApp = false))
        val request = mirrorRequest(
            source = "/dev/input/event9",
            target = "/dev/input/event2",
            sourceGuid = "external-guid",
            targetGuid = "local-guid",
            homeAsBack = true,
            comboHoldKillApp = true,
        )

        StartMirrorUseCase(process, settings, nowMillis = { 1234L })(request)

        assertEquals(listOf(request), process.startRequests)
        assertEquals(
            MirrorSettings(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                sourceGuid = "external-guid",
                targetGuid = "local-guid",
                homeAsBack = false,
                comboHoldKillApp = false,
                expectedRunning = true,
                startedAt = 1234L,
            ),
            settings.state,
        )
    }

    @Test
    fun stopMirrorStopsProcessClearsFilesAndMarksMirrorAsNotExpected() {
        val process = FakeMirrorProcessRepository()
        val settings = FakeMirrorSettingsRepository(
            MirrorSettings(source = "/dev/input/event9", target = "/dev/input/event2", expectedRunning = true),
        )

        StopMirrorUseCase(process, settings)()

        assertEquals(1, process.stopCount)
        assertEquals(1, process.clearProcessFilesCount)
        assertFalse(settings.state.expectedRunning)
    }

    @Test
    fun stopMirrorStillClearsFilesAndMarksNotExpectedWhenStopFails() {
        val process = FakeMirrorProcessRepository(throwOnStop = true)
        val settings = FakeMirrorSettingsRepository(
            MirrorSettings(source = "/dev/input/event9", target = "/dev/input/event2", expectedRunning = true),
        )

        runCatching { StopMirrorUseCase(process, settings)() }

        assertEquals(1, process.stopCount)
        assertEquals(1, process.clearProcessFilesCount)
        assertFalse(settings.state.expectedRunning)
    }

    @Test
    fun getMirrorStatusReturnsRunningCheckAndPersistedSettings() {
        val process = FakeMirrorProcessRepository(running = true)
        val settings = FakeMirrorSettingsRepository(
            MirrorSettings(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                sourceGuid = "external-guid",
                targetGuid = "local-guid",
                homeAsBack = true,
                comboHoldKillApp = false,
                expectedRunning = true,
            ),
        )

        val status = GetMirrorStatusUseCase(process, settings, FakeDockStateRepository(docked = true))()

        assertTrue(status.running)
        assertTrue(status.expectedRunning)
        assertEquals("/dev/input/event9", status.source)
        assertEquals("/dev/input/event2", status.target)
        assertEquals("external-guid", status.sourceGuid)
        assertEquals("local-guid", status.targetGuid)
        assertTrue(status.homeAsBack)
        assertFalse(status.comboHoldKillApp)
        assertTrue(status.docked)
        assertEquals(1, process.isRunningCount)
    }

    @Test
    fun findSavedDevicePrefersGuidBeforePath() {
        val devices = listOf(
            externalController(path = "/dev/input/event9", guid = "old-path-device"),
            externalController(path = "/dev/input/event11", guid = "external-guid"),
        )

        val found = devices.findSavedControllerDevice(
            path = "/dev/input/event9",
            guid = "external-guid",
        )

        assertEquals("/dev/input/event11", found?.path)
    }

    @Test
    fun findSavedDeviceFallsBackToPathWhenGuidIsMissingOrUnknown() {
        val devices = listOf(externalController(path = "/dev/input/event9", guid = "external-guid"))

        val foundWithoutGuid = devices.findSavedControllerDevice(
            path = "/dev/input/event9",
            guid = null,
        )
        val foundWithUnknownGuid = devices.findSavedControllerDevice(
            path = "/dev/input/event9",
            guid = "unknown-guid",
        )

        assertEquals("/dev/input/event9", foundWithoutGuid?.path)
        assertEquals("/dev/input/event9", foundWithUnknownGuid?.path)
    }

    @Test
    fun findSavedDeviceReturnsNullWithoutUsableIdentity() {
        val devices = listOf(externalController())

        assertNull(devices.findSavedControllerDevice(path = null, guid = null))
        assertNull(devices.findSavedControllerDevice(path = "/dev/input/missing", guid = "missing"))
    }

    @Test
    fun setMirrorOptionsPersistIndividualFlagsWithoutChangingOtherSettings() {
        val settings = FakeMirrorSettingsRepository(
            MirrorSettings(source = "/dev/input/event9", target = "/dev/input/event2", expectedRunning = true),
        )

        SetHomeAsBackEnabledUseCase(settings)(true)
        SetComboHoldKillAppEnabledUseCase(settings)(true)
        SetVirtualMouseEnabledUseCase(settings)(true)
        SetTouchpadMouseEnabledUseCase(settings)(true)

        assertTrue(settings.state.homeAsBack)
        assertTrue(settings.state.comboHoldKillApp)
        assertTrue(settings.state.virtualMouse)
        assertTrue(settings.state.touchpadMouse)
        assertTrue(settings.state.expectedRunning)
        assertEquals("/dev/input/event9", settings.state.source)
        assertEquals("/dev/input/event2", settings.state.target)
    }

    @Test
    fun startMirrorPropagatesVirtualMouseFlagWithoutRewritingTheSetting() {
        val process = FakeMirrorProcessRepository()
        // Stored off: the user switched it off after the tick built this request.
        val settings = FakeMirrorSettingsRepository()
        val request = mirrorRequest(virtualMouse = true)

        StartMirrorUseCase(process, settings, nowMillis = { 1L })(request)

        assertTrue(process.startRequests.single().virtualMouse)
        assertFalse(settings.state.virtualMouse)
    }

    @Test
    fun getMirrorStatusReflectsVirtualMouseSetting() {
        val process = FakeMirrorProcessRepository(running = true)
        val settings = FakeMirrorSettingsRepository(MirrorSettings(virtualMouse = true))

        val status = GetMirrorStatusUseCase(process, settings, FakeDockStateRepository())()

        assertTrue(status.virtualMouse)
    }

    @Test
    fun autoMirrorPropagatesVirtualMouseFlagIntoStartRequest() {
        val firstExternal = externalController(path = "/dev/input/event9", guid = "first-external")
        val local = localController(path = "/dev/input/event2", guid = "odin-internal")

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(local, firstExternal),
            settings = MirrorSettings(virtualMouse = true),
            mirrorRunning = false,
        )

        assertEquals(
            AutoMirrorDecision.Start(
                mirrorRequest(
                    source = "/dev/input/event9",
                    target = "/dev/input/event2",
                    sourceGuid = "first-external",
                    targetGuid = "odin-internal",
                    virtualMouse = true,
                )
            ),
            decision,
        )
    }

    /**
     * With no pick, a pad that arrives while another is mirrored must not take the mirror over: it
     * did whenever it sorted first, and every tick that reordered the list swapped pads again.
     * Measured on the Odin with two virtual pads (app.sh, scenario B).
     */
    @Test
    fun autoMirrorKeepsTheMirroredPadWhenAnotherArrives() {
        val mirrored = externalController(path = "/dev/input/event12", guid = "gamesir")
        val newcomer = externalController(path = "/dev/input/event15", guid = "generic")
        val local = localController(path = "/dev/input/event2", guid = "odin-internal")
        val settings = MirrorSettings(
            source = "/dev/input/event12",
            sourceGuid = "gamesir",
            target = "/dev/input/event2",
            targetGuid = "odin-internal",
            expectedRunning = true,
        )

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(local, newcomer, mirrored),
            settings = settings,
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.Running, decision)
    }

    /** The mirrored pad gone, the one left is taken: keeping the old source is no reason to wait. */
    @Test
    fun autoMirrorMovesToThePadLeftWhenTheMirroredOneGoes() {
        val left = externalController(path = "/dev/input/event15", guid = "generic")
        val local = localController()
        val settings = MirrorSettings(source = "/dev/input/event12", sourceGuid = "gamesir", target = local.path, targetGuid = local.guid)

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(local, left),
            settings = settings,
            mirrorRunning = false,
        )

        assertEquals(
            AutoMirrorDecision.Start(mirrorRequest(source = "/dev/input/event15", sourceGuid = "generic")),
            decision,
        )
    }

    @Test
    fun autoMirrorStopsWhenDockIsInactive() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = false,
            devices = reconnectedControllers(),
            settings = MirrorSettings(),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.StopForDock, decision)
    }

    @Test
    fun autoMirrorWaitsForInternalController() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(externalController()),
            settings = MirrorSettings(),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.WaitingForInternalController, decision)
    }

    @Test
    fun autoMirrorPrefersTheManuallyPickedExternalController() {
        val virtualMouse = externalController(path = "/dev/input/event5", guid = "virtual-mouse", controllerNumber = 2)
        val realPad = externalController(path = "/dev/input/event9", guid = "real-pad", controllerNumber = 3)

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), virtualMouse, realPad),
            settings = MirrorSettings(manualExternalGuid = "real-pad"),
            mirrorRunning = false,
        )

        assertEquals(
            AutoMirrorDecision.Start(mirrorRequest(source = "/dev/input/event9", sourceGuid = "real-pad")),
            decision,
        )
    }

    // As on a real RP5: the virtual mouse and the external pad's twin are both 2022:3001, so their
    // guids are identical and the mouse, listed first, wins any match on the guid alone.
    @Test
    fun autoMirrorTellsThePickedPadFromADeviceSharingItsGuidByName() {
        val sharedGuid = "00000000000030010000000000002022"
        val virtualMouse = externalController(
            path = "/dev/input/event9",
            guid = sharedGuid,
            controllerNumber = 2,
            name = "Retroid Pocket Virtual Mouse",
        )
        val pad = externalController(
            path = "/dev/input/event11",
            guid = sharedGuid,
            controllerNumber = 3,
            name = "Nintendo Switch Pro Controller",
        )

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), virtualMouse, pad),
            settings = MirrorSettings(
                manualExternalGuid = sharedGuid,
                manualExternalName = "Nintendo Switch Pro Controller",
            ),
            mirrorRunning = false,
        )

        assertEquals(
            AutoMirrorDecision.Start(mirrorRequest(source = "/dev/input/event11", sourceGuid = sharedGuid)),
            decision,
        )
    }

    @Test
    fun autoMirrorTellsTwoPadsOfOneModelApartByTheirStableId() {
        // Both republished by the firmware: same twin guid, same name. Only the id says which one.
        val twinGuid = "00000000000001110000000000002020"
        val first = externalController(
            path = "/dev/input/event9", guid = twinGuid, controllerNumber = 2,
            name = "GameSir-Tegenaria Lite", stableId = "uniq/aaaa",
        )
        val second = externalController(
            path = "/dev/input/event11", guid = twinGuid, controllerNumber = 3,
            name = "GameSir-Tegenaria Lite", stableId = "uniq/bbbb",
        )

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), first, second),
            settings = MirrorSettings(
                manualExternalGuid = twinGuid,
                manualExternalName = "GameSir-Tegenaria Lite",
                manualExternalId = "uniq/bbbb",
            ),
            mirrorRunning = false,
        )

        assertEquals(
            AutoMirrorDecision.Start(mirrorRequest(source = "/dev/input/event11", sourceGuid = twinGuid)),
            decision,
        )
    }

    @Test
    fun autoMirrorFollowsThePickedPadWhenTheFirmwareUntwinsIt() {
        // Picked while twinned (guid 2020:0111); now read from its own node under its real guid.
        val untwinned = externalController(
            path = "/dev/input/event11", guid = "000000000000301c0000000000002dc8",
            name = "8BitDo 8BitDo Ultimate 2C Wireless Controller", stableId = "uniq/e4aa8fa3ba",
        )
        val otherTwin = externalController(
            path = "/dev/input/event9", guid = "00000000000001110000000000002020", controllerNumber = 3,
            name = "Microsoft X-Box 360 pad", stableId = "045e:028e/phys/usb-1.4.3/input0",
        )

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), otherTwin, untwinned),
            settings = MirrorSettings(
                manualExternalGuid = "00000000000001110000000000002020",
                manualExternalName = "8BitDo 8BitDo Ultimate 2C Wireless Controller",
                manualExternalId = "uniq/e4aa8fa3ba",
            ),
            mirrorRunning = false,
        )

        assertEquals(
            AutoMirrorDecision.Start(
                mirrorRequest(source = "/dev/input/event11", sourceGuid = "000000000000301c0000000000002dc8"),
            ),
            decision,
        )
    }

    @Test
    fun autoMirrorFallsBackToGuidAndNameWhenThePickedIdIsNotListed() {
        // A pad with no serial, replugged into another port: its id moved, its guid and name did not.
        val pad = externalController(
            path = "/dev/input/event9", guid = "twin-guid", name = "GameSir-Tegenaria Lite",
            stableId = "3537:1094/phys/usb-1.4.2/input0",
        )

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), pad),
            settings = MirrorSettings(
                manualExternalGuid = "twin-guid",
                manualExternalName = "GameSir-Tegenaria Lite",
                manualExternalId = "3537:1094/phys/usb-1.4.1/input0",
            ),
            mirrorRunning = false,
        )

        assertEquals(
            AutoMirrorDecision.Start(mirrorRequest(source = "/dev/input/event9", sourceGuid = "twin-guid")),
            decision,
        )
    }

    @Test
    fun autoMirrorWaitsWhenOnlyADeviceSharingThePickedGuidIsPresent() {
        val sharedGuid = "00000000000030010000000000002022"
        val virtualMouse = externalController(
            path = "/dev/input/event9",
            guid = sharedGuid,
            name = "Retroid Pocket Virtual Mouse",
        )

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), virtualMouse),
            settings = MirrorSettings(
                manualExternalGuid = sharedGuid,
                manualExternalName = "Nintendo Switch Pro Controller",
            ),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.WaitingForExternalController, decision)
    }

    @Test
    fun autoMirrorStopsARunningMirrorWhenThePickedExternalIsAbsent() {
        val virtualMouse = externalController(path = "/dev/input/event5", guid = "virtual-mouse")

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), virtualMouse),
            settings = MirrorSettings(
                source = "/dev/input/event5",
                target = "/dev/input/event2",
                sourceGuid = "virtual-mouse",
                targetGuid = "local-guid",
                manualExternalGuid = "real-pad",
            ),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.StopForSourceChange, decision)
    }

    @Test
    fun autoMirrorKeepsRunningOnThePickedExternal() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController(guid = "real-pad")),
            settings = MirrorSettings(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                sourceGuid = "real-pad",
                targetGuid = "local-guid",
                manualExternalGuid = "real-pad",
            ),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.Running, decision)
    }

    // Automatic mode is deliberately unchanged: no pick, no external, mirror running -> just wait.
    @Test
    fun autoMirrorOnlyWaitsWithoutAPickEvenWhileRunning() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController()),
            settings = MirrorSettings(),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.WaitingForExternalController, decision)
    }

    // A pick saved before names were recorded has only the guid, and must keep working.
    @Test
    fun autoMirrorStillHonoursAPickSavedWithoutAName() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController(guid = "real-pad")),
            settings = MirrorSettings(manualExternalGuid = "real-pad", manualExternalName = null),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.Start(mirrorRequest(sourceGuid = "real-pad")), decision)
    }

    @Test
    fun autoMirrorWaitsWhileThePickedExternalIsAbsentInsteadOfFallingBack() {
        val virtualMouse = externalController(path = "/dev/input/event5", guid = "virtual-mouse")

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), virtualMouse),
            settings = MirrorSettings(manualExternalGuid = "real-pad"),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.WaitingForExternalController, decision)
    }

    @Test
    fun autoMirrorIgnoresAManualExternalPickThatIsTheInternalController() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController()),
            settings = MirrorSettings(manualExternalGuid = "local-guid"),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.WaitingForExternalController, decision)
    }

    @Test
    fun autoMirrorWaitsForExternalController() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController()),
            settings = MirrorSettings(),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.WaitingForExternalController, decision)
    }

    @Test
    fun autoMirrorIgnoresDuplicateInternalControllerEventAsExternal() {
        val local = localController(controllerNumber = 1)
        val duplicateInternalEvent = externalController(
            path = "/dev/input/event8",
            guid = "odin-mode-secondary-node",
            controllerNumber = 1,
        )

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(local, duplicateInternalEvent),
            settings = MirrorSettings(),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.WaitingForExternalController, decision)
    }

    @Test
    fun autoMirrorStartsWithInternalTargetAndFirstExternalSource() {
        val firstExternal = externalController(path = "/dev/input/event9", guid = "first-external")
        val secondExternal = externalController(path = "/dev/input/event10", guid = "second-external")
        val local = localController(path = "/dev/input/event2", guid = "odin-internal")

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(local, firstExternal, secondExternal),
            settings = MirrorSettings(homeAsBack = true, comboHoldKillApp = true),
            mirrorRunning = false,
        )

        assertEquals(
            AutoMirrorDecision.Start(
                mirrorRequest(
                    source = "/dev/input/event9",
                    target = "/dev/input/event2",
                    sourceGuid = "first-external",
                    targetGuid = "odin-internal",
                    homeAsBack = true,
                    comboHoldKillApp = true,
                )
            ),
            decision,
        )
    }

    /**
     * The request carries the generation of the snapshot its flags came from, so the daemon is
     * started on a matching pair. Pairing old flags with a newer generation would have it
     * acknowledge a toggle it never received.
     */
    @Test
    fun autoMirrorStartRequestCarriesTheSnapshotsGeneration() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController()),
            settings = MirrorSettings(virtualMouse = true, touchpadMouse = true, quickMenu = true, configGeneration = 7L),
            mirrorRunning = false,
        )

        val start = decision as AutoMirrorDecision.Start
        assertEquals(7L, start.request.configGeneration)
        assertTrue(start.request.virtualMouse)
        assertTrue(start.request.touchpadMouse)
        assertTrue(start.request.quickMenu)
    }

    @Test
    fun autoMirrorKeepsRunningWhenSelectedDevicesMatch() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = reconnectedControllers(),
            settings = restartableSettings().copy(
                source = "/dev/input/event11",
                target = "/dev/input/event4",
            ),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.Running, decision)
    }

    @Test
    fun autoMirrorRestartsADaemonLeftOverFromBeforeAnAppUpdate() {
        // Same pads, same nodes: only the daemon binary is stale. Without the restart, the fix the
        // update shipped would not run until the next dock.
        val settings = restartableSettings().copy(source = "/dev/input/event11", target = "/dev/input/event4")
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = reconnectedControllers(),
            settings = settings,
            mirrorRunning = true,
            runningBinaryCurrent = false,
        )

        assertEquals(AutoMirrorDecision.Restart::class, decision::class)
    }

    @Test
    fun autoMirrorWaitsOutTheThrottleBeforeRestartingAStaleDaemon() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = reconnectedControllers(),
            settings = restartableSettings().copy(source = "/dev/input/event11", target = "/dev/input/event4"),
            mirrorRunning = true,
            restartAllowed = false,
            runningBinaryCurrent = false,
        )

        assertEquals(AutoMirrorDecision.WaitingForRestartThrottle, decision)
    }

    @Test
    fun autoMirrorAlwaysPassesTheExternalsHideNode() {
        // Hiding the external is the default behaviour, not a toggle.
        val external = externalController(
            path = "/dev/input/event9",
            guid = "ext",
            hideNodePath = "/dev/input/event10",
        )
        val local = localController(path = "/dev/input/event2", guid = "odin")

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(local, external),
            settings = MirrorSettings(),
            mirrorRunning = false,
        )

        assertEquals(listOf("/dev/input/event10"), (decision as AutoMirrorDecision.Start).request.hideNodes)
    }

    @Test
    fun autoMirrorCarriesTheBuiltInPadsNintendoLayout() {
        val external = externalController(path = "/dev/input/event9", guid = "ext")
        val local = localController(path = "/dev/input/event2", guid = "odin").copy(nintendoLayout = true)

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(local, external),
            settings = MirrorSettings(),
            mirrorRunning = false,
        )

        assertTrue((decision as AutoMirrorDecision.Start).request.nintendoLayout)
    }

    @Test
    fun autoMirrorHideNodesEmptyWhenExternalHasNoHideNode() {
        val external = externalController(path = "/dev/input/event9", guid = "ext", hideNodePath = null)
        val local = localController(path = "/dev/input/event2", guid = "odin")

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(local, external),
            settings = MirrorSettings(),
            mirrorRunning = false,
        )

        assertTrue((decision as AutoMirrorDecision.Start).request.hideNodes.isEmpty())
    }

    @Test
    fun autoMirrorPushesSettingsInsteadOfRestartingWhenOptionsChanged() {
        // The user toggled an option, so the settings have moved to a newer generation than the one
        // the running daemon reports. Same devices, still running: it needs the new config handed
        // to it, NOT a restart — a restart would release the grab and flash the pad visible.
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = reconnectedControllers(),
            settings = restartableSettings().copy(
                source = "/dev/input/event11",
                target = "/dev/input/event4",
                virtualMouse = true,
                configGeneration = 5L,
            ),
            mirrorRunning = true,
            appliedGeneration = 4L,
        )

        assertEquals(AutoMirrorDecision.ApplyLiveSettings, decision)
    }

    @Test
    fun autoMirrorIsRunningOnceTheDaemonAcknowledgesTheGeneration() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = reconnectedControllers(),
            settings = restartableSettings().copy(
                source = "/dev/input/event11",
                target = "/dev/input/event4",
                configGeneration = 5L,
            ),
            mirrorRunning = true,
            appliedGeneration = 5L,
        )

        assertEquals(AutoMirrorDecision.Running, decision)
    }

    @Test
    fun autoMirrorLeavesADaemonAloneUntilItReportsAGeneration() {
        // A daemon that has not answered yet is not a stale one. Treating silence as staleness would
        // push settings at it on every tick of its startup window.
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = reconnectedControllers(),
            settings = restartableSettings().copy(
                source = "/dev/input/event11",
                target = "/dev/input/event4",
                virtualMouse = true,
                configGeneration = 5L,
            ),
            mirrorRunning = true,
            appliedGeneration = null,
        )

        assertEquals(AutoMirrorDecision.Running, decision)
    }

    @Test
    fun autoMirrorRestartsWhenExternalControllerChanges() {
        val newExternal = externalController(path = "/dev/input/event12", guid = "new-external")
        val local = localController(path = "/dev/input/event4", guid = "local-guid")

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(local, newExternal),
            settings = restartableSettings().copy(
                source = "/dev/input/event11",
                target = "/dev/input/event4",
            ),
            mirrorRunning = true,
        )

        assertEquals(
            AutoMirrorDecision.Restart(
                mirrorRequest(
                    source = "/dev/input/event12",
                    target = "/dev/input/event4",
                    sourceGuid = "new-external",
                    targetGuid = "local-guid",
                    homeAsBack = true,
                    comboHoldKillApp = true,
                )
            ),
            decision,
        )
    }

    // -- favourite ---------------------------------------------------------------

    @Test
    fun favoriteIsMirroredOverTheFirstConnectedPadOfTheSameModel() {
        val first = externalController(path = "/dev/input/event9", stableId = "pad/uniq/aa")
        val favorite = externalController(path = "/dev/input/event11", controllerNumber = 3, stableId = "pad/uniq/bb")

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), first, favorite),
            settings = MirrorSettings(favoriteExternalId = "pad/uniq/bb"),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.Start(mirrorRequest(source = "/dev/input/event11")), decision)
    }

    @Test
    fun favoriteOutranksAManualPick() {
        val picked = externalController(path = "/dev/input/event9", guid = "picked", stableId = "a")
        val favorite = externalController(path = "/dev/input/event11", controllerNumber = 3, stableId = "b")

        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), picked, favorite),
            settings = MirrorSettings(manualExternalGuid = "picked", favoriteExternalId = "b"),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.Start(mirrorRequest(source = "/dev/input/event11")), decision)
    }

    @Test
    fun anAbsentFavoriteIsWaitedForEvenWithAnotherPadConnected() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController(stableId = "other")),
            settings = MirrorSettings(favoriteExternalId = "favorite"),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.WaitingForExternalController, decision)
    }

    @Test
    fun aMirrorOfAnotherPadIsStoppedWhileTheFavoriteIsAway() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController(stableId = "other")),
            settings = restartableSettings().copy(favoriteExternalId = "favorite"),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.StopForSourceChange, decision)
    }

    @Test
    fun theFavoriteAlreadyBeingMirroredKeepsRunning() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController(stableId = "favorite")),
            settings = restartableSettings().copy(source = "/dev/input/event9", favoriteExternalId = "favorite"),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.Running, decision)
    }

    @Test
    fun clearingTheFavoriteFallsBackToTheFirstConnectedPad() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController(stableId = "other")),
            settings = MirrorSettings(favoriteExternalId = null),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.Start(mirrorRequest()), decision)
    }

    @Test
    fun aFavoriteSavedWithItsModelSurvivesTheModeSwitch() {
        // Saved before ids dropped the model, while the pad was in Switch mode; it now reports X-input.
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(
                localController(),
                externalController(path = "/dev/input/event8", stableId = "uniq/other"),
                externalController(stableId = "uniq/e4aa8fa3ba"),
            ),
            settings = MirrorSettings(favoriteExternalId = "2dc8:301b/uniq/e4aa8fa3ba"),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.Start(mirrorRequest()), decision)
    }

    @Test
    fun aFavoriteByUsbPortIsNotMatchedByASerialAlone() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController(stableId = "1234:5678/phys/usb-1")),
            settings = MirrorSettings(favoriteExternalId = "abcd:ef01/phys/usb-1"),
            mirrorRunning = false,
        )

        assertEquals(AutoMirrorDecision.WaitingForExternalController, decision)
    }

    @Test
    fun aNodeToHideThatTheRunningMirrorWasNotGivenIsHiddenLive() {
        // The firmware twinned the pad after the mirror started: the new twin must be hidden too, and
        // a restart for it would cut the game off seconds after plugging the pad.
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController(hideNodePath = "/dev/input/event12")),
            settings = restartableSettings(),
            mirrorRunning = true,
            appliedGeneration = 0L,
        )

        assertEquals(AutoMirrorDecision.HideNodes(listOf("/dev/input/event12")), decision)
    }

    @Test
    fun aLateNodeWaitsForADaemonThatHasNotReportedYet() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController(hideNodePath = "/dev/input/event12")),
            settings = restartableSettings(),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.Running, decision)
    }

    @Test
    fun lateNodesAreRecordedOnlyOnceTheDaemonWasTold() {
        val process = FakeMirrorProcessRepository(running = true)
        val settings = FakeMirrorSettingsRepository(MirrorSettings(startedHideNodes = listOf("/dev/input/event9")))
        val hide = HideLateNodesUseCase(process, settings)

        process.hideDelivered = false
        assertFalse(hide(listOf("/dev/input/event12")))
        assertEquals(listOf("/dev/input/event9"), settings.state.startedHideNodes)

        process.hideDelivered = true
        assertTrue(hide(listOf("/dev/input/event12")))
        assertEquals(listOf("/dev/input/event9", "/dev/input/event12"), settings.state.startedHideNodes)
    }

    @Test
    fun theSameNodesToHideKeepTheMirrorRunning() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController(hideNodePath = "/dev/input/event12")),
            settings = restartableSettings().copy(startedHideNodes = listOf("/dev/input/event12")),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.Running, decision)
    }

    @Test
    fun aHiddenNodeNoLongerAskedForDoesNotRestartTheMirror() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), externalController()),
            settings = restartableSettings().copy(startedHideNodes = listOf("/dev/input/event12")),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.Running, decision)
    }

    // A USB XInput pad read over usbfs: no /dev/input node, and nothing to hide.
    private fun usbPad() = ControllerDevice(
        name = "Controller",
        path = "usb:001:007:0",
        guid = "usb-pad",
        controllerNumber = 0,
        stableId = "2dc8:310a/usb/1-1",
    )

    @Test
    fun startRequestCarriesUsbSource() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), usbPad()),
            settings = MirrorSettings(),
            mirrorRunning = false,
        )

        val request = (decision as AutoMirrorDecision.Start).request
        assertEquals("usb:001:007:0", request.source)
        assertTrue(request.hideNodes.isEmpty())
    }

    // The daemon detaching xpad from the pad changes nothing the decision looks at: the pad keeps
    // its usbfs path and identity, so the running mirror is left alone.
    @Test
    fun detachKeepsTheSameController() {
        val decision = ResolveAutoMirrorDecisionUseCase()(
            dockActive = true,
            devices = listOf(localController(), usbPad()),
            settings = MirrorSettings(
                source = "usb:001:007:0",
                target = "/dev/input/event2",
                sourceGuid = "usb-pad",
                targetGuid = "local-guid",
                favoriteExternalId = "2dc8:310a/usb/1-1",
            ),
            mirrorRunning = true,
        )

        assertEquals(AutoMirrorDecision.Running, decision)
    }

    private fun restartableSettings() = MirrorSettings(
        source = "/dev/input/event9",
        target = "/dev/input/event2",
        sourceGuid = "external-guid",
        targetGuid = "local-guid",
        homeAsBack = true,
        comboHoldKillApp = true,
        expectedRunning = true,
    )

    private fun reconnectedControllers() = listOf(
        externalController(path = "/dev/input/event11", guid = "external-guid"),
        localController(path = "/dev/input/event4", guid = "local-guid"),
    )

    private fun mirrorRequest(
        source: String = "/dev/input/event9",
        target: String = "/dev/input/event2",
        sourceGuid: String? = "external-guid",
        targetGuid: String? = "local-guid",
        homeAsBack: Boolean = false,
        comboHoldKillApp: Boolean = false,
        virtualMouse: Boolean = false,
    ) = MirrorStartRequest(
        source = source,
        target = target,
        sourceGuid = sourceGuid,
        targetGuid = targetGuid,
        homeAsBack = homeAsBack,
        comboHoldKillApp = comboHoldKillApp,
        virtualMouse = virtualMouse,
    )

    private fun externalController(
        path: String = "/dev/input/event9",
        guid: String = "external-guid",
        controllerNumber: Int = 2,
        hideNodePath: String? = null,
        name: String = "External Controller",
        stableId: String? = null,
    ) = ControllerDevice(
        name = name,
        path = path,
        guid = guid,
        controllerNumber = controllerNumber,
        handlers = listOf("event${path.substringAfterLast("event")}"),
        hideNodePath = hideNodePath,
        stableId = stableId,
    )

    private fun localController(
        path: String = "/dev/input/event2",
        guid: String = "local-guid",
        controllerNumber: Int = 1,
    ) = ControllerDevice(
        name = "Odin Controller",
        path = path,
        guid = guid,
        controllerNumber = controllerNumber,
        handlers = listOf("event${path.substringAfterLast("event")}"),
        isInternal = true,
    )
}

private class FakeMirrorProcessRepository(
    private val running: Boolean = false,
    private val throwOnStop: Boolean = false,
) : MirrorProcessRepository {
    val startRequests = mutableListOf<MirrorStartRequest>()
    var stopCount = 0
    var isRunningCount = 0
    var clearProcessFilesCount = 0

    override fun start(request: MirrorStartRequest) {
        startRequests += request
    }

    override fun stop() {
        stopCount += 1
        if (throwOnStop) {
            throw IllegalStateException("Stop failed")
        }
    }

    override fun isRunning(): Boolean {
        isRunningCount += 1
        return running
    }

    override fun clearProcessFiles() {
        clearProcessFilesCount += 1
    }

    override fun healOrphanedHideNodes() {}

    val liveSettingsPushes = mutableListOf<MirrorSettings>()
    var reloadDelivered = true
    var reportedGeneration: Long? = null

    override fun applyLiveSettings(settings: MirrorSettings, mapping: ControllerMapping): Boolean {
        liveSettingsPushes += settings
        return reloadDelivered
    }

    var hideDelivered = true
    override fun hideNodes(nodes: List<String>): Boolean = hideDelivered

    override fun appliedConfigGeneration(): Long? = reportedGeneration

    val captureCommands = mutableListOf<String>()

    override fun beginCapture(kind: CaptureKind): Boolean {
        captureCommands += "begin:$kind"
        return true
    }

    override fun endCapture(): Boolean {
        captureCommands += "end"
        return true
    }

    override fun readCaptures(offset: Long): CaptureRead = CaptureRead(offset = offset)

    override fun clearCaptures() {
        captureCommands += "clear"
    }
}

private class FakeMirrorSettingsRepository(
    initialState: MirrorSettings = MirrorSettings(),
) : MirrorSettingsRepository {
    var state = initialState

    override fun getSettings(): MirrorSettings = state

    override fun saveStarted(request: MirrorStartRequest, startedAt: Long) {
        state = state.copy(
            source = request.source,
            target = request.target,
            sourceGuid = request.sourceGuid,
            targetGuid = request.targetGuid,
            expectedRunning = true,
            startedAt = startedAt,
        )
    }

    override fun addStartedHideNodes(nodes: List<String>) {
        state = state.copy(startedHideNodes = state.startedHideNodes + nodes)
    }

    override fun setExpectedRunning(expectedRunning: Boolean) {
        state = state.copy(expectedRunning = expectedRunning)
    }

    override fun setHomeAsBackEnabled(enabled: Boolean) {
        state = state.copy(homeAsBack = enabled)
    }

    override fun setComboHoldKillAppEnabled(enabled: Boolean) {
        state = state.copy(comboHoldKillApp = enabled)
    }

    override fun setPopupMessagesEnabled(enabled: Boolean) {
        state = state.copy(popupMessages = enabled)
    }

    override fun setQuickMenuEnabled(enabled: Boolean) {
        state = state.copy(quickMenu = enabled)
    }

    override fun setTouchpadMouseEnabled(enabled: Boolean) {
        state = state.copy(touchpadMouse = enabled)
    }

    override fun setVirtualMouseEnabled(enabled: Boolean) {
        state = state.copy(virtualMouse = enabled)
    }

    override fun setRumbleStrength(percent: Int) {
        state = state.copy(rumbleStrength = percent)
    }

    override fun setRumbleEnabled(enabled: Boolean) {
        state = state.copy(rumble = enabled)
    }

    override fun bumpConfigGeneration() {
        state = state.copy(configGeneration = state.configGeneration + 1)
    }

    override fun setComboTrigger(action: ComboAction, trigger: ComboTrigger) {
        state = state.copy(
            comboTriggers = state.comboTriggers.with(action, trigger),
            configGeneration = state.configGeneration + 1,
        )
    }

    override fun resetComboTriggers() {
        state = state.copy(comboTriggers = ComboTriggers.DEFAULT, configGeneration = state.configGeneration + 1)
    }

    override fun setAutoMirrorEnabled(enabled: Boolean) {
        state = state.copy(autoMirrorEnabled = enabled)
    }

    override fun setManualInternalController(guid: String?) {
        state = state.copy(manualInternalGuid = guid)
    }

    override fun setManualExternalController(guid: String?, name: String?, id: String?) {
        state = state.copy(manualExternalGuid = guid, manualExternalName = name, manualExternalId = id)
    }

    override fun setFavoriteExternalController(id: String?, name: String?) {
        state = state.copy(favoriteExternalId = id, favoriteExternalName = name)
    }
}

private class FakeDockStateRepository(
    private val docked: Boolean = false,
) : DockStateRepository {
    override fun isDockActive(): Boolean = docked
}
