package com.odininputmirror

import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.usecase.AutoMirrorDecision
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PadGoneWatchTest {
    private val watch = PadGoneWatch()
    private val automatic = MirrorSettings()
    private val favorite = MirrorSettings(favoriteExternalId = "e4:17", favoriteExternalName = "8BitDo")

    @Test
    fun `in automatic mode a pad no longer there is gone`() {
        assertFalse(watch.next(AutoMirrorDecision.Running, automatic))
        assertTrue(watch.next(AutoMirrorDecision.WaitingForExternalController, automatic))
    }

    @Test
    fun `a favourite that fell asleep is gone, whether its daemon ended yet or not`() {
        watch.next(AutoMirrorDecision.Running, favorite)
        assertTrue(watch.next(AutoMirrorDecision.StopForSourceChange, favorite))
        assertTrue(watch.next(AutoMirrorDecision.WaitingForExternalController, favorite))
    }

    @Test
    fun `picking another controller is not a disconnection`() {
        watch.next(AutoMirrorDecision.Running, automatic)
        assertFalse(watch.next(AutoMirrorDecision.StopForSourceChange, favorite))
        assertFalse(watch.next(AutoMirrorDecision.WaitingForExternalController, favorite))
        val picked = MirrorSettings(manualExternalGuid = "054c:09cc", manualExternalName = "PS4", manualExternalId = "x")
        assertFalse(watch.next(AutoMirrorDecision.StopForSourceChange, picked))
    }

    // Starring the pad in use restarts nothing: the choice to compare with is the one it last ran under.
    @Test
    fun `a pad made favourite while in use can still go`() {
        watch.next(AutoMirrorDecision.Start(MirrorStartRequest("a", "b", homeAsBack = false, comboHoldKillApp = false)), automatic)
        watch.next(AutoMirrorDecision.Running, favorite)
        assertTrue(watch.next(AutoMirrorDecision.StopForSourceChange, favorite))
    }

    @Test
    fun `leaving the dock or losing the built-in controls is not the pad's doing`() {
        watch.next(AutoMirrorDecision.Running, automatic)
        assertFalse(watch.next(AutoMirrorDecision.StopForDock, automatic))
        assertFalse(watch.next(AutoMirrorDecision.WaitingForInternalController, automatic))
    }

    @Test
    fun `nothing served yet, nothing gone`() {
        assertFalse(watch.next(AutoMirrorDecision.WaitingForExternalController, automatic))
    }
}
