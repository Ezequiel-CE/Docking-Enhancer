package com.odininputmirror.quickmenu

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import android.os.FileObserver
import android.os.PowerManager
import android.os.SystemClock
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
    fun show(
        menu: StateFlow<QuickMenuState>,
        onAction: (MenuAction) -> Unit,
        onDrag: (item: MenuItem, percent: Int) -> Unit,
        onSelect: (MenuItem) -> Unit,
    ): Boolean

    fun hide()
}

/**
 * The quick menu, for as long as the supervisor lives. The daemon opens it, because it is what sees the
 * controller, and holds the controller for it; this draws it, answers the presses the daemon passes on,
 * and gives the controller back.
 */
class QuickMenuHost(context: Context, private val graph: InputMirrorGraph, private val window: QuickMenuWindow) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val menu = MutableStateFlow(QuickMenuState())
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private var showing: Job? = null
    private var repeating: Job? = null
    private var watching: Job? = null
    private var strengthWrite: Job? = null
    private val audio = context.getSystemService(AudioManager::class.java)
    private val console = graph.consoleOptionsRepository
    private val writers = mapOf(
        MenuItem.BRIGHTNESS to writer { console.setBrightness(it) },
        // No flags: Android's own volume panel would cover the game.
        MenuItem.VOLUME to writer {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, stepIndex(it, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0)
        },
    )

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
            MenuPanel(channel, ::screenUsable, ::draw, window::hide).run {
                val device = pad()
                menu.value = withContext(Dispatchers.IO) { read(device) }
            }
        }
        watching = scope.launch { followConsole() }
        closeChannel = { scope.launch(Dispatchers.IO) { channel.close() } }
    }

    private var closeChannel: () -> Unit = {}

    private fun writer(write: (percent: Int) -> Unit) = LevelWriter(scope, SystemClock::uptimeMillis) { percent ->
        withContext(Dispatchers.IO) { runCatching { write(percent) } }
            .onFailure { AppLog.w(TAG, "The quick menu could not change it", it) }
    }

    // The volume keys and Android's own bars go on working with the menu open.
    private suspend fun followConsole() {
        while (true) {
            delay(FOLLOW_MS)
            val resting = writers.filterValues { !it.busy }.keys
            val shown = menu.value.levels[MenuItem.BRIGHTNESS]?.percent
            val now = withContext(Dispatchers.IO) { consoleLevels(shown) }
                .filterKeys { it in resting && !writers.getValue(it).busy }
            menu.update { it.copy(levels = it.levels + now) }
        }
    }

    private fun consoleLevels(brightnessShown: Int? = null): Map<MenuItem, Level> = buildMap {
        console.brightness(brightnessShown)?.let { percent ->
            val dark = docked() && runCatching { console.options(true).screenOff }.getOrNull() == true
            put(MenuItem.BRIGHTNESS, Level(percent, blocked = if (dark) "Off" else null))
        }
        val steps = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val volume = stepPercent(audio.getStreamVolume(AudioManager.STREAM_MUSIC), steps)
        put(MenuItem.VOLUME, Level(volume, steps, snaps = true, blocked = if (audio.isVolumeFixed) "Set on the TV" else null))
    }

    // Both true of a console whose own panel is dark while it plays on a television.
    private fun screenUsable() = power.isInteractive && !keyguard.isKeyguardLocked

    private fun draw() = window.show(menu, ::act, ::drag) { item -> menu.update { it.copy(selected = item) } }

    private fun drag(item: MenuItem, percent: Int) {
        val before = menu.value
        menu.value = before.dragged(item, percent).copy(selected = item)
        val landed = menu.value.levels[item]?.percent
        if (landed != null && landed != before.levels[item]?.percent) act(MenuAction.SetLevel(item, landed))
    }

    private fun hide() {
        repeating?.cancel()
        watching?.cancel()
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
            is MenuAction.SetLevel -> {
                writers[action.item]?.let { return it.set(action.percent) }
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
            MenuItem.BRIGHTNESS, MenuItem.VOLUME, MenuItem.RUMBLE -> Unit
            MenuItem.SCREEN_OFF -> console.setScreenOff(on, docked())
            MenuItem.CHARGING -> console.setChargingSeparation(on, docked())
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
        val options = runCatching { console.options(docked()) }.getOrNull()
        val key = pad?.mappingKey
        return QuickMenuState(
            padName = pad?.name.orEmpty(),
            padDetail = pad?.let { padDetail(it.connectionName, heartbeat?.battery) }.orEmpty(),
            levels = consoleLevels() + (MenuItem.RUMBLE to Level(if (settings.rumble) settings.rumbleStrength else 0)),
            switches = buildMap {
                options?.screenOff?.let { put(MenuItem.SCREEN_OFF, it) }
                options?.chargingSeparation?.let { put(MenuItem.CHARGING, it) }
                if (key != null) put(MenuItem.SWAP, graph.profileRepository.remaps(key).facesSwapped)
                if (heartbeat?.extras.orEmpty().contains(ExtraButtons.TOUCHPAD)) put(MenuItem.TOUCHPAD, settings.touchpadMouse)
            },
        )
    }

    private companion object {
        const val TAG = "QuickMenu"
        const val MENU_FILE = "input_mirror.menu"
        const val REPEAT_AFTER_MS = 400L
        const val REPEAT_MS = 120L
        const val FOLLOW_MS = 500L
        const val STRENGTH_SETTLE_MS = 300L
    }
}
