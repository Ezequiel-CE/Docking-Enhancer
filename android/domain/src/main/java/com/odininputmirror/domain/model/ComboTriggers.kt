package com.odininputmirror.domain.model

import com.odininputmirror.domain.profile.Shortcut
import com.odininputmirror.domain.profile.SideButton

/** A shortcut the external controller can trigger while mirrored. */
enum class ComboAction(val needsTwoButtons: Boolean) {
    KILL_APP(needsTwoButtons = true),
    MOUSE(needsTwoButtons = true),
    BACK(needsTwoButtons = false),
    MENU(needsTwoButtons = true),
}

/**
 * The button, or the two buttons held together, behind a shortcut. Codes are the external pad's own,
 * before any remap, so remapping a button never moves a shortcut.
 */
data class ComboTrigger(val codes: List<Int>)

data class ComboTriggers(
    val killApp: ComboTrigger = ComboTrigger(listOf(ComboCodes.SELECT, ComboCodes.START)),
    val mouse: ComboTrigger = ComboTrigger(listOf(ComboCodes.SELECT, ComboCodes.THUMBR)),
    val back: ComboTrigger = ComboTrigger(listOf(ComboCodes.HOME)),
    val menu: ComboTrigger = ComboTrigger(listOf(ComboCodes.SELECT, ComboCodes.R1)),
) {
    fun of(action: ComboAction): ComboTrigger = when (action) {
        ComboAction.KILL_APP -> killApp
        ComboAction.MOUSE -> mouse
        ComboAction.BACK -> back
        ComboAction.MENU -> menu
    }

    fun with(action: ComboAction, trigger: ComboTrigger): ComboTriggers = when (action) {
        ComboAction.KILL_APP -> copy(killApp = trigger)
        ComboAction.MOUSE -> copy(mouse = trigger)
        ComboAction.BACK -> copy(back = trigger)
        ComboAction.MENU -> copy(menu = trigger)
    }

    companion object {
        /** What the app used before the shortcuts could be changed. */
        val DEFAULT = ComboTriggers()
    }
}

object ComboCodes {
    const val R1 = 311
    const val SELECT = 314
    const val START = 315
    const val HOME = 316
    const val THUMBL = 317
    const val THUMBR = 318

    // evdev's KEY_CNT: the first number that is not a button.
    private const val CODE_LIMIT = 0x300

    /**
     * Some pads report Select or Home with a keyboard code. The daemon takes those as the same button
     * (`trigger_key_matches` in combos.c), so two triggers differing only in that are one trigger.
     */
    fun canonical(code: Int): Int = when (code) {
        0x161 -> SELECT // KEY_SELECT
        172, 102 -> HOME // KEY_HOMEPAGE, KEY_HOME
        else -> code
    }

    /** Whether [trigger] is one the daemon would accept for [action], rather than fall back from. */
    fun isUsable(action: ComboAction, trigger: ComboTrigger): Boolean =
        trigger.codes.all { it in 1 until CODE_LIMIT } &&
            trigger.codes.size == trigger.canonicalCodes().size &&
            trigger.codes.size in (if (action.needsTwoButtons) 2..2 else 1..2)
}

private fun ComboTrigger.canonicalCodes(): Set<Int> = codes.map(ComboCodes::canonical).toSet()

/** Whether a trigger the user just pressed can be saved for an action. */
sealed interface TriggerCheck {
    data object Ok : TriggerCheck
    data object NeedsTwoButtons : TriggerCheck

    /** Another shortcut already has these buttons; both would fire at once. */
    data class UsedBy(val action: ComboAction) : TriggerCheck

    /** Allowed, but games stop receiving this button: Back takes over every press of it. */
    data object SwallowsButton : TriggerCheck

    /** Allowed, but [code] alone is all of [action]'s trigger, or all of this one and part of [action]'s. */
    data class SharedWith(val code: Int, val action: ComboAction) : TriggerCheck

    /** Allowed, but the extra button [code] runs [shortcut] by itself. */
    data class HasShortcut(val code: Int, val shortcut: Shortcut) : TriggerCheck
}

/** Whether it can be saved, warning or not. */
val TriggerCheck.savable: Boolean
    get() = this !is TriggerCheck.UsedBy && this !is TriggerCheck.NeedsTwoButtons

/** [shortcuts] is what the extra buttons of the pad in use do, by code. */
fun checkTrigger(
    action: ComboAction,
    trigger: ComboTrigger,
    current: ComboTriggers,
    shortcuts: Map<Int, Shortcut> = emptyMap(),
): TriggerCheck {
    val codes = trigger.canonicalCodes()
    if (action.needsTwoButtons && codes.size != 2) return TriggerCheck.NeedsTwoButtons
    ComboAction.entries
        .firstOrNull { it != action && current.of(it).canonicalCodes() == codes }
        ?.let { return TriggerCheck.UsedBy(it) }
    trigger.codes.forEach { code -> shortcuts[code]?.let { return TriggerCheck.HasShortcut(code, it) } }
    // Two pairs may share a button, as the defaults share Select: it fires neither alone.
    ComboAction.entries.filter { it != action }.forEach { other ->
        val others = current.of(other).canonicalCodes()
        if (codes.size > 1 && others.size > 1) return@forEach
        trigger.codes.firstOrNull { ComboCodes.canonical(it) in others }?.let { return TriggerCheck.SharedWith(it, other) }
    }
    // Home never reached games as a button, so taking it costs nothing.
    if (codes.size == 1 && codes.single() != ComboCodes.HOME) return TriggerCheck.SwallowsButton
    return TriggerCheck.Ok
}

/** Button names in the handheld's own lettering, which is also how SDL's codes come out of the daemon. */
object ButtonNames {
    private val names = mapOf(
        304 to "A",
        305 to "B",
        307 to "X",
        308 to "Y",
        310 to "L1",
        ComboCodes.R1 to "R1",
        312 to "L2",
        313 to "R2",
        ComboCodes.SELECT to "Select",
        ComboCodes.START to "Start",
        ComboCodes.HOME to "Home",
        ComboCodes.THUMBL to "L3",
        ComboCodes.THUMBR to "R3",
        544 to "D-pad up",
        545 to "D-pad down",
        546 to "D-pad left",
        547 to "D-pad right",
        167 to "Share/Capture",
        708 to "R4",
        709 to "R5",
        710 to "L4",
        711 to "L5",
        712 to "Touchpad press",
    ) + SideButton.entries.associate { it.code to it.name }

    fun label(code: Int): String = names[ComboCodes.canonical(code)] ?: "Button $code"
}

fun ComboTrigger.describe(): String = codes.joinToString(" + ", transform = ButtonNames::label)
