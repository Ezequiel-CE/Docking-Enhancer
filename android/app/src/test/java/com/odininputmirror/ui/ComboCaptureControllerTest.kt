package com.odininputmirror.ui

import com.odininputmirror.domain.model.CaptureKind
import com.odininputmirror.domain.model.CaptureRead
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboAction.BACK
import com.odininputmirror.domain.model.ComboAction.KILL_APP
import com.odininputmirror.domain.model.ComboAction.MOUSE
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.TriggerCheck
import com.odininputmirror.domain.profile.Shortcut
import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import com.odininputmirror.ui.ComboCaptureState.Captured
import com.odininputmirror.ui.ComboCaptureState.Failed
import com.odininputmirror.ui.ComboCaptureState.Idle
import com.odininputmirror.ui.ComboCaptureState.Listening
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComboCaptureControllerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val process = FakeProcess()
    private val settings = FakeSettings()
    @Volatile private var saves = 0
    @Volatile private var shortcuts = emptyMap<Int, Shortcut>()

    private fun controller(timeoutMs: Long = 5_000L) =
        ComboCaptureController(process, settings, scope, { saves++ }, { shortcuts }, stepTimeoutMs = timeoutMs, settleMs = 1L)

    private val ComboCaptureController.listening get() = state.value as? Listening

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun aPairIsCheckedSavedAndReported() {
        val controller = controller()
        controller.start(KILL_APP)
        process.press(310, 311)
        awaitUntil { controller.state.value == Captured(KILL_APP, ComboTrigger(listOf(310, 311)), TriggerCheck.Ok) }
        assertFalse("the pad must drive the Save button", process.capturing)

        controller.save()
        awaitUntil { saves == 1 }
        assertEquals(Idle, controller.state.value)
        assertEquals(listOf(310, 311), settings.state.comboTriggers.killApp.codes)
        assertEquals(settings.state.comboTriggers, controller.triggers.value)
    }

    @Test
    fun oneButtonForAHoldAsksForTheSecond() {
        val controller = controller()
        controller.start(KILL_APP)
        process.press(304)
        awaitUntil { controller.listening?.first == 304 }
        // The same button again is not a second one.
        process.press(304)
        awaitUntil { process.opened == 3 }
        assertEquals(304, controller.listening?.first)
        process.press(305)
        awaitUntil { controller.state.value == Captured(KILL_APP, ComboTrigger(listOf(304, 305)), TriggerCheck.Ok) }
    }

    @Test
    fun aTriggerOrDpadIsRefusedAndListeningGoesOn() {
        val controller = controller()
        controller.start(BACK)
        process.answer(CaptureResult.ChordAxis)
        awaitUntil { controller.listening?.axisRejected == true && process.opened == 2 }
        process.press(316)
        awaitUntil { controller.state.value == Captured(BACK, ComboTrigger(listOf(316)), TriggerCheck.Ok) }
    }

    @Test
    fun aPairAnotherShortcutHasIsNotSaved() {
        val controller = controller()
        controller.start(MOUSE)
        process.press(315, 314)
        awaitUntil { (controller.state.value as? Captured)?.check == TriggerCheck.UsedBy(KILL_APP) }
        controller.save()
        assertTrue(controller.state.value is Captured)
        assertEquals(ComboTriggers.DEFAULT, settings.state.comboTriggers)

        controller.retry()
        process.press(310, 311)
        awaitUntil { (controller.state.value as? Captured)?.check == TriggerCheck.Ok }
    }

    @Test
    fun aButtonGamesUseIsSavedOnlyOnceTheWarningIsAnswered() {
        val controller = controller()
        controller.start(BACK)
        process.press(304)
        awaitUntil { (controller.state.value as? Captured)?.check == TriggerCheck.SwallowsButton }
        assertEquals(ComboTriggers.DEFAULT, settings.state.comboTriggers)
        controller.save()
        awaitUntil { settings.state.comboTriggers.back.codes == listOf(304) }
    }

    @Test
    fun aButtonWithAShortcutWarnsAndCanBeSaved() {
        shortcuts = mapOf(710 to Shortcut.QUICK_MENU)
        val controller = controller()
        controller.start(MOUSE)
        process.press(314, 710)
        awaitUntil { (controller.state.value as? Captured)?.check == TriggerCheck.HasShortcut(710, Shortcut.QUICK_MENU) }
        assertEquals(ComboTriggers.DEFAULT, settings.state.comboTriggers)
        controller.save()
        awaitUntil { settings.state.comboTriggers.mouse.codes == listOf(314, 710) }
    }

    @Test
    fun cancelGivesTheControllerBack() {
        val controller = controller()
        controller.start(BACK)
        awaitUntil { process.capturing }
        controller.cancel()
        assertEquals(Idle, controller.state.value)
        awaitUntil { !process.capturing }
        Thread.sleep(200)
        assertEquals("a step already running wrote over the cancel", Idle, controller.state.value)
        assertFalse(process.capturing)
    }

    @Test
    fun silenceEndsOnItsOwnAndGivesTheControllerBack() {
        val controller = controller(timeoutMs = 150L)
        controller.start(BACK)
        awaitUntil { controller.state.value is Failed }
        assertFalse(process.capturing)
    }

    @Test
    fun aMirrorThatIsNotRunningFails() {
        process.accepts = false
        val controller = controller()
        controller.start(BACK)
        awaitUntil { controller.state.value is Failed }
    }

    @Test
    fun restoringDefaultsPutsEveryTriggerBack() {
        settings.setComboTrigger(BACK, ComboTrigger(listOf(304)))
        val controller = controller()
        awaitUntil { controller.triggers.value.back.codes == listOf(304) }
        controller.restoreDefaults()
        awaitUntil { controller.triggers.value == ComboTriggers.DEFAULT && saves == 1 }
    }

    private fun awaitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(5L)
        }
        throw AssertionError("timed out")
    }

    /** Latches after one answer, as the daemon does, until the next beginCapture. */
    private class FakeProcess : MirrorProcessRepository {
        @Volatile var accepts = true
        @Volatile var capturing = false
        @Volatile var opened = 0
        private var latched = true
        private val log = mutableListOf<CaptureResult>()

        fun press(vararg codes: Int) = answer(CaptureResult.Chord(codes.toList()))

        fun answer(result: CaptureResult) {
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                synchronized(log) {
                    if (capturing && !latched) {
                        log += result
                        latched = true
                        return
                    }
                }
                Thread.sleep(5L)
            }
            throw AssertionError("no capture was open")
        }

        override fun beginCapture(kind: CaptureKind): Boolean = synchronized(log) {
            assertEquals(CaptureKind.CHORD, kind)
            if (accepts) {
                capturing = true
                latched = false
                opened++
            }
            accepts
        }
        override fun endCapture(): Boolean = synchronized(log) { capturing = false; true }
        override fun readCaptures(offset: Long) = synchronized(log) {
            CaptureRead(results = log.drop(offset.toInt()), offset = log.size.toLong())
        }
        override fun clearCaptures() = synchronized(log) { log.clear() }
        override fun start(request: MirrorStartRequest) = Unit
        override fun stop() = Unit
        override fun isRunning() = true
        override fun clearProcessFiles() = Unit
        override fun healOrphanedHideNodes() = Unit
        override fun applyLiveSettings(settings: MirrorSettings, mapping: ControllerMapping) = true
        override fun appliedConfigGeneration(): Long? = 0L
    }

    private class FakeSettings : MirrorSettingsRepository {
        @Volatile var state = MirrorSettings()
        override fun getSettings() = state
        override fun setComboTrigger(action: ComboAction, trigger: ComboTrigger) {
            state = state.copy(comboTriggers = state.comboTriggers.with(action, trigger))
        }
        override fun resetComboTriggers() { state = state.copy(comboTriggers = ComboTriggers.DEFAULT) }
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
        override fun setAutoMirrorEnabled(enabled: Boolean) = Unit
        override fun setManualInternalController(guid: String?) = Unit
        override fun setManualExternalController(guid: String?, name: String?, id: String?) = Unit
        override fun setFavoriteExternalController(id: String?, name: String?) = Unit
        override fun bumpConfigGeneration() = Unit
    }
}
