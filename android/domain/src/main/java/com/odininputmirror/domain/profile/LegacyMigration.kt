package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.ControlKind
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingSlot

/** What an old binding-table mapping became. [lost] counts bindings the new model could not express. */
data class Migrated(val profile: UserProfile?, val remaps: Remaps, val lost: Int)

/**
 * Carry a mapping saved by the old editor into the new model, once.
 *
 * A seeded mapping was only ever a copy of the database, which is now consulted live: dropped (null).
 * Otherwise the old table is read as what it most likely was. On a node that already speaks the
 * internal pad's layout nothing needed fixing, so each binding was a preference and becomes a remap.
 * Anywhere else it was a hardware fix and becomes a user profile over the node the daemon reads. A
 * stick survives only as both halves of one axis; anything else inexpressible is counted, not guessed.
 */
fun migrateLegacy(
    old: ControllerMapping,
    seeded: Boolean,
    slots: List<MappingSlot>,
    read: Layout,
    target: Layout,
): Migrated? {
    if (seeded || old.isEmpty) return null
    val slotByTarget = slots.associateBy { it.target }
    return if (read == target) asRemaps(old, slots, slotByTarget) else asProfile(old, slotByTarget, read)
}

private fun asRemaps(old: ControllerMapping, slots: List<MappingSlot>, slotByTarget: Map<ControlRef, MappingSlot>): Migrated {
    val roleBySource = identitySources(slots).entries.associate { (role, ref) -> ref to role }
    val remaps = mutableMapOf<GamepadRole, RoleTarget>()
    var lost = 0
    for (binding in old.bindings) {
        val slot = slotByTarget[binding.target]
        val role = roleBySource[binding.source]
        if (slot == null || role == null) { lost++; continue }
        val target = RoleTarget(slot.role, slot.roleDirection)
        if (target != RoleTarget(role)) remaps[role] = target
    }
    return Migrated(null, Remaps(remaps), lost)
}

private fun asProfile(old: ControllerMapping, slotByTarget: Map<ControlRef, MappingSlot>, read: Layout): Migrated {
    val entries = mutableMapOf<GamepadRole, SdlSource>()
    var lost = 0
    val stickHalves = mutableMapOf<GamepadRole, MutableMap<Int, ControlRef>>()
    for (binding in old.bindings) {
        val slot = slotByTarget[binding.target]
        if (slot == null) { lost++; continue }
        if (slot.role.isStick) {
            stickHalves.getOrPut(slot.role) { mutableMapOf() }[slot.roleDirection] = binding.source
            continue
        }
        val source = toSdl(binding.source, read)
        if (source == null) lost++ else entries[slot.role] = source
    }
    for ((role, halves) in stickHalves) {
        val positive = halves[1]
        val negative = halves[-1]
        val axis = if (
            positive != null && negative != null &&
            positive.kind == ControlKind.HALF_AXIS && negative.kind == ControlKind.HALF_AXIS &&
            positive.code == negative.code && positive.direction == -negative.direction
        ) {
            SdlJoystickIndex.axisIndexOf(positive.code, read.axes)?.let { SdlSource.Axis(it, inverted = positive.direction < 0) }
        } else {
            null
        }
        if (axis == null) lost += halves.size else entries[role] = axis
    }
    val profile = if (entries.isEmpty()) null else UserProfile(SdlMapping(entries), read)
    return Migrated(profile, Remaps(), lost)
}

private fun toSdl(source: ControlRef, read: Layout): SdlSource? = when (source.kind) {
    ControlKind.BUTTON -> SdlJoystickIndex.buttonIndexOf(source.code, read.keys)?.let { SdlSource.Button(it) }
    ControlKind.AXIS -> SdlJoystickIndex.axisIndexOf(source.code, read.axes)
        ?.let { SdlSource.Axis(it, inverted = source.direction < 0) }
    ControlKind.HALF_AXIS -> if (source.code in ABS_HAT0X..ABS_HAT3Y) {
        hatSource(source)
    } else {
        SdlJoystickIndex.axisIndexOf(source.code, read.axes)?.let { SdlSource.Axis(it, half = source.direction) }
    }
}

// SDL hat masks: 1 up, 2 right, 4 down, 8 left; evdev counts hat Y downward.
private fun hatSource(source: ControlRef): SdlSource {
    val offset = source.code - ABS_HAT0X
    val hat = offset / 2
    val isY = offset % 2 == 1
    val mask = when {
        isY && source.direction < 0 -> 1
        isY -> 4
        source.direction < 0 -> 8
        else -> 2
    }
    return SdlSource.Hat(hat, mask)
}

private const val ABS_HAT0X = 0x10
private const val ABS_HAT3Y = 0x17
