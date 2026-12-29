package com.odininputmirror.data

import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.ComboTriggers
import org.junit.Assert.assertEquals
import org.junit.Test

class ComboTriggerPrefsTest {
    @Test
    fun triggersSurviveBeingStored() {
        val saved = ComboTriggers.DEFAULT
            .with(ComboAction.BACK, ComboTrigger(listOf(314, 304)))
            .with(ComboAction.MOUSE, ComboTrigger(listOf(310, 311)))
            .with(ComboAction.MENU, ComboTrigger(listOf(314, 710)))
        val prefs = ComboAction.entries.associate { it.prefsKey to saved.of(it).toPrefs() }
        assertEquals(saved, comboTriggersFromPrefs(prefs::get))
    }

    @Test
    fun nothingStoredReadsAsTheFactoryTriggers() =
        assertEquals(ComboTriggers.DEFAULT, comboTriggersFromPrefs { null })

    @Test
    fun anUnusableValueReadsAsTheFactoryTrigger() {
        for (value in listOf("abc", "", "304,", "304,305,307", "99999")) {
            assertEquals(value, ComboTriggers.DEFAULT, comboTriggersFromPrefs { key -> value.takeIf { key == KEY_TRIGGER_BACK } })
        }
        // One button is fine for Back and not for a hold.
        assertEquals(ComboTriggers.DEFAULT, comboTriggersFromPrefs { key -> "304".takeIf { key == KEY_TRIGGER_MOUSE } })
    }
}
