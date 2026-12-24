package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.ResolvedProfile
import com.odininputmirror.domain.profile.acceptsProfiles
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import com.odininputmirror.domain.repository.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The controller setup screen as a whole: the pad live, its remaps, and mapping it.
 *
 * The three share the daemon's one log and one capture, so whatever starts or stops one of them goes
 * through here, one step at a time and in the order it was asked for. The pad is the one the screen
 * was opened on for as long as it is open: another one connecting meanwhile must not get its mapping
 * replaced by a reset meant for this one.
 */
class ControllerSetup(
    private val wizard: MappingWizardController,
    private val remaps: RemapController,
    private val test: ControllerTestController,
    private val profiles: ProfileRepository,
    private val settings: MirrorSettingsRepository,
    /** The profile in force for a pad, or null when there is none to know of. BLOCKS. */
    private val currentProfile: (MappingKey) -> ResolvedProfile?,
    private val scope: CoroutineScope,
    /** Called after the pad was put back to its defaults. */
    private val onReset: () -> Unit,
) {
    private class Pad(val name: String, val key: MappingKey)

    private var pad: Pad? = null
    private var hidden = false
    private var starting: Job? = null
    private val turn = Mutex()

    fun open(name: String, key: MappingKey) {
        if (pad != null) return
        val opened = Pad(name, key).also { pad = it }
        step {
            test.open(opened.name)
            remaps.open(opened.name, opened.key)
        }
    }

    fun close() {
        if (pad == null) return
        pad = null
        starting?.cancel()
        step {
            wizard.cancelAndWait()
            test.close()
            remaps.close()
        }
    }

    /**
     * The pad being mirrored now, or null while there is none. Another one taking over closes the
     * screen: what is pressed on it would be saved as the mapping of the pad this was opened on.
     */
    fun onPadInUse(key: MappingKey?) {
        if (key != null && key != (pad ?: return).key) close()
    }

    /**
     * Map every control ([only] null) or one. Prefilled with the profile in force (the user's or the
     * database's), so skipping keeps what already works.
     */
    fun map(only: GamepadRole? = null) {
        val pad = pad ?: return
        if (wizard.state.value.open || starting?.isActive == true) return
        starting = step {
            val current = withContext(Dispatchers.IO) { currentProfile(pad.key) }
            // A pad the console already translates can't take a profile; what is pressed becomes
            // remaps instead, which is what the user meant by pressing it.
            val asRemaps = !acceptsProfiles(current?.source)
            // The daemon has one log: the live view's echo stops before a capture starts.
            test.pause()
            wizard.open(
                pad.name,
                pad.key,
                startFrom = if (asRemaps) null else current?.mapping,
                only = only,
                asRemaps = asRemaps,
            )
        }
    }

    fun cancelMapping() {
        starting?.cancel()
        step {
            wizard.cancelAndWait()
            if (!hidden) test.resume()
        }
    }

    /** The wizard wrote its profile: back to the live view, which now shows it. */
    fun mappingSaved() {
        val changed = wizard.state.value.wizard.changed
        wizard.close()
        remaps.reload()
        step { if (!hidden) test.resume() }
        test.say(if (changed) "Saved. Use Try it to see it work." else "Nothing was pressed, so nothing changed.")
    }

    /**
     * Put this pad back exactly as the console first detected it: drop the user's own profiles and
     * every remap, handing it back to the database or the firmware.
     */
    fun resetToDefault() {
        val key = pad?.key ?: return
        scope.launch {
            withContext(Dispatchers.IO) {
                profiles.clearUsers(key)
                profiles.saveRemaps(key, Remaps())
                settings.bumpConfigGeneration()
            }
            remaps.reload()
            test.say("Every button is back to normal.")
            onReset()
        }
    }

    /**
     * The app left the screen. A capture mutes the controller in whatever is in front now, and the
     * live view writes every event to a log nobody is looking at.
     */
    fun onHidden() {
        hidden = true
        if (pad == null) return
        starting?.cancel()
        step {
            wizard.cancelAndWait()
            test.pause()
        }
    }

    fun onShown() {
        hidden = false
        val pad = pad ?: return
        step {
            // Hidden before it had opened: open it now.
            if (test.state.value.open) test.resume() else test.open(pad.name)
        }
    }

    private fun step(block: suspend () -> Unit): Job = scope.launch { turn.withLock { block() } }
}
