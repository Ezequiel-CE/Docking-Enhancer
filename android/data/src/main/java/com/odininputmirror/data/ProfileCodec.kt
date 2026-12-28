package com.odininputmirror.data

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.profile.ExtraUse
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SdlMapping
import com.odininputmirror.domain.profile.Shortcut
import com.odininputmirror.domain.profile.SideButton
import com.odininputmirror.domain.profile.UserProfile

/** Everything stored for one controller: its user profiles, one per layout, and its remaps. */
internal data class ProfileRecord(
    val users: List<UserProfile> = emptyList(),
    val remaps: Remaps = Remaps(),
    /** Old bindings migration could not carry over; any new work by the user clears it. */
    val lost: Int = 0,
    val extras: Extras = Extras(),
) {
    /** This record with [profile] in place of any profile for the same layout. */
    fun withUser(profile: UserProfile) =
        copy(users = users.filter { it.fingerprint != profile.fingerprint } + profile, lost = 0)

    fun withRemaps(remaps: Remaps) = copy(remaps = remaps, lost = 0)
}

/**
 * A plain-text form of [ProfileRecord], one fact per line, tab-separated:
 *
 * ```
 * v1
 * user	a:b1,b:b0	130,131	0,1,10,11
 * remap	a	b	0
 * lost	2
 * extra	2c4	a	0
 * extra	a7	-	0
 * extra	2c6	=L4	0
 * extra	2c8	!HOME	0
 * confirmed	2c4,2c6
 * hidden	2c5
 * ```
 *
 * Codes in hex; an extra button with "-" does nothing, with "=" it is a side button and with "!" it runs
 * a shortcut. Anything unreadable decodes to an empty record rather than failing: a
 * corrupt entry costs the user their customisation, never the mirror.
 */
internal object ProfileCodec {
    private const val HEADER = "v1"
    private const val NOTHING = "-"
    private const val KEY_MAX = 0x2ff

    fun encode(record: ProfileRecord): String = buildList {
        add(HEADER)
        record.users.forEach { user ->
            add(listOf("user", user.mapping.format(), hex(user.fingerprint.keys), hex(user.fingerprint.axes)).joinToString("\t"))
        }
        record.remaps.map.forEach { (role, to) ->
            add(listOf("remap", role.sdlName, to.role.sdlName, to.direction.toString()).joinToString("\t"))
        }
        record.extras.map.forEach { (code, to) ->
            val direction = (to as? RoleTarget)?.direction ?: 0
            add(listOf("extra", code.toString(16), nameOf(to), direction.toString()).joinToString("\t"))
        }
        if (record.extras.confirmed.isNotEmpty()) add("confirmed\t${hex(record.extras.confirmed)}")
        if (record.extras.hidden.isNotEmpty()) add("hidden\t${hex(record.extras.hidden)}")
        if (record.lost > 0) add("lost\t${record.lost}")
    }.joinToString("\n")

    fun decode(text: String?): ProfileRecord {
        val lines = text?.lines() ?: return ProfileRecord()
        if (lines.firstOrNull() != HEADER) return ProfileRecord()
        val users = mutableListOf<UserProfile>()
        val remaps = mutableMapOf<GamepadRole, RoleTarget>()
        val extras = mutableMapOf<Int, ExtraUse?>()
        var confirmed = emptySet<Int>()
        var hidden = emptySet<Int>()
        var lost = 0
        for (line in lines.drop(1)) {
            val parts = line.split('\t')
            when (parts.firstOrNull()) {
                "user" -> if (parts.size == 4) {
                    val keys = codes(parts[2]) ?: continue
                    val axes = codes(parts[3]) ?: continue
                    users += UserProfile(SdlMapping.parseFields(parts[1].split(',')), Layout(keys, axes))
                }
                "remap" -> if (parts.size == 4) {
                    val from = GamepadRole.fromSdl(parts[1]) ?: continue
                    val to = GamepadRole.fromSdl(parts[2]) ?: continue
                    val direction = parts[3].toIntOrNull()?.coerceIn(-1, 1) ?: continue
                    remaps[from] = RoleTarget(to, direction)
                }
                "extra" -> if (parts.size == 4) {
                    val code = parts[1].toIntOrNull(16)?.takeIf { it in 1..KEY_MAX } ?: continue
                    val direction = parts[3].toIntOrNull()?.coerceIn(-1, 1) ?: continue
                    extras[code] = if (parts[2] == NOTHING) null else useOf(parts[2], direction) ?: continue
                }
                "confirmed" -> if (parts.size == 2) confirmed = buttons(parts[1])
                "hidden" -> if (parts.size == 2) hidden = buttons(parts[1])
                "lost" -> if (parts.size == 2) lost = parts[1].toIntOrNull()?.coerceAtLeast(0) ?: 0
            }
        }
        return ProfileRecord(users, Remaps(remaps), lost, Extras(extras, confirmed, hidden))
    }

    private fun nameOf(use: ExtraUse?): String = when (use) {
        null -> NOTHING
        is RoleTarget -> use.role.sdlName
        is SideButton -> "=${use.name}"
        is Shortcut -> "!${use.name}"
    }

    private fun useOf(name: String, direction: Int): ExtraUse? = when (name.firstOrNull()) {
        '=' -> SideButton.entries.firstOrNull { it.name == name.drop(1) }
        '!' -> Shortcut.entries.firstOrNull { it.name == name.drop(1) }
        else -> GamepadRole.fromSdl(name)?.let { RoleTarget(it, direction) }
    }

    private fun buttons(text: String): Set<Int> = codes(text).orEmpty().filter { it in 1..KEY_MAX }.toSet()

    private fun hex(codes: Set<Int>) = codes.sorted().joinToString(",") { it.toString(16) }

    private fun codes(text: String): Set<Int>? =
        if (text.isEmpty()) emptySet() else text.split(',').map { it.toIntOrNull(16) ?: return null }.toSet()
}
