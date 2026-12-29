package com.odininputmirror.domain.repository

import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest

interface MirrorSettingsRepository {
    fun getSettings(): MirrorSettings
    fun saveStarted(request: MirrorStartRequest, startedAt: Long)

    /** Record [nodes] as hidden by the running mirror too, besides those it started with. */
    fun addStartedHideNodes(nodes: List<String>)
    fun setExpectedRunning(expectedRunning: Boolean)
    fun setHomeAsBackEnabled(enabled: Boolean)
    fun setComboHoldKillAppEnabled(enabled: Boolean)
    fun setVirtualMouseEnabled(enabled: Boolean)

    fun setTouchpadMouseEnabled(enabled: Boolean)
    fun setQuickMenuEnabled(enabled: Boolean)
    fun setRumbleEnabled(enabled: Boolean)
    /** [percent] of the vibration a game asks for, 0 to 100. */
    fun setRumbleStrength(percent: Int)
    /** Change the buttons behind [action]. Live, like the toggles: it advances the config generation. */
    fun setComboTrigger(action: ComboAction, trigger: ComboTrigger)

    /** Put every shortcut back on its factory buttons. */
    fun resetComboTriggers()
    fun setAutoMirrorEnabled(enabled: Boolean)

    /** Whether the app says on screen what happens to the mirror and the pad. */
    fun setPopupMessagesEnabled(enabled: Boolean)
    fun setManualInternalController(guid: String?)
    /**
     * Saves the picked external controller, or clears the pick when [guid] is null or blank. [id] is
     * its [com.odininputmirror.domain.model.ControllerDevice.stableId], when it has one.
     */
    fun setManualExternalController(guid: String?, name: String?, id: String? = null)

    /** Saves the favourite external controller, or clears it when [id] is null or blank. */
    fun setFavoriteExternalController(id: String?, name: String?)

    /**
     * Advance the config generation without changing a setting.
     *
     * Saving a mapping has to reach the running daemon, and the generation is what makes it look:
     * the supervisor pushes the config when the number it sees differs from the one stored here.
     */
    fun bumpConfigGeneration()
}
