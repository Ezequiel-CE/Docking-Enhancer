package com.odininputmirror.ui

import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.MirrorStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ExternalInUseTest {
    private val builtIn = ControllerDevice(
        name = "Xbox Wireless Controller", path = "/dev/input/event7",
        guid = "00000000000001120000000000002020", controllerNumber = 1, isInternal = true,
    )
    private val eightBitDo = ControllerDevice(
        name = "8BitDo Ultimate 2C Wireless Controller", path = "/dev/input/event12",
        guid = "00000000000001110000000000002020", controllerNumber = 2, stableId = "uniq/e4aa",
    )
    private val xbox360 = ControllerDevice(
        name = "Xbox 360 Controller", path = "sdl:1-1.2.2:1.0#0",
        guid = "030049b05e0400008e02000014016800", controllerNumber = 0, stableId = "045e:028e/sn/70dd",
    )
    private val mirroringThe360 = MirrorStatus(
        running = true, expectedRunning = true,
        source = xbox360.path, target = builtIn.path, sourceGuid = xbox360.guid, targetGuid = builtIn.guid,
        homeAsBack = true, comboHoldKillApp = true, virtualMouse = true, autoMirrorEnabled = true, docked = true,
        manualInternalGuid = null,
    )

    @Test
    fun `a pad that connects and is listed first does not take the name of the mirrored one`() {
        assertEquals(xbox360, listOf(builtIn, eightBitDo, xbox360).externalInUse(mirroringThe360, builtIn))
    }

    @Test
    fun `once the mirrored pad is gone the next one is named`() {
        assertEquals(eightBitDo, listOf(builtIn, eightBitDo).externalInUse(mirroringThe360, builtIn))
    }

    @Test
    fun `a pad the user picked is still the one named`() {
        val picked = mirroringThe360.copy(
            manualExternalGuid = eightBitDo.guid, manualExternalName = eightBitDo.name, manualExternalId = eightBitDo.stableId,
        )
        assertEquals(eightBitDo, listOf(builtIn, xbox360, eightBitDo).externalInUse(picked, builtIn))
    }
}
