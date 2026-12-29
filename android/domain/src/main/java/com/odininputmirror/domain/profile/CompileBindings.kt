package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.Binding
import com.odininputmirror.domain.model.ControlKind
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingSlot

/**
 * The daemon's binding table for a profile, the user's remaps and the pad's extra buttons, on this
 * target's slots.
 *
 * Recomputed on every push and never stored: a derived table saved to disk is exactly what went stale
 * in the old seeding. A binding whose source already is its target is left out, so an identity
 * profile with no remaps compiles to nothing and the daemon forwards everything untouched. Except on
 * an axis something else drives too: forwarded raw, the resting stick's noise would go on writing over
 * a D-pad held as that stick. In the table, the daemon combines the two.
 */
fun compileBindings(
    sources: Map<GamepadRole, ControlRef>,
    slots: List<MappingSlot>,
    remaps: Remaps,
    extras: Extras = Extras(),
): ControllerMapping {
    val bindings = mutableListOf<Binding>()
    val assigned = extras.assigned.mapKeys { (code, _) -> ControlRef.button(code) }
    for ((source, use) in assigned) {
        when (use) {
            is RoleTarget -> bindings += landing(source, use, slots)
            is SideButton -> bindings += Binding(source, ControlRef.button(use.code))
            is Shortcut -> Unit
        }
    }
    for ((role, source) in sources) {
        // Mapped as another button before it was given something to do: the assignment wins.
        if (source in assigned) continue
        val wanted = remaps.map[role] ?: RoleTarget(role)
        // A remap onto a role this target lacks lands nowhere; the role keeps its own place instead.
        val targets = landing(source, wanted, slots).ifEmpty { landing(source, RoleTarget(role), slots) }
        bindings += targets
    }
    val moved = bindings.filter { it.source != it.target }
    val sharedAxes = moved.filter { it.target.kind != ControlKind.BUTTON }.map { it.target.code }.toSet()
    return ControllerMapping(
        bindings.filter { it.source != it.target || (it.target.kind != ControlKind.BUTTON && it.target.code in sharedAxes) },
        shortcuts = extras.assigned.mapNotNull { (code, use) -> (use as? Shortcut)?.let { code to it } }.toMap(),
    )
}

/**
 * The sources an identity profile stands for: every slot's own target. Lets remaps work on a pad
 * that needs no translation, and compiles to nothing on its own.
 */
fun identitySources(slots: List<MappingSlot>): Map<GamepadRole, ControlRef> {
    val sources = mutableMapOf<GamepadRole, ControlRef>()
    for (slot in slots) {
        sources[slot.role] = if (slot.role.isStick) ControlRef.axis(slot.target.code) else slot.target
    }
    return sources
}

private fun landing(source: ControlRef, wanted: RoleTarget, slots: List<MappingSlot>): List<Binding> {
    val candidates = slots.filter { it.role == wanted.role }
    if (candidates.isEmpty()) return emptyList()
    if (!wanted.role.isStick) {
        return listOf(Binding(asHalf(source), candidates.first().target))
    }
    if (wanted.direction != 0) {
        val slot = candidates.firstOrNull { it.roleDirection == wanted.direction } ?: return emptyList()
        return listOf(Binding(asHalf(source), slot.target))
    }
    // A whole stick role: a whole source axis splits into its two halves, oriented by the source's
    // direction; anything else drives the positive half, full deflection one way.
    if (source.kind == ControlKind.AXIS) {
        return candidates.map { slot ->
            Binding(ControlRef.half(source.code, source.direction * slot.roleDirection), slot.target)
        }
    }
    val positive = candidates.firstOrNull { it.roleDirection > 0 } ?: return emptyList()
    return listOf(Binding(source, positive.target))
}

// A whole axis landing on a single slot drives it with the half its orientation points to.
private fun asHalf(source: ControlRef): ControlRef =
    if (source.kind == ControlKind.AXIS) ControlRef.half(source.code, source.direction) else source
