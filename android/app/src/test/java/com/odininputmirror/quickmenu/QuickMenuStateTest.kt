package com.odininputmirror.quickmenu

import com.odininputmirror.data.MenuKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickMenuStateTest {
    private val volume = Level(stepPercent(6, 15), steps = 15, snaps = true)
    private val menu = QuickMenuState(
        padName = "DualSense",
        levels = mapOf(MenuItem.RUMBLE to Level(70)),
        switches = mapOf(MenuItem.SCREEN_OFF to true, MenuItem.SWAP to false),
        selected = MenuItem.RUMBLE,
    )

    private fun QuickMenuState.pressing(vararg keys: MenuKey) = keys.fold(this) { state, key -> state.press(key).state }
    private fun QuickMenuState.at(percent: Int) = copy(levels = levels + (MenuItem.RUMBLE to Level(percent)))
    private fun QuickMenuState.percent(item: MenuItem = MenuItem.RUMBLE) = levels.getValue(item).percent

    @Test
    fun `only what this console and pad have is listed, in order`() {
        assertEquals(listOf(MenuItem.RUMBLE, MenuItem.SCREEN_OFF, MenuItem.SWAP), menu.items)
        val all = menu.copy(levels = menu.levels + mapOf(MenuItem.VOLUME to volume, MenuItem.BRIGHTNESS to Level(50)))
        assertEquals(listOf(MenuItem.BRIGHTNESS, MenuItem.VOLUME, MenuItem.RUMBLE), all.items.take(3))
    }

    @Test
    fun `up and down walk the list and stop at its ends`() {
        assertEquals(MenuItem.RUMBLE, menu.pressing(MenuKey.UP).selected)
        assertEquals(MenuItem.SCREEN_OFF, menu.pressing(MenuKey.DOWN).selected)
        assertEquals(MenuItem.SWAP, menu.pressing(MenuKey.DOWN, MenuKey.DOWN, MenuKey.DOWN).selected)
    }

    @Test
    fun `left and right set the strength in tens`() {
        val less = menu.press(MenuKey.LEFT)
        assertEquals(60, less.state.percent())
        assertEquals(MenuAction.SetLevel(MenuItem.RUMBLE, 60), less.action)
        assertEquals(100, menu.at(100).press(MenuKey.RIGHT).state.percent())
        assertNull(menu.at(100).press(MenuKey.RIGHT).action)
        assertNull(menu.at(0).press(MenuKey.LEFT).action)
        assertEquals(70, menu.at(66).press(MenuKey.RIGHT).state.percent())
        assertEquals(60, menu.at(66).press(MenuKey.LEFT).state.percent())
    }

    @Test
    fun `rumble that is off reads as zero and comes back with a strength`() {
        assertEquals(MenuAction.SetLevel(MenuItem.RUMBLE, 10), menu.at(0).press(MenuKey.RIGHT).action)
    }

    @Test
    fun `volume goes through every step Android has, both ways`() {
        var state = QuickMenuState(levels = mapOf(MenuItem.VOLUME to volume.copy(percent = 0)), selected = MenuItem.VOLUME)
        val up = List(15) { state.press(MenuKey.RIGHT).state.also { state = it }.percent(MenuItem.VOLUME) }
        assertEquals((1..15).toList(), up.map { stepIndex(it, 15) })
        assertNull(state.press(MenuKey.RIGHT).action)
        val down = List(15) { state.press(MenuKey.LEFT).state.also { state = it }.percent(MenuItem.VOLUME) }
        assertEquals((14 downTo 0).toList(), down.map { stepIndex(it, 15) })
    }

    @Test
    fun `a finger sets any brightness but only a volume there is`() {
        val both = QuickMenuState(levels = mapOf(MenuItem.VOLUME to volume, MenuItem.BRIGHTNESS to Level(50)))
        assertEquals(63, both.dragged(MenuItem.BRIGHTNESS, 63).percent(MenuItem.BRIGHTNESS))
        assertEquals(stepPercent(9, 15), both.dragged(MenuItem.VOLUME, 62).percent(MenuItem.VOLUME))
    }

    @Test
    fun `a level that cannot be changed stays put`() {
        val fixed = menu.copy(levels = mapOf(MenuItem.VOLUME to volume.copy(blocked = "Set on the TV")), selected = MenuItem.VOLUME)
        assertNull(fixed.press(MenuKey.RIGHT).action)
        assertEquals(fixed, fixed.press(MenuKey.LEFT).state)
        assertEquals(fixed, fixed.dragged(MenuItem.VOLUME, 90))
    }

    @Test
    fun `A flips a switch and does nothing on a level`() {
        assertNull(menu.press(MenuKey.A).action)
        val flipped = menu.pressing(MenuKey.DOWN).press(MenuKey.A)
        assertEquals(MenuAction.Switch(MenuItem.SCREEN_OFF, false), flipped.action)
        assertEquals(false, flipped.state.switches[MenuItem.SCREEN_OFF])
    }

    @Test
    fun `left and right leave the switches alone`() = assertNull(menu.pressing(MenuKey.DOWN).press(MenuKey.LEFT).action)

    @Test
    fun `B closes`() = assertEquals(MenuAction.Close, menu.press(MenuKey.B).action)
}
