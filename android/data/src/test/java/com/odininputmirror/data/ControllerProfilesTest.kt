package com.odininputmirror.data

import com.odininputmirror.domain.model.Binding
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.TargetTraits
import com.odininputmirror.domain.model.odinFallbackTraits
import com.odininputmirror.domain.profile.ControllerIdentity
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.ProfileSource
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SDL_LAYOUT
import com.odininputmirror.domain.profile.SdlMapping
import com.odininputmirror.domain.profile.UserProfile
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MappingRepository
import com.odininputmirror.domain.repository.ProfileRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerProfilesTest {
    private val key = MappingKey("2dc8:3106")
    private val identity = ControllerIdentity(3, 0x2dc8, 0x3106, 0x0110, "8BitDo Ultimate")
    private val target = odinFallbackTraits()
    private val targetLayout = Layout(target.keys, target.axes)
    private val real = Layout(setOf(0x130, 0x131, 0x133, 0x134, 0x136, 0x137, 0x13a, 0x13b), setOf(0x00, 0x01, 0x10, 0x11))
    private val dbLine = "03000000c82d00000631000010010000,8BitDo Ultimate,a:b1,b:b0,platform:Linux,"

    private class FakeDevices(
        var target: TargetTraits?,
        var read: Layout?,
        var real: Layout?,
        val identity: ControllerIdentity?,
    ) : InputDeviceRepository {
        override fun getConnectedControllers(): List<ControllerDevice> = emptyList()
        override fun targetTraits() = target
        override fun sourceTraits(key: MappingKey) = real?.let { TargetTraits(it.keys, it.axes) }
        override fun identity(key: MappingKey) = identity
        override fun readNodeLayout(path: String) = read
    }

    private class FakeProfiles : ProfileRepository {
        val users = mutableMapOf<MappingKey, List<UserProfile>>()
        val remaps = mutableMapOf<MappingKey, Remaps>()
        val migrated = mutableSetOf<MappingKey>()
        val lost = mutableMapOf<MappingKey, Int>()
        override fun users(key: MappingKey) = users[key].orEmpty()
        override fun saveUser(key: MappingKey, profile: UserProfile) {
            users[key] = users[key].orEmpty().filter { it.fingerprint != profile.fingerprint } + profile
        }
        override fun clearUsers(key: MappingKey) { users.remove(key) }
        override fun remaps(key: MappingKey) = remaps[key] ?: Remaps()
        override fun saveRemaps(key: MappingKey, remaps: Remaps) { this.remaps[key] = remaps }
        val extras = mutableMapOf<MappingKey, Extras>()
        override fun extras(key: MappingKey) = extras[key] ?: Extras()
        override fun saveExtras(key: MappingKey, extras: Extras) { this.extras[key] = extras }
        override fun isMigrated(key: MappingKey) = key in migrated
        override fun markMigrated(key: MappingKey, lost: Int) { migrated += key; this.lost[key] = lost }
        override fun migrationLost(key: MappingKey) = lost[key] ?: 0
    }

    private class FakeLegacy(var mapping: ControllerMapping = ControllerMapping(), var seeded: Boolean = false) : MappingRepository {
        var cleared = false
        override fun get(key: MappingKey) = mapping
        override fun save(key: MappingKey, mapping: ControllerMapping) { this.mapping = mapping }
        override fun clear(key: MappingKey) { mapping = ControllerMapping(); seeded = false; cleared = true }
        override fun isSeeded(key: MappingKey) = seeded
        override fun setSeeded(key: MappingKey, seeded: Boolean) { this.seeded = seeded }
    }

    private fun profiles(
        devices: FakeDevices,
        store: FakeProfiles = FakeProfiles(),
        legacy: FakeLegacy = FakeLegacy(),
        lines: List<String> = listOf(dbLine),
    ) = ControllerProfiles({ lines.asSequence() }, devices, store, legacy)

    @Test
    fun databaseProfileOnTheRealLayout() {
        val subject = profiles(FakeDevices(target, read = real, real = real, identity = identity))
        val bindings = subject.bindingsFor(key, "/dev/input/event9").bindings.toSet()
        assertEquals(
            setOf(
                Binding(ControlRef.button(0x131), ControlRef.button(0x130)),
                Binding(ControlRef.button(0x130), ControlRef.button(0x131)),
            ),
            bindings,
        )
        assertEquals(ProfileSource.Database("8BitDo Ultimate"), subject.lastSource(key))
    }

    @Test
    fun templateTwinIgnoresEvenALegacyHandMadeMapping() {
        // The open bug: a hand-edited copy of the database default, read through a twin that already
        // speaks the internal pad's layout. It must not translate a second time.
        val legacy = FakeLegacy(ControllerMapping(listOf(Binding(ControlRef.button(0x131), ControlRef.button(0x130)))), seeded = false)
        val subject = profiles(FakeDevices(target, read = targetLayout, real = real, identity = identity), legacy = legacy)
        val bindings = subject.bindingsFor(key, "/dev/input/event9")
        // The row is the database default (a:b1 over the real pad) the old seeder wrote: dropped, not
        // carried forward as a remap that would go on translating a second time.
        assertTrue(bindings.isEmpty)
        assertEquals(ProfileSource.Firmware, subject.lastSource(key))
    }

    @Test
    fun templateTwinKeepsLegacyRowsTheUserAddedOverTheDefault() {
        val legacy = FakeLegacy(
            ControllerMapping(
                listOf(
                    Binding(ControlRef.button(0x131), ControlRef.button(0x130)), // the database default
                    Binding(ControlRef.button(0x13b), ControlRef.button(0x13a)), // the user's own: Menu acts as View
                ),
            ),
            seeded = false,
        )
        val store = FakeProfiles()
        val subject = profiles(FakeDevices(target, read = targetLayout, real = real, identity = identity), store, legacy)
        subject.bindingsFor(key, "/dev/input/event9")
        assertEquals(
            mapOf(com.odininputmirror.domain.model.GamepadRole.START to com.odininputmirror.domain.profile.RoleTarget(com.odininputmirror.domain.model.GamepadRole.BACK)),
            store.remaps(key).map,
        )
    }

    @Test
    fun seededLegacyIsDroppedOnce() {
        val store = FakeProfiles()
        val legacy = FakeLegacy(ControllerMapping(listOf(Binding(ControlRef.button(0x131), ControlRef.button(0x130)))), seeded = true)
        val subject = profiles(FakeDevices(target, read = real, real = real, identity = identity), store, legacy)
        subject.bindingsFor(key, "/dev/input/event9")
        assertTrue(legacy.cleared)
        assertTrue(store.isMigrated(key))
        assertTrue(store.users(key).isEmpty())
    }

    @Test
    fun handMadeLegacyBecomesAUserProfileForTheReadLayout() {
        val store = FakeProfiles()
        val legacy = FakeLegacy(ControllerMapping(listOf(Binding(ControlRef.button(0x133), ControlRef.button(0x130)))))
        val subject = profiles(FakeDevices(target, read = real, real = real, identity = identity), store, legacy)
        subject.bindingsFor(key, "/dev/input/event9")
        assertEquals("a:b2", store.users(key).single().mapping.format())
        assertEquals(ProfileSource.User, subject.lastSource(key))
    }

    @Test
    fun whatMigrationCouldNotCarryIsRecorded() {
        val store = FakeProfiles()
        // Half a stick: the new model needs both halves of one axis.
        val legacy = FakeLegacy(ControllerMapping(listOf(Binding(ControlRef.half(0x00, 1), ControlRef.half(0x02, 1)))))
        profiles(FakeDevices(target, read = real, real = real, identity = identity), store, legacy).bindingsFor(key, "/x")
        assertEquals(1, store.migrationLost(key))
    }

    @Test
    fun noReadableTargetForwardsUntouched() {
        val subject = profiles(FakeDevices(null, read = real, real = real, identity = identity))
        assertTrue(subject.bindingsFor(key, "/dev/input/event9").isEmpty)
        assertNull(subject.lastSource(key))
    }

    @Test
    fun migrationWaitsForReadableLayouts() {
        val store = FakeProfiles()
        val legacy = FakeLegacy(ControllerMapping(listOf(Binding(ControlRef.button(0x133), ControlRef.button(0x130)))))
        profiles(FakeDevices(target, read = null, real = real, identity = identity), store, legacy).bindingsFor(key, "/x")
        assertFalse(store.isMigrated(key))
        assertFalse(legacy.cleared)
    }

    @Test
    fun remapsApplyToRolesTheProfileDoesNotName() {
        val store = FakeProfiles().apply { saveRemaps(key, Remaps.swapFaceButtons()) }
        val subject = profiles(FakeDevices(target, read = real, real = real, identity = identity), store, lines = emptyList())
        val byTarget = subject.bindingsFor(key, "/x").bindings.associate { it.target to it.source }
        assertEquals(ControlRef.button(0x133), byTarget[ControlRef.button(0x134)])
        assertEquals(ProfileSource.Unknown, subject.lastSource(key))
    }

    // --- SDL pads: the daemon reads them in SDL's standard layout (sdl_map.c), so that is their profile.

    private val sdlKey = MappingKey("sdl:03008fe54c050000cc09000079016800")

    private fun countingProfiles(devices: FakeDevices, store: FakeProfiles = FakeProfiles(), lookups: IntArray) =
        ControllerProfiles({ lookups[0]++; listOf(dbLine).asSequence() }, devices, store, FakeLegacy())

    @Test
    fun sdlSourceGetsIdentityByDefault() {
        val lookups = intArrayOf(0)
        val subject = countingProfiles(FakeDevices(target, read = null, real = real, identity = identity), lookups = lookups)
        val bindings = subject.bindingsFor(sdlKey, "sdl:/dev/hidraw0#0")
        // Nothing to bind: the daemon's own SDL translation already lands every control.
        assertTrue(bindings.isEmpty)
        assertEquals(ProfileSource.Sdl, subject.lastSource(sdlKey))
        assertEquals(0, lookups[0])
    }

    @Test
    fun kernelSourceStillUsesTheDatabase() {
        val lookups = intArrayOf(0)
        val subject = countingProfiles(FakeDevices(target, read = real, real = real, identity = identity), lookups = lookups)
        subject.bindingsFor(key, "/dev/input/event9")
        assertEquals(ProfileSource.Database("8BitDo Ultimate"), subject.lastSource(key))
        assertEquals(1, lookups[0])
    }

    @Test
    fun userMappingStillOverridesSdl() {
        val store = FakeProfiles()
        // A: the SDL layout's second button (BTN_EAST), so A and B trade places.
        store.users[sdlKey] = listOf(UserProfile(SdlMapping.parseFields(listOf("a:b1", "b:b0")), SDL_LAYOUT))
        val subject = profiles(FakeDevices(target, read = null, real = real, identity = identity), store)
        val bindings = subject.bindingsFor(sdlKey, "sdl:/dev/hidraw0#0").bindings.toSet()
        assertEquals(ProfileSource.User, subject.lastSource(sdlKey))
        assertTrue(Binding(ControlRef.button(0x131), ControlRef.button(0x130)) in bindings)
        assertTrue(Binding(ControlRef.button(0x130), ControlRef.button(0x131)) in bindings)
    }

    @Test
    fun anAssignedExtraReachesTheTableOfItsOwnPadOnly() {
        val store = FakeProfiles()
        val gameSir = MappingKey("sdl:03008fe54c050000cc09000079016800")
        val dualShock = MappingKey("sdl:03008fe54c050000cc09000000016800")
        store.extras[gameSir] = Extras(mapOf(0xa7 to RoleTarget(GamepadRole.A)))
        val subject = profiles(FakeDevices(target, read = null, real = real, identity = identity), store)
        val path = "sdl:/dev/hidraw0#0"
        assertTrue(Binding(ControlRef.button(0xa7), ControlRef.button(0x130)) in subject.bindingsFor(sdlKey, path, gameSir).bindings)
        assertTrue(subject.bindingsFor(sdlKey, path, dualShock).isEmpty)
        assertTrue(subject.bindingsFor(sdlKey, path).isEmpty)
    }

    @Test
    fun aRemapOnAnSdlPadStartsFromSdlCodes() {
        val store = FakeProfiles()
        store.remaps[sdlKey] = Remaps(mapOf(GamepadRole.BACK to RoleTarget(GamepadRole.START)))
        val subject = profiles(FakeDevices(target, read = null, real = real, identity = identity), store)
        val bindings = subject.bindingsFor(sdlKey, "sdl:/dev/hidraw0#0").bindings.toSet()
        assertEquals(ProfileSource.Sdl, subject.lastSource(sdlKey))
        // SDL's Back (BTN_SELECT) now lands on the target's Start.
        assertTrue(Binding(ControlRef.button(0x13a), ControlRef.button(0x13b)) in bindings)
    }

    // --- Mappings per driver: an SDL pad is keyed sdl:<guid>, a kernel pad by vid:pid, and neither
    // ever reads the other's.

    @Test
    fun legacyMappingIsTheKernelOne() {
        val legacy = FakeLegacy(ControllerMapping(listOf(Binding(ControlRef.button(0x131), ControlRef.button(0x130)))))
        val subject = ControllerProfiles({ listOf(dbLine).asSequence() }, FakeDevices(target, null, real, identity), FakeProfiles(), legacy)
        assertTrue(subject.bindingsFor(sdlKey, "sdl:/dev/hidraw0#0").isEmpty)
        // Left for the kernel path, which migrates it under its own key.
        assertFalse(legacy.cleared)
        assertEquals(1, legacy.mapping.bindings.size)
    }

    @Test
    fun sdlPadStartsFromIdentityNotTheOldCapture() {
        val store = FakeProfiles()
        // A profile captured on the kernel node (its own layout), stored under the SDL key all the same.
        store.users[sdlKey] = listOf(UserProfile(SdlMapping.parseFields(listOf("a:b1", "b:b0")), real))
        val subject = profiles(FakeDevices(target, read = null, real = real, identity = identity), store)
        assertTrue(subject.bindingsFor(sdlKey, "sdl:/dev/hidraw0#0").isEmpty)
        assertEquals(ProfileSource.Sdl, subject.lastSource(sdlKey))
    }

    // Mapped before SDL read this pad: that mapping speaks the old layout and is not used, so the
    // card has to say it is gone, once, until the user maps the pad again.
    @Test
    fun aMappingMadeBeforeSdlIsReportedAsLostOnce() {
        val store = FakeProfiles()
        val kernelKey = MappingKey("054c:09cc")
        store.users[kernelKey] = listOf(UserProfile(SdlMapping.parseFields(listOf("a:b1", "b:b0")), real))
        val subject = profiles(FakeDevices(target, read = null, real = real, identity = identity), store)
        assertTrue(subject.bindingsFor(sdlKey, "sdl:/dev/hidraw0#0").isEmpty)
        assertEquals(2, store.migrationLost(sdlKey))
        assertEquals(1, store.users(kernelKey).size)
        store.lost[sdlKey] = 0
        subject.bindingsFor(sdlKey, "sdl:/dev/hidraw0#0")
        assertEquals(0, store.migrationLost(sdlKey))
    }

    @Test
    fun aPadNeverMappedLosesNothing() {
        val store = FakeProfiles()
        profiles(FakeDevices(target, read = null, real = real, identity = identity), store)
            .bindingsFor(sdlKey, "sdl:/dev/hidraw0#0")
        assertEquals(0, store.migrationLost(sdlKey))
        assertTrue(store.isMigrated(sdlKey))
    }
}
