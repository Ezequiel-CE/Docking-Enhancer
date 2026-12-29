package com.odininputmirror.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Test

/** The log says them by toString, which must not be the class's name: a release build renames classes. */
class AutoMirrorDecisionNamesTest {
    @Test
    fun `each decision says its own name`() {
        assertEquals(
            listOf(
                "StopForDock",
                "WaitingForInternalController",
                "WaitingForExternalController",
                "StopForSourceChange",
                "WaitingForRestartThrottle",
                "Running",
                "ApplyLiveSettings",
                "HideNodes(nodes=[/dev/input/event9])",
            ),
            listOf(
                AutoMirrorDecision.StopForDock,
                AutoMirrorDecision.WaitingForInternalController,
                AutoMirrorDecision.WaitingForExternalController,
                AutoMirrorDecision.StopForSourceChange,
                AutoMirrorDecision.WaitingForRestartThrottle,
                AutoMirrorDecision.Running,
                AutoMirrorDecision.ApplyLiveSettings,
                AutoMirrorDecision.HideNodes(listOf("/dev/input/event9")),
            ).map { it.toString() },
        )
    }
}
