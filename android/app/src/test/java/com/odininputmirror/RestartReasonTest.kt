package com.odininputmirror

import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import org.junit.Assert.assertEquals
import org.junit.Test

class RestartReasonTest {
    private val running = MirrorSettings(
        source = "sdl:/dev/hidraw1#0",
        target = "/dev/input/event7",
        sourceGuid = "aaa",
        targetGuid = "ttt",
        startedHideNodes = listOf("/dev/input/event10"),
    )
    private val same = MirrorStartRequest(
        source = "sdl:/dev/hidraw1#0",
        target = "/dev/input/event7",
        homeAsBack = false,
        comboHoldKillApp = false,
        sourceGuid = "aaa",
        targetGuid = "ttt",
        hideNodes = listOf("/dev/input/event10"),
    )

    @Test
    fun namesWhatChanged() {
        assertEquals(
            "source sdl:/dev/hidraw1#0 -> sdl:/dev/hidraw0#0, source guid aaa -> bbb",
            restartReason(running, same.copy(source = "sdl:/dev/hidraw0#0", sourceGuid = "bbb")),
        )
    }

    @Test
    fun nothingChangedMeansTheBinaryDid() {
        assertEquals("daemon binary updated", restartReason(running, same))
        // A node to hide is never why: the running daemon takes a new one live.
        assertEquals("daemon binary updated", restartReason(running, same.copy(hideNodes = listOf("/dev/input/event12"))))
    }
}
