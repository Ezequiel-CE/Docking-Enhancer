package com.odininputmirror.ui

import com.odininputmirror.domain.model.CaptureKind
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboCodes
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.TriggerCheck
import com.odininputmirror.domain.model.checkTrigger
import com.odininputmirror.domain.model.savable
import com.odininputmirror.domain.profile.Shortcut
import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface ComboCaptureState {
    data object Idle : ComboCaptureState

    /** Waiting for a press. [first] is the button already pressed when the action needs another. */
    data class Listening(
        val action: ComboAction,
        val secondsLeft: Int,
        val first: Int? = null,
        /** The last thing pressed was a trigger or the d-pad, which cannot be used. */
        val axisRejected: Boolean = false,
    ) : ComboCaptureState

    /** Something was pressed; [check] says whether it can be saved. Forwarding is back on by now. */
    data class Captured(val action: ComboAction, val trigger: ComboTrigger, val check: TriggerCheck) : ComboCaptureState

    data class Failed(val action: ComboAction, val reason: String) : ComboCaptureState
}

/**
 * Asks the external controller which buttons a shortcut should use, and saves them.
 *
 * The controller drives nothing while it is being listened to, so the user could not reach Cancel with
 * it. That is why listening ends on its own after [stepTimeoutMs], and why capture is closed the moment
 * there is an answer: Save is pressed with the very pad that was being read.
 */
class ComboCaptureController(
    private val process: MirrorProcessRepository,
    private val settings: MirrorSettingsRepository,
    private val scope: CoroutineScope,
    private val onSaved: () -> Unit = {},
    /** What the extra buttons of the pad in use do, by code. Reads storage. */
    private val shortcuts: () -> Map<Int, Shortcut> = { emptyMap() },
    private val stepTimeoutMs: Long = STEP_TIMEOUT_MS,
    private val settleMs: Long = SETTLE_MS,
) {
    private val _state = MutableStateFlow<ComboCaptureState>(ComboCaptureState.Idle)
    val state: StateFlow<ComboCaptureState> = _state.asStateFlow()

    private val _triggers = MutableStateFlow(ComboTriggers.DEFAULT)
    val triggers: StateFlow<ComboTriggers> = _triggers.asStateFlow()

    private var job: Job? = null

    init {
        scope.launch(Dispatchers.IO) { _triggers.value = settings.getSettings().comboTriggers }
    }

    fun start(action: ComboAction) {
        _state.value = ComboCaptureState.Listening(action, secondsLeft(stepTimeoutMs))
        replaceJob { listen(action) }
    }

    /** Listen again from scratch, whatever the last attempt ended in. */
    fun retry() {
        when (val current = _state.value) {
            is ComboCaptureState.Captured -> start(current.action)
            is ComboCaptureState.Failed -> start(current.action)
            is ComboCaptureState.Idle, is ComboCaptureState.Listening -> Unit
        }
    }

    fun save() {
        val captured = _state.value as? ComboCaptureState.Captured ?: return
        if (!captured.check.savable) return
        _state.value = ComboCaptureState.Idle
        store { settings.setComboTrigger(captured.action, captured.trigger) }
    }

    fun restoreDefaults() = store { settings.resetComboTriggers() }

    fun cancel() {
        if (_state.value is ComboCaptureState.Idle) return
        _state.value = ComboCaptureState.Idle
        replaceJob { stopCapture() }
    }

    private fun store(write: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            write()
            _triggers.value = settings.getSettings().comboTriggers
            onSaved()
        }
    }

    // The daemon has one capture and one log, so the previous step is fully over before the next.
    private fun replaceJob(block: suspend () -> Unit) {
        val previous = job
        job = scope.launch(Dispatchers.IO) {
            previous?.cancelAndJoin()
            block()
        }
    }

    private suspend fun listen(action: ComboAction) {
        var listening = ComboCaptureState.Listening(action, secondsLeft(stepTimeoutMs))
        if (!openCapture()) return publish(ComboCaptureState.Failed(action, MIRROR_NOT_RUNNING))
        var offset = 0L
        var stepStarted = monotonicMs()
        while (currentCoroutineContext().isActive) {
            val left = stepTimeoutMs - (monotonicMs() - stepStarted)
            if (left <= 0) {
                stopCapture()
                return publish(ComboCaptureState.Failed(action, NOTHING_PRESSED))
            }
            listening = listening.copy(secondsLeft = secondsLeft(left))
            publish(listening)

            val log = process.readCaptures(offset)
            offset = log.offset
            val result = log.results.firstOrNull { it is CaptureResult.Chord || it is CaptureResult.ChordAxis }
            if (result != null) {
                if (result is CaptureResult.Chord) {
                    val trigger = complete(listening.first, result.codes)
                    val check = checkTrigger(action, trigger, settings.getSettings().comboTriggers, shortcuts())
                    if (check != TriggerCheck.NeedsTwoButtons) {
                        stopCapture()
                        return publish(ComboCaptureState.Captured(action, trigger, check))
                    }
                    listening = listening.copy(first = trigger.codes.first(), axisRejected = false)
                } else {
                    listening = listening.copy(axisRejected = true)
                    publish(listening)
                    // Some pads follow a trigger's axis with a button for the same pull, which would
                    // otherwise answer the step reopened below.
                    delay(settleMs)
                }
                // The daemon latches on every answer: ask again.
                if (!openCapture()) return publish(ComboCaptureState.Failed(action, MIRROR_NOT_RUNNING))
                offset = 0L
                stepStarted = monotonicMs()
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    // A single press completes the pair started before it; two pressed together are the pair.
    private fun complete(first: Int?, codes: List<Int>): ComboTrigger = when {
        first == null || codes.size > 1 -> ComboTrigger(codes)
        ComboCodes.canonical(first) == ComboCodes.canonical(codes.single()) -> ComboTrigger(listOf(first))
        else -> ComboTrigger(listOf(first, codes.single()))
    }

    private fun openCapture(): Boolean {
        process.clearCaptures()
        return process.beginCapture(CaptureKind.CHORD)
    }

    private fun stopCapture() {
        process.endCapture()
        process.clearCaptures()
    }

    // Never over a cancel that landed while this step was blocked reading the log.
    private suspend fun publish(next: ComboCaptureState) {
        if (currentCoroutineContext().isActive) _state.value = next
    }

    private fun secondsLeft(ms: Long): Int = ((ms + 999) / 1000).toInt()

    private companion object {
        const val POLL_INTERVAL_MS = 80L
        const val STEP_TIMEOUT_MS = 10_000L
        const val SETTLE_MS = 1_000L
        const val MIRROR_NOT_RUNNING = "Connect the controller and dock to change combos."
        const val NOTHING_PRESSED = "No button was pressed, so nothing changed."
    }
}
