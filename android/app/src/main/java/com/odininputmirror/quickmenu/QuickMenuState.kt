package com.odininputmirror.quickmenu

import com.odininputmirror.data.MenuKey

/** A line of the quick menu, in the order they are listed. All but the first are switches. */
enum class MenuItem(val title: String) {
    RUMBLE("Rumble strength"),
    SCREEN_OFF("Screen off"),
    CHARGING("Charging separation"),
    SWAP("Swap A/B and X/Y"),
    TOUCHPAD("Touchpad as mouse"),
}

sealed interface MenuAction {
    data class SetStrength(val percent: Int) : MenuAction
    data class Switch(val item: MenuItem, val on: Boolean) : MenuAction
    data object Close : MenuAction
}

/** The menu after a press, and what the press asks for. */
data class MenuStep(val state: QuickMenuState, val action: MenuAction? = null)

data class QuickMenuState(
    val padName: String = "",
    /** How it is connected and its battery. */
    val padDetail: String = "",
    /** 0 while rumble is off altogether. */
    val strength: Int = 100,
    /** The switches there are here, and how each is. */
    val switches: Map<MenuItem, Boolean> = emptyMap(),
    val selected: MenuItem = MenuItem.RUMBLE,
) {
    val items: List<MenuItem> get() = MenuItem.entries.filter { it == MenuItem.RUMBLE || it in switches }

    fun withSwitches(switches: Map<MenuItem, Boolean>): QuickMenuState =
        copy(switches = switches).let { if (selected in it.items) it else it.copy(selected = MenuItem.RUMBLE) }

    fun press(key: MenuKey): MenuStep = when (key) {
        MenuKey.UP -> MenuStep(moved(-1))
        MenuKey.DOWN -> MenuStep(moved(1))
        // To the next ten, from wherever a finger left it.
        MenuKey.LEFT -> strengthened((strength - 1).floorDiv(STEP) * STEP)
        MenuKey.RIGHT -> strengthened((strength / STEP + 1) * STEP)
        MenuKey.A -> toggled()
        MenuKey.B -> MenuStep(this, MenuAction.Close)
    }

    private fun moved(by: Int): QuickMenuState =
        copy(selected = items[(items.indexOf(selected) + by).coerceIn(items.indices)])

    private fun strengthened(wanted: Int): MenuStep {
        val percent = wanted.coerceIn(0, 100)
        if (selected != MenuItem.RUMBLE || percent == strength) return MenuStep(this)
        return MenuStep(copy(strength = percent), MenuAction.SetStrength(percent))
    }

    private fun toggled(): MenuStep {
        val on = switches[selected] ?: return MenuStep(this)
        return MenuStep(copy(switches = switches + (selected to !on)), MenuAction.Switch(selected, !on))
    }

    private companion object {
        const val STEP = 10
    }
}
