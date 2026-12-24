package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.CaptureKind
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.MappingWizard
import com.odininputmirror.domain.profile.SdlMapping
import com.odininputmirror.domain.profile.UserProfile
import com.odininputmirror.domain.profile.WizardState
import com.odininputmirror.domain.profile.WizardStep
import com.odininputmirror.domain.profile.WizardVerdict
import com.odininputmirror.domain.profile.remapsFromMapping
import com.odininputmirror.domain.profile.wizardSteps
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import com.odininputmirror.domain.repository.ProfileRepository
import com.odininputmirror.ui.monotonicMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class WizardUiState(
    val open: Boolean = false,
    val controllerName: String = "",
    val steps: List<WizardStep> = emptyList(),
    val wizard: WizardState = WizardState(),
    /** Shown instead of the steps when the wizard cannot run (no mirror, unreadable pads). */
    val blocker: String? = null,
    /** Set once the profile has been written, so the screen can move on to the test view. */
    val saved: Boolean = false,
    /** Mapping one control only: one press saves, and Skip leaves. */
    val single: Boolean = false,
    /** Seconds before the current step moves on by itself; 0 when not counting. */
    val secondsLeft: Int = 0,
    /** A press was just taken and the next step is not listening yet: the user should let go. */
    val settling: Boolean = false,
    /** The press being settled skipped its step (it repeated a control already set) rather than set it. */
    val settlingSkip: Boolean = false,
) {
    val current: WizardStep? get() = steps.getOrNull(wizard.index)
}

/**
 * Drives the guided mapping: one role at a time, each filled by a press the daemon captures.
 *
 * Every press comes from the daemon, because while the mirror runs the controller is grabbed and its
 * node unlinked: the app never sees it. The rules — what a press becomes, what is refused — live in
 * [MappingWizard]; this only moves presses in and the result out.
 */
class MappingWizardController(
    private val profiles: ProfileRepository,
    private val devices: InputDeviceRepository,
    private val process: MirrorProcessRepository,
    private val settings: MirrorSettingsRepository,
    private val scope: CoroutineScope,
    /** Called after the profile is written, so whatever displays it can catch up. */
    private val onSaved: () -> Unit = {},
    /**
     * How long a step waits for a press before moving on. While a capture is open the daemon forwards
     * nothing, so the external pad cannot reach Skip: waiting is how it skips, and how a single
     * mapping ends when nothing is pressed.
     */
    private val stepTimeoutMs: Long = STEP_TIMEOUT_MS,
) {
    private val _state = MutableStateFlow(WizardUiState())
    val state: StateFlow<WizardUiState> = _state.asStateFlow()

    private var wizard: MappingWizard? = null
    private var read: Layout? = null
    private var key: MappingKey? = null
    private var poller: Job? = null
    private var opening: Job? = null
    private var asRemaps = false
    private var slots: List<MappingSlot> = emptyList()

    /**
     * Start mapping. With [only], just that role is asked for, and its first accepted press saves.
     */
    fun open(
        controllerName: String,
        key: MappingKey,
        startFrom: SdlMapping?,
        only: GamepadRole? = null,
        /** The console already translates this pad: save what is pressed as remaps, not a profile. */
        asRemaps: Boolean = false,
    ) {
        if (_state.value.open || opening?.isActive == true) return
        this.key = key
        this.asRemaps = asRemaps
        opening = scope.launch {
            val (traits, layout) = withContext(Dispatchers.IO) {
                val source = settings.getSettings().source
                devices.targetTraits() to source?.let { runCatching { devices.readNodeLayout(it) }.getOrNull() }
            }
            if (traits == null || layout == null) {
                _state.value = WizardUiState(open = true, controllerName = controllerName, blocker = NOT_READABLE)
                return@launch
            }
            val slots = mappingSlots(traits)
            this@MappingWizardController.slots = slots
            // Remaps cannot move a stick, so on a translated pad the sticks are not asked for.
            val steps = wizardSteps(slots).filter { !asRemaps || !it.role.isStick }
            val built = MappingWizard(steps, layout, startFrom)
            val index = if (only == null) 0 else steps.indexOfFirst { it.role == only }
            if (index < 0) {
                _state.value = WizardUiState(open = true, controllerName = controllerName, blocker = NOT_MAPPABLE)
                return@launch
            }
            wizard = built
            read = layout
            _state.value = WizardUiState(
                open = true,
                controllerName = controllerName,
                steps = steps,
                wizard = built.start().copy(index = index),
                single = only != null,
            )
            listen()
        }
    }

    /** Open on a message instead of the steps, when mapping cannot help this pad. */
    fun openBlocked(controllerName: String, message: String) {
        if (_state.value.open) return
        _state.value = WizardUiState(open = true, controllerName = controllerName, blocker = message)
    }

    fun skip() {
        if (_state.value.single) cancel() else move { it.skip(_state.value.wizard) }
    }

    fun back() {
        if (!_state.value.single) move { it.back(_state.value.wizard) }
    }

    /** Jump to one role, for "fix this profile". */
    fun goTo(index: Int) = move { _state.value.wizard.copy(index = index.coerceIn(0, it.steps.size), notice = null) }

    /** Save what has been captured so far; roles never reached are forwarded as the pad reports. */
    fun finishLeavingRest() {
        val built = wizard ?: return
        val layout = read ?: return
        val profileKey = key ?: return
        stopListening()
        val finished = _state.value.wizard
        val mapping = built.finish(finished)
        val remapMode = asRemaps
        val padSlots = slots
        scope.launch(Dispatchers.IO) {
            process.endCapture()
            // One unit: a cancel between the save and the bump would store a profile the daemon never
            // hears about until something unrelated restarts it.
            withContext(NonCancellable) {
                // Nothing pressed means the pre-fill was only looked at: saving it would freeze a
                // database profile into a user one that no database update could ever reach again.
                if (mapping.entries.isNotEmpty() && finished.changed) {
                    if (remapMode) {
                        profiles.saveRemaps(profileKey, remapsFromMapping(mapping, layout, padSlots, profiles.remaps(profileKey)))
                    } else {
                        profiles.saveUser(profileKey, UserProfile(mapping, layout))
                    }
                    settings.bumpConfigGeneration()
                }
            }
            withContext(Dispatchers.Main) {
                _state.update { if (it.open) it.copy(saved = true) else it }
                onSaved()
            }
        }
    }

    /** Leave without writing anything. */
    fun cancel() {
        stopListening()
        scope.launch(Dispatchers.IO) { process.endCapture() }
        reset()
    }

    /** [cancel], returning once the daemon has dropped the capture, so a monitor can follow safely. */
    suspend fun cancelAndWait() {
        stopListening()
        reset()
        withContext(Dispatchers.IO) { process.endCapture() }
    }

    /** Close after a save (the screen has moved on). */
    fun close() {
        stopListening()
        reset()
    }

    private fun reset() {
        wizard = null
        read = null
        key = null
        asRemaps = false
        slots = emptyList()
        _state.value = WizardUiState()
    }

    private fun move(change: (MappingWizard) -> WizardState) {
        val built = wizard ?: return
        _state.update { it.copy(wizard = change(built)) }
        if (_state.value.wizard.done) finishLeavingRest() else listen()
    }

    /**
     * Open a capture and poll its log until the current step is filled.
     *
     * Opening and polling are one coroutine so the log is cleared before anything reads it: as two,
     * a press left over from the previous step could fill the next one.
     */
    private fun listen() {
        poller?.cancel()
        poller = scope.launch(Dispatchers.IO) {
            process.clearCaptures()
            var offset = 0L
            if (!process.beginCapture(CaptureKind.BUTTON)) {
                return@launch showMirrorLost()
            }
            var stepStarted = monotonicMs()
            while (isActive) {
                val idle = monotonicMs() - stepStarted
                if (idle >= stepTimeoutMs) {
                    withContext(Dispatchers.Main) {
                        // A single mapping ends saving nothing; the full one moves to the next control.
                        if (_state.value.single) finishLeavingRest() else skip()
                    }
                    return@launch
                }
                val secondsLeft = ((stepTimeoutMs - idle + 999) / 1000).toInt()
                if (secondsLeft != _state.value.secondsLeft) {
                    withContext(Dispatchers.Main) { _state.update { it.copy(secondsLeft = secondsLeft) } }
                }
                val log = process.readCaptures(offset)
                offset = log.offset
                // Every result of the read, in order, up to the first one that counts: an echo or a
                // stick gesture ahead of a real press must not swallow it. What follows a press that
                // counted is its tail, and the capture is reopened clean below.
                val built = if (log.results.isEmpty()) null else wizard ?: return@launch
                val outcome = built?.let { wizard ->
                    log.results.asSequence()
                        .map { wizard.accept(_state.value.wizard, it) }
                        .firstOrNull { it.verdict != WizardVerdict.IGNORED }
                }
                if (outcome != null) {
                    withContext(Dispatchers.Main) { _state.update { it.copy(wizard = outcome.state) } }
                    when (outcome.verdict) {
                        WizardVerdict.ACCEPTED -> {
                            if (outcome.state.done || _state.value.single) {
                                withContext(Dispatchers.Main) { finishLeavingRest() }
                                return@launch
                            }
                            // The daemon latched on this press. Let the control settle before reopening:
                            // a trigger sends its axis first and its digital button at the end of the
                            // travel, and that tail would otherwise answer the next step.
                            withContext(Dispatchers.Main) { _state.update { it.copy(settling = true) } }
                            delay(SETTLE_MS)
                            withContext(Dispatchers.Main) { _state.update { it.copy(settling = false) } }
                            process.clearCaptures()
                            offset = 0L
                            if (!process.beginCapture(CaptureKind.BUTTON)) return@launch showMirrorLost()
                            stepStarted = monotonicMs()
                        }
                        WizardVerdict.REFUSED -> {
                            // Pressing a control already set this session skips the step: the
                            // external pad is busy answering prompts and cannot reach a Skip button.
                            if (!_state.value.single && outcome.repeatOf != null) {
                                withContext(Dispatchers.Main) {
                                    _state.update {
                                        it.copy(settling = true, settlingSkip = true, wizard = it.wizard.copy(notice = null))
                                    }
                                }
                                delay(SETTLE_MS)
                                withContext(Dispatchers.Main) {
                                    _state.update { it.copy(settling = false, settlingSkip = false) }
                                    skip()
                                }
                                return@launch
                            }
                            process.clearCaptures()
                            offset = 0L
                            if (!process.beginCapture(CaptureKind.BUTTON)) return@launch showMirrorLost()
                            stepStarted = monotonicMs()
                        }
                        WizardVerdict.IGNORED -> Unit
                    }
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun showMirrorLost() =
        withContext(Dispatchers.Main) { _state.update { it.copy(blocker = MIRROR_NOT_RUNNING) } }

    private fun stopListening() {
        opening?.cancel()
        opening = null
        poller?.cancel()
        poller = null
    }

    private companion object {
        const val POLL_INTERVAL_MS = 80L
        const val STEP_TIMEOUT_MS = 8_000L
        const val SETTLE_MS = 1_000L
        const val MIRROR_NOT_RUNNING =
            "The mirror isn't running, so the controller can't be read. Dock with the controller connected and try again."
        const val NOT_MAPPABLE = "This control can't be mapped on its own."
        const val NOT_READABLE =
            "The controllers can't be read right now. Make sure the mirror is running with this controller, then try again."
    }
}
