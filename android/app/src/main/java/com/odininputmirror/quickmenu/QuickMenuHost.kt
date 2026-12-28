package com.odininputmirror.quickmenu

import android.content.Context
import android.os.FileObserver
import com.odininputmirror.MirrorStateStore
import com.odininputmirror.data.AppLog
import com.odininputmirror.data.InputMirrorGraph
import com.odininputmirror.data.MenuEvent
import com.odininputmirror.data.MenuKey
import com.odininputmirror.data.QuickMenuChannel
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.profile.ExtraButtons
import com.odininputmirror.ui.connectionName
import com.odininputmirror.ui.padDetail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the menu is drawn. */
interface QuickMenuWindow {
    /** False when Android does not let the app draw there. */
    fun show(menu: StateFlow<QuickMenuState>, onAction: (MenuAction) -> Unit, onSelect: (MenuItem) -> Unit): Boolean

    fun hide()
}

/**
 * The quick menu, for as long as the supervisor lives. The daemon opens it, because it is what sees the
 * controller, and holds the controller for it; this draws it, answers the presses the daemon passes on,
 * and gives the controller back.
 */
class QuickMenuHost(context: Context, private val graph: InputMirrorGraph, private val window: QuickMenuWindow) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val menu = MutableStateFlow(QuickMenuState())
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private var showing: Job? = null
    private var repeating: Job? = null
    private var strengthWrite: Job? = null

    // The daemon's file is watched through its folder: it does not exist until the first menu.
    private val observer = @Suppress("DEPRECATION") object : FileObserver(context.filesDir.path, MODIFY) {
        override fun onEvent(event: Int, path: String?) {
            if (path == MENU_FILE) signals.trySend(Unit)
        }
    }

    init {
        observer.startWatching()
        scope.launch {
            val channel = withContext(Dispatchers.IO) { graph.quickMenuChannel() }
            for (signal in signals) {
                withContext(Dispatchers.IO) { channel.read() }.forEach { event ->
                    when (event) {
                        MenuEvent.Opened -> open(channel)
                        MenuEvent.Closed -> hide()
                        is MenuEvent.Key -> onKey(event)
                    }
                }
            }
        }
        // A daemon that was killed says nothing.
        scope.launch {
            MirrorStateStore.snapshot.collect { if (it?.status?.running == false) hide() }
        }
    }

    fun destroy() {
        observer.stopWatching()
        hide()
        scope.cancel()
    }

    private fun open(channel: QuickMenuChannel) {
        hide()
        AppLog.i(TAG, "Quick menu opened")
        showing = scope.launch {
            val device = pad()
            menu.value = withContext(Dispatchers.IO) { read(device) }
            if (!draw()) {
                withContext(Dispatchers.IO) { channel.allowOverlay() }
                // The permission takes a moment to reach this process.
                var tries = 0
                while (!draw()) {
                    if (++tries > DRAW_TRIES) {
                        AppLog.w(TAG, "Android does not let the app draw the quick menu")
                        withContext(Dispatchers.IO) { channel.close() }
                        return@launch
                    }
                    delay(DRAW_RETRY_MS)
                }
            }
            // The daemon takes the controller back from a menu nobody shows.
            while (isActive && withContext(Dispatchers.IO) { channel.keep() }) delay(KEEP_MS)
            window.hide()
        }
        closeChannel = { scope.launch(Dispatchers.IO) { channel.close() } }
    }

    private var closeChannel: () -> Unit = {}

    private fun draw() = window.show(menu, ::act) { item -> menu.update { it.copy(selected = item) } }

    private fun hide() {
        repeating?.cancel()
        showing?.cancel()
        showing = null
        window.hide()
    }

    private fun onKey(event: MenuEvent.Key) {
        repeating?.cancel()
        if (!event.down || showing?.isActive != true) return
        press(event.key)
        if (event.key == MenuKey.A || event.key == MenuKey.B) return
        repeating = scope.launch {
            delay(REPEAT_AFTER_MS)
            while (isActive) {
                press(event.key)
                delay(REPEAT_MS)
            }
        }
    }

    private fun press(key: MenuKey) {
        val step = menu.value.press(key)
        menu.value = step.state
        step.action?.let(::act)
    }

    private fun act(action: MenuAction) {
        when (action) {
            MenuAction.Close -> {
                closeChannel()
                hide()
            }
            is MenuAction.SetStrength -> {
                menu.update { it.copy(strength = action.percent) }
                strengthWrite?.cancel()
                // Once it stops moving: the controller shakes at every strength saved.
                strengthWrite = scope.launch {
                    delay(STRENGTH_SETTLE_MS)
                    change("rumble strength ${action.percent}%") {
                        if (action.percent > 0) {
                            graph.setRumbleStrength(action.percent)
                            if (!graph.settingsRepository.getSettings().rumble) graph.setRumbleEnabled(true)
                        } else {
                            graph.setRumbleStrength(0)
                        }
                    }
                }
            }
            is MenuAction.Switch -> {
                menu.update { it.copy(switches = it.switches + (action.item to action.on)) }
                scope.launch { change("${action.item} ${action.on}") { write(action.item, action.on) } }
            }
        }
    }

    private suspend fun change(what: String, write: () -> Unit) {
        AppLog.i(TAG, "User: quick menu, $what")
        val failure = withContext(Dispatchers.IO) { runCatching(write).exceptionOrNull() }
        if (failure != null) {
            AppLog.w(TAG, "The quick menu could not change it", failure)
            // Show what is really in force.
            val now = withContext(Dispatchers.IO) { read(pad()) }
            menu.update { now.copy(selected = it.selected) }
        }
        MirrorStateStore.wake()
    }

    private fun write(item: MenuItem, on: Boolean) {
        when (item) {
            MenuItem.RUMBLE -> Unit
            MenuItem.SCREEN_OFF -> graph.consoleOptionsRepository.setScreenOff(on, docked())
            MenuItem.CHARGING -> graph.consoleOptionsRepository.setChargingSeparation(on, docked())
            MenuItem.SWAP -> pad()?.mappingKey?.let { key ->
                graph.profileRepository.saveRemaps(key, graph.profileRepository.remaps(key).withFacesSwapped(on))
                graph.settingsRepository.bumpConfigGeneration()
            }
            MenuItem.TOUCHPAD -> graph.setTouchpadMouseEnabled(on)
        }
    }

    private fun docked() = graph.realDockStateRepository.isDockActive()

    // The pad being mirrored, as the supervisor last saw it.
    private fun pad(): ControllerDevice? = MirrorStateStore.snapshot.value?.let { snapshot ->
        snapshot.devices.firstOrNull { it.path == snapshot.status.source }
    }

    private fun read(pad: ControllerDevice?): QuickMenuState {
        val settings = graph.settingsRepository.getSettings()
        val heartbeat = graph.processRepository.readHeartbeat()
        val console = runCatching { graph.consoleOptionsRepository.options(docked()) }.getOrNull()
        val key = pad?.mappingKey
        return QuickMenuState(
            padName = pad?.name.orEmpty(),
            padDetail = pad?.let { padDetail(it.connectionName, heartbeat?.battery) }.orEmpty(),
            strength = if (settings.rumble) settings.rumbleStrength else 0,
            switches = buildMap {
                console?.screenOff?.let { put(MenuItem.SCREEN_OFF, it) }
                console?.chargingSeparation?.let { put(MenuItem.CHARGING, it) }
                if (key != null) put(MenuItem.SWAP, graph.profileRepository.remaps(key).facesSwapped)
                if (heartbeat?.extras.orEmpty().contains(ExtraButtons.TOUCHPAD)) put(MenuItem.TOUCHPAD, settings.touchpadMouse)
            },
        )
    }

    private companion object {
        const val TAG = "QuickMenu"
        const val MENU_FILE = "input_mirror.menu"
        const val KEEP_MS = 2000L
        const val DRAW_TRIES = 10
        const val DRAW_RETRY_MS = 100L
        const val REPEAT_AFTER_MS = 400L
        const val REPEAT_MS = 120L
        const val STRENGTH_SETTLE_MS = 300L
    }
}
