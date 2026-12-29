package com.odininputmirror.ui

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.odininputmirror.BuildConfig
import com.odininputmirror.MirrorStateStore
import com.odininputmirror.data.AppLog
import com.odininputmirror.data.InputMirrorGraph
import com.odininputmirror.domain.model.RumbleHints
import com.odininputmirror.domain.profile.Shortcut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SettingsUiState(
    // A report is being gathered. It takes a few privileged reads, so a second press waits.
    val working: Boolean = false,
    // What the last action did, in words, or null before the first one.
    val result: String? = null,
    val resultIsError: Boolean = false,
    // How much of the game's rumble reaches the controller, in percent.
    val rumbleStrength: Int = 100,
    // Why the last press of Test could not be felt, or null when it could.
    val rumbleTestProblem: String? = null,
    // The controller's touchpad moves the pointer.
    val touchpadMouse: Boolean = false,
    // The app says on screen what happens to the mirror and the pad.
    val popupMessages: Boolean = true,
)

/**
 * Behind the Settings screen: gathering the diagnostics report and handing it over.
 *
 * Gathering blocks on privileged reads, so it runs on the IO dispatcher and the screen only ever sees
 * "working" and then a result.
 */
class SettingsViewModel(private val appContext: Context) : ViewModel() {
    private val graph = InputMirrorGraph.of(appContext, forceDockMode = BuildConfig.FORCE_DOCK_MODE_FOR_DEV)

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    val combos = ComboCaptureController(
        process = graph.processRepository,
        settings = graph.settingsRepository,
        scope = viewModelScope,
        // The supervisor pushes the new buttons to the running daemon on its next tick: make it now.
        onSaved = {
            AppLog.i(TAG, "User: combos ${graph.settingsRepository.getSettings().comboTriggers}")
            MirrorStateStore.wake()
        },
        shortcuts = ::shortcutsOfPadInUse,
    )

    private var strengthWrite: Job? = null

    private val saved = SavedOptions(
        scope = viewModelScope,
        changes = MirrorStateStore.snapshot,
        read = { withContext(Dispatchers.IO) { graph.settingsRepository.getSettings() } },
        show = { saved ->
            _state.update {
                it.copy(
                    rumbleStrength = saved.rumbleStrength,
                    touchpadMouse = saved.touchpadMouse,
                    popupMessages = saved.popupMessages,
                )
            }
        },
    )

    private fun shortcutsOfPadInUse(): Map<Int, Shortcut> {
        val (devices, status) = MirrorStateStore.snapshot.value ?: return emptyMap()
        val key = devices.externalInUse(status, devices.firstOrNull { it.isInternal })?.extrasKey ?: return emptyMap()
        return graph.profileRepository.extras(key).assigned
            .mapNotNull { (code, use) -> (use as? Shortcut)?.let { code to it } }.toMap()
    }

    /**
     * Show [percent] now, and save it once the user stops: the controller shakes at every strength
     * saved, and stepping from 100 to 50 should be felt once, not five times.
     */
    fun setRumbleStrength(percent: Int, done: Boolean) {
        _state.update { it.copy(rumbleStrength = percent, rumbleTestProblem = null) }
        strengthWrite?.cancel()
        strengthWrite = viewModelScope.launch {
            saved.changing {
                // Still under the finger, which always ends in another call.
                if (!done) awaitCancellation()
                delay(STRENGTH_SETTLE_MS)
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: rumble strength $percent%")
                    graph.setRumbleStrength(percent)
                }
            }
            MirrorStateStore.wake()
        }
    }

    fun setTouchpadMouse(enabled: Boolean) {
        _state.update { it.copy(touchpadMouse = enabled) }
        viewModelScope.launch {
            saved.changing {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: touchpad as mouse $enabled")
                    graph.setTouchpadMouseEnabled(enabled)
                }
            }
            MirrorStateStore.wake()
        }
    }

    fun setPopupMessages(enabled: Boolean) {
        _state.update { it.copy(popupMessages = enabled) }
        viewModelScope.launch {
            saved.changing {
                withContext(Dispatchers.IO) {
                    AppLog.i(TAG, "User: pop-up messages $enabled")
                    graph.settingsRepository.setPopupMessagesEnabled(enabled)
                }
            }
        }
    }

    /** Shake the controller once, so rumble can be felt without opening a game. */
    fun testRumble() {
        val rumble = MirrorStateStore.snapshot.value?.status?.takeIf { it.running }?.rumbleState
        val problem = RumbleHints.testProblem(rumble, _state.value.rumbleStrength)
        _state.update { it.copy(rumbleTestProblem = problem) }
        // A strength still being saved shakes the controller by itself once it lands.
        if (problem != null || strengthWrite?.isActive == true) return
        viewModelScope.launch(Dispatchers.IO) {
            if (!graph.processRepository.testRumble()) {
                AppLog.w(TAG, "Rumble test did not reach the mirror")
                _state.update { it.copy(rumbleTestProblem = "The controller did not answer. Try again.") }
            }
        }
    }

    /** Write a fresh report to the cache and hand back a shareable uri for it. */
    fun prepareShare(onReady: (Uri) -> Unit) = run("Could not build the report") {
        val file = writeReportToCache()
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.diagnostics", file)
        withContext(Dispatchers.Main) { onReady(uri) }
        "Report ready to share: ${file.name}"
    }

    /** Save a report in Downloads/DockingEnhancer, where a file manager or a PC over USB finds it. */
    fun saveToDownloads() = run("Could not save the report") {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw IllegalStateException("Saving to Downloads needs Android 10 or newer; use Share instead")
        }
        val name = reportFileName()
        val text = buildReport()
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOAD_FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Android refused to create the file")
        try {
            resolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                ?: throw IllegalStateException("Android refused to open the file")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
        AppLog.i(TAG, "Diagnostics saved to Downloads/$DOWNLOAD_FOLDER/$name")
        "Saved to Downloads/$DOWNLOAD_FOLDER/$name"
    }

    fun clearLogs() = run("Could not clear the logs") {
        graph.clearLogs()
        cacheDir().listFiles()?.forEach { it.delete() }
        AppLog.i(TAG, "Logs cleared by the user")
        "Logs cleared. Reproduce the problem, then export again."
    }

    private fun run(failure: String, action: suspend () -> String) {
        if (_state.value.working) return
        _state.update { it.copy(working = true) }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { action() } }
            _state.update {
                outcome.fold(
                    onSuccess = { text -> it.copy(working = false, result = text, resultIsError = false) },
                    onFailure = { error ->
                        AppLog.w(TAG, failure, error)
                        it.copy(working = false, result = "$failure: ${error.message ?: error}", resultIsError = true)
                    },
                )
            }
        }
    }

    private fun buildReport(): String = graph.buildDiagnosticsReport(
        "App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.BUILD_TYPE}, ${appContext.packageName}",
    )

    private fun writeReportToCache(): File {
        val dir = cacheDir()
        // One report at a time: the previous ones were already shared or abandoned.
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, reportFileName())
        file.writeText(buildReport())
        return file
    }

    private fun cacheDir(): File = File(appContext.cacheDir, CACHE_FOLDER).apply { mkdirs() }

    private fun reportFileName(): String =
        "docking-enhancer-diagnostics-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"

    companion object {
        private const val TAG = "Settings"
        private const val STRENGTH_SETTLE_MS = 300L
        // Must match res/xml/diagnostics_paths.xml.
        private const val CACHE_FOLDER = "diagnostics"
        private const val DOWNLOAD_FOLDER = "DockingEnhancer"

        fun factory(context: Context): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                SettingsViewModel(context.applicationContext) as T
        }
    }
}
