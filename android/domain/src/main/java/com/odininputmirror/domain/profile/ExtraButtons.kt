package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ControlRef

/**
 * What a pad's extra buttons do, by the code each arrives as. One without a target is known to be there
 * and does nothing: the daemon keeps it from the game.
 *
 * Apart from [Remaps], which are between buttons every pad has: a preset replaces those and must leave
 * these alone.
 */
data class Extras(val map: Map<Int, RoleTarget?> = emptyMap()) {
    val assigned: Map<Int, RoleTarget>
        get() = map.mapNotNull { (code, target) -> target?.let { code to it } }.toMap()

    fun targetOf(code: Int): RoleTarget? = map[code]

    fun with(code: Int, target: RoleTarget?): Extras = Extras(map + (code to target))

    /** These with [code] known to be on the pad, keeping what it does if it already was. */
    fun withFound(code: Int): Extras = if (code in map) this else with(code, null)

    /** The same buttons, all doing nothing. */
    fun cleared(): Extras = Extras(map.mapValues { null })
}

/** What a press said about the button behind it. */
sealed interface Arrival {
    data class Extra(val code: Int) : Arrival

    /** The pad itself sends another button's press for it. */
    data class Copy(val of: RoleTarget) : Arrival

    /** A button that is neither, by name. */
    data class Other(val name: String) : Arrival
}

/** The buttons no standard gamepad has, as the daemon writes them (`sdl_map_is_extra` in sdl_map.c). */
object ExtraButtons {
    const val CAPTURE = 0xa7
    const val TOUCHPAD = 0x2c8

    /** In the order they are listed: right paddles, left paddles, upper before lower. */
    val ALL = listOf(CAPTURE, 0x2c4, 0x2c5, 0x2c6, 0x2c7, TOUCHPAD)

    /** Null for something that is not a press. */
    fun arrival(result: CaptureResult): Arrival? = when (result) {
        is CaptureResult.Button ->
            if (result.code in ALL) {
                Arrival.Extra(result.code)
            } else {
                copyOf(ControlRef.button(result.code)) ?: Arrival.Other(ButtonNames.label(result.code))
            }
        is CaptureResult.AxisButton -> copyOf(ControlRef.half(result.code, result.sign))
        else -> null
    }

    private fun copyOf(control: ControlRef): Arrival.Copy? =
        SDL_SOURCES.entries.firstOrNull { it.value == control }?.let { Arrival.Copy(RoleTarget(it.key)) }
}
