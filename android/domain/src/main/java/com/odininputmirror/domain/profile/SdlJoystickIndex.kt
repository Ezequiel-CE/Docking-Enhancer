package com.odininputmirror.domain.profile

/**
 * SDL's Linux joystick numbering, reproduced over capability bitmasks.
 *
 * SDL walks the declared keys from `BTN_JOYSTICK` (0x120) to `KEY_MAX` and then from 0 up to
 * `BTN_JOYSTICK`, handing each declared code the next button index; axes are walked in `ABS_*`
 * order with the whole hat range skipped, because hats become `hN` values instead. Database indices
 * only mean anything through this exact walk.
 */
object SdlJoystickIndex {
    private const val BTN_JOYSTICK = 0x120
    private const val KEY_MAX = 0x2ff
    private const val ABS_HAT0X = 0x10
    private const val ABS_HAT3Y = 0x17
    private const val ABS_MAX = 0x3f

    fun buttonCodes(keys: Set<Int>): List<Int> =
        (BTN_JOYSTICK..KEY_MAX).filter { it in keys } + (0 until BTN_JOYSTICK).filter { it in keys }

    fun axisCodes(axes: Set<Int>): List<Int> =
        (0..ABS_MAX).filter { it in axes && it !in ABS_HAT0X..ABS_HAT3Y }

    /** The SDL button index of [code] on a node declaring [keys]; null when it is not declared. */
    fun buttonIndexOf(code: Int, keys: Set<Int>): Int? = buttonCodes(keys).indexOf(code).takeIf { it >= 0 }

    /** The SDL axis index of [code]; null when undeclared or a hat axis (hats are `hN`, not `aN`). */
    fun axisIndexOf(code: Int, axes: Set<Int>): Int? = axisCodes(axes).indexOf(code).takeIf { it >= 0 }
}
