package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.CaptureKind
import com.odininputmirror.domain.model.CaptureRead
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.domain.model.TargetTraits
import com.odininputmirror.domain.model.odinFallbackTraits
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MirrorProcessRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ControllerTestControllerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun installMainDispatcher() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun aForwardedPressLightsItsSlotAndReleasingItGoesDark() {
        val process = FakeProcess()
        val controller = ControllerTestController(FakeDevices(), process, scope)
        controller.open("Pad")
        awaitUntil("the monitor never started") { "beginMonitor" in process.calls }
        process.push(CaptureResult.Forwarded(EV_KEY, 0x130, 1), CaptureResult.Forwarded(EV_ABS, 0x10, 1))
        awaitUntil("A never lit") { controller.state.value.lit == setOf(SlotIcon.A, SlotIcon.DPAD_RIGHT) }
        process.push(CaptureResult.Forwarded(EV_KEY, 0x130, 0), CaptureResult.Forwarded(EV_ABS, 0x10, 0))
        awaitUntil("A never went dark") { controller.state.value.lit.isEmpty() }
    }

    @Test
    fun theSticksFollowWhatTheDaemonForwards() {
        val process = FakeProcess()
        val controller = ControllerTestController(FakeDevices(), process, scope)
        controller.open("Pad")
        awaitUntil("the monitor never started") { "beginMonitor" in process.calls }
        listOf(0x00, 0x01, 0x02, 0x05).forEach { process.push(CaptureResult.AxisRange(it, -100, 100, 0)) }
        process.push(CaptureResult.Forwarded(EV_ABS, 0x00, 10))
        awaitUntil("a light push never moved the stick") { controller.sticks.value?.leftX == 0.1f }
        assertTrue(controller.state.value.lit.isEmpty())
        runBlocking { controller.pause() }
        assertEquals(null, controller.sticks.value)
    }

    @Test
    fun aMirrorThatIsNotRunningShowsTheBlocker() {
        val process = FakeProcess().apply { monitorAccepted = false }
        val controller = ControllerTestController(FakeDevices(), process, scope)
        controller.open("Pad")
        awaitUntil("the blocker was never shown") { controller.state.value.blocker != null }
    }

    @Test
    fun anUnreadableTargetShowsTheBlockerWithoutTouchingTheDaemon() {
        val process = FakeProcess()
        val controller = ControllerTestController(FakeDevices(traits = null), process, scope)
        controller.open("Pad")
        awaitUntil("the blocker was never shown") { controller.state.value.blocker != null }
        assertTrue(controller.state.value.slots.isEmpty())
        assertTrue(process.calls.none { it == "beginMonitor" })
    }

    @Test
    fun pauseDropsTheMonitorAndDarkensAndResumeListensAgain() {
        val process = FakeProcess()
        val controller = ControllerTestController(FakeDevices(), process, scope)
        controller.open("Pad")
        awaitUntil("the monitor never started") { "beginMonitor" in process.calls }
        process.push(CaptureResult.Forwarded(EV_KEY, 0x130, 1))
        awaitUntil("A never lit") { SlotIcon.A in controller.state.value.lit }

        runBlocking { controller.pause() }
        assertTrue(controller.state.value.lit.isEmpty())
        assertEquals("clearCaptures", process.calls.last())
        assertTrue("endMonitor" in process.calls)

        val monitorsBefore = process.calls.count { it == "beginMonitor" }
        controller.resume()
        awaitUntil("resume never renewed the monitor") { process.calls.count { it == "beginMonitor" } > monitorsBefore }
        process.push(CaptureResult.Forwarded(EV_KEY, 0x131, 1))
        awaitUntil("B never lit after resume") { SlotIcon.B in controller.state.value.lit }
    }

    @Test
    fun closedWhileTheTargetIsReadItStaysClosed() {
        val controller = ControllerTestController(FakeDevices(traits = null, delayMs = 150L), FakeProcess(), scope)
        controller.open("Pad")
        Thread.sleep(50)
        controller.close()
        Thread.sleep(300)
        assertEquals(false, controller.state.value.open)
    }

    private fun awaitUntil(message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10L)
        }
        throw AssertionError(message)
    }

    private class FakeDevices(
        private val traits: TargetTraits? = odinFallbackTraits(),
        private val delayMs: Long = 0L,
    ) : InputDeviceRepository {
        override fun getConnectedControllers(): List<ControllerDevice> = emptyList()
        override fun targetTraits(): TargetTraits? {
            Thread.sleep(delayMs)
            return traits
        }
    }

    private class FakeProcess : MirrorProcessRepository {
        val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        @Volatile var monitorAccepted = true
        private val log = java.util.Collections.synchronizedList(mutableListOf<CaptureResult>())

        fun push(vararg results: CaptureResult) { log.addAll(results) }

        override fun beginMonitor(): Boolean { calls += "beginMonitor"; return monitorAccepted }
        override fun endMonitor(): Boolean { calls += "endMonitor"; return true }
        override fun readCaptures(offset: Long): CaptureRead = synchronized(log) {
            CaptureRead(results = log.drop(offset.toInt()), offset = log.size.toLong())
        }
        override fun clearCaptures() { calls += "clearCaptures"; log.clear() }
        override fun beginCapture(kind: CaptureKind) = false
        override fun endCapture() = true
        override fun start(request: MirrorStartRequest) = Unit
        override fun stop() = Unit
        override fun isRunning() = true
        override fun clearProcessFiles() = Unit
        override fun healOrphanedHideNodes() = Unit
        override fun applyLiveSettings(settings: MirrorSettings, mapping: ControllerMapping) = true
        override fun appliedConfigGeneration(): Long? = 0L
    }

    private companion object {
        const val EV_KEY = 1
        const val EV_ABS = 3
    }
}
