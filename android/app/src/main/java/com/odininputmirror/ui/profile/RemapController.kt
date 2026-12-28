package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SideButton
import com.odininputmirror.domain.profile.remapChoices
import com.odininputmirror.domain.profile.remapRows
import com.odininputmirror.domain.profile.sideButtons
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import com.odininputmirror.domain.repository.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RemapUiState(
    val open: Boolean = false,
    val controllerName: String = "",
    val rows: List<GamepadRole> = emptyList(),
    val choices: List<RoleTarget> = emptyList(),
    /** What an extra button can also be, on this console. */
    val sides: List<SideButton> = emptyList(),
    val remaps: Remaps = Remaps(),
    /** The row whose choice list is open. */
    val picking: GamepadRole? = null,
    val blocker: String? = null,
)

/**
 * The user's preferences between roles ("A does: B"). Chosen from lists, never captured: a remap
 * names roles, not codes, so it holds whatever profile the pad has now or gets later.
 */
class RemapController(
    private val profiles: ProfileRepository,
    private val devices: InputDeviceRepository,
    private val settings: MirrorSettingsRepository,
    private val scope: CoroutineScope,
    private val onSaved: () -> Unit = {},
) {
    private val _state = MutableStateFlow(RemapUiState())
    val state: StateFlow<RemapUiState> = _state.asStateFlow()
    private var key: MappingKey? = null
    private var openedWith = Remaps()
    private var loading: Job? = null

    fun open(controllerName: String, key: MappingKey) {
        if (_state.value.open) return
        this.key = key
        loading?.cancel()
        loading = scope.launch {
            val (traits, remaps) = withContext(Dispatchers.IO) { devices.targetTraits() to profiles.remaps(key) }
            if (traits == null) {
                _state.value = RemapUiState(open = true, controllerName = controllerName, blocker = NOT_READABLE)
                return@launch
            }
            val slots = mappingSlots(traits)
            openedWith = remaps
            _state.value = RemapUiState(
                open = true,
                controllerName = controllerName,
                rows = remapRows(slots),
                choices = remapChoices(slots),
                sides = sideButtons(traits),
                remaps = remaps,
            )
        }
    }

    /** Read the remaps again, after something other than this screen wrote them. */
    fun reload() {
        val profileKey = key ?: return
        scope.launch {
            val remaps = withContext(Dispatchers.IO) { profiles.remaps(profileKey) }
            // Closed meanwhile, or closed and opened on another pad.
            if (key != profileKey) return@launch
            openedWith = remaps
            _state.update { it.copy(remaps = remaps) }
        }
    }

    fun startPicking(role: GamepadRole) = _state.update { it.copy(picking = role) }

    fun cancelPicking() = _state.update { it.copy(picking = null) }

    fun pick(target: RoleTarget) {
        _state.update { state ->
            val role = state.picking ?: return@update state
            state.copy(remaps = state.remaps.with(role, target), picking = null)
        }
        persist()
    }

    /** Make [role] act as itself again. */
    fun clear(role: GamepadRole) {
        _state.update { it.copy(remaps = it.remaps.with(role, RoleTarget(role)), picking = null) }
        persist()
    }

    fun applyPreset(preset: Remaps) {
        _state.update { it.copy(remaps = preset, picking = null) }
        persist()
    }

    fun reset() {
        _state.update { it.copy(remaps = Remaps(), picking = null) }
        persist()
    }

    /** Leave. Every change was already written as it was made. */
    fun close() {
        loading?.cancel()
        persist()
        key = null
        _state.value = RemapUiState()
    }

    /**
     * Write the remaps as soon as they change, so the mirror applies them while the setup screen is
     * still open and the live view shows the result straight away.
     */
    private fun persist() {
        val profileKey = key ?: return
        // Not read yet: what the state holds is a blank, and saving it would erase the pad's remaps.
        if (!_state.value.open) return
        val remaps = _state.value.remaps
        if (remaps == openedWith) return
        openedWith = remaps
        scope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                profiles.saveRemaps(profileKey, remaps)
                settings.bumpConfigGeneration()
            }
            withContext(Dispatchers.Main) { onSaved() }
        }
    }

    private companion object {
        const val NOT_READABLE = "The built-in controller can't be read right now."
    }
}
