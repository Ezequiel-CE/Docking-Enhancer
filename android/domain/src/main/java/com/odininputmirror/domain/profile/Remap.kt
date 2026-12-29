package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingSlot

/**
 * What a role should act as: another role, or for a stick role one half of it (1 or -1, evdev
 * sense: right/down positive). Direction 0 means the whole role.
 */
data class RoleTarget(val role: GamepadRole, val direction: Int = 0) : ExtraUse

/**
 * The user's preferences, between standard roles. Never mentions a raw code, so a remap survives a
 * new profile, a database update and the firmware republishing the pad.
 */
data class Remaps(val map: Map<GamepadRole, RoleTarget> = emptyMap()) {
    val isEmpty: Boolean get() = map.isEmpty()

    /** What [role] acts as: its remap, or itself. */
    fun targetOf(role: GamepadRole): RoleTarget = map[role] ?: RoleTarget(role)

    /** These remaps with [role] acting as [target]; acting as itself means no remap at all. */
    fun with(role: GamepadRole, target: RoleTarget): Remaps =
        if (target == RoleTarget(role)) Remaps(map - role) else Remaps(map + (role to target))

    /** The labels are traded as [swapFaceButtons] does, whatever the other buttons do. */
    val facesSwapped: Boolean get() = swapFaceButtons().map.all { (role, target) -> map[role] == target }

    /** These with the face buttons traded, or acting as themselves again; the others stay as they are. */
    fun withFacesSwapped(swapped: Boolean): Remaps {
        val faces = swapFaceButtons().map
        return Remaps(map - faces.keys + if (swapped) faces else emptyMap())
    }

    companion object {
        /** Nintendo-style labels: A and B trade places, as do X and Y. */
        fun swapFaceButtons() = Remaps(
            mapOf(
                GamepadRole.A to RoleTarget(GamepadRole.B),
                GamepadRole.B to RoleTarget(GamepadRole.A),
                GamepadRole.X to RoleTarget(GamepadRole.Y),
                GamepadRole.Y to RoleTarget(GamepadRole.X),
            ),
        )

        /** The d-pad pushes the left stick to its ends. */
        fun dpadAsLeftStick() = Remaps(
            mapOf(
                GamepadRole.DPUP to RoleTarget(GamepadRole.LEFTY, -1),
                GamepadRole.DPDOWN to RoleTarget(GamepadRole.LEFTY, 1),
                GamepadRole.DPLEFT to RoleTarget(GamepadRole.LEFTX, -1),
                GamepadRole.DPRIGHT to RoleTarget(GamepadRole.LEFTX, 1),
            ),
        )
    }
}

/** The roles the remap screen lists as rows: every button-like role this target has. */
fun remapRows(slots: List<MappingSlot>): List<GamepadRole> =
    slots.map { it.role }.filter { !it.isStick }.distinct()

/** What a row can be set to act as: every button-like role, and each half of each stick. */
fun remapChoices(slots: List<MappingSlot>): List<RoleTarget> = slots.map { slot ->
    if (slot.role.isStick) RoleTarget(slot.role, slot.roleDirection) else RoleTarget(slot.role)
}.distinct()

/** How a choice reads on screen. */
fun describeChoice(target: RoleTarget): String {
    if (!target.role.isStick || target.direction == 0) return roleLabel(target.role)
    val stick = if (target.role == GamepadRole.LEFTX || target.role == GamepadRole.LEFTY) "Left stick" else "Right stick"
    val horizontal = target.role == GamepadRole.LEFTX || target.role == GamepadRole.RIGHTX
    val way = when {
        horizontal && target.direction < 0 -> "left"
        horizontal -> "right"
        target.direction < 0 -> "up"
        else -> "down"
    }
    return "$stick $way"
}

/**
 * A mapping made on a pad the console already translates, turned into remaps.
 *
 * There a profile can never apply (the pad already arrives in the handheld's layout), so the only
 * thing a press can mean is "the control that arrives as this role should act as the one asked for".
 * Sticks are left out: they swap with presets. Roles not pressed keep whatever remap they had.
 */
fun remapsFromMapping(mapping: SdlMapping, read: Layout, slots: List<MappingSlot>, current: Remaps): Remaps {
    val arrivesAs = slots.filter { !it.role.isStick }.associate { it.target to it.role }
    var result = current
    for ((wanted, ref) in mapping.resolve(read)) {
        if (wanted.isStick) continue
        val pressed = arrivesAs[ref] ?: continue
        result = result.with(pressed, RoleTarget(wanted))
    }
    return result
}
