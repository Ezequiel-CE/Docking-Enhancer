package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.GamepadRole

/**
 * What a role should act as: another role, or for a stick role one half of it (1 or -1, evdev
 * sense: right/down positive). Direction 0 means the whole role.
 */
data class RoleTarget(val role: GamepadRole, val direction: Int = 0)

/**
 * The user's preferences, between standard roles. Never mentions a raw code, so a remap survives a
 * new profile, a database update and the firmware republishing the pad.
 */
data class Remaps(val map: Map<GamepadRole, RoleTarget> = emptyMap()) {
    val isEmpty: Boolean get() = map.isEmpty()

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
