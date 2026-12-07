package com.odininputmirror.data

import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SdlMapping
import com.odininputmirror.domain.profile.UserProfile

/** A named set of bindings the user keeps for one controller ("GameCube", "Wii"…). */
internal data class SavedProfile(
    val name: String,
    val users: List<UserProfile> = emptyList(),
    val remaps: Remaps = Remaps(),
)

/**
 * Everything stored for one controller: what is in force (its user profiles, one per layout, and
 * its remaps), and the named profiles the user saved. While one of those is [active], every change
 * to what is in force is kept in it too, so a profile is edited simply by using it.
 */
internal data class ProfileRecord(
    val users: List<UserProfile> = emptyList(),
    val remaps: Remaps = Remaps(),
    /** Old bindings migration could not carry over; any new work by the user clears it. */
    val lost: Int = 0,
    val saved: List<SavedProfile> = emptyList(),
    /** The saved profile in force; null is Default, the controller as the console detects it. */
    val active: String? = null,
) {
    /** This record with [profile] in place of any profile for the same layout. */
    fun withUser(profile: UserProfile) =
        copy(users = users.filter { it.fingerprint != profile.fingerprint } + profile, lost = 0).synced()

    fun withoutUsers() = copy(users = emptyList(), lost = 0).synced()

    fun withRemaps(remaps: Remaps) = copy(remaps = remaps, lost = 0).synced()

    /** Keep what is in force as [name], replacing any profile of that name, and make it the active one. */
    fun saveAs(name: String) =
        copy(saved = saved.filter { it.name != name } + SavedProfile(name, users, remaps), active = name)

    /** Put the profile called [name] in force; null goes back to Default. An unknown name changes nothing. */
    fun use(name: String?): ProfileRecord {
        if (name == null) return copy(users = emptyList(), remaps = Remaps(), lost = 0, active = null)
        val profile = saved.firstOrNull { it.name == name } ?: return this
        return copy(users = profile.users, remaps = profile.remaps, lost = 0, active = name)
    }

    /** Forget the profile called [name]; forgetting the one in force goes back to Default. */
    fun delete(name: String): ProfileRecord {
        val rest = copy(saved = saved.filter { it.name != name })
        return if (active == name) rest.use(null) else rest
    }

    private fun synced(): ProfileRecord {
        val name = active ?: return this
        return copy(saved = saved.map { if (it.name == name) it.copy(users = users, remaps = remaps) else it })
    }
}

/**
 * A plain-text form of [ProfileRecord], one fact per line, tab-separated:
 *
 * ```
 * v1
 * user	a:b1,b:b0	130,131	0,1,10,11
 * remap	a	b	0
 * lost	2
 * saved	GameCube
 * saved-remap	a	b	0
 * active	GameCube
 * ```
 *
 * A `saved` line starts a saved profile; the `saved-user` and `saved-remap` lines after it are its own.
 *
 * Capability codes in hex. Anything unreadable decodes to an empty record rather than failing: a
 * corrupt entry costs the user their customisation, never the mirror.
 */
internal object ProfileCodec {
    private const val HEADER = "v1"

    fun encode(record: ProfileRecord): String = buildList {
        add(HEADER)
        addAll(bindingLines("", record.users, record.remaps))
        if (record.lost > 0) add("lost\t${record.lost}")
        record.saved.forEach { profile ->
            add("saved\t${profile.name}")
            addAll(bindingLines("saved-", profile.users, profile.remaps))
        }
        record.active?.let { add("active\t$it") }
    }.joinToString("\n")

    private fun bindingLines(prefix: String, users: List<UserProfile>, remaps: Remaps): List<String> = buildList {
        users.forEach { user ->
            add(listOf("${prefix}user", user.mapping.format(), hex(user.fingerprint.keys), hex(user.fingerprint.axes)).joinToString("\t"))
        }
        remaps.map.forEach { (role, to) ->
            add(listOf("${prefix}remap", role.sdlName, to.role.sdlName, to.direction.toString()).joinToString("\t"))
        }
    }

    fun decode(text: String?): ProfileRecord {
        val lines = text?.lines() ?: return ProfileRecord()
        if (lines.firstOrNull() != HEADER) return ProfileRecord()
        val users = mutableListOf<UserProfile>()
        val remaps = mutableMapOf<GamepadRole, RoleTarget>()
        var lost = 0
        val saved = mutableListOf<SavedProfile>()
        var savedUsers = mutableListOf<UserProfile>()
        var savedRemaps = mutableMapOf<GamepadRole, RoleTarget>()
        var savedName: String? = null
        var active: String? = null
        fun closeSaved() {
            val name = savedName ?: return
            saved += SavedProfile(name, savedUsers, Remaps(savedRemaps))
            savedUsers = mutableListOf()
            savedRemaps = mutableMapOf()
            savedName = null
        }
        for (line in lines.drop(1)) {
            val parts = line.split('\t')
            when (parts.firstOrNull()) {
                "user" -> parseUser(parts)?.let { users += it }
                "remap" -> parseRemap(parts)?.let { remaps += it }
                "lost" -> if (parts.size == 2) lost = parts[1].toIntOrNull()?.coerceAtLeast(0) ?: 0
                "saved" -> if (parts.size == 2) {
                    closeSaved()
                    savedName = parts[1]
                }
                "saved-user" -> if (savedName != null) parseUser(parts)?.let { savedUsers += it }
                "saved-remap" -> if (savedName != null) parseRemap(parts)?.let { savedRemaps += it }
                "active" -> if (parts.size == 2) active = parts[1]
            }
        }
        closeSaved()
        return ProfileRecord(users, Remaps(remaps), lost, saved, active?.takeIf { name -> saved.any { it.name == name } })
    }

    private fun parseUser(parts: List<String>): UserProfile? {
        if (parts.size != 4) return null
        val keys = codes(parts[2]) ?: return null
        val axes = codes(parts[3]) ?: return null
        return UserProfile(SdlMapping.parseFields(parts[1].split(',')), Layout(keys, axes))
    }

    private fun parseRemap(parts: List<String>): Pair<GamepadRole, RoleTarget>? {
        if (parts.size != 4) return null
        val from = GamepadRole.fromSdl(parts[1]) ?: return null
        val to = GamepadRole.fromSdl(parts[2]) ?: return null
        val direction = parts[3].toIntOrNull()?.coerceIn(-1, 1) ?: return null
        return from to RoleTarget(to, direction)
    }

    private fun hex(codes: Set<Int>) = codes.sorted().joinToString(",") { it.toString(16) }

    private fun codes(text: String): Set<Int>? =
        if (text.isEmpty()) emptySet() else text.split(',').map { it.toIntOrNull(16) ?: return null }.toSet()
}
