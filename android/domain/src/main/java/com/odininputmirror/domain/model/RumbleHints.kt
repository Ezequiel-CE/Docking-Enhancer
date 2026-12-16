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

    private val hints = mapOf(
        // GameSir Tegenaria Lite, in its default (X-input) and Switch modes.
        MappingKey.of(0x3537, 0x1093) to GAMESIR_PS4_MODE,
        MappingKey.of(0x3537, 0x1094) to GAMESIR_PS4_MODE,
    )

    /** The model-specific advice for this pad, or null when there is none. */
    fun hintFor(vendorId: Int, productId: Int): String? = hints[MappingKey.of(vendorId, productId)]

    fun hintFor(key: MappingKey?): String? = key?.let { hints[it] }
}
