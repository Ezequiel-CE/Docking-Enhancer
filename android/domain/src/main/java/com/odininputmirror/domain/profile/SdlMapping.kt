package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.GamepadRole

/**
 * The capability sets of one input node: which key and axis codes it declares.
 *
 * SDL indices (`b3`, `a2`) only mean something counted over exactly such a set, so this doubles as a
 * profile's fingerprint: the layout it was written against, and the only one it may be applied to.
 */
data class Layout(val keys: Set<Int>, val axes: Set<Int>)

/** One control as an SDL mapping value names it: an index into the pad's own numbering. */
sealed interface SdlSource {
    /** `bN`: the Nth declared button in SDL's walk. */
    data class Button(val index: Int) : SdlSource

    /** `hH.M`: one direction of hat H; mask 1 up, 2 right, 4 down, 8 left. */
    data class Hat(val hat: Int, val mask: Int) : SdlSource

    /** `aN`, `+aN`/`-aN` (one half), `aN~` (inverted). */
    data class Axis(val index: Int, val half: Int = 0, val inverted: Boolean = false) : SdlSource
}

/** The buttons past a standard pad's that a database line can name. */
enum class ExtraRole(val sdlName: String, val label: String) {
    MISC1("misc1", "Share/Capture"),
    PADDLE1("paddle1", "Right paddle 1"),
    PADDLE2("paddle2", "Left paddle 1"),
    PADDLE3("paddle3", "Right paddle 2"),
    PADDLE4("paddle4", "Left paddle 2"),
    TOUCHPAD("touchpad", "Touchpad"),
    ;

    companion object {
        fun fromSdl(name: String): ExtraRole? = entries.firstOrNull { it.sdlName == name }
    }
}

/**
 * A pad described in GameControllerDB terms: which of its controls plays each standard role.
 *
 * Holds only the roles this app has slots for; everything else a database line carries (`guide`,
 * `platform`, `crc`, `hint`, output modifiers) is dropped on parsing, because nothing could use it.
 */
data class SdlMapping(
    val entries: Map<GamepadRole, SdlSource>,
    /** The pad's extra buttons. The database's to say: a profile of the user's never has them. */
    val extras: Map<ExtraRole, SdlSource.Button> = emptyMap(),
) {

    /** The mapping fields alone, in role order: `a:b0,b:b1,…`. */
    fun format(): String = GamepadRole.entries
        .mapNotNull { role -> entries[role]?.let { "${role.sdlName}:${formatSource(it)}" } }
        .joinToString(",")

    /**
     * The controls this mapping names on a node with [layout], as raw evdev references.
     *
     * Same rules the database seeding always used: a stick role's axis is a whole axis (inverted by
     * `~`); any other role's axis is its positive half unless `+`/`-` names one, because a
     * button-like role driven by an axis is a trigger, and triggers rest at their minimum. An index
     * past what the layout declares drops that role: a partial profile beats a wrong guess.
     */
    fun resolve(layout: Layout): Map<GamepadRole, ControlRef> {
        val buttons = SdlJoystickIndex.buttonCodes(layout.keys)
        val axes = SdlJoystickIndex.axisCodes(layout.axes)
        val resolved = mutableMapOf<GamepadRole, ControlRef>()
        for ((role, source) in entries) {
            val ref = when (source) {
                is SdlSource.Button -> buttons.getOrNull(source.index)?.let { ControlRef.button(it) }
                is SdlSource.Hat -> hatHalf(source)
                is SdlSource.Axis -> axes.getOrNull(source.index)?.let { code ->
                    when {
                        source.half != 0 -> ControlRef.half(code, source.half)
                        role.isStick -> ControlRef.axis(code, if (source.inverted) -1 else 1)
                        else -> ControlRef.half(code, if (source.inverted) -1 else 1)
                    }
                }
            }
            if (ref != null) resolved[role] = ref
        }
        return resolved
    }

    companion object {
        /** Parse the fields of a mapping (no GUID or name). Unknown or malformed fields are skipped. */
        fun parseFields(fields: List<String>): SdlMapping {
            val entries = mutableMapOf<GamepadRole, SdlSource>()
            val extras = mutableMapOf<ExtraRole, SdlSource.Button>()
            for (field in fields) {
                val at = field.indexOf(':')
                if (at <= 0) continue
                val name = field.take(at).trim()
                val source = parseSource(field.substring(at + 1).trim()) ?: continue
                GamepadRole.fromSdl(name)?.let { entries[it] = source }
                if (source is SdlSource.Button) ExtraRole.fromSdl(name)?.let { extras[it] = source }
            }
            return SdlMapping(entries, extras)
        }

        private fun parseSource(spec: String): SdlSource? {
            var body = spec
            var half = 0
            if (body.startsWith("+")) { half = 1; body = body.drop(1) }
            else if (body.startsWith("-")) { half = -1; body = body.drop(1) }
            var inverted = false
            if (body.endsWith("~")) { inverted = true; body = body.dropLast(1) }
            return when {
                body.startsWith("b") -> body.drop(1).toIntOrNull()?.takeIf { it >= 0 }?.let { SdlSource.Button(it) }
                body.startsWith("h") -> {
                    val parts = body.drop(1).split('.')
                    val hat = parts.getOrNull(0)?.toIntOrNull()
                    val mask = parts.getOrNull(1)?.toIntOrNull()
                    if (parts.size == 2 && hat != null && hat >= 0 && mask in HAT_MASKS) SdlSource.Hat(hat, mask!!) else null
                }
                body.startsWith("a") -> body.drop(1).toIntOrNull()?.takeIf { it >= 0 }
                    ?.let { SdlSource.Axis(it, half, inverted) }
                else -> null
            }
        }

        private fun formatSource(source: SdlSource): String = when (source) {
            is SdlSource.Button -> "b${source.index}"
            is SdlSource.Hat -> "h${source.hat}.${source.mask}"
            is SdlSource.Axis -> buildString {
                if (source.half > 0) append('+')
                if (source.half < 0) append('-')
                append("a${source.index}")
                if (source.inverted) append('~')
            }
        }

        // evdev counts hat Y downward, so up is the negative half of the hat's Y axis.
        private fun hatHalf(source: SdlSource.Hat): ControlRef? {
            val x = ABS_HAT0X + source.hat * 2
            if (x + 1 > ABS_HAT3Y) return null
            return when (source.mask) {
                1 -> ControlRef.half(x + 1, -1)
                4 -> ControlRef.half(x + 1, 1)
                8 -> ControlRef.half(x, -1)
                2 -> ControlRef.half(x, 1)
                else -> null
            }
        }

        private val HAT_MASKS = setOf(1, 2, 4, 8)
        private const val ABS_HAT0X = 0x10
        private const val ABS_HAT3Y = 0x17
    }
}
