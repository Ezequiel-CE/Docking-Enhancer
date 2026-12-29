package com.odininputmirror.quickmenu

import com.odininputmirror.data.MenuKey
import kotlin.math.roundToInt

/** A line of the quick menu, in the order they are listed: the levels, then the switches. */
enum class MenuItem(val title: String) {
    BRIGHTNESS("Brightness"),
    VOLUME("Volume"),
    RUMBLE("Rumble"),
    SCREEN_OFF("Screen off"),
    CHARGING("Charging separation"),
    SWAP("Swap A/B and X/Y"),
    TOUCHPAD("Touchpad as mouse"),
}

/** A bar of the menu. Left and right move it by one of its [steps]. */
data class Level(
    val percent: Int,
    val steps: Int = 10,
    /** There is nothing between its steps, so a finger lands on them too. */
    val snaps: Boolean = false,
    /** What to say in place of the bar while it cannot be changed. */
    val blocked: String? = null,
)

sealed interface MenuAction {
    data class SetLevel(val item: MenuItem, val percent: Int) : MenuAction
    data class Switch(val item: MenuItem, val on: Boolean) : MenuAction
    data object Close : MenuAction
}

/** The menu after a press, and what the press asks for. */
data class MenuStep(val state: QuickMenuState, val action: MenuAction? = null)

data class QuickMenuState(
    val padName: String = "",
    /** How it is connected and its battery. */
    val padDetail: String = "",
    /** The bars there are here. Rumble is 0 while it is off altogether. */
    val levels: Map<MenuItem, Level> = emptyMap(),
    /** The switches there are here, and how each is. */
    val switches: Map<MenuItem, Boolean> = emptyMap(),
    val selected: MenuItem = levels.keys.minOrNull() ?: MenuItem.RUMBLE,
) {
    val items: List<MenuItem> get() = MenuItem.entries.filter { it in levels || it in switches }

    fun press(key: MenuKey): MenuStep = when (key) {
        MenuKey.UP -> MenuStep(moved(-1))
        MenuKey.DOWN -> MenuStep(moved(1))
        // To the next step, from wherever a finger left it.
        MenuKey.LEFT -> stepped { steps, now -> steps.lastOrNull { it < now } }
        MenuKey.RIGHT -> stepped { steps, now -> steps.firstOrNull { it > now } }
        MenuKey.A -> toggled()
        MenuKey.B -> MenuStep(this, MenuAction.Close)
    }

    /** A finger on the bar of [item]. */
    fun dragged(item: MenuItem, percent: Int): QuickMenuState {
        val level = levels[item]?.takeIf { it.blocked == null } ?: return this
        val landed = if (level.snaps) stepPercent(stepIndex(percent, level.steps), level.steps) else percent
        return copy(levels = levels + (item to level.copy(percent = landed)))
    }

    private fun moved(by: Int): QuickMenuState =
        if (items.isEmpty()) this else copy(selected = items[(items.indexOf(selected) + by).coerceIn(items.indices)])

    private fun stepped(next: (steps: List<Int>, now: Int) -> Int?): MenuStep {
        val level = levels[selected]?.takeIf { it.blocked == null } ?: return MenuStep(this)
        val percent = next((0..level.steps).map { stepPercent(it, level.steps) }, level.percent) ?: return MenuStep(this)
        return MenuStep(
            copy(levels = levels + (selected to level.copy(percent = percent))),
            MenuAction.SetLevel(selected, percent),
        )
    }

    private fun toggled(): MenuStep {
        val on = switches[selected] ?: return MenuStep(this)
        return MenuStep(copy(switches = switches + (selected to !on)), MenuAction.Switch(selected, !on))
    }
}

/** Step [index] of [steps] in percent, and back. */
internal fun stepPercent(index: Int, steps: Int): Int = (index * 100f / steps).roundToInt()

internal fun stepIndex(percent: Int, steps: Int): Int = (percent * steps / 100f).roundToInt()
