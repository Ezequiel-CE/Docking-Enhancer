package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.TargetTraits
import com.odininputmirror.domain.model.odinFallbackTraits
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SideButton
import com.odininputmirror.domain.profile.sideButtons
import com.odininputmirror.domain.profile.UserProfile
import com.odininputmirror.domain.repository.InputDeviceRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import com.odininputmirror.domain.repository.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RemapControllerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val key = MappingKey("2dc8:3106")
    private val profiles = FakeProfiles()
    private val settings = FakeSettings()
    private val controller = RemapController(profiles, FakeDevices(), settings, scope)

    @Before
    fun installMainDispatcher() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun openAndAwait() {
        controller.open("Pad", key)
        awaitUntil { controller.state.value.open }
    }

    // Only what the console's own controller can send reaches a game.
    @Test
    fun l4AndR4AreOfferedWhereTheConsoleHasThem() {
        openAndAwait()
        assertEquals(SideButton.entries, controller.state.value.sides)
        assertEquals(emptyList<SideButton>(), sideButtons(odinFallbackTraits().copy(keys = setOf(0x130))))
    }

    @Test
    fun pickSetsRemap() {
        openAndAwait()
        controller.startPicking(GamepadRole.A)
        controller.pick(RoleTarget(GamepadRole.B))
        assertEquals(mapOf(GamepadRole.A to RoleTarget(GamepadRole.B)), controller.state.value.remaps.map)
    }

    @Test
    fun aPickIsSavedRightAwaySoTheMirrorUsesIt() {
        openAndAwait()
        controller.startPicking(GamepadRole.A)
        controller.pick(RoleTarget(GamepadRole.B))
        awaitUntil { settings.bumps == 1 }
        assertEquals(RoleTarget(GamepadRole.B), profiles.remaps(key).targetOf(GamepadRole.A))
    }

    @Test
    fun presetReplacesAllAndResetClears() {
        openAndAwait()
        controller.startPicking(GamepadRole.START)
        controller.pick(RoleTarget(GamepadRole.BACK))
        controller.applyPreset(Remaps.swapFaceButtons())
        assertEquals(Remaps.swapFaceButtons(), controller.state.value.remaps)
        controller.reset()
        assertTrue(controller.state.value.remaps.isEmpty)
    }

    @Test
    fun saveBumpsGenerationOnlyWhenChanged() {
        openAndAwait()
        controller.close()
        Thread.sleep(200)
        assertEquals(0, settings.bumps)
        openAndAwait()
        controller.applyPreset(Remaps.dpadAsLeftStick())
        controller.close()
        awaitUntil { settings.bumps == 1 }
        assertEquals(Remaps.dpadAsLeftStick(), profiles.remaps(key))
    }

    @Test
    fun clearingOneRowKeepsTheOtherRemapsAndSavesThem() {
        openAndAwait()
        controller.applyPreset(Remaps.swapFaceButtons())
        awaitUntil { settings.bumps == 1 }
        controller.clear(GamepadRole.A)
        awaitUntil { settings.bumps == 2 }
        assertEquals(setOf(GamepadRole.B, GamepadRole.X, GamepadRole.Y), profiles.stored.map.keys)
        assertEquals(RoleTarget(GamepadRole.A), profiles.stored.targetOf(GamepadRole.A))
    }

    @Test
    fun aPresetReplacesRemapsSavedBeforeTheScreenOpened() {
        profiles.stored = Remaps().with(GamepadRole.START, RoleTarget(GamepadRole.BACK))
        openAndAwait()
        assertEquals(profiles.stored, controller.state.value.remaps)
        controller.applyPreset(Remaps.dpadAsLeftStick())
        awaitUntil { settings.bumps == 1 }
        assertEquals(Remaps.dpadAsLeftStick(), profiles.stored)
    }

    @Test
    fun reloadAfterAnOutsideResetShowsDefaultsAndWritesNothing() {
        profiles.stored = Remaps.swapFaceButtons()
        openAndAwait()
        profiles.stored = Remaps() // reset to default, done by the view model
        controller.reload()
        awaitUntil { controller.state.value.remaps.isEmpty }
        controller.close()
        Thread.sleep(200)
        assertEquals(0, settings.bumps)
        assertTrue(profiles.stored.isEmpty)
    }

    @Test
    fun pickingItselfOnARowWithNoRemapWritesNothing() {
        openAndAwait()
        controller.startPicking(GamepadRole.A)
        controller.pick(RoleTarget(GamepadRole.A))
        Thread.sleep(200)
        assertEquals(0, settings.bumps)
        assertEquals(null, controller.state.value.picking)
    }

    @Test
    fun anUnreadableTargetShowsTheBlockerAndNoRows() {
        val blocked = RemapController(profiles, FakeDevices(traits = null), settings, scope)
        blocked.open("Pad", key)
        awaitUntil { blocked.state.value.open }
        assertTrue(blocked.state.value.blocker != null)
        assertTrue(blocked.state.value.rows.isEmpty())
    }

    // Closed before the pad could be read: the screen then came up over whatever was open, on this pad.
    @Test
    fun closedWhileLoadingItStaysClosed() {
        val devices = FakeDevices().apply { delayMs = 150 }
        val slow = RemapController(profiles, devices, settings, scope)
        slow.open("Pad", key)
        slow.close()
        Thread.sleep(400)
        assertEquals(RemapUiState(), slow.state.value)
        slow.open("Other", MappingKey("045e:028e"))
        awaitUntil { slow.state.value.open }
        assertEquals("Other", slow.state.value.controllerName)
    }

    // What the last pad had must not be mistaken for a change to this one, and written over it.
    @Test
    fun closingWhileLoadingWritesNothingToThePad() {
        val devices = FakeDevices()
        val slow = RemapController(profiles, devices, settings, scope)
        profiles.stored = Remaps.swapFaceButtons()
        slow.open("Pad", key)
        awaitUntil { slow.state.value.open }
        slow.close()
        devices.delayMs = 150
        slow.open("Pad", key)
        slow.close()
        Thread.sleep(400)
        assertEquals(0, settings.bumps)
        assertEquals(Remaps.swapFaceButtons(), profiles.stored)
    }

    private fun awaitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10L)
        }
        throw AssertionError("condition never held")
    }

    private class FakeDevices(private val traits: TargetTraits? = odinFallbackTraits()) : InputDeviceRepository {
        override fun getConnectedControllers(): List<ControllerDevice> = emptyList()
        @Volatile var delayMs = 0L
        override fun targetTraits(): TargetTraits? {
            Thread.sleep(delayMs)
            return traits
        }
    }

    private class FakeProfiles : ProfileRepository {
        @Volatile var stored = Remaps()
        override fun users(key: MappingKey) = emptyList<UserProfile>()
        override fun saveUser(key: MappingKey, profile: UserProfile) = Unit
        override fun clearUsers(key: MappingKey) = Unit
        override fun remaps(key: MappingKey) = stored
        override fun saveRemaps(key: MappingKey, remaps: Remaps) { stored = remaps }
        val extras = java.util.concurrent.ConcurrentHashMap<MappingKey, Extras>()
        override fun extras(key: MappingKey) = extras[key] ?: Extras()
        override fun saveExtras(key: MappingKey, extras: Extras) { this.extras[key] = extras }
        override fun isMigrated(key: MappingKey) = true
        override fun markMigrated(key: MappingKey, lost: Int) = Unit
        override fun migrationLost(key: MappingKey) = 0
    }

    private class FakeSettings : MirrorSettingsRepository {
        @Volatile var bumps = 0
        override fun getSettings() = MirrorSettings()
        override fun saveStarted(request: MirrorStartRequest, startedAt: Long) = Unit
        override fun addStartedHideNodes(nodes: List<String>) = Unit
        override fun setExpectedRunning(expectedRunning: Boolean) = Unit
        override fun setHomeAsBackEnabled(enabled: Boolean) = Unit
        override fun setComboHoldKillAppEnabled(enabled: Boolean) = Unit
        override fun setVirtualMouseEnabled(enabled: Boolean) = Unit
        override fun setTouchpadMouseEnabled(enabled: Boolean) = Unit
        override fun setQuickMenuEnabled(enabled: Boolean) = Unit
        override fun setPopupMessagesEnabled(enabled: Boolean) = Unit
        override fun setRumbleEnabled(enabled: Boolean) = Unit
        override fun setRumbleStrength(percent: Int) = Unit
        override fun setComboTrigger(action: ComboAction, trigger: ComboTrigger) = Unit
        override fun resetComboTriggers() = Unit
        override fun setAutoMirrorEnabled(enabled: Boolean) = Unit
        override fun setManualInternalController(guid: String?) = Unit
        override fun setManualExternalController(guid: String?, name: String?, id: String?) = Unit
        override fun setFavoriteExternalController(id: String?, name: String?) = Unit
        override fun bumpConfigGeneration() { bumps++ }
    }
}
