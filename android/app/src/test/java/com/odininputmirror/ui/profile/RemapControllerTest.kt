package com.odininputmirror.ui.profile

import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.odinFallbackTraits
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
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

    private fun awaitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10L)
        }
        throw AssertionError("condition never held")
    }

    private class FakeDevices : InputDeviceRepository {
        override fun getConnectedControllers(): List<ControllerDevice> = emptyList()
        override fun targetTraits() = odinFallbackTraits()
    }

    private class FakeProfiles : ProfileRepository {
        @Volatile var stored = Remaps()
        override fun users(key: MappingKey) = emptyList<UserProfile>()
        override fun saveUser(key: MappingKey, profile: UserProfile) = Unit
        override fun clearUsers(key: MappingKey) = Unit
        override fun remaps(key: MappingKey) = stored
        override fun saveRemaps(key: MappingKey, remaps: Remaps) { stored = remaps }
        override fun isMigrated(key: MappingKey) = true
        override fun markMigrated(key: MappingKey, lost: Int) = Unit
        override fun migrationLost(key: MappingKey) = 0
    }

    private class FakeSettings : MirrorSettingsRepository {
        @Volatile var bumps = 0
        override fun getSettings() = MirrorSettings()
        override fun saveStarted(request: MirrorStartRequest, startedAt: Long) = Unit
        override fun setExpectedRunning(expectedRunning: Boolean) = Unit
        override fun setHomeAsBackEnabled(enabled: Boolean) = Unit
        override fun setComboHoldKillAppEnabled(enabled: Boolean) = Unit
        override fun setVirtualMouseEnabled(enabled: Boolean) = Unit
        override fun setAutoMirrorEnabled(enabled: Boolean) = Unit
        override fun setManualInternalController(guid: String?) = Unit
        override fun setManualExternalController(guid: String?, name: String?, id: String?) = Unit
        override fun setFavoriteExternalController(id: String?, name: String?) = Unit
        override fun bumpConfigGeneration() { bumps++ }
    }
}
