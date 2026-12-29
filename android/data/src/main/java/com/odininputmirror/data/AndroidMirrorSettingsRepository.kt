package com.odininputmirror.data

import android.content.Context
import android.content.SharedPreferences
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.repository.MirrorSettingsRepository

class AndroidMirrorSettingsRepository internal constructor(
    private val prefs: SharedPreferences,
) : MirrorSettingsRepository {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    override fun getSettings(): MirrorSettings {
        return MirrorSettings(
            source = prefs.getString(KEY_SOURCE, null),
            target = prefs.getString(KEY_TARGET, null),
            sourceGuid = prefs.getString(KEY_SOURCE_GUID, null),
            targetGuid = prefs.getString(KEY_TARGET_GUID, null),
            homeAsBack = prefs.getBoolean(KEY_HOME_AS_BACK, false),
            comboHoldKillApp = prefs.getBoolean(KEY_COMBO_HOLD_KILL_APP, false),
            virtualMouse = prefs.getBoolean(KEY_VIRTUAL_MOUSE, false),
            touchpadMouse = prefs.getBoolean(KEY_TOUCHPAD_MOUSE, false),
            quickMenu = prefs.getBoolean(KEY_QUICK_MENU, false),
            rumble = prefs.getBoolean(KEY_RUMBLE, true),
            rumbleStrength = prefs.getInt(KEY_RUMBLE_STRENGTH, 100).coerceIn(0, 100),
            comboTriggers = comboTriggersFromPrefs { prefs.getString(it, null) },
            autoMirrorEnabled = prefs.getBoolean(KEY_AUTO_MIRROR_ENABLED, true),
            popupMessages = prefs.getBoolean(KEY_POPUP_MESSAGES, true),
            expectedRunning = prefs.getBoolean(KEY_EXPECTED_RUNNING, false),
            startedAt = prefs.getLong(KEY_STARTED_AT, 0L),
            manualInternalGuid = prefs.getString(KEY_MANUAL_INTERNAL_GUID, null),
            manualExternalGuid = prefs.getString(KEY_MANUAL_EXTERNAL_GUID, null),
            manualExternalName = prefs.getString(KEY_MANUAL_EXTERNAL_NAME, null),
            manualExternalId = prefs.getString(KEY_MANUAL_EXTERNAL_ID, null),
            favoriteExternalId = prefs.getString(KEY_FAVORITE_EXTERNAL_ID, null),
            favoriteExternalName = prefs.getString(KEY_FAVORITE_EXTERNAL_NAME, null),
            startedHideNodes = prefs.getString(KEY_STARTED_HIDE_NODES, null)
                ?.split('\n')
                ?.filter { it.isNotBlank() }
                .orEmpty(),
            configGeneration = prefs.getLong(KEY_CONFIG_GENERATION, 0L),
        )
    }

    // Records which mirror was started. The live options are deliberately NOT written back here:
    // they are the user's settings, not part of the start, and the request carries the values read
    // at the start of the tick — writing them would undo a toggle the user flipped while the launch
    // was in flight. The daemon picks up any such change through the config generation instead.
    override fun saveStarted(request: MirrorStartRequest, startedAt: Long) {
        prefs.edit()
            .putString(KEY_SOURCE, request.source)
            .putString(KEY_TARGET, request.target)
            .putString(KEY_SOURCE_GUID, request.sourceGuid)
            .putString(KEY_TARGET_GUID, request.targetGuid)
            .putString(KEY_STARTED_HIDE_NODES, request.hideNodes.joinToString("\n"))
            .putBoolean(KEY_EXPECTED_RUNNING, true)
            .putLong(KEY_STARTED_AT, startedAt)
            .apply()
    }

    override fun addStartedHideNodes(nodes: List<String>) {
        val hidden = (getSettings().startedHideNodes + nodes).distinct()
        prefs.edit().putString(KEY_STARTED_HIDE_NODES, hidden.joinToString("\n")).apply()
    }

    override fun setExpectedRunning(expectedRunning: Boolean) {
        prefs.edit().putBoolean(KEY_EXPECTED_RUNNING, expectedRunning).apply()
    }

    override fun setHomeAsBackEnabled(enabled: Boolean) = setLiveOption(KEY_HOME_AS_BACK, enabled)

    override fun setComboHoldKillAppEnabled(enabled: Boolean) = setLiveOption(KEY_COMBO_HOLD_KILL_APP, enabled)

    override fun setVirtualMouseEnabled(enabled: Boolean) = setLiveOption(KEY_VIRTUAL_MOUSE, enabled)

    override fun setTouchpadMouseEnabled(enabled: Boolean) = setLiveOption(KEY_TOUCHPAD_MOUSE, enabled)

    override fun setQuickMenuEnabled(enabled: Boolean) = setLiveOption(KEY_QUICK_MENU, enabled)

    override fun setRumbleEnabled(enabled: Boolean) = setLiveOption(KEY_RUMBLE, enabled)

    override fun setRumbleStrength(percent: Int) = synchronized(generationLock) {
        prefs.edit()
            .putInt(KEY_RUMBLE_STRENGTH, percent)
            .putLong(KEY_CONFIG_GENERATION, prefs.getLong(KEY_CONFIG_GENERATION, 0L) + 1)
            .apply()
    }

    override fun setComboTrigger(action: ComboAction, trigger: ComboTrigger) = synchronized(generationLock) {
        prefs.edit()
            .putString(action.prefsKey, trigger.toPrefs())
            .putLong(KEY_CONFIG_GENERATION, prefs.getLong(KEY_CONFIG_GENERATION, 0L) + 1)
            .apply()
    }

    override fun resetComboTriggers() = synchronized(generationLock) {
        prefs.edit().apply {
            ComboAction.entries.forEach { remove(it.prefsKey) }
            putLong(KEY_CONFIG_GENERATION, prefs.getLong(KEY_CONFIG_GENERATION, 0L) + 1)
        }.apply()
    }

    // Options the running daemon can adopt without being restarted. The generation advances in the
    // same commit as the value: it is the number the daemon acknowledges once it has adopted the
    // change, so a value stored without advancing it would be a change nobody ever asks it to make.
    override fun bumpConfigGeneration() = synchronized(generationLock) {
        prefs.edit().putLong(KEY_CONFIG_GENERATION, prefs.getLong(KEY_CONFIG_GENERATION, 0L) + 1).apply()
    }

    private fun setLiveOption(key: String, enabled: Boolean) = synchronized(generationLock) {
        prefs.edit()
            .putBoolean(key, enabled)
            .putLong(KEY_CONFIG_GENERATION, prefs.getLong(KEY_CONFIG_GENERATION, 0L) + 1)
            .apply()
    }

    private companion object {
        /*
         * The generation is read-modify-written, and every writer runs on its own IO coroutine: two
         * toggles flipped in quick succession both read N and both write N+1, so the supervisor sees
         * the number it already pushed and the second change never reaches the daemon. It reads as a
         * setting that silently did nothing.
         *
         * Held on the companion rather than the instance because the settings are one file and
         * nothing guarantees one repository object per process — two instances synchronizing on
         * themselves would take two different locks and protect nothing.
         */
        val generationLock = Any()
    }

    override fun setPopupMessagesEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_POPUP_MESSAGES, enabled).apply()
    }

    override fun setAutoMirrorEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_MIRROR_ENABLED, enabled).apply()
    }

    override fun setManualInternalController(guid: String?) = setOptionalGuid(KEY_MANUAL_INTERNAL_GUID, guid)

    // Guid, name and id go in one edit: a pick stored half-written would match on the guid alone,
    // which is exactly the ambiguity the other two are there to resolve.
    override fun setManualExternalController(guid: String?, name: String?, id: String?) {
        prefs.edit().apply {
            if (guid.isNullOrBlank()) {
                remove(KEY_MANUAL_EXTERNAL_GUID)
                remove(KEY_MANUAL_EXTERNAL_NAME)
                remove(KEY_MANUAL_EXTERNAL_ID)
            } else {
                putString(KEY_MANUAL_EXTERNAL_GUID, guid)
                if (name.isNullOrBlank()) remove(KEY_MANUAL_EXTERNAL_NAME) else putString(KEY_MANUAL_EXTERNAL_NAME, name)
                if (id.isNullOrBlank()) remove(KEY_MANUAL_EXTERNAL_ID) else putString(KEY_MANUAL_EXTERNAL_ID, id)
            }
        }.apply()
    }

    override fun setFavoriteExternalController(id: String?, name: String?) {
        prefs.edit().apply {
            if (id.isNullOrBlank()) {
                remove(KEY_FAVORITE_EXTERNAL_ID)
                remove(KEY_FAVORITE_EXTERNAL_NAME)
            } else {
                putString(KEY_FAVORITE_EXTERNAL_ID, id)
                if (name.isNullOrBlank()) remove(KEY_FAVORITE_EXTERNAL_NAME) else putString(KEY_FAVORITE_EXTERNAL_NAME, name)
            }
        }.apply()
    }

    private fun setOptionalGuid(key: String, guid: String?) {
        prefs.edit().apply {
            if (guid.isNullOrBlank()) {
                remove(key)
            } else {
                putString(key, guid)
            }
        }.apply()
    }
}
