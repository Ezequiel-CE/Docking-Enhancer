package com.odininputmirror.domain.model

import com.odininputmirror.domain.model.ComboAction.BACK
import com.odininputmirror.domain.model.ComboAction.KILL_APP
import com.odininputmirror.domain.model.ComboAction.MOUSE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComboTriggersTest {
    private val default = ComboTriggers.DEFAULT

    private fun check(action: ComboAction, vararg codes: Int) = checkTrigger(action, ComboTrigger(codes.toList()), default)

    @Test
    fun defaultsMatchTheFixedCombosTheyReplace() {
        assertEquals(listOf(314, 315), default.killApp.codes)
        assertEquals(listOf(314, 318), default.mouse.codes)
        assertEquals(listOf(316), default.back.codes)
        assertEquals(listOf(314, 317), default.of(ComboAction.MENU).codes)
    }

    @Test
    fun withChangesOnlyItsOwnAction() {
        val changed = default.with(MOUSE, ComboTrigger(listOf(310, 311)))
        assertEquals(listOf(310, 311), changed.of(MOUSE).codes)
        assertEquals(default.killApp, changed.of(KILL_APP))
        assertEquals(default.back, changed.of(BACK))
    }

    @Test
    fun holdActionsNeedTwoButtons() {
        assertEquals(TriggerCheck.NeedsTwoButtons, check(KILL_APP, 304))
        assertEquals(TriggerCheck.NeedsTwoButtons, check(MOUSE, 314, 0x161))
    }

    @Test
    fun aPairAnotherActionHasIsRejectedInAnyOrder() {
        assertEquals(TriggerCheck.UsedBy(KILL_APP), check(MOUSE, 315, 314))
        assertEquals(TriggerCheck.UsedBy(KILL_APP), check(MOUSE, 0x161, 315))
        assertEquals(TriggerCheck.UsedBy(ComboAction.MENU), check(MOUSE, 314, 317))
    }

    @Test
    fun anActionsOwnButtonsAreNotADuplicate() = assertEquals(TriggerCheck.Ok, check(KILL_APP, 314, 315))

    @Test
    fun backOnOneButtonWarnsUnlessItIsHome() {
        assertEquals(TriggerCheck.SwallowsButton, check(BACK, 304))
        assertEquals(TriggerCheck.Ok, check(BACK, 316))
        assertEquals(TriggerCheck.Ok, check(BACK, 172))
        assertEquals(TriggerCheck.Ok, check(BACK, 314, 304))
    }

    @Test
    fun usableMeansTheDaemonWouldTakeIt() {
        assertTrue(ComboCodes.isUsable(BACK, ComboTrigger(listOf(304))))
        assertFalse(ComboCodes.isUsable(KILL_APP, ComboTrigger(listOf(304))))
        assertFalse(ComboCodes.isUsable(BACK, ComboTrigger(emptyList())))
        assertFalse(ComboCodes.isUsable(BACK, ComboTrigger(listOf(304, 304))))
        assertFalse(ComboCodes.isUsable(BACK, ComboTrigger(listOf(0x300))))
        assertFalse(ComboCodes.isUsable(BACK, ComboTrigger(listOf(304, 305, 307))))
    }

    @Test
    fun namesButtonsAndFallsBackToTheCode() {
        assertEquals("Select + Start", default.killApp.describe())
        assertEquals("Select + R3", default.mouse.describe())
        assertEquals("Home", ButtonNames.label(172))
        assertEquals("Button 704", ButtonNames.label(704))
    }
}
