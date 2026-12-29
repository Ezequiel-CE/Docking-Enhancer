package com.odininputmirror.data

import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboCodes
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.ComboTriggers

internal val ComboAction.prefsKey: String
    get() = when (this) {
        ComboAction.KILL_APP -> KEY_TRIGGER_KILL_APP
        ComboAction.MOUSE -> KEY_TRIGGER_MOUSE
        ComboAction.BACK -> KEY_TRIGGER_BACK
        ComboAction.MENU -> KEY_TRIGGER_MENU
    }

internal fun ComboTrigger.toPrefs(): String = codes.joinToString(",")

/** Anything missing or unusable reads as the factory trigger: a shortcut must never end up on nothing. */
internal fun comboTriggersFromPrefs(read: (String) -> String?): ComboTriggers =
    ComboAction.entries.fold(ComboTriggers.DEFAULT) { triggers, action ->
        val codes = read(action.prefsKey)?.split(',')?.map { it.toIntOrNull() ?: return@fold triggers }
            ?: return@fold triggers
        val trigger = ComboTrigger(codes)
        if (ComboCodes.isUsable(action, trigger)) triggers.with(action, trigger) else triggers
    }
