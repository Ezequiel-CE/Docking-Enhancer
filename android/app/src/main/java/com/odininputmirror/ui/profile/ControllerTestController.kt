package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.profile.ForwardedTracker
import com.odininputmirror.domain.profile.StickPositions
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.ui.monotonicMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TestUiState(
    val open: Boolean = false,
    val controllerName: String = "",
    val slots: List<MappingSlot> = emptyList(),
    val lit: Set<SlotIcon> = emptySet(),
    val blocker: String? = null,
    /** A one-line result of the last copy/paste, shown under the controls. */
    val message: String? = null,
)

/**
 * The live test view: what the internal pad RECEIVES, lit up as it arrives, so a profile can be
 * checked without leaving the app. Reads the daemon's monitor echo, which keeps forwarding meanwhile.
 */
class ControllerTestController(
    private val devices: InputDeviceRepository,
    private val process: MirrorProcessRepository,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(TestUiState())
    val state: StateFlow<TestUiState> = _state.asStateFlow()

    /**
     * Where the sticks are, or null while unknown. Apart from [state] because it changes on every
     * frame: only the drawing reads it, so nothing else is composed again.
     */
    private val _sticks = MutableStateFlow<StickPositions?>(null)
    val sticks: StateFlow<StickPositions?> = _sticks.asStateFlow()
    private var poller: Job? = null

    fun open(controllerName: String) {
        if (_state.value.open) return
        poller?.cancel()
        poller = scope.launch(Dispatchers.IO) {
            val traits = devices.targetTraits()
            if (traits == null) {
                // Through the main thread, which is where a close during the read is noticed.
                withContext(Dispatchers.Main) {
                    _state.value = TestUiState(open = true, controllerName = controllerName, blocker = NOT_READABLE)
                }
                return@launch
            }
            val slots = mappingSlots(traits)
            withContext(Dispatchers.Main) {
                _state.value = TestUiState(open = true, controllerName = controllerName, slots = slots)
            }
            watch(slots)
        }
    }

    /**
     * Stop lighting controls and drop the daemon's monitor, returning once it is dropped, so a
     * capture can start without the two fighting over the log.
     */
    suspend fun pause() {
        poller?.cancelAndJoin()
        poller = null
        withContext(Dispatchers.IO) {
            process.endMonitor()
            process.clearCaptures()
        }
        _state.update { it.copy(lit = emptySet()) }
        _sticks.value = null
    }

    /** Light controls again after [pause]. */
    fun resume() {
        val current = _state.value
        if (!current.open || current.slots.isEmpty() || poller?.isActive == true) return
        _state.update { it.copy(blocker = null) }
        poller = scope.launch(Dispatchers.IO) { watch(current.slots) }
    }

    private suspend fun watch(slots: List<MappingSlot>) {
        val tracker = ForwardedTracker(slots)
        process.clearCaptures()
        var offset = 0L
        var lastKeepAlive: Long? = null
        while (currentCoroutineContext().isActive) {
            val now = monotonicMs()
            // The daemon drops monitor mode 30 s after the last command; renewing well inside that
            // keeps it alive exactly as long as this screen is open.
            if (lastKeepAlive == null || now - lastKeepAlive >= KEEP_ALIVE_MS) {
                if (!process.beginMonitor()) {
                    withContext(Dispatchers.Main) { _state.update { it.copy(blocker = MIRROR_NOT_RUNNING) } }
                    return
                }
                lastKeepAlive = now
            }
            val log = process.readCaptures(offset)
            offset = log.offset
            if (log.results.isNotEmpty()) {
                log.results.forEach {
                    when (it) {
                        is CaptureResult.Forwarded -> tracker.feed(it.type, it.code, it.value)
                        is CaptureResult.AxisRange -> tracker.range(it)
                        else -> Unit
                    }
                }
                _sticks.value = tracker.sticks()
                val lit = tracker.lit()
                if (lit != _state.value.lit) withContext(Dispatchers.Main) { _state.update { it.copy(lit = lit) } }
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    fun say(message: String) = _state.update { it.copy(message = message) }

    fun close() {
        poller?.cancel()
        poller = null
        scope.launch(Dispatchers.IO) {
            process.endMonitor()
            // The echo grows with every event; nothing else reads it once this screen is gone.
            process.clearCaptures()
        }
        _state.value = TestUiState()
        _sticks.value = null
    }

    private companion object {
        // One frame of a 120 Hz screen: a stick has to move as it is moved.
        const val POLL_INTERVAL_MS = 8L
        const val KEEP_ALIVE_MS = 10_000L
        const val MIRROR_NOT_RUNNING =
            "The mirror isn't running, so nothing lights up and controls can't be mapped. Dock with the controller connected."
        const val NOT_READABLE = "The built-in controller can't be read right now."
    }
}
