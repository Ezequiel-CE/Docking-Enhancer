package com.odininputmirror.domain.profile

/** A profile the user made or imported, and the layout of the node it was written against. */
data class UserProfile(val mapping: SdlMapping, val fingerprint: Layout)

/** Where the profile in force came from, which is what the controller card tells the user. */
sealed interface ProfileSource {
    /** The node the daemon reads already speaks the internal pad's layout. */
    data object Firmware : ProfileSource

    data object User : ProfileSource

    data class Database(val name: String) : ProfileSource

    /** The user has profiles for this pad, but none for the layout it shows now. */
    data object StaleUser : ProfileSource

    /** The database knows the pad, but the node the daemon reads is not the layout it describes. */
    data object UnrecognisedLayout : ProfileSource

    data object Unknown : ProfileSource

    /** SDL reads the pad and the daemon writes SDL's standard layout ([SDL_LAYOUT]). */
    data object Sdl : ProfileSource
}

/**
 * The profile in force. [mapping] null means identity: forward as the pad reports. [layout] is what
 * [mapping] must be resolved over — always the node the daemon reads.
 */
data class ResolvedProfile(val source: ProfileSource, val mapping: SdlMapping?, val layout: Layout?)

/**
 * Pick the profile for one push, never applying one to a layout it was not written for.
 *
 * @param read capabilities of the node the daemon reads (the twin, when the firmware made one)
 * @param real capabilities of the real pad, which database entries are indexed against; null if
 *   unreadable, in which case no database entry is trusted
 * @param target capabilities of the internal pad
 * @param database the database entry (name, mapping) for this pad; only called when needed
 */
fun resolveGamepadProfile(
    read: Layout,
    real: Layout?,
    target: Layout,
    users: List<UserProfile>,
    database: () -> Pair<String, SdlMapping>?,
): ResolvedProfile {
    // A twin carrying the internal pad's exact bits has been translated by the firmware already.
    // Checked first: any profile on top of it would translate a second time.
    if (read == target) return ResolvedProfile(ProfileSource.Firmware, null, null)

    users.firstOrNull { it.fingerprint == read }?.let {
        return ResolvedProfile(ProfileSource.User, it.mapping, read)
    }
    // A user profile for another layout (the same pad over its other connection, or before the
    // firmware republished it) does not shut the database out: if an entry fits this layout, use it.
    // "Map again" is only worth saying when nothing else applies.
    val hit = database()
    if (hit != null && real != null && read == real) return ResolvedProfile(ProfileSource.Database(hit.first), hit.second, read)
    if (users.isNotEmpty()) return ResolvedProfile(ProfileSource.StaleUser, null, null)
    if (hit == null) return ResolvedProfile(ProfileSource.Unknown, null, null)
    return ResolvedProfile(ProfileSource.UnrecognisedLayout, null, null)
}

/** The controller card's line for where the profile in force came from (spec §4). */
fun describeProfileSource(source: ProfileSource): String = when (source) {
    ProfileSource.Firmware -> "Translated by the console"
    ProfileSource.User -> "Your profile"
    is ProfileSource.Database -> "Database: ${source.name}"
    ProfileSource.StaleUser -> "Your profile was made for another layout — map again"
    ProfileSource.UnrecognisedLayout -> "Unrecognised layout — map it"
    ProfileSource.Unknown -> "Unknown controller — map it"
    ProfileSource.Sdl -> "Uses SDL's layout. Change a button to override it."
}

/**
 * Whether the card should say the user changed this pad: a profile of theirs in force, a remap, or an
 * extra button with something to do.
 * A saved profile that resolution set aside here is not what the pad is doing, so it does not count.
 */
fun isCustomized(source: ProfileSource?, remaps: Remaps, extras: Extras = Extras()): Boolean =
    source == ProfileSource.User || !remaps.isEmpty || extras.assigned.isNotEmpty()

/**
 * Whether a profile made now could ever apply. Not on a node the firmware already translates:
 * resolution skips every profile there, so the only lever left is remaps.
 */
fun acceptsProfiles(source: ProfileSource?): Boolean = source != ProfileSource.Firmware
