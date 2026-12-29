package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.CaptureKind
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.profile.Arrival
import com.odininputmirror.domain.profile.ExtraButtons
import com.odininputmirror.domain.profile.ExtraUse
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.PadButtons
import com.odininputmirror.domain.profile.SDL_SOURCES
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the search for a button is. */
sealed interface Finding {
    data class Listening(val leftMs: Long, val ofMs: Long) : Finding {
        val secondsLeft: Int get() = ((leftMs + 999) / 1000).toInt()
    }

    data class Arrived(val what: Arrival) : Finding

    data object Nothing : Finding

    data object NoMirror : Finding
}

data class ExtrasUiState(
    /** The mirror is on, and what the pad's buttons are is known. */
    val available: Boolean = false,
    /** The buttons to list, by code. */
    val rows: List<Int> = emptyList(),
    val extras: Extras = Extras(),
    /** The button whose choices are open. */
    val picking: Int? = null,
    val finding: Finding? = null,
    /** The one being checked by pressing it; null while looking for any. */
    val checking: Int? = null,
    val hasTouchpad: Boolean = false,
    /** The touchpad moves the pointer, so its click is the mouse's and not one of these. */
    val touchpadIsMouse: Boolean = false,
    /** What the pad's own are called; one found by pressing it goes by its code. */
    val names: Map<Int, String> = emptyMap(),
    /** The pad has some that cannot arrive in this mode. */
    val lost: Boolean = false,
) {
    fun nameOf(code: Int): String = names[code] ?: ButtonNames.label(code)

    /** Whether [code] is known to be there. A pad can say it has buttons it lacks, but not a touchpad. */
    fun isConfirmed(code: Int): Boolean = code == ExtraButtons.TOUCHPAD || extras.isConfirmed(code)
}

/**
 * The buttons of a pad no other pad has, what each does, and finding one by pressing it.
 *
 * A pad passing as another model announces that model's buttons, not its own. So the list starts from
 * what SDL or its database says and grows with what the user finds.
 */
class ExtraButtonsController(
    private val profiles: ProfileRepository,
    private val settings: MirrorSettingsRepository,
    private val process: MirrorProcessRepository,
    private val scope: CoroutineScope,
    private val onSaved: () -> Unit = {},
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    private val _state = MutableStateFlow(ExtrasUiState())
    val state: StateFlow<ExtrasUiState> = _state.asStateFlow()
    private var key: MappingKey? = null
    private var pad: PadButtons? = null
    private var touchpadMouse = false
    private var loading: Job? = null

    fun open(key: MappingKey?) {
        this.key = key ?: return
        load(key)
    }

    fun close() {
        loading?.cancel()
        key = null
        _state.value = ExtrasUiState()
    }

    /** Read them again, after something other than this wrote them. */
    fun reload() {
        key?.let(::load)
    }

    /** What is known of the mirrored pad's buttons; null while nothing is. */
    fun onReported(buttons: PadButtons?) {
        // The mirror restarts now and then, and the open screen must not lose its list to that.
        if (buttons == null && key != null) return
        if (buttons == pad) return
        pad = buttons
        _state.update { if (key == null) it else it.listed() }
    }

    fun startPicking(code: Int) = _state.update { it.copy(picking = code) }

    fun cancelPicking() = _state.update { it.copy(picking = null) }

    /** Null for nothing. */
    fun pick(target: ExtraUse?) {
        val code = _state.value.picking ?: return
        val extras = _state.value.extras.with(code, target)
        _state.update { it.copy(extras = extras, picking = null).listed() }
        save(extras, changesTheTable = true)
    }

    /**
     * Listen for one press and say what it was; an extra button joins the list and is asked about.
     * Suspends until then, and gives the controller back however it ends. The live view must be
     * paused: the daemon has one log.
     *
     * [checking] is the listed button the user means to press, or null for any.
     */
    suspend fun find(checking: Int? = null) {
        if (key == null) return
        _state.update { it.copy(finding = Finding.Listening(timeoutMs, timeoutMs), checking = checking) }
        try {
            val found = try {
                withContext(Dispatchers.IO) { listen() }
            } finally {
                // Before the answer shows: the controller itself has to move around it.
                withContext(NonCancellable + Dispatchers.IO) {
                    process.endCapture()
                    process.clearCaptures()
                }
            }
            val extra = (found as? Finding.Arrived)?.what as? Arrival.Extra
            if (extra == null) {
                _state.update { it.copy(finding = found) }
                return
            }
            val extras = _state.value.extras.withFound(extra.code)
            _state.update { it.copy(extras = extras, finding = null, checking = null, picking = extra.code).listed() }
            save(extras, changesTheTable = false)
        } finally {
            _state.update { if (it.finding is Finding.Listening) it.copy(finding = null, checking = null) else it }
        }
    }

    fun dismissFinding() = _state.update { it.copy(finding = null, checking = null) }

    /** Take the button that was being checked off the list. Pressing it, or a reset, brings it back. */
    fun hideChecked() {
        val code = _state.value.checking ?: return
        val extras = _state.value.extras.hide(code)
        _state.update { it.copy(extras = extras, finding = null, checking = null).listed() }
        save(extras, changesTheTable = true)
    }

    private suspend fun listen(): Finding {
        process.clearCaptures()
        if (!process.beginCapture(CaptureKind.BUTTON)) return Finding.NoMirror
        val started = monotonicMs()
        var offset = 0L
        while (true) {
            val left = timeoutMs - (monotonicMs() - started)
            if (left <= 0) return Finding.Nothing
            _state.update { it.copy(finding = Finding.Listening(left, timeoutMs)) }
            val log = process.readCaptures(offset)
            offset = log.offset
            log.results.firstNotNullOfOrNull { ExtraButtons.arrival(it, pad ?: PadButtons(SDL_SOURCES)) }?.let { return Finding.Arrived(it) }
            delay(POLL_INTERVAL_MS)
        }
    }

    private fun load(from: MappingKey) {
        loading?.cancel()
        loading = scope.launch {
            val (extras, asMouse) = withContext(Dispatchers.IO) {
                profiles.extras(from) to settings.getSettings().touchpadMouse
            }
            // Closed meanwhile, or closed and opened on another pad.
            if (key != from) return@launch
            touchpadMouse = asMouse
            _state.update { it.copy(extras = extras).listed() }
        }
    }

    private fun ExtrasUiState.listed(): ExtrasUiState {
        val names = pad?.extras.orEmpty()
        val known = names.keys + extras.map.keys - extras.hidden
        val touchpadIsMouse = touchpadMouse && ExtraButtons.TOUCHPAD in known
        return copy(
            available = pad != null,
            names = names,
            lost = pad?.lost == true,
            rows = known
                .filter { !(touchpadIsMouse && it == ExtraButtons.TOUCHPAD) }
                .sortedBy { code -> ExtraButtons.ALL.indexOf(code).let { if (it < 0) Int.MAX_VALUE else it } },
            hasTouchpad = ExtraButtons.TOUCHPAD in known,
            touchpadIsMouse = touchpadIsMouse,
        )
    }

    private fun save(extras: Extras, changesTheTable: Boolean) {
        val saveTo = key ?: return
        scope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                profiles.saveExtras(saveTo, extras)
                if (changesTheTable) settings.bumpConfigGeneration()
            }
            if (changesTheTable) withContext(Dispatchers.Main) { onSaved() }
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 80L
        const val TIMEOUT_MS = 6_000L
    }
}
