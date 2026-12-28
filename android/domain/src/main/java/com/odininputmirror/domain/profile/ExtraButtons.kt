package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ComboCodes
import com.odininputmirror.domain.model.ControlKind
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.GamepadRole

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

/**
 * What each button of a pad is, by the codes the daemon reads: the standard ones by role, and the
 * extra ones it is known to have, by name.
 */
data class PadButtons(
    val sources: Map<GamepadRole, ControlRef>,
    val extras: Map<Int, String> = emptyMap(),
    /** The pad has some the console's copy of it does not carry, so they cannot arrive. */
    val lost: Boolean = false,
)

/** The buttons no standard gamepad has, as the daemon writes them for a pad SDL reads (`sdl_map_is_extra` in sdl_map.c). */
object ExtraButtons {
    const val CAPTURE = 0xa7
    const val TOUCHPAD = 0x2c8

    /** In the order they are listed: right paddles, left paddles, upper before lower. */
    val ALL = listOf(CAPTURE, 0x2c4, 0x2c5, 0x2c6, 0x2c7, TOUCHPAD)

    /** Null for something that is not a press. */
    fun arrival(result: CaptureResult, pad: PadButtons = PadButtons(SDL_SOURCES)): Arrival? = when (result) {
        is CaptureResult.Button -> when {
            result.code in pad.extras -> Arrival.Extra(result.code)
            ComboCodes.canonical(result.code) == ComboCodes.HOME -> Arrival.Other(ButtonNames.label(result.code))
            else -> pad.copyOf(ControlRef.button(result.code)) ?: pad.shadowOf(result.code) ?: Arrival.Extra(result.code)
        }
        is CaptureResult.AxisButton -> pad.copyOf(ControlRef.half(result.code, result.sign))
        else -> null
    }

    private fun PadButtons.copyOf(control: ControlRef): Arrival.Copy? =
        sources.entries.firstOrNull { it.value == control }?.let { Arrival.Copy(RoleTarget(it.key)) }

    // The button many pads press along with a trigger or a d-pad that is an axis.
    private fun PadButtons.shadowOf(code: Int): Arrival.Copy? {
        val role = SHADOWS[code] ?: return null
        return if (sources[role]?.kind == ControlKind.BUTTON) null else Arrival.Copy(RoleTarget(role))
    }

    private val SHADOWS = mapOf(
        0x138 to GamepadRole.LEFTTRIGGER,
        0x139 to GamepadRole.RIGHTTRIGGER,
        0x220 to GamepadRole.DPUP,
        0x221 to GamepadRole.DPDOWN,
        0x222 to GamepadRole.DPLEFT,
        0x223 to GamepadRole.DPRIGHT,
    )
}
