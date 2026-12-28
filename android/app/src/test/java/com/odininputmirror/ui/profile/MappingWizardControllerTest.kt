package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.CaptureKind
import com.odininputmirror.domain.model.CaptureRead
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.TargetTraits
import com.odininputmirror.domain.model.odinFallbackTraits
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SdlSource
import com.odininputmirror.domain.profile.UserProfile
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import com.odininputmirror.domain.repository.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MappingWizardControllerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val read = Layout(setOf(0x130, 0x131, 0x133, 0x134), setOf(0x00, 0x01))
    private val key = MappingKey("2dc8:3106")

    @Before
    fun installMainDispatcher() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun pressAdvances() {
        val process = FakeProcess()
        val controller = controllerWith(process = process)
        controller.openAndAwait()
        process.deliver(CaptureResult.Button(0x131))
        awaitUntil("the press never advanced the wizard") { controller.state.value.wizard.index == 1 }
        assertEquals(SdlSource.Button(1), controller.state.value.wizard.captured[GamepadRole.A])
    }

    @Test
    fun finishSavesWithReadFingerprintAndBumps() {
        val process = FakeProcess()
        val profiles = FakeProfiles()
        val settings = FakeSettings()
        val controller = controllerWith(process = process, profiles = profiles, settings = settings)
        controller.openAndAwait()
        process.deliver(CaptureResult.Button(0x131))
        awaitUntil("never advanced") { controller.state.value.wizard.index == 1 }
        controller.finishLeavingRest()
        awaitUntil("never saved") { profiles.saved != null }
        assertEquals("a:b1", profiles.saved!!.mapping.format())
        assertEquals(read, profiles.saved!!.fingerprint)
        awaitUntil("never bumped") { settings.bumps == 1 }
    }

    @Test
    fun finishWithoutPressesSavesNothing() {
        val profiles = FakeProfiles()
        val controller = controllerWith(profiles = profiles)
        controller.openAndAwait()
        controller.finishLeavingRest()
        awaitUntil("never finished") { controller.state.value.saved }
        assertEquals(null, profiles.saved)
    }

    @Test
    fun cancelWritesNothing() {
        val process = FakeProcess()
        val profiles = FakeProfiles()
        val controller = controllerWith(process = process, profiles = profiles)
        controller.openAndAwait()
        process.deliver(CaptureResult.Button(0x131))
        awaitUntil("never advanced") { controller.state.value.wizard.index == 1 }
        controller.cancel()
        Thread.sleep(200)
        assertEquals(null, profiles.saved)
        assertTrue("capture left open", process.calls.last() == "endCapture")
    }

    @Test
    fun mappingOneControlSavesAfterOnePress() {
        val process = FakeProcess()
        val profiles = FakeProfiles()
        val controller = controllerWith(process = process, profiles = profiles)
        controller.open("Test pad", key, startFrom = null, only = GamepadRole.X)
        awaitUntil("the wizard never opened") { controller.state.value.open }
        assertEquals(GamepadRole.X, controller.state.value.current?.role)
        process.deliver(CaptureResult.Button(0x134))
        awaitUntil("one press never saved") { controller.state.value.saved }
        assertEquals(setOf(GamepadRole.X), profiles.saved?.mapping?.entries?.keys)
    }

    @Test
    fun skippingTheOnlyControlLeavesWithoutSaving() {
        val profiles = FakeProfiles()
        val controller = controllerWith(profiles = profiles)
        controller.open("Test pad", key, startFrom = null, only = GamepadRole.X)
        awaitUntil("the wizard never opened") { controller.state.value.open }
        controller.skip()
        awaitUntil("skip did not leave") { !controller.state.value.open }
        assertEquals(null, profiles.saved)
    }

    @Test
    fun aStepWithNoPressIsSkippedSoTheControllerAloneCanGetThrough() {
        val controller = controllerWith(stepTimeoutMs = 150L)
        controller.openAndAwait()
        awaitUntil("an idle step was never skipped") { controller.state.value.wizard.index >= 1 }
    }

    @Test
    fun mappingOneControlWithNoPressLeavesWithoutSaving() {
        val profiles = FakeProfiles()
        val controller = controllerWith(profiles = profiles, stepTimeoutMs = 150L)
        controller.open("Test pad", key, startFrom = null, only = GamepadRole.X)
        awaitUntil("an idle single mapping never ended") { controller.state.value.saved }
        assertEquals(null, profiles.saved)
    }

    @Test
    fun onAPadTheConsoleTranslatesPressesBecomeRemaps() {
        val process = FakeProcess()
        val profiles = FakeProfiles()
        val controller = controllerWith(process = process, profiles = profiles)
        controller.open("Test pad", key, startFrom = null, only = GamepadRole.A, asRemaps = true)
        awaitUntil("the wizard never opened") { controller.state.value.open }
        // B's code, pressed when asked for A: B should act as A.
        process.deliver(CaptureResult.Button(0x131))
        awaitUntil("never saved") { controller.state.value.saved }
        assertEquals(null, profiles.saved)
        assertEquals(RoleTarget(GamepadRole.A), profiles.remapsSaved?.targetOf(GamepadRole.B))
    }

    @Test
    fun theTailOfAnAcceptedPressDoesNotFillTheNextStep() {
        // A trigger reports its axis first and its digital button at the end of its travel: the
        // second event must not answer the step after the one the first answered.
        val process = FakeProcess()
        val controller = controllerWith(process = process)
        controller.openAndAwait()
        process.deliver(CaptureResult.Button(0x131))
        awaitUntil("the press never advanced the wizard") { controller.state.value.wizard.index == 1 }
        Thread.sleep(100)
        process.deliver(CaptureResult.Button(0x130))
        Thread.sleep(1_500)
        assertEquals(1, controller.state.value.wizard.index)
    }

    @Test
    fun theScreenIsToldWhileAPressSettles() {
        val process = FakeProcess()
        val controller = controllerWith(process = process)
        controller.openAndAwait()
        process.deliver(CaptureResult.Button(0x131))
        awaitUntil("never said it was settling") { controller.state.value.settling }
        awaitUntil("never stopped settling") { !controller.state.value.settling }
        assertEquals(1, controller.state.value.wizard.index)
    }

    @Test
    fun pressingAControlAlreadySetSkipsTheStep() {
        val process = FakeProcess()
        val controller = controllerWith(process = process)
        controller.openAndAwait()
        process.deliver(CaptureResult.Button(0x131))
        awaitUntil("the press never advanced the wizard") { controller.state.value.wizard.index == 1 }
        awaitUntil("never stopped settling") { !controller.state.value.settling }
        process.deliver(CaptureResult.Button(0x131))
        awaitUntil("the repeat never skipped") { controller.state.value.wizard.index == 2 }
        assertEquals(false, GamepadRole.B in controller.state.value.wizard.captured)
    }

    @Test
    fun timingOutOnTheLastStepSavesWhatWasPressed() {
        val process = FakeProcess()
        val profiles = FakeProfiles()
        val controller = controllerWith(process = process, profiles = profiles, stepTimeoutMs = 400L)
        controller.openAndAwait()
        process.deliver(CaptureResult.Button(0x131))
        awaitUntil("the press never advanced the wizard") { controller.state.value.wizard.index == 1 }
        controller.goTo(controller.state.value.steps.size - 1)
        awaitUntil("the last step never timed out into a save") { controller.state.value.saved }
        assertEquals("a:b1", profiles.saved?.mapping?.format())
    }

    @Test
    fun aPressBehindAnIgnoredResultInTheSameReadIsNotLost() {
        val process = FakeProcess()
        val controller = controllerWith(process = process)
        controller.openAndAwait()
        process.deliverAll(CaptureResult.Forwarded(1, 0x130, 1), CaptureResult.Button(0x131))
        awaitUntil("the press behind the echo was dropped") { controller.state.value.wizard.index == 1 }
    }

    @Test
    fun anAnalogAndADigitalTriggerArrivingTogetherFillOnlyTheirOwnStep() {
        // A trigger with both an axis and an end-of-travel button reports both for one pull.
        val withTriggers = Layout(read.keys + 0x138, read.axes + 0x02)
        val process = FakeProcess()
        val controller = controllerWith(process = process, read = withTriggers)
        controller.openAndAwait()
        val lt = controller.state.value.steps.indexOfFirst { it.role == GamepadRole.LEFTTRIGGER }
        controller.goTo(lt)
        process.deliverAll(CaptureResult.AxisButton(0x02, 1), CaptureResult.Button(0x138))
        awaitUntil("the trigger never filled its step") { controller.state.value.wizard.index == lt + 1 }
        awaitUntil("never stopped settling") { !controller.state.value.settling }
        Thread.sleep(300)
        val wizard = controller.state.value.wizard
        assertEquals(lt + 1, wizard.index)
        assertEquals(SdlSource.Axis(2, half = 1), wizard.captured[GamepadRole.LEFTTRIGGER])
        assertEquals(false, GamepadRole.RIGHTTRIGGER in wizard.captured)
    }

    @Test
    fun aMirrorThatRefusesTheCaptureShowsTheBlocker() {
        val process = FakeProcess().apply { refuseCapture = true }
        val controller = controllerWith(process = process)
        controller.openAndAwait()
        awaitUntil("the refusal was never shown") { controller.state.value.blocker != null }
        assertEquals(0, controller.state.value.wizard.index)
    }

    @Test
    fun aStickCannotBeRemappedOnItsOwn() {
        val controller = controllerWith()
        controller.open("Test pad", key, startFrom = null, only = GamepadRole.LEFTX, asRemaps = true)
        awaitUntil("the wizard never opened") { controller.state.value.open }
        assertTrue(controller.state.value.blocker != null)
        assertTrue(controller.state.value.steps.isEmpty())
    }

    @Test
    fun cancelledWhileOpeningItNeverStartsListening() {
        val process = FakeProcess()
        val controller = controllerWith(process = process, readDelayMs = 150L)
        controller.open("Test pad", key, startFrom = null)
        controller.cancel()
        Thread.sleep(400)
        assertEquals(false, controller.state.value.open)
        assertTrue("beginCapture" !in process.calls)
    }

    @Test
    fun openedTwiceItListensOnce() {
        val process = FakeProcess()
        val controller = controllerWith(process = process, readDelayMs = 100L)
        controller.open("Test pad", key, startFrom = null)
        controller.open("Test pad", key, startFrom = null, only = GamepadRole.X)
        awaitUntil("the wizard never opened") { controller.state.value.open }
        Thread.sleep(300)
        assertEquals(false, controller.state.value.single)
        assertEquals(1, process.calls.count { it == "beginCapture" })
    }

    // The mirror stopped between two steps: without this the wizard sat there reading nothing.
    @Test
    fun aMirrorLostMidWayShowsTheBlocker() {
        val process = FakeProcess()
        val controller = controllerWith(process = process)
        controller.openAndAwait()
        process.deliver(CaptureResult.Button(0x131))
        process.refuseCapture = true
        awaitUntil("the loss was never shown") { controller.state.value.blocker != null }
    }

    // ---- harness ----------------------------------------------------------------------------

    private fun controllerWith(
        process: FakeProcess = FakeProcess(),
        profiles: FakeProfiles = FakeProfiles(),
        settings: FakeSettings = FakeSettings(),
        stepTimeoutMs: Long = 60_000L,
        read: Layout = this.read,
        readDelayMs: Long = 0L,
    ) = MappingWizardController(
        profiles = profiles,
        devices = FakeDevices(odinFallbackTraits(), read, readDelayMs),
        process = process,
        settings = settings,
        scope = scope,
        stepTimeoutMs = stepTimeoutMs,
    )

    private fun MappingWizardController.openAndAwait() {
        open("Test pad", key, startFrom = null)
        awaitUntil("the wizard never opened") { state.value.open }
    }

    private fun awaitUntil(message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10L)
        }
        throw AssertionError(message)
    }

    private class FakeDevices(private val traits: TargetTraits, private val read: Layout, private val delayMs: Long) : InputDeviceRepository {
        override fun getConnectedControllers(): List<ControllerDevice> = emptyList()
        override fun targetTraits(): TargetTraits {
            Thread.sleep(delayMs)
            return traits
        }
        override fun readNodeLayout(path: String) = read
    }

    private class FakeProfiles : ProfileRepository {
        @Volatile var saved: UserProfile? = null
        override fun users(key: MappingKey) = listOfNotNull(saved)
        override fun saveUser(key: MappingKey, profile: UserProfile) { saved = profile }
        override fun clearUsers(key: MappingKey) { saved = null }
        override fun remaps(key: MappingKey) = Remaps()
        @Volatile var remapsSaved: Remaps? = null
        override fun saveRemaps(key: MappingKey, remaps: Remaps) { remapsSaved = remaps }
        val extras = java.util.concurrent.ConcurrentHashMap<MappingKey, Extras>()
        override fun extras(key: MappingKey) = extras[key] ?: Extras()
        override fun saveExtras(key: MappingKey, extras: Extras) { this.extras[key] = extras }
        override fun isMigrated(key: MappingKey) = true
        override fun markMigrated(key: MappingKey, lost: Int) = Unit
        override fun migrationLost(key: MappingKey) = 0
    }

    private class FakeSettings : MirrorSettingsRepository {
        @Volatile var bumps = 0
        override fun getSettings() = MirrorSettings(source = "/dev/input/event9")
        override fun saveStarted(request: MirrorStartRequest, startedAt: Long) = Unit
        override fun addStartedHideNodes(nodes: List<String>) = Unit
        override fun setExpectedRunning(expectedRunning: Boolean) = Unit
        override fun setHomeAsBackEnabled(enabled: Boolean) = Unit
        override fun setComboHoldKillAppEnabled(enabled: Boolean) = Unit
        override fun setVirtualMouseEnabled(enabled: Boolean) = Unit
        override fun setTouchpadMouseEnabled(enabled: Boolean) = Unit
        override fun setQuickMenuEnabled(enabled: Boolean) = Unit
        override fun setPopupMessagesEnabled(enabled: Boolean) = Unit
        override fun setRumbleEnabled(enabled: Boolean) = Unit
        override fun setRumbleStrength(percent: Int) = Unit
        override fun setComboTrigger(action: ComboAction, trigger: ComboTrigger) = Unit
        override fun resetComboTriggers() = Unit
        override fun setAutoMirrorEnabled(enabled: Boolean) = Unit
        override fun setManualInternalController(guid: String?) = Unit
        override fun setManualExternalController(guid: String?, name: String?, id: String?) = Unit
        override fun setFavoriteExternalController(id: String?, name: String?) = Unit
        override fun bumpConfigGeneration() { bumps++ }
    }

    private class FakeProcess : MirrorProcessRepository {
        val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        @Volatile private var pending: List<CaptureResult>? = null
        @Volatile private var capturing = false
        /** Makes the daemon refuse to open a capture, as it does when the mirror is not running. */
        @Volatile var refuseCapture = false
        /** Waits for an open capture: a press sent before it would be wiped by the clear that opens it. */
        fun deliver(result: CaptureResult) {
            val deadline = System.currentTimeMillis() + 5_000L
            while (!capturing && System.currentTimeMillis() < deadline) Thread.sleep(5L)
            pending = listOf(result)
        }
        /** Several results landing in the log between two polls, read back in one go. */
        fun deliverAll(vararg results: CaptureResult) {
            val deadline = System.currentTimeMillis() + 5_000L
            while (!capturing && System.currentTimeMillis() < deadline) Thread.sleep(5L)
            pending = results.toList()
        }
        override fun readCaptures(offset: Long): CaptureRead {
            val next = pending ?: return CaptureRead(offset = offset)
            pending = null
            return CaptureRead(results = next, offset = offset + next.size)
        }
        override fun clearCaptures() { calls += "clearCaptures"; capturing = false; pending = null }
        override fun beginCapture(kind: CaptureKind): Boolean {
            calls += "beginCapture"
            if (refuseCapture) return false
            capturing = true
            return true
        }
        override fun endCapture(): Boolean { calls += "endCapture"; capturing = false; return true }
        override fun start(request: MirrorStartRequest) = Unit
        override fun stop() = Unit
        override fun isRunning() = true
        override fun clearProcessFiles() = Unit
        override fun healOrphanedHideNodes() = Unit
        override fun applyLiveSettings(settings: MirrorSettings, mapping: ControllerMapping) = true
        override fun appliedConfigGeneration(): Long? = 0L
    }
}
