package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.CaptureKind
import com.odininputmirror.domain.model.CaptureRead
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.TargetTraits
import com.odininputmirror.domain.model.odinFallbackTraits
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.Arrival
import com.odininputmirror.domain.profile.ExtraButtons
import com.odininputmirror.domain.profile.PadButtons
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SDL_SOURCES
import com.odininputmirror.domain.profile.UserProfile
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import com.odininputmirror.domain.repository.ProfileRepository
import java.util.Collections
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ControllerSetupTest {
    // One thread, as the app's main one: the order things are asked for is what is under test.
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val pad = MappingKey("2dc8:3106")
    private val padExtras = MappingKey("sdl:pad")
    private val paddle = 0x2c4
    private val process = FakeProcess()
    private val profiles = FakeProfiles()
    private val devices = FakeDevices()
    private val settings = FakeSettings()
    private val wizard = MappingWizardController(profiles, devices, process, settings, scope)
    private val remaps = RemapController(profiles, devices, settings, scope)
    private val test = ControllerTestController(devices, process, scope)
    private val extras = ExtraButtonsController(profiles, settings, process, scope, timeoutMs = 400L)
    @Volatile private var profileDelayMs = 0L
    @Volatile private var resets = 0
    private val setup = ControllerSetup(
        wizard, remaps, test, extras, profiles, settings,
        currentProfile = { Thread.sleep(profileDelayMs); null },
        scope = scope,
        onReset = { resets++ },
    )

    @Before
    fun installMainDispatcher() = kotlinx.coroutines.Dispatchers.setMain(main)

    @After
    fun tearDown() {
        scope.cancel()
        kotlinx.coroutines.Dispatchers.resetMain()
        main.close()
    }

    private fun onMain(block: ControllerSetup.() -> Unit) = runBlocking { withContext(main) { setup.block() } }

    private fun openAndAwait() {
        onMain { open("Pad", pad, padExtras) }
        awaitUntil("never opened") { test.state.value.open && remaps.state.value.open && process.monitoring }
    }

    @Test
    fun closedRightAfterOpeningNothingStaysOpen() {
        devices.delayMs = 100
        onMain { open("Pad", pad); close() }
        Thread.sleep(400)
        assertFalse(test.state.value.open)
        assertFalse(remaps.state.value.open)
        assertFalse(process.monitoring)
    }

    // The wizard went on reading presses behind the main screen, with the controller mute.
    @Test
    fun closedWhileTheWizardIsStartingItNeverStarts() {
        openAndAwait()
        profileDelayMs = 150
        onMain { map(); close() }
        Thread.sleep(500)
        assertFalse(wizard.state.value.open)
        assertFalse(process.capturing)
        assertFalse(test.state.value.open)
    }

    @Test
    fun aDoubleTapStartsOneWizard() {
        openAndAwait()
        profileDelayMs = 100
        onMain { map(); map() }
        awaitUntil("the wizard never started") { process.capturing }
        Thread.sleep(300)
        assertEquals(1, process.captures)
    }

    @Test
    fun leavingTheAppEndsTheMappingAndComingBackShowsThePadLive() {
        openAndAwait()
        onMain { map() }
        awaitUntil("the wizard never started") { process.capturing }

        onMain { onHidden() }
        awaitUntil("the controller stayed mute") { !process.capturing && !wizard.state.value.open }
        Thread.sleep(200)
        assertFalse("the live view kept reading", process.monitoring)

        onMain { onShown() }
        awaitUntil("the live view never came back") { process.monitoring }
        assertTrue(test.state.value.open)
    }

    @Test
    fun aQuickTripOutOfTheAppEndsWithThePadLive() {
        openAndAwait()
        repeat(5) { onMain { onHidden(); onShown() } }
        Thread.sleep(300)
        assertTrue(process.monitoring)
    }

    @Test
    fun leavingBeforeItOpenedOpensItOnReturn() {
        devices.delayMs = 100
        onMain { open("Pad", pad); onHidden() }
        Thread.sleep(300)
        assertFalse(process.monitoring)
        onMain { onShown() }
        awaitUntil("never opened") { test.state.value.open && process.monitoring }
    }

    @Test
    fun aResetIsForThePadTheScreenIsOnAndTellsTheMirror() {
        openAndAwait()
        onMain { resetToDefault() }
        awaitUntil("never reset") { resets == 1 }
        assertEquals(listOf(pad), profiles.cleared.toList())
        assertEquals(1, settings.bumps)
    }

    // Its presses would otherwise be saved as the mapping of the pad the screen was opened on.
    @Test
    fun anotherPadTakingOverClosesTheScreen() {
        openAndAwait()
        onMain { map() }
        awaitUntil("the wizard never started") { process.capturing }
        onMain { onPadInUse(null) } // away for a moment, not replaced
        onMain { onPadInUse(pad) }
        Thread.sleep(200)
        assertTrue(process.capturing)
        onMain { onPadInUse(MappingKey("045e:028e")) }
        awaitUntil("the screen stayed open") { !test.state.value.open && !wizard.state.value.open && !process.capturing }
    }

    // --- Extra buttons

    private fun sdl(codes: Set<Int>) = PadButtons(SDL_SOURCES, codes.associateWith(ButtonNames::label))

    @Test
    fun aKernelPadListsWhatTheDatabaseNames() {
        onMain { extras.onReported(PadButtons(SDL_SOURCES, mapOf(0x135 to "R4", 0x132 to "L4"))) }
        openAndAwait()
        assertEquals(listOf(0x135, 0x132), extras.state.value.rows)
        assertEquals("L4", extras.state.value.nameOf(0x132))
        find(CaptureResult.Button(0x2c0))
        assertEquals(listOf(0x135, 0x132, 0x2c0), extras.state.value.rows)
    }

    private fun find(answer: CaptureResult?) {
        onMain { findButton() }
        awaitUntil("never listened") { process.capturing }
        answer?.let { process.results += it }
        awaitUntil("never ended") { extras.state.value.finding !is Finding.Listening && process.monitoring }
        assertFalse("the pad has to drive the answer", process.capturing)
    }

    @Test
    fun aFoundExtraIsKeptAndAskedAbout() {
        openAndAwait()
        find(CaptureResult.Button(paddle))
        assertEquals(paddle, extras.state.value.picking)
        assertEquals(null, extras.state.value.finding)
        assertEquals(listOf(paddle), extras.state.value.rows)
        assertEquals(Extras().withFound(paddle), profiles.extras(padExtras))

        onMain { extras.pick(RoleTarget(GamepadRole.A)) }
        awaitUntil("never saved") { settings.bumps == 1 }
        assertEquals(RoleTarget(GamepadRole.A), profiles.extras(padExtras).targetOf(paddle))
        assertEquals(null, extras.state.value.picking)
    }

    @Test
    fun aCopyOfAnotherButtonIsSaidAndNotKept() {
        openAndAwait()
        find(CaptureResult.Button(0x130))
        assertEquals(Finding.Arrived(Arrival.Copy(RoleTarget(GamepadRole.A))), extras.state.value.finding)
        assertTrue(profiles.extras(padExtras).map.isEmpty())
    }

    @Test
    fun silenceIsSaidToo() {
        openAndAwait()
        find(null)
        assertEquals(Finding.Nothing, extras.state.value.finding)
        assertTrue(profiles.extras(padExtras).map.isEmpty())
    }

    // The pad says it has it, or its database does. Neither has seen this one pad.
    @Test
    fun anAnnouncedButtonIsPressedBeforeItIsAskedAbout() {
        onMain { extras.onReported(sdl(setOf(paddle, ExtraButtons.TOUCHPAD))) }
        openAndAwait()
        assertFalse(extras.state.value.isConfirmed(paddle))
        // This one is in plain sight.
        assertTrue(extras.state.value.isConfirmed(ExtraButtons.TOUCHPAD))

        onMain { findButton(paddle) }
        awaitUntil("never listened") { process.capturing }
        assertEquals(paddle, extras.state.value.checking)
        process.results += CaptureResult.Button(paddle)
        awaitUntil("never asked") { extras.state.value.picking == paddle && process.monitoring }
        assertEquals(null, extras.state.value.checking)
        assertTrue(extras.state.value.isConfirmed(paddle))
        assertTrue(profiles.extras(padExtras).isConfirmed(paddle))
    }

    @Test
    fun aButtonThatIsNotThereCanBeHiddenAndFoundAgain() {
        onMain { extras.onReported(sdl(setOf(paddle, ExtraButtons.CAPTURE))) }
        openAndAwait()
        onMain { findButton(paddle) }
        awaitUntil("never ended") { extras.state.value.finding == Finding.Nothing && process.monitoring }
        assertEquals(paddle, extras.state.value.checking)

        onMain { extras.hideChecked() }
        awaitUntil("never saved") { settings.bumps == 1 }
        assertEquals(null, extras.state.value.finding)
        assertEquals(listOf(ExtraButtons.CAPTURE), extras.state.value.rows)
        assertEquals(setOf(paddle), profiles.extras(padExtras).hidden)

        find(CaptureResult.Button(paddle))
        assertEquals(listOf(ExtraButtons.CAPTURE, paddle), extras.state.value.rows)
    }

    @Test
    fun lookingForAnyButtonChecksNone() {
        onMain { extras.onReported(sdl(setOf(paddle))) }
        openAndAwait()
        find(null)
        assertEquals(null, extras.state.value.checking)
        onMain { extras.hideChecked() }
        assertEquals(listOf(paddle), extras.state.value.rows)
    }

    @Test
    fun leavingTheAppWhileListeningGivesTheControllerBack() {
        openAndAwait()
        onMain { findButton() }
        awaitUntil("never listened") { process.capturing }
        onMain { onHidden() }
        awaitUntil("the controller stayed mute") { !process.capturing && extras.state.value.finding == null }
        Thread.sleep(200)
        assertFalse(process.monitoring)
    }

    @Test
    fun cancellingTheSearchBringsTheLiveViewBack() {
        openAndAwait()
        onMain { findButton() }
        awaitUntil("never listened") { process.capturing }
        onMain { cancelFind() }
        awaitUntil("the live view never came back") { process.monitoring && extras.state.value.finding == null }
    }

    @Test
    fun theListIsWhatThePadSaysPlusWhatWasFound() {
        profiles.saveExtras(padExtras, Extras(mapOf(paddle to null)))
        onMain { extras.onReported(sdl(setOf(ExtraButtons.TOUCHPAD, ExtraButtons.CAPTURE))) }
        openAndAwait()
        awaitUntil("never listed") { extras.state.value.rows == listOf(ExtraButtons.CAPTURE, paddle, ExtraButtons.TOUCHPAD) }
    }

    // Its click is the mouse's then, and never gets as far as an assignment.
    @Test
    fun theTouchpadIsNotListedWhileItIsAMouse() {
        settings.touchpadMouse = true
        onMain { extras.onReported(sdl(setOf(ExtraButtons.TOUCHPAD))) }
        openAndAwait()
        awaitUntil("never said so") { extras.state.value.touchpadIsMouse }
        assertTrue(extras.state.value.rows.isEmpty())
    }

    @Test
    fun aPadWithoutATouchpadIsNotToldAboutIt() {
        settings.touchpadMouse = true
        onMain { extras.onReported(sdl(setOf(paddle))) }
        openAndAwait()
        awaitUntil("never listed") { extras.state.value.rows == listOf(paddle) }
        assertFalse(extras.state.value.touchpadIsMouse)
    }

    @Test
    fun aPadTheMirrorKnowsNothingAboutOffersNoExtras() {
        openAndAwait()
        assertFalse(extras.state.value.available)
        onMain { extras.onReported(sdl(emptySet())) }
        assertTrue(extras.state.value.available)
        // The mirror restarting under the screen does not take it away.
        onMain { extras.onReported(null) }
        assertTrue(extras.state.value.available)
    }

    @Test
    fun aResetPutsTheExtrasBackToNothingButKeepsThem() {
        profiles.saveExtras(padExtras, Extras(mapOf(paddle to RoleTarget(GamepadRole.A))))
        openAndAwait()
        onMain { resetToDefault() }
        awaitUntil("never reset") { resets == 1 && extras.state.value.extras.assigned.isEmpty() }
        assertEquals(Extras(mapOf(paddle to null)), profiles.extras(padExtras))
    }

    // A GameSir posing as a DualShock 4 and a real one share their mapping, not their buttons.
    @Test
    fun aPadPassingAsTheSameModelClosesTheScreenToo() {
        openAndAwait()
        onMain { onPadInUse(pad, padExtras) }
        Thread.sleep(100)
        assertTrue(test.state.value.open)
        onMain { onPadInUse(pad, MappingKey("sdl:other")) }
        awaitUntil("the screen stayed open") { !test.state.value.open }
    }

    private fun awaitUntil(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(5L)
        }
        throw AssertionError(message)
    }

    private class FakeDevices : InputDeviceRepository {
        @Volatile var delayMs = 0L
        override fun getConnectedControllers(): List<ControllerDevice> = emptyList()
        override fun targetTraits(): TargetTraits {
            Thread.sleep(delayMs)
            return odinFallbackTraits()
        }
        override fun readNodeLayout(path: String) = Layout(setOf(0x130, 0x131), setOf(0x00, 0x01))
    }

    private class FakeProfiles : ProfileRepository {
        val cleared: MutableList<MappingKey> = Collections.synchronizedList(mutableListOf())
        override fun users(key: MappingKey) = emptyList<UserProfile>()
        override fun saveUser(key: MappingKey, profile: UserProfile) = Unit
        override fun clearUsers(key: MappingKey) { cleared += key }
        override fun remaps(key: MappingKey) = Remaps()
        override fun saveRemaps(key: MappingKey, remaps: Remaps) = Unit
        val extras = java.util.concurrent.ConcurrentHashMap<MappingKey, Extras>()
        override fun extras(key: MappingKey) = extras[key] ?: Extras()
        override fun saveExtras(key: MappingKey, extras: Extras) { this.extras[key] = extras }
        override fun isMigrated(key: MappingKey) = true
        override fun markMigrated(key: MappingKey, lost: Int) = Unit
        override fun migrationLost(key: MappingKey) = 0
    }

    /** Keeps the daemon's rule: a capture and the monitor are never on together. */
    private class FakeProcess : MirrorProcessRepository {
        @Volatile var capturing = false
        @Volatile var monitoring = false
        @Volatile var captures = 0
        override fun beginCapture(kind: CaptureKind): Boolean { results.clear(); capturing = true; monitoring = false; captures++; return true }
        override fun endCapture(): Boolean { capturing = false; return true }
        override fun beginMonitor(): Boolean { monitoring = true; capturing = false; return true }
        override fun endMonitor(): Boolean { monitoring = false; return true }
        val results: MutableList<CaptureResult> = java.util.concurrent.CopyOnWriteArrayList()
        override fun readCaptures(offset: Long) = CaptureRead(if (capturing) results.toList() else emptyList(), offset)
        override fun clearCaptures() = Unit
        override fun start(request: MirrorStartRequest) = Unit
        override fun stop() = Unit
        override fun isRunning() = true
        override fun clearProcessFiles() = Unit
        override fun healOrphanedHideNodes() = Unit
        override fun applyLiveSettings(settings: MirrorSettings, mapping: ControllerMapping) = true
        override fun appliedConfigGeneration(): Long? = 0L
    }

    private class FakeSettings : MirrorSettingsRepository {
        @Volatile var bumps = 0
        @Volatile var touchpadMouse = false
        override fun getSettings() = MirrorSettings(source = "/dev/input/event9", touchpadMouse = touchpadMouse)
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
}
