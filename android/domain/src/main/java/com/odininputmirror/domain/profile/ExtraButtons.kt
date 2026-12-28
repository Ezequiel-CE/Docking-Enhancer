package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ComboCodes
import com.odininputmirror.domain.model.ControlKind
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.TargetTraits

/** What an extra button can be made to do: act as a [RoleTarget], be a [SideButton], or run a [Shortcut]. */
sealed interface ExtraUse

/**
 * The two buttons beside or behind a pad that a standard one lacks, by the code the console sends them
 * as. The only place that says which side is which: names, and what the app sends, follow it.
 *
 * L4 is BTN_C and R4 is BTN_Z on the 8BitDo Ultimate 2C, by SDL's database. Nobody has measured it.
 */
enum class SideButton(val code: Int) : ExtraUse {
    L4(0x132),
    R4(0x135),
}

/** The side buttons the console's own controller declares, so an app can be sent them. */
fun sideButtons(target: TargetTraits): List<SideButton> = SideButton.entries.filter { it.code in target.keys }

/** Something the console does at the press of an extra button, which then never reaches the game. */
enum class Shortcut(
    /** `enum shortcut` in config.h. */
    val wire: Int,
) : ExtraUse {
    QUICK_MENU(1),
    BACK(2),
    HOME(3),
    RECENTS(4),
    MOUSE(5),

    /** The only one that is held. */
    CLOSE_APP(6),
}

/**
 * What a pad's extra buttons do, by the code each arrives as. One without a use is known to be there
 * and does nothing: the daemon keeps it from the game.
 *
 * Apart from [Remaps], which are between buttons every pad has: a preset replaces those and must leave
 * these alone.
 */
data class Extras(
    val map: Map<Int, ExtraUse?> = emptyMap(),
    /** The ones the user has pressed. A pad can announce buttons it does not have. */
    val confirmed: Set<Int> = emptySet(),
    /** Announced by the pad, and taken off the list by the user. */
    val hidden: Set<Int> = emptySet(),
) {
    val assigned: Map<Int, ExtraUse>
        get() = map.mapNotNull { (code, use) -> use?.let { code to it } }.toMap()

    fun targetOf(code: Int): ExtraUse? = map[code]

    fun isConfirmed(code: Int): Boolean = code in confirmed

    fun with(code: Int, use: ExtraUse?): Extras = copy(map = map + (code to use))

    /** These with [code] just pressed, keeping what it does if it was known. */
    fun withFound(code: Int): Extras =
        with(code, map[code]).copy(confirmed = confirmed + code, hidden = hidden - code)

    fun hide(code: Int): Extras = Extras(map - code, confirmed - code, hidden + code)

    /** The same buttons, all doing nothing, and the hidden ones back. */
    fun cleared(): Extras = copy(map = map.mapValues { null }, hidden = emptySet())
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
