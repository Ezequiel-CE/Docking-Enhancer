package com.odininputmirror.domain.repository

import com.odininputmirror.domain.model.ConsoleOptions

/** Every call BLOCKS on privileged reads or writes: never on the main thread. */
interface ConsoleOptionsRepository {
    fun options(docked: Boolean): ConsoleOptions

    /** The console's own setting, so its own menu shows the change too. */
    fun setScreenOff(enabled: Boolean, docked: Boolean)

    /** On means "on whenever docked": see [followDock]. */
    fun setChargingSeparation(enabled: Boolean, docked: Boolean)

    /**
     * Switch charging separation on when the console is docked, and back to what it was when it leaves.
     * Called on every supervisor tick.
     */
    fun followDock(docked: Boolean)
}
