package com.odininputmirror.data

import com.odininputmirror.domain.model.Binding
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.mappingSlots
import com.odininputmirror.domain.profile.ControllerIdentity
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.PadButtons
import com.odininputmirror.domain.profile.ProfileSource
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.SDL_LAYOUT
import com.odininputmirror.domain.profile.SDL_SOURCES
import com.odininputmirror.domain.profile.ResolvedProfile
import com.odininputmirror.domain.profile.SdlJoystickIndex
import com.odininputmirror.domain.profile.SdlMapping
import com.odininputmirror.domain.profile.compileBindings
import com.odininputmirror.domain.profile.identitySources
import com.odininputmirror.domain.profile.migrateLegacy
import com.odininputmirror.domain.profile.resolveGamepadProfile
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MappingRepository
import com.odininputmirror.domain.repository.ProfileRepository
import java.util.concurrent.ConcurrentHashMap

/**
 * The binding table for whichever controller is about to be mirrored, worked out fresh each push.
 *
 * Reads the live layouts, carries an old-editor mapping over once, picks the profile in force and
 * compiles it with the user's remaps. Nothing it computes is stored except what the user made, so a
 * database refresh, a new firmware twin or a different bus is picked up by the next push.
 */
internal class ControllerProfiles(
    private val databaseLines: () -> Sequence<String>,
    private val devices: InputDeviceRepository,
    private val profiles: ProfileRepository,
    private val legacy: MappingRepository,
    private val warn: (String) -> Unit = {},
) {
    // The bundled database cannot change while the app runs, so one lookup per pad is enough.
    private val databaseHits = ConcurrentHashMap<ControllerIdentity, Pair<String, SdlMapping>>()
    private val databaseMisses: MutableSet<ControllerIdentity> = ConcurrentHashMap.newKeySet()

    // What the last push resolved for each pad, for the controller card and the wizard's prefill.
    private val lastResolved = ConcurrentHashMap<MappingKey, ResolvedProfile>()

    // And what each of its buttons is.
    private val lastButtons = ConcurrentHashMap<MappingKey, PadButtons>()

    /** What the last push knew of the buttons of [key]; null before any push. */
    fun lastButtons(key: MappingKey): PadButtons? = lastButtons[key]

    /** The profile source the last push used for [key]; null before any push could resolve one. */
    fun lastSource(key: MappingKey): ProfileSource? = lastResolved[key]?.source

    /** The whole profile the last push used for [key]. */
    fun lastProfile(key: MappingKey): ResolvedProfile? = lastResolved[key]

    /** [extrasKey] is the pad's own, for its extra buttons; without it they do nothing. */
    fun bindingsFor(key: MappingKey, sourcePath: String, extrasKey: MappingKey? = null): ControllerMapping {
        if (sourcePath.startsWith("sdl:")) return sdlBindings(key, extrasKey?.let(profiles::extras) ?: Extras())
        // Without either layout nothing can be resolved honestly: forward everything untouched, and
        // leave migration for a push that can see both.
        val target = devices.targetTraits() ?: return ControllerMapping()
        val read = devices.readNodeLayout(sourcePath) ?: return ControllerMapping()
        val targetLayout = Layout(target.keys, target.axes)
        val slots = mappingSlots(target)

        migrateIfNeeded(key, slots, read, targetLayout)

        val resolved = resolveGamepadProfile(
            read = read,
            real = devices.sourceTraits(key)?.let { Layout(it.keys, it.axes) },
            target = targetLayout,
            users = profiles.users(key),
            database = { database(key) },
        )
        lastResolved[key] = resolved

        val named = resolved.mapping?.resolve(resolved.layout ?: read).orEmpty()
        // Roles the profile does not name still get their own code as a source, so a remap reaches
        // them too — unless that code already plays another role in the profile.
        val claimed = named.values.toSet()
        val unnamed = identitySources(slots).filter { (role, ref) -> role !in named && ref !in claimed }
        val sources: Map<GamepadRole, ControlRef> = unnamed + named
        val buttons = withDatabaseExtras(PadButtons(sources), key, read)
        lastButtons[key] = buttons
        if (extrasKey == null) return compileBindings(sources, slots, profiles.remaps(key))
        val extras = profiles.extras(extrasKey)
        // The daemon knows the extra buttons of a pad SDL reads. Of this one it has to be told.
        return compileBindings(sources, slots, profiles.remaps(key), extras)
            .copy(silent = buttons.extras.keys + extras.map.keys + extras.hidden - extras.assigned.keys)
    }

    // The extra buttons the database names. Its numbers count over the real pad's own buttons, and what
    // arrives is what the node the daemon reads declares.
    private fun withDatabaseExtras(pad: PadButtons, key: MappingKey, read: Layout): PadButtons {
        val named = database(key)?.second?.extras.orEmpty()
        val real = devices.sourceTraits(key)
        if (named.isEmpty() || real == null) return pad
        val codes = SdlJoystickIndex.buttonCodes(real.keys)
        val extras = named.entries
            .mapNotNull { (role, source) -> codes.getOrNull(source.index)?.let { it to role.label } }
            // A button in use is no extra, whatever a line written for another layout says.
            .filter { (code, _) -> ControlRef.button(code) !in pad.sources.values }
        val (arriving, lost) = extras.partition { (code, _) -> code in read.keys }
        return pad.copy(extras = arriving.toMap(), lost = lost.isNotEmpty())
    }

    // An SDL pad needs no database: the daemon already lands every role on its standard code
    // (SDL_LAYOUT). A profile the user made against that layout replaces it; remaps go on top.
    private fun sdlBindings(key: MappingKey, extras: Extras): ControllerMapping {
        val target = devices.targetTraits() ?: return ControllerMapping()
        val slots = mappingSlots(target)
        noteMappingFromBeforeSdl(key)
        val user = profiles.users(key).firstOrNull { it.fingerprint == SDL_LAYOUT }
        val resolved = if (user != null) {
            ResolvedProfile(ProfileSource.User, user.mapping, SDL_LAYOUT)
        } else {
            ResolvedProfile(ProfileSource.Sdl, null, SDL_LAYOUT)
        }
        lastResolved[key] = resolved
        lastButtons[key] = PadButtons(SDL_SOURCES)
        val remaps = profiles.remaps(key)
        // Untouched, the daemon's own translation (and its axis layout bridge) does the whole job.
        if (user == null && remaps.isEmpty && extras.assigned.isEmpty()) return ControllerMapping()
        val named = user?.mapping?.resolve(SDL_LAYOUT) ?: emptyMap()
        val claimed = named.values.toSet()
        val sources = SDL_SOURCES.filter { (role, ref) -> role !in named && ref !in claimed } + named
        return compileBindings(sources, slots, remaps, extras)
    }

    /**
     * Record, once, how much this pad had mapped before SDL read it, for the card to say so.
     *
     * Those mappings are kept under the pad's vendor:product and name the codes of the kernel's layout.
     * Here they would press the wrong buttons, so they are not used; silently, the pad just seemed to
     * have forgotten them.
     */
    private fun noteMappingFromBeforeSdl(key: MappingKey) {
        if (profiles.isMigrated(key)) return
        val before = kernelKeyOf(key)
        val lost = if (before == null) {
            0
        } else {
            val old = if (legacy.isSeeded(before)) 0 else legacy.get(before).bindings.size
            old + profiles.users(before).sumOf { it.mapping.entries.size } + profiles.remaps(before).map.size
        }
        profiles.markMigrated(key, lost)
    }

    // The vendor and product inside an SDL key ("sdl:" and a GUID, each number low byte first).
    private fun kernelKeyOf(key: MappingKey): MappingKey? {
        val guid = key.value.removePrefix("sdl:")
        if (guid.length != 32) return null
        fun number(at: Int) = guid.substring(at + 2, at + 4) + guid.substring(at, at + 2)
        return MappingKey("${number(8)}:${number(16)}".lowercase())
    }

    // What the old seeder would have written for this pad: the database entry over the REAL pad.
    private fun databaseDefaultRows(key: MappingKey, slots: List<MappingSlot>): Set<Binding> {
        val mapping = database(key)?.second ?: return emptySet()
        val real = devices.sourceTraits(key)?.let { Layout(it.keys, it.axes) } ?: return emptySet()
        return compileBindings(mapping.resolve(real), slots, Remaps()).bindings.toSet()
    }

    private fun database(key: MappingKey): Pair<String, SdlMapping>? {
        val identity = devices.identity(key) ?: return null
        databaseHits[identity]?.let { return it }
        if (identity in databaseMisses) return null
        val entry = GameControllerDb(databaseLines()).lookup(identity)
        if (entry == null) {
            databaseMisses += identity
            return null
        }
        return (entry.name to entry.mapping).also { databaseHits[identity] = it }
    }

    private fun migrateIfNeeded(key: MappingKey, slots: List<MappingSlot>, read: Layout, target: Layout) {
        if (profiles.isMigrated(key)) return
        var old = legacy.get(key)
        if (read == target && !old.isEmpty) {
            // On a twin that already speaks the internal layout, the old table was most likely the
            // database default, seeded and then edited (which cleared the seeded mark). Its default
            // rows are the very double translation this redesign removes: drop them, and carry over
            // only what the user added on top.
            val defaults = databaseDefaultRows(key, slots)
            old = ControllerMapping(old.bindings.filterNot { it in defaults })
        }
        val migrated = migrateLegacy(old, legacy.isSeeded(key), slots, read, target)
        if (migrated != null) {
            migrated.profile?.let { profiles.saveUser(key, it) }
            if (!migrated.remaps.isEmpty) profiles.saveRemaps(key, migrated.remaps)
            if (migrated.lost > 0) warn("Migrating ${key.value}: ${migrated.lost} binding(s) could not be carried over")
        }
        profiles.markMigrated(key, migrated?.lost ?: 0)
        legacy.clear(key)
    }
}
