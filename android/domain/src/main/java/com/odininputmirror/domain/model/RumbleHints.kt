package com.odininputmirror.domain.model

/**
 * What to tell the user when their controller cannot rumble.
 *
 * Some pads only expose force feedback in one of their modes. Keyed by the REAL pad's ids (its
 * [MappingKey]), never the firmware twin's, which is the same for every pad.
 */
object RumbleHints {
    const val NO_RUMBLE = "This controller can't rumble in its current mode."

    private const val GAMESIR_PS4_MODE = "For rumble, switch it to PS4 mode: hold Home + B for 2 s."

    private const val EIGHTBITDO_DONGLE =
        "For rumble, use its 2.4G dongle in X-input mode: hold X while turning it on."

    private val hints = mapOf(
        // GameSir Tegenaria Lite, in its default (X-input) and Switch modes.
        MappingKey.of(0x3537, 0x1093) to GAMESIR_PS4_MODE,
        MappingKey.of(0x3537, 0x1094) to GAMESIR_PS4_MODE,
        // 8BitDo Ultimate 2C over Bluetooth or cable: no force feedback reaches the handheld. Its
        // dongle in X-input mode (2dc8:310a) is read over usbfs, where the daemon drives the motors.
        MappingKey.of(0x2dc8, 0x301c) to EIGHTBITDO_DONGLE,
        MappingKey.of(0x2dc8, 0x301b) to EIGHTBITDO_DONGLE,
    )

    /** The model-specific advice for this pad, or null when there is none. */
    fun hintFor(vendorId: Int, productId: Int): String? = hints[MappingKey.of(vendorId, productId)]

    fun hintFor(key: MappingKey?): String? = key?.let { hints[it] }

    /** Why a test shake would not be felt, or null when it will. [state] is null while nothing is mirrored. */
    fun testProblem(state: RumbleState?, strength: Int): String? = when {
        state == null -> "Connect a controller and start the mirror first."
        state == RumbleState.OFF -> "Rumble is turned off."
        state == RumbleState.NO_FF -> NO_RUMBLE
        strength == 0 -> "The strength is at 0%."
        else -> null
    }
}
