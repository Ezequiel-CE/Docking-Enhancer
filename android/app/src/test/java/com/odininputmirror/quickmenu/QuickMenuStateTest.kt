package com.odininputmirror.quickmenu

import com.odininputmirror.data.MenuKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickMenuStateTest {
    private val menu = QuickMenuState(
        padName = "DualSense",
        strength = 70,
        switches = mapOf(MenuItem.SCREEN_OFF to true, MenuItem.SWAP to false),
    )

    private fun QuickMenuState.pressing(vararg keys: MenuKey) = keys.fold(this) { state, key -> state.press(key).state }

    @Test
    fun `only what this console and pad have is listed, in order`() {
        assertEquals(listOf(MenuItem.RUMBLE, MenuItem.SCREEN_OFF, MenuItem.SWAP), menu.items)
        assertEquals(MenuItem.RUMBLE, menu.selected)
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
        assertEquals(60, less.state.strength)
        assertEquals(MenuAction.SetStrength(60), less.action)
        assertEquals(100, menu.copy(strength = 100).press(MenuKey.RIGHT).state.strength)
        assertNull(menu.copy(strength = 100).press(MenuKey.RIGHT).action)
        assertEquals(70, menu.copy(strength = 66).press(MenuKey.RIGHT).state.strength)
        assertEquals(60, menu.copy(strength = 66).press(MenuKey.LEFT).state.strength)
    }

    @Test
    fun `rumble that is off reads as zero and comes back with a strength`() {
        val off = menu.copy(strength = 0)
        assertEquals(MenuAction.SetStrength(10), off.press(MenuKey.RIGHT).action)
    }

    @Test
    fun `A flips a switch and does nothing on the slider`() {
        assertNull(menu.press(MenuKey.A).action)
        val flipped = menu.pressing(MenuKey.DOWN).press(MenuKey.A)
        assertEquals(MenuAction.Switch(MenuItem.SCREEN_OFF, false), flipped.action)
        assertEquals(false, flipped.state.switches[MenuItem.SCREEN_OFF])
    }

    @Test
    fun `left and right leave the switches alone`() = assertNull(menu.pressing(MenuKey.DOWN).press(MenuKey.LEFT).action)

    @Test
    fun `B closes`() = assertEquals(MenuAction.Close, menu.press(MenuKey.B).action)

    @Test
    fun `a switch that goes away does not take the selection with it`() {
        val gone = menu.pressing(MenuKey.DOWN).withSwitches(mapOf(MenuItem.SWAP to false))
        assertEquals(MenuItem.RUMBLE, gone.selected)
    }
}
