package com.odininputmirror.ui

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
import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.ConsoleOptions
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.PadButtons
import com.odininputmirror.domain.profile.ProfileSource
import com.odininputmirror.domain.profile.isCustomized
import com.odininputmirror.ui.profile.ControllerSetup
import com.odininputmirror.ui.profile.ControllerTestController
import com.odininputmirror.ui.profile.ExtraButtonsController
import com.odininputmirror.ui.profile.MappingWizardController
import com.odininputmirror.ui.profile.RemapController
import com.odininputmirror.domain.model.MirrorStatus
import com.odininputmirror.domain.model.PadBattery
import com.odininputmirror.domain.model.RumbleHints
import com.odininputmirror.domain.model.RumbleState
import com.odininputmirror.domain.model.findSavedControllerDevice
import com.odininputmirror.domain.model.selectExternalController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    // The last thing the user asked for that failed, until the next reading.
    val error: String? = null,
    val homeAsBack: Boolean = false,
    val comboHoldKillApp: Boolean = false,
    val autoMirrorEnabled: Boolean = true,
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
    val quickMenu: Boolean = false,
    val rumble: Boolean = true,
    val comboTriggers: ComboTriggers = ComboTriggers.DEFAULT,
    // What the running mirror reports about rumble; null while it is not running.
    val rumbleState: RumbleState? = null,
    // The mirrored pad's battery; null while nothing is mirrored or when it does not say.
    val battery: PadBattery? = null,
    // Every connected pad the user changed, for the list to say so.
    val customizedKeys: Set<MappingKey> = emptySet(),
    val console: ConsoleOptions = ConsoleOptions(),
) {
    /** The console's own controls are here; false when nothing was recognised or picked as them. */
    val consoleFound: Boolean
        get() = devices.any { it.isInternal }

    /** The pad on the card is connected, rather than a name remembered from last time. */
    val padConnected: Boolean
        get() = externalDevice != null && (enabled || devices.any { it.path == externalDevice.path })

    val hasFavoriteExternal: Boolean
        get() = favoriteExternalId != null

    // Set when the mirror runs but this pad cannot take the game's rumble.
    val rumbleHint: String?
        get() = if (rumble && rumbleState == RumbleState.NO_FF) {
            listOfNotNull(RumbleHints.NO_RUMBLE, RumbleHints.hintFor(externalDevice?.mappingKey)).joinToString(" ")
        } else {
            null
        }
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
        onSaved = ::onMappingChanged,
    )

    val remapEditor = RemapController(
        profiles = graph.profileRepository,
        devices = graph.inputDeviceRepository,
        settings = graph.settingsRepository,
        scope = viewModelScope,
        onSaved = ::onMappingChanged,
    )

    val extraButtons = ExtraButtonsController(
        profiles = graph.profileRepository,
        settings = graph.settingsRepository,
        process = graph.processRepository,
        scope = viewModelScope,
        onSaved = ::onMappingChanged,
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
        controllerSetup.open(device.name, key, device.extrasKey)
        viewModelScope.launch {
            // Only a push says what the buttons are, and an app opened to a running mirror made none.
            withContext(Dispatchers.IO) {
                if (graph.padButtons(key) == null) graph.bindingsFor(key, device.path, device.extrasKey)
            }
            extraButtons.onReported(padButtons())
        }
    }

    val controllerSetup = ControllerSetup(
        wizard = mappingWizard,
        remaps = remapEditor,
        test = controllerTest,
        extras = extraButtons,
        profiles = graph.profileRepository,
        settings = graph.settingsRepository,
        // Only the supervisor's pushes record what is in force; right after the app starts there may
        // not have been one yet. Resolve now rather than guess, because guessing "a profile applies"
        // on a pad the console translates would save one that never does.
        currentProfile = { key ->
            graph.currentProfile(key) ?: graph.settingsRepository.getSettings().source?.let { source ->
                graph.bindingsFor(key, source)
                graph.currentProfile(key)
            }
        },
        scope = viewModelScope,
        onReset = ::onMappingChanged,
    )

    // The card's badge is read straight back out of storage, and the supervisor hands the running
    // daemon the new table now rather than at the end of its sleep.
    private fun onMappingChanged() {
        refreshMappingBadges()
        MirrorStateStore.wake()
    }

    // Establishing support and then following the supervisor; ends only on an unsupported device.
    private var connection: Job? = null

    init {
        connect()
    }

    private fun connect() {
        connection = viewModelScope.launch {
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

            _state.update { it.copy(unsupported = false, serviceUnresponsive = false) }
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
        if (connection?.isActive == true) {
            viewModelScope.launch { refresh() }
        } else {
            // It was called unsupported. The firmware's service may have been starting, or stuck.
            connect()
        }
    }

    // BLOCKS on privileged reads.
    private fun readNow(): Pair<List<ControllerDevice>, MirrorStatus> {
        val console = runCatching {
            graph.consoleOptionsRepository.options(graph.realDockStateRepository.isDockActive())
        }.getOrElse { _state.value.console }
        return graph.getConnectedDevices() to graph.getMirrorStatus().copy(console = console)
    }

    private suspend fun initialLoad() {
        try {
            val (devices, status) = withContext(Dispatchers.IO) { readNow() }
            applyStatus(status, devices)
        } catch (error: Exception) {
            _state.update { it.copy(error = error.message ?: error.toString()) }
        } finally {
            _state.update { it.copy(loading = false) }
        }
    }

    private suspend fun refresh() {
        try {
            val (devices, status) = withContext(Dispatchers.IO) { readNow() }
            applyStatus(status, devices)
        } catch (_: Exception) {
            // Transient root/device failures are expected during reconnects; keep last state.
        }
    }

    private fun applyStatus(status: MirrorStatus, available: List<ControllerDevice>) {
        val autoLocal = available.firstOrNull { it.isInternal }
        val autoExternal = available.externalInUse(status, autoLocal)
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
                quickMenu = status.quickMenu,
                rumble = status.rumble,
                comboTriggers = status.comboTriggers,
                rumbleState = status.rumbleState,
                battery = status.battery,
                autoMirrorEnabled = status.autoMirrorEnabled,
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
                hasCustomizations = externalDevice?.let(::hasCustomizationsFor) ?: false,
                profileSource = externalDevice?.mappingKey?.let(graph::profileSource),
                migrationLost = externalDevice?.mappingKey?.let(graph.profileRepository::migrationLost) ?: 0,
                customizedKeys = available.filter(::hasCustomizationsFor).mapNotNull { device -> device.mappingKey }.toSet(),
                console = status.console,
                error = null,
            )
        }
        controllerSetup.onPadInUse(externalDevice?.mappingKey, externalDevice?.extrasKey)
        padExtras = status.padExtras
        extraButtons.onReported(padButtons())
    }

    private var padExtras: Set<Int>? = null

    // Of a pad SDL reads the daemon lists the extra buttons; of one the kernel reads, the database.
    private fun padButtons(): PadButtons? {
        val device = _state.value.externalDevice?.takeIf { _state.value.enabled && it.extrasKey != null } ?: return null
        val pad = device.mappingKey?.let(graph::padButtons) ?: return null
        val listed = padExtras
        return when {
            device.path.startsWith("sdl:") -> listed?.let { pad.copy(extras = it.associateWith(ButtonNames::label)) }
            // SDL took a pad listed by its kernel node: these codes are not the ones it sends.
            listed != null -> null
            else -> pad
        }
    }

    private fun hasCustomizationsFor(device: ControllerDevice): Boolean {
        val key = device.mappingKey ?: return false
        val profiles = graph.profileRepository
        return isCustomized(graph.profileSource(key), profiles.remaps(key), device.extrasKey?.let(profiles::extras) ?: Extras())
    }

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
            val device = _state.value.externalDevice ?: return@launch
            val key = device.mappingKey ?: return@launch
            val (custom, source, lost) = withContext(Dispatchers.IO) {
                Triple(hasCustomizationsFor(device), graph.profileSource(key), graph.profileRepository.migrationLost(key))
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
                    AppLog.i(TAG, "User: Back shortcut $nextValue")
                    graph.setHomeAsBackEnabled(nextValue)
                }
                MirrorStateStore.wake()
            } catch (error: Exception) {
                _state.update { it.copy(homeAsBack = !nextValue, error = error.message ?: error.toString()) }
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
                    AppLog.i(TAG, "User: Close app shortcut $nextValue")
                    graph.setComboHoldKillAppEnabled(nextValue)
                }
                MirrorStateStore.wake()
            } catch (error: Exception) {
                _state.update { it.copy(comboHoldKillApp = !nextValue, error = error.message ?: error.toString()) }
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
                    )
                }
            } catch (error: Exception) {
                _state.update { it.copy(autoMirrorEnabled = !nextValue, error = error.message ?: error.toString()) }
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
                _state.update { it.copy(error = error.message ?: error.toString()) }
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
                _state.update { it.copy(error = error.message ?: error.toString()) }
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
                        error = error.message ?: error.toString(),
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
                _state.update { it.copy(virtualMouse = !nextValue, error = error.message ?: error.toString()) }
            }
        }
    }

    fun toggleQuickMenu(nextValue: Boolean) {
        val current = _state.value
        if (current.busy) return
        _state.update { it.copy(quickMenu = nextValue) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: quick menu $nextValue")
                    graph.settingsRepository.setQuickMenuEnabled(nextValue)
                }
                MirrorStateStore.wake()
            } catch (error: Exception) {
                _state.update { it.copy(quickMenu = !nextValue, error = error.message ?: error.toString()) }
            }
        }
    }

    fun toggleRumble(nextValue: Boolean) {
        val current = _state.value
        if (current.busy) return
        _state.update { it.copy(rumble = nextValue) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: controller rumble $nextValue")
                    graph.setRumbleEnabled(nextValue)
                }
                MirrorStateStore.wake()
            } catch (error: Exception) {
                _state.update { it.copy(rumble = !nextValue, error = error.message ?: error.toString()) }
            }
        }
    }

    fun toggleScreenOff(nextValue: Boolean) = changeConsole(
        "screen off $nextValue",
        { it.copy(screenOff = nextValue) },
    ) { docked -> graph.consoleOptionsRepository.setScreenOff(nextValue, docked) }

    fun toggleChargingSeparation(nextValue: Boolean) = changeConsole(
        "charging separation $nextValue",
        { it.copy(chargingSeparation = nextValue) },
    ) { docked -> graph.consoleOptionsRepository.setChargingSeparation(nextValue, docked) }

    private fun changeConsole(
        what: String,
        change: (ConsoleOptions) -> ConsoleOptions,
        write: (docked: Boolean) -> Unit,
    ) {
        val before = _state.value.console
        _state.update { it.copy(console = change(it.console)) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: $what")
                    write(graph.realDockStateRepository.isDockActive())
                }
                MirrorStateStore.wake()
            } catch (error: Exception) {
                _state.update { it.copy(console = before, error = error.message ?: error.toString()) }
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

/**
 * The same selection the supervisor makes, so the card never names a pad other than the one being
 * mirrored.
 */
internal fun List<ControllerDevice>.externalInUse(status: MirrorStatus, local: ControllerDevice?): ControllerDevice? =
    selectExternalController(
        local,
        status.manualExternalGuid,
        status.manualExternalName,
        status.favoriteExternalId,
        status.manualExternalId,
        currentPath = status.source,
        currentGuid = status.sourceGuid,
    )
