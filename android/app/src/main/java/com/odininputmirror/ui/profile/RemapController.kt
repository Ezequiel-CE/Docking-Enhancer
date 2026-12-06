package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.remapChoices
import com.odininputmirror.domain.profile.remapRows
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import com.odininputmirror.domain.repository.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

    fun open(controllerName: String, key: MappingKey) {
        if (_state.value.open) return
        this.key = key
        scope.launch {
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
                remaps = remaps,
            )
        }
    }

    fun startPicking(role: GamepadRole) = _state.update { it.copy(picking = role) }

    fun cancelPicking() = _state.update { it.copy(picking = null) }

    fun pick(target: RoleTarget) = _state.update { state ->
        val role = state.picking ?: return@update state
        state.copy(remaps = state.remaps.with(role, target), picking = null)
    }

    fun applyPreset(preset: Remaps) = _state.update { it.copy(remaps = preset, picking = null) }

    fun reset() = _state.update { it.copy(remaps = Remaps(), picking = null) }

    /** Leave, writing the remaps if they changed. */
    fun close() {
        val profileKey = key
        val remaps = _state.value.remaps
        val changed = remaps != openedWith
        scope.launch(Dispatchers.IO) {
            if (profileKey != null && changed) {
                withContext(NonCancellable) {
                    profiles.saveRemaps(profileKey, remaps)
                    settings.bumpConfigGeneration()
                }
            }
            withContext(Dispatchers.Main) { onSaved() }
        }
        key = null
        _state.value = RemapUiState()
    }

    private companion object {
        const val NOT_READABLE = "The built-in controller can't be read right now."
    }
}
