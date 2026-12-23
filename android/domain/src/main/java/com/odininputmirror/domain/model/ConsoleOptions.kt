package com.odininputmirror.domain.model

/**
 * The handheld's own options the app offers for the dock. They are the console's, not the mirror's: they
 * work with no controller connected. Null means this console does not have the option.
 */
data class ConsoleOptions(
    /** The console's screen goes dark while it plays on an external display. */
    val screenOff: Boolean? = null,
    /** The console runs off the charger without charging its battery. */
    val chargingSeparation: Boolean? = null,
) {
    val isEmpty: Boolean get() = screenOff == null && chargingSeparation == null
}
