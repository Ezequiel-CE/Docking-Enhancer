package com.odininputmirror.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.odininputmirror.BuildConfig
import com.odininputmirror.InputMirrorSupervisorService
import com.odininputmirror.MirrorStateStore
import com.odininputmirror.data.AppLog
import com.odininputmirror.data.InputMirrorGraph
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.profile.ProfileSource
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.UserProfile
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.profile.acceptsProfiles
import com.odininputmirror.domain.profile.isCustomized
import com.odininputmirror.domain.profile.exportLine
import com.odininputmirror.domain.profile.importLine
import com.odininputmirror.ui.profile.ControllerTestController
import com.odininputmirror.ui.profile.MappingWizardController
import com.odininputmirror.ui.profile.RemapController
import com.odininputmirror.domain.model.MirrorStatus
import com.odininputmirror.domain.model.findSavedControllerDevice
import com.odininputmirror.domain.model.selectExternalController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MirrorUiState(
    val devices: List<ControllerDevice> = emptyList(),
    val localDevice: ControllerDevice? = null,
    val externalDevice: ControllerDevice? = null,
    val enabled: Boolean = false,
    val loading: Boolean = true,
    val busy: Boolean = false,
    val message: String = "",
    val homeAsBack: Boolean = false,
    val comboHoldKillApp: Boolean = false,
    val autoMirrorEnabled: Boolean = true,
    val restartWaiting: Boolean = false,
    val docked: Boolean = false,
    val manualInternalGuid: String? = null,
    val manualExternalGuid: String? = null,
    val manualExternalName: String? = null,
    val manualExternalId: String? = null,
    val favoriteExternalId: String? = null,
    val favoriteExternalName: String? = null,
    val unsupported: Boolean = false,
    // The user made something for the external pad: a profile of their own or a remap.
    val hasCustomizations: Boolean = false,
    // Where the external pad's profile came from, as the last push resolved it; null before one.
    val profileSource: ProfileSource? = null,
    // Old-editor bindings the upgrade could not carry over; cleared once the user maps or remaps.
    val migrationLost: Int = 0,
    // The service is published but never answers (Odin 2 Mini). Distinct from absent, because
    // telling that owner their device "doesn't have it" would be flatly wrong.
    val serviceUnresponsive: Boolean = false,
    val virtualMouse: Boolean = false,
) {
    // On a recognised handheld (e.g. Odin) the native layer flags the internal controller by
    // hardware signature and locks it. Otherwise the internal defaults to the first detected
    // controller and the user can re-pick it manually.
    val hasKnownInternalProfile: Boolean
        get() = devices.any { it.isKnownInternal }

    val hasFavoriteExternal: Boolean
        get() = favoriteExternalId != null
}

class MirrorViewModel(private val appContext: Context) : ViewModel() {
    // Literally the same graph the supervisor uses, not a second one configured to match. They have
    // to agree about whether a dock is present — when only one was told to force dock mode the screen
    // flipped to "undocked" the moment anything made it re-read, telling the user the dock had gone
    // while the supervisor happily went on mirroring — and sharing it also means one cached PServer
    // verdict and one seeding cache instead of two that can disagree.
    private val graph = InputMirrorGraph.of(appContext, forceDockMode = BuildConfig.FORCE_DOCK_MODE_FOR_DEV)

    private val _state = MutableStateFlow(MirrorUiState())
    val state: StateFlow<MirrorUiState> = _state.asStateFlow()

    // Owned rather than injected as second ViewModels: they live and die with this screen, and
    // borrowing this scope is what keeps their polling tied to the same lifecycle.
    val mappingWizard = MappingWizardController(
        profiles = graph.profileRepository,
        devices = graph.inputDeviceRepository,
        process = graph.processRepository,
        settings = graph.settingsRepository,
        scope = viewModelScope,
        // The card's badge is read straight back out of storage once the profile is written.
        onSaved = ::refreshMappingBadges,
    )

    val remapEditor = RemapController(
        profiles = graph.profileRepository,
        devices = graph.inputDeviceRepository,
        settings = graph.settingsRepository,
        scope = viewModelScope,
        onSaved = ::refreshMappingBadges,
    )

    val controllerTest = ControllerTestController(
        devices = graph.inputDeviceRepository,
        process = graph.processRepository,
        scope = viewModelScope,
    )

    /**
     * Open the controller setup: the pad live, its remaps, and mapping, all on one screen. Remaps are
     * written as they are made, so the live view shows each change straight away.
     */
    fun openControllerSetup() {
        val device = _state.value.externalDevice ?: return
        val key = device.mappingKey ?: return
        controllerTest.open(device.name)
        remapEditor.open(device.name, key)
    }

    fun closeControllerSetup() {
        viewModelScope.launch {
            if (mappingWizard.state.value.open) mappingWizard.cancelAndWait()
            controllerTest.close()
            remapEditor.close()
        }
    }

    /**
     * Map every control ([only] null) or one, on the setup screen. Prefilled with the profile in
     * force (the user's or the database's), so skipping keeps what already works.
     */
    fun mapControls(only: GamepadRole? = null) {
        val device = _state.value.externalDevice ?: return
        val key = device.mappingKey ?: return
        if (mappingWizard.state.value.open) return
        viewModelScope.launch {
            val current = withContext(Dispatchers.IO) {
                // Only the supervisor's pushes record what is in force; right after the app starts
                // there may not have been one yet. Resolve now rather than guess, because guessing
                // "a profile applies" on a pad the console translates would save one that never does.
                graph.currentProfile(key) ?: graph.settingsRepository.getSettings().source?.let { source ->
                    graph.bindingsFor(key, source)
                    graph.currentProfile(key)
                }
            }
            // A pad the console already translates can't take a profile; what is pressed becomes
            // remaps instead, which is what the user meant by pressing it.
            val asRemaps = !acceptsProfiles(current?.source)
            // The daemon has one log: the live view's echo stops before a capture starts.
            controllerTest.pause()
            mappingWizard.open(
                device.name,
                key,
                startFrom = if (asRemaps) null else current?.mapping,
                only = only,
                asRemaps = asRemaps,
            )
        }
    }

    fun cancelMapping() {
        viewModelScope.launch {
            mappingWizard.cancelAndWait()
            controllerTest.resume()
        }
    }

    /** The wizard wrote its profile: back to the live view, which now shows it. */
    fun mappingSaved() {
        val changed = mappingWizard.state.value.wizard.changed
        mappingWizard.close()
        remapEditor.reload()
        controllerTest.resume()
        controllerTest.say(if (changed) "Saved. Try it: the pad lights up with the new mapping." else "Nothing was pressed, so nothing changed.")
    }

    /** Copy the profile in force as a GameControllerDB line, to share or contribute. */
    fun exportProfile() {
        val key = _state.value.externalDevice?.mappingKey ?: return
        viewModelScope.launch {
            val line = withContext(Dispatchers.IO) {
                val mapping = graph.currentProfile(key)?.mapping
                val identity = graph.inputDeviceRepository.identity(key)
                if (mapping != null && identity != null) exportLine(identity, mapping) else null
            }
            if (line == null) {
                controllerTest.say("There is no profile to copy: this controller is used as it reports.")
                return@launch
            }
            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Controller profile", line))
            controllerTest.say("Profile copied as a database line.")
        }
    }

    /** Use a pasted GameControllerDB line as this controller's profile, for the layout it shows now. */
    fun importProfile() {
        val key = _state.value.externalDevice?.mappingKey ?: return
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(appContext)?.toString()
        if (!acceptsProfiles(graph.profileSource(key))) {
            controllerTest.say(FIRMWARE_TRANSLATES)
            return
        }
        val mapping = text?.let(::importLine)
        if (mapping == null) {
            controllerTest.say("The clipboard doesn't hold a Linux GameControllerDB line.")
            return
        }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                val layout = graph.settingsRepository.getSettings().source
                    ?.let { graph.inputDeviceRepository.readNodeLayout(it) }
                    ?: return@withContext false
                graph.profileRepository.saveUser(key, UserProfile(mapping, layout))
                graph.settingsRepository.bumpConfigGeneration()
                true
            }
            controllerTest.say(
                if (saved) "Profile pasted and applied." else "The controller can't be read right now; start the mirror and try again.",
            )
            refreshMappingBadges()
        }
    }

    /**
     * Put this pad back exactly as the console first detected it: drop the user's own profiles
     * and every remap, handing it back to the database or the firmware.
     */
    fun resetToDefault() {
        val key = _state.value.externalDevice?.mappingKey ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                graph.profileRepository.clearUsers(key)
                graph.profileRepository.saveRemaps(key, Remaps())
                graph.settingsRepository.bumpConfigGeneration()
            }
            remapEditor.reload()
            controllerTest.say("Back to default: the controller works as the console first detected it.")
            refreshMappingBadges()
        }
    }

    init {
        viewModelScope.launch {
            // Off the main thread: establishing this costs a binder transact the first time, and on
            // a device that publishes PServerBinder without answering it that transact hangs until it
            // fails. It used to run right here, in the ViewModel's constructor, on the UI thread.
            val support = withContext(Dispatchers.IO) {
                graph.isSupportedDevice to graph.isServiceUnresponsive
            }
            if (!support.first) {
                _state.update {
                    it.copy(loading = false, unsupported = true, serviceUnresponsive = support.second)
                }
                return@launch
            }

            startSupervisor()
            // Cold start: the supervisor may not have published a snapshot yet, so read once
            // directly to fill the screen immediately. Then observe the shared snapshot the
            // supervisor keeps fresh — the UI no longer runs its own PServer poll loop in
            // parallel with the service.
            if (MirrorStateStore.snapshot.value == null) {
                initialLoad()
            }
            MirrorStateStore.snapshot.collect { snapshot ->
                if (snapshot != null) {
                    applyStatus(snapshot.status, snapshot.devices)
                    _state.update { it.copy(loading = false) }
                }
            }
        }
    }

    // Pull a fresh reading immediately on resume so opening the app doesn't wait for the next
    // supervisor tick; steady-state updates arrive through the observed snapshot.
    fun onResume() {
        viewModelScope.launch { refresh() }
    }

    private suspend fun initialLoad() {
        try {
            val (devices, status) = withContext(Dispatchers.IO) {
                graph.getConnectedDevices() to graph.getMirrorStatus()
            }
            applyStatus(status, devices)
        } catch (error: Exception) {
            _state.update { it.copy(message = error.message ?: error.toString()) }
        } finally {
            _state.update { it.copy(loading = false) }
        }
    }

    private suspend fun refresh() {
        try {
            val (devices, status) = withContext(Dispatchers.IO) {
                graph.getConnectedDevices() to graph.getMirrorStatus()
            }
            applyStatus(status, devices)
        } catch (_: Exception) {
            // Transient root/device failures are expected during reconnects; keep last state.
        }
    }

    private fun applyStatus(status: MirrorStatus, available: List<ControllerDevice>) {
        val autoLocal = available.firstOrNull { it.isInternal }
        // The same selection the supervisor makes, so the card never names a pad other than the one
        // being mirrored.
        val autoExternal = available.selectExternalController(
            autoLocal,
            status.manualExternalGuid,
            status.manualExternalName,
            status.favoriteExternalId,
            status.manualExternalId,
        )
        val savedExternalIsLocal =
            autoLocal != null && savedIdentityMatches(status.source, status.sourceGuid, autoLocal)

        val localDevice = autoLocal
            ?: deviceFromSavedIdentity(status.target, status.targetGuid, available, "Saved built-in controller")
        val externalDevice = autoExternal
            ?: if (status.favoriteExternalId != null) {
                // The favourite is away. Still name it, so the card says what it is waiting for and
                // keeps the button that lets go of it.
                ControllerDevice(
                    name = status.favoriteExternalName ?: "Favorite controller",
                    path = "",
                    guid = "",
                    controllerNumber = 0,
                    stableId = status.favoriteExternalId,
                )
            } else if (savedExternalIsLocal || status.manualExternalGuid != null) {
                // With a manual pick that is absent, the last-mirrored identity may be the very
                // device the user picked away from; showing it would claim it is still the source.
                null
            } else {
                deviceFromSavedIdentity(status.source, status.sourceGuid, available, "Waiting for external controller")
            }

        _state.update {
            it.copy(
                devices = available,
                localDevice = localDevice,
                externalDevice = externalDevice,
                enabled = status.running,
                homeAsBack = status.homeAsBack,
                comboHoldKillApp = status.comboHoldKillApp,
                virtualMouse = status.virtualMouse,
                autoMirrorEnabled = status.autoMirrorEnabled,
                restartWaiting = status.expectedRunning && !status.running,
                docked = status.docked,
                manualInternalGuid = status.manualInternalGuid,
                manualExternalGuid = status.manualExternalGuid,
                manualExternalName = status.manualExternalName,
                manualExternalId = status.manualExternalId,
                favoriteExternalId = status.favoriteExternalId,
                favoriteExternalName = status.favoriteExternalName,
                // Database profiles deliberately do not count: the green border and CUSTOM MAPPING
                // badge mean "the user made this", and a pad that merely matched its profile would
                // otherwise wear them out of the box.
                hasCustomizations = externalDevice?.mappingKey?.let(::hasCustomizationsFor) ?: false,
                profileSource = externalDevice?.mappingKey?.let(graph::profileSource),
                migrationLost = externalDevice?.mappingKey?.let(graph.profileRepository::migrationLost) ?: 0,
                message = buildStatusMessage(status, available),
            )
        }
    }

    private fun hasCustomizationsFor(key: MappingKey): Boolean =
        isCustomized(graph.profileSource(key), graph.profileRepository.remaps(key))

    /**
     * Recompute just the badge fields after the editor writes.
     *
     * Needed because the rest of this screen's state arrives on the supervisor's snapshot, and that
     * only re-emits when the mirror or the device list changes — neither of which a mapping edit
     * does. Without this the card keeps whatever badge it had when the last snapshot landed, so a
     * freshly seeded or freshly cleared pad shows the previous answer until something unrelated
     * happens to move the supervisor.
     */
    fun refreshMappingBadges() {
        viewModelScope.launch {
            val key = _state.value.externalDevice?.mappingKey ?: return@launch
            val (custom, source, lost) = withContext(Dispatchers.IO) {
                Triple(hasCustomizationsFor(key), graph.profileSource(key), graph.profileRepository.migrationLost(key))
            }
            _state.update { it.copy(hasCustomizations = custom, profileSource = source, migrationLost = lost) }
        }
    }

    // Option toggles only persist the setting and advance its config generation. The supervisor
    // pushes the new options to the running daemon over the control fifo and waits for the daemon to
    // echo that generation; it restarts the daemon only if the echo never comes (LiveSettingsWatch).
    fun toggleHomeAsBack(nextValue: Boolean) {
        val current = _state.value
        if (current.busy) return
        _state.update { it.copy(homeAsBack = nextValue) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: Home as Back $nextValue")
                    graph.setHomeAsBackEnabled(nextValue)
                }
                MirrorStateStore.wake()
            } catch (error: Exception) {
                _state.update { it.copy(homeAsBack = !nextValue, message = error.message ?: error.toString()) }
            }
        }
    }

    fun toggleComboHoldKillApp(nextValue: Boolean) {
        val current = _state.value
        if (current.busy) return
        _state.update { it.copy(comboHoldKillApp = nextValue) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: Select+Start closes app $nextValue")
                    graph.setComboHoldKillAppEnabled(nextValue)
                }
                MirrorStateStore.wake()
            } catch (error: Exception) {
                _state.update { it.copy(comboHoldKillApp = !nextValue, message = error.message ?: error.toString()) }
            }
        }
    }

    fun toggleAutoMirrorEnabled(nextValue: Boolean) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, autoMirrorEnabled = nextValue) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: automatic mirror $nextValue")
                    graph.setAutoMirrorEnabled(nextValue)
                    if (!nextValue) {
                        // Best-effort: the setting is already persisted and the supervisor also
                        // stops the mirror, so a stop hiccup (e.g. nothing was running) must not
                        // revert the toggle or surface an error to the user.
                        runCatching { graph.stopMirror() }
                    }
                }
                // Let the supervisor act and republish now rather than at the end of its idle sleep.
                MirrorStateStore.wake()
                if (nextValue) startSupervisor()
                _state.update {
                    it.copy(
                        enabled = if (nextValue) it.enabled else false,
                        message = if (nextValue) "Automatic dock mirror is enabled." else "Automatic dock mirror is disabled.",
                    )
                }
            } catch (error: Exception) {
                _state.update { it.copy(autoMirrorEnabled = !nextValue, message = error.message ?: error.toString()) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun selectInternalController(guid: String?) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: internal controller ${guid ?: "automatic"}")
                    graph.setManualInternalController(guid)
                }
                MirrorStateStore.wake()
                _state.update { it.copy(manualInternalGuid = guid) }
                refresh()
            } catch (error: Exception) {
                _state.update { it.copy(message = error.message ?: error.toString()) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    // Persist only. Unlike the internal pick this is allowed while the mirror runs — a wrong source
    // is exactly when the user needs it — and the supervisor restarts onto the new source on its own.
    // Takes the device, not just its guid: the name is saved alongside so a pad can be told apart from
    // a firmware device sharing its vendor:product. Null goes back to automatic.
    //
    // Refused while a favourite is set: the favourite is a lock, and the only way to another pad is
    // to unpin it first. The card does not open the picker then either; this guards the rest.
    fun selectExternalController(device: ControllerDevice?) {
        val current = _state.value
        if (current.busy || current.favoriteExternalId != null) return
        val guid = device?.guid?.takeIf { it.isNotBlank() }
        val name = device?.name?.takeIf { guid != null }
        val id = device?.stableId?.takeIf { guid != null && it.isNotBlank() }
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: external controller ${name ?: "automatic"} ${guid.orEmpty()} ${id.orEmpty()}".trimEnd())
                    graph.setManualExternalController(guid, name, id)
                }
                MirrorStateStore.wake()
                _state.update { it.copy(manualExternalGuid = guid, manualExternalName = name, manualExternalId = id) }
                refresh()
            } catch (error: Exception) {
                _state.update { it.copy(message = error.message ?: error.toString()) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /**
     * Pin the external controller on the card as the favourite, or let go of the favourite.
     *
     * Persist only, like the pick: the supervisor restarts onto the favourite, or stops a mirror of
     * any other pad, on its own. Pinning needs a controller that is actually here — the placeholder
     * shown while a favourite is away has no path, and is only ever unpinned.
     */
    fun toggleFavoriteExternal() {
        val current = _state.value
        if (current.busy) return
        val pin = current.favoriteExternalId == null
        val device = current.externalDevice
        val id = if (pin) device?.stableId?.takeIf { device.path.isNotEmpty() } ?: return else null
        val name = if (pin) device?.name else null
        _state.update {
            it.copy(
                busy = true,
                favoriteExternalId = id,
                favoriteExternalName = name,
                // Unpinning returns to "first connected". A manual pick left over from before the pin
                // would otherwise quietly take over, and the user would not know why.
                manualExternalGuid = if (pin) it.manualExternalGuid else null,
                manualExternalName = if (pin) it.manualExternalName else null,
                manualExternalId = if (pin) it.manualExternalId else null,
            )
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, if (pin) "User: pinned favorite $name ($id)" else "User: unpinned favorite")
                    if (!pin) {
                        graph.setManualExternalController(null, null)
                    }
                    graph.setFavoriteExternalController(id, name)
                }
                MirrorStateStore.wake()
                refresh()
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        favoriteExternalId = current.favoriteExternalId,
                        favoriteExternalName = current.favoriteExternalName,
                        manualExternalGuid = current.manualExternalGuid,
                        manualExternalName = current.manualExternalName,
                        message = error.message ?: error.toString(),
                    )
                }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun toggleVirtualMouse(nextValue: Boolean) {
        val current = _state.value
        if (current.busy) return
        _state.update { it.copy(virtualMouse = nextValue) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: virtual mouse $nextValue")
                    graph.setVirtualMouseEnabled(nextValue)
                }
                MirrorStateStore.wake()
            } catch (error: Exception) {
                _state.update { it.copy(virtualMouse = !nextValue, message = error.message ?: error.toString()) }
            }
        }
    }

    private fun startSupervisor() {
        val intent = Intent(appContext, InputMirrorSupervisorService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.startForegroundService(intent)
        } else {
            appContext.startService(intent)
        }
    }

    private fun buildStatusMessage(status: MirrorStatus, devices: List<ControllerDevice>): String = when {
        status.running -> "Dock mirror active."
        !status.autoMirrorEnabled -> "Automatic dock mirror is disabled."
        devices.none { it.isInternal } -> "Waiting for the built-in controller."
        devices.selectExternalController(
            devices.firstOrNull { it.isInternal },
            status.manualExternalGuid,
            status.manualExternalName,
            status.favoriteExternalId,
            status.manualExternalId,
        ) == null ->
            if (status.favoriteExternalId != null) "Waiting for your favorite controller."
            else if (status.manualExternalGuid != null) "Waiting for the selected external controller."
            else "Waiting for an external controller."
        status.expectedRunning -> "Controller detected. Mirror will start automatically."
        else -> "Automatic dock mirror is ready."
    }

    private fun savedIdentityMatches(path: String?, guid: String?, device: ControllerDevice): Boolean =
        (guid != null && device.guid == guid) || (path != null && device.path == path)

    private fun deviceFromSavedIdentity(
        path: String?,
        guid: String?,
        devices: List<ControllerDevice>,
        fallbackName: String,
    ): ControllerDevice? {
        devices.findSavedControllerDevice(path = path, guid = guid)?.let { return it }
        if (path.isNullOrEmpty() && guid.isNullOrEmpty()) return null
        return ControllerDevice(
            name = fallbackName,
            path = path ?: "",
            guid = guid ?: "",
            controllerNumber = 0,
        )
    }

    companion object {
        private const val TAG = "MirrorUi"
        fun factory(context: Context): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                MirrorViewModel(context.applicationContext) as T
        }
    }
}

private const val FIRMWARE_TRANSLATES =
    "The console already translates this controller, so a pasted profile would not apply. " +
        "Use Map all buttons or change buttons from the list instead."
