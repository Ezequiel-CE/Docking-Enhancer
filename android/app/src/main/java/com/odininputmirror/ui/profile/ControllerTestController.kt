package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.profile.ForwardedTracker
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MirrorProcessRepository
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
    private var poller: Job? = null

    fun open(controllerName: String) {
        if (_state.value.open) return
        poller?.cancel()
        poller = scope.launch(Dispatchers.IO) {
            val traits = devices.targetTraits()
            if (traits == null) {
                _state.value = TestUiState(open = true, controllerName = controllerName, blocker = NOT_READABLE)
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
        var lastKeepAlive = 0L
        while (currentCoroutineContext().isActive) {
            val now = System.currentTimeMillis()
            // The daemon drops monitor mode 30 s after the last command; renewing well inside that
            // keeps it alive exactly as long as this screen is open.
            if (now - lastKeepAlive >= KEEP_ALIVE_MS) {
                if (!process.beginMonitor()) {
                    withContext(Dispatchers.Main) { _state.update { it.copy(blocker = MIRROR_NOT_RUNNING) } }
                    return
                }
                lastKeepAlive = now
            }
            val log = process.readCaptures(offset)
            offset = log.offset
            if (log.results.isNotEmpty()) {
                log.results.filterIsInstance<CaptureResult.Forwarded>().forEach { tracker.feed(it.type, it.code, it.value) }
                val lit = tracker.lit()
                withContext(Dispatchers.Main) { _state.update { it.copy(lit = lit) } }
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
    }

    private companion object {
        const val POLL_INTERVAL_MS = 50L
        const val KEEP_ALIVE_MS = 10_000L
        const val MIRROR_NOT_RUNNING =
            "The mirror isn't running, so nothing lights up and controls can't be mapped. Dock with the controller connected."
        const val NOT_READABLE = "The built-in controller can't be read right now."
    }
}
