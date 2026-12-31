package com.odininputmirror.data

import android.content.Context
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.profile.PadButtons
import com.odininputmirror.domain.profile.ProfileSource
import com.odininputmirror.domain.profile.ResolvedProfile
import com.odininputmirror.domain.repository.ConsoleOptionsRepository
import com.odininputmirror.domain.repository.DockStateRepository
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MappingRepository
import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import com.odininputmirror.domain.repository.ProfileRepository
import com.odininputmirror.domain.usecase.GetConnectedDevicesUseCase
import com.odininputmirror.domain.usecase.GetMirrorStatusUseCase
import com.odininputmirror.domain.usecase.HideLateNodesUseCase
import com.odininputmirror.domain.usecase.ResolveAutoMirrorDecisionUseCase
import com.odininputmirror.domain.usecase.SetAutoMirrorEnabledUseCase
import com.odininputmirror.domain.usecase.SetComboHoldKillAppEnabledUseCase
import com.odininputmirror.domain.usecase.SetFavoriteExternalControllerUseCase
import com.odininputmirror.domain.usecase.SetHomeAsBackEnabledUseCase
import com.odininputmirror.domain.usecase.SetManualExternalControllerUseCase
import com.odininputmirror.domain.usecase.SetManualInternalControllerUseCase
import com.odininputmirror.domain.usecase.SetRumbleEnabledUseCase
import com.odininputmirror.domain.usecase.SetRumbleStrengthUseCase
import com.odininputmirror.domain.usecase.SetTouchpadMouseEnabledUseCase
import com.odininputmirror.domain.usecase.SetVirtualMouseEnabledUseCase
import com.odininputmirror.domain.usecase.StartMirrorUseCase
import com.odininputmirror.domain.usecase.StopMirrorUseCase

class InputMirrorGraph private constructor(context: Context, forceDockMode: Boolean) {
    private val appContext = context.applicationContext

    // The mirror runs entirely through the stock firmware's PServerBinder service (no root). On a
    // device that doesn't ship it, [isSupportedDevice] is false and the app surfaces that instead
    // of running.
    private val shell: MirrorShell = PServerShell(appContext)

    /** True when this device ships the PServerBinder service the mirror needs. */
    val isSupportedDevice: Boolean get() = shell.isAvailable

    /** True when the firmware publishes PServerBinder but it does not answer (Odin 2 Mini). */
    val isServiceUnresponsive: Boolean get() = shell.isRegisteredButUnresponsive

    val settingsRepository: MirrorSettingsRepository = AndroidMirrorSettingsRepository(appContext)
    val dockStateRepository: DockStateRepository = AndroidDisplayDockStateRepository(appContext, forceDockMode)

    // The display that is really there, whatever [forceDockMode] pretends: the console's own options
    // change the hardware, so they never act on a pretend dock.
    val realDockStateRepository: DockStateRepository = AndroidDisplayDockStateRepository(appContext)
    val consoleOptionsRepository: ConsoleOptionsRepository = ShellConsoleOptionsRepository(
        shell = shell,
        readSetting = systemSettingReader(appContext, shell),
        store = PrefsChargingSeparationStore(appContext),
    )
    private val files = InputMirrorFiles(appContext)
    val hasPendingRumbleRestore: Boolean get() = files.rumbleStateFile.length() > 0L

    val processRepository: MirrorProcessRepository = RootMirrorProcessRepository(
        mirrorSettingsRepository = settingsRepository,
        files = files,
        shell = shell,
    )
    /** Created by whoever draws the menu: it only sees what happens from then on. */
    fun quickMenuChannel() = QuickMenuChannel(files, shell, appContext.packageName)

    // Read only to migrate what the old editor saved; ControllerProfiles clears it once carried over.
    val mappingRepository: MappingRepository = AndroidMappingRepository(appContext)
    val profileRepository: ProfileRepository = AndroidProfileRepository(appContext)
    private val learnedHandheldStore = LearnedHandheldStore(appContext)

    val inputDeviceRepository: InputDeviceRepository = AndroidInputDeviceRepository(
        shell = shell,
        manualInternalGuidProvider = { settingsRepository.getSettings().manualInternalGuid },
        hiddenSourcePathProvider = { settingsRepository.getSettings().source },
        mirrorRunningProvider = { processRepository.isRunning() },
        // What the last start asked to hide, plus its source, which the daemon may hide itself.
        // Stale after a stop, which is harmless: a node counted present that is not only keeps one
        // pair out of the inference, it never adds a wrong vendor.
        hiddenNodesProvider = {
            settingsRepository.getSettings().let { it.startedHideNodes.toSet() + listOfNotNull(it.source) }
        },
        learnedVendorProvider = learnedHandheldStore::firmwareVendor,
        onLearnedVendorChanged = learnedHandheldStore::setFirmwareVendor,
        sdlScan = SdlScanner(
            shell = shell,
            // The bundled daemon. Installed here when no mirror runs; while one does, a stale copy is
            // left alone (it tells the supervisor the mirror is outdated) and nothing is scanned.
            binary = {
                when {
                    files.isInstalledBinaryCurrent() -> files.installedBinary
                    processRepository.isRunning() -> null
                    else -> runCatching { files.ensureBinaryInstalled() }.getOrNull()
                }
            },
            cacheFile = files.sdlScanCacheFile,
            heartbeatFile = files.heartbeatFile,
        )::scan,
        openPadProvider = { processRepository.readHeartbeat()?.openPad },
    )

    // Profiles from the user, the bundled SDL_GameControllerDB (see third-party/gamecontrollerdb) or
    // the firmware, resolved on every push. The asset is read at most once per controller.
    private val controllerProfiles = ControllerProfiles(
        databaseLines = {
            appContext.assets.open("gamecontrollerdb.txt").bufferedReader().readLines().asSequence()
        },
        devices = inputDeviceRepository,
        profiles = profileRepository,
        legacy = mappingRepository,
        warn = { AppLog.w("ControllerProfiles", it) },
    )

    /**
     * The binding table for the controller behind [key], read through [sourcePath]. BLOCKS on /proc
     * reads. Never throws: a failure forwards the pad untouched rather than refusing to mirror it.
     */
    fun bindingsFor(key: MappingKey, sourcePath: String, extrasKey: MappingKey? = null): ControllerMapping =
        runCatching { controllerProfiles.bindingsFor(key, sourcePath, extrasKey) }.getOrElse { failure ->
            AppLog.w("ControllerProfiles", "Could not resolve a profile for ${key.value}", failure)
            ControllerMapping()
        }

    /** What the last push knew of the buttons of the pad behind [key]; null before any push. */
    fun padButtons(key: MappingKey): PadButtons? = controllerProfiles.lastButtons(key)

    /** Where the profile the last push used for [key] came from; null before any push. */
    fun profileSource(key: MappingKey): ProfileSource? = controllerProfiles.lastSource(key)

    /** The profile the last push used for [key], to prefill the wizard with; null before any push. */
    fun currentProfile(key: MappingKey): ResolvedProfile? = controllerProfiles.lastProfile(key)

    /**
     * The shareable diagnostics text: device, status, every input device, the kernel's view, the
     * daemon's output and the app log. BLOCKS on privileged reads, so never on the main thread.
     */
    fun buildDiagnosticsReport(appSummary: String): String =
        DiagnosticsReport(this, shell, files).build(appSummary)

    /** Forget the app log and the daemon output, for a clean capture of the next attempt. */
    fun clearLogs() {
        AppLog.clear()
        // Truncated, not deleted: a running daemon holds it open in append mode, and would go on
        // writing into an unlinked file nobody can read until its next launch.
        runCatching { if (files.daemonLogFile.exists()) files.daemonLogFile.writeText("") }
        files.previousDaemonLogFile.delete()
    }

    val getConnectedDevices = GetConnectedDevicesUseCase(inputDeviceRepository)
    val startMirror = StartMirrorUseCase(processRepository, settingsRepository)
    val hideLateNodes = HideLateNodesUseCase(processRepository, settingsRepository)
    val stopMirror = StopMirrorUseCase(processRepository, settingsRepository)
    val getMirrorStatus = GetMirrorStatusUseCase(processRepository, settingsRepository, dockStateRepository)
    val setHomeAsBackEnabled = SetHomeAsBackEnabledUseCase(settingsRepository)
    val setComboHoldKillAppEnabled = SetComboHoldKillAppEnabledUseCase(settingsRepository)
    val setVirtualMouseEnabled = SetVirtualMouseEnabledUseCase(settingsRepository)
    val setTouchpadMouseEnabled = SetTouchpadMouseEnabledUseCase(settingsRepository)
    val setRumbleEnabled = SetRumbleEnabledUseCase(settingsRepository)
    val setRumbleStrength = SetRumbleStrengthUseCase(settingsRepository)
    val setAutoMirrorEnabled = SetAutoMirrorEnabledUseCase(settingsRepository)
    val setManualInternalController = SetManualInternalControllerUseCase(settingsRepository)
    val setManualExternalController = SetManualExternalControllerUseCase(settingsRepository)
    val setFavoriteExternalController = SetFavoriteExternalControllerUseCase(settingsRepository)
    val resolveAutoMirrorDecision = ResolveAutoMirrorDecisionUseCase()

    companion object {
        @Volatile
        private var shared: InputMirrorGraph? = null

        /**
         * The one graph for this process.
         *
         * The supervisor service and the screen both need it, and building two was not free: each
         * carried its own [PServerExec] — hence its own cached binder and its own "does this device
         * answer" verdict, which costs a blocking transact to establish — and its own
         * [ControllerProfiles], whose database cache and last resolved sources could then disagree
         * with the other's. One graph pays each of those once.
         *
         * [forceDockMode] is honoured from whoever builds it first. That is not a race in practice:
         * both callers pass the same build flag, and the screen already depends on agreeing with the
         * supervisor about whether a dock is present.
         */
        fun of(context: Context, forceDockMode: Boolean): InputMirrorGraph =
            shared ?: synchronized(this) {
                shared ?: InputMirrorGraph(context, forceDockMode).also { shared = it }
            }
    }
}

/**
 * True when this device ships the PServerBinder service the mirror needs (no root).
 *
 * Answering costs a real transact the first time, so it goes through the shared [PServerExec] and is
 * cached from then on. It also BLOCKS, which is why nothing on the main thread should ask: the
 * supervisor establishes this on its worker and the screen on an IO dispatcher.
 */
fun isPServerSupported(): Boolean = PServerExec.shared.isAvailable
