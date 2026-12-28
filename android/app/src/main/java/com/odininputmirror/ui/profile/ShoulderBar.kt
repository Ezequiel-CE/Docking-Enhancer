package com.odininputmirror.ui.profile

/** Where the shoulder buttons take the selection on a bar above a list: along it, or onto it. */
internal class ShoulderBar {
    private var option = 0
    private var onBar = false

    /** The selection is on this option. */
    fun onOption(index: Int) {
        option = index
        onBar = true
    }

    fun onList() {
        onBar = false
    }

    /** The option to go to, of [size]. From the list, the one the bar was left on. */
    fun move(forward: Boolean, size: Int): Int {
        val target = if (!onBar) option else if (forward) option + 1 else option - 1
        return target.coerceIn(0, size - 1)
    }
}
