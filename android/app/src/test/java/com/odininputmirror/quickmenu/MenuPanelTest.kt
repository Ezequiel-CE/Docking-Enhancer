package com.odininputmirror.quickmenu

import com.odininputmirror.data.MenuLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MenuPanelTest {
    private val said = mutableListOf<String>()
    private var daemon = true
    private var usable = true
    private var drawable = true
    private val link = object : MenuLink {
        override fun keep() = daemon.also { said += "keep" }
        override fun close() = daemon.also { said += "close" }
        override fun allowOverlay() = true.also { said += "allow" }
    }
    private val scheduler = TestCoroutineScheduler()
    private val panel = MenuPanel(
        link,
        usable = { usable },
        draw = { drawable.also { if (it) said += "draw" } },
        hide = { said += "hide" },
        io = StandardTestDispatcher(scheduler),
    )

    private fun runTest(body: suspend TestScope.() -> Unit) = runTest(StandardTestDispatcher(scheduler)) { body() }

    @Test
    fun behindALockedScreenNothingIsDrawnAndTheControllerGoesBack() = runTest {
        usable = false
        panel.run { said += "prepare" }
        assertEquals(listOf("close"), said)
    }

    // The daemon waits a moment for an answer, less than reading the settings can take.
    @Test
    fun theDaemonHearsBeforeAnythingSlow() = runTest {
        val menu = launch { panel.run { said += "prepare" } }
        runCurrent()
        assertEquals(listOf("keep", "prepare", "draw", "keep"), said)
        menu.cancelAndJoin()
    }

    @Test
    fun aScreenThatGoesOffEndsTheMenu() = runTest {
        launch { panel.run {} }
        runCurrent()
        usable = false
        advanceTimeBy(1_500)
        assertEquals(listOf("close", "hide"), said.takeLast(2))
    }

    @Test
    fun aPanelAndroidRefusesGivesTheControllerBack() = runTest {
        drawable = false
        panel.run {}
        assertEquals(listOf("keep", "allow", "close", "hide"), said)
        assertTrue("took $currentTime ms", currentTime <= 1_000)
    }

    @Test
    fun aPanelThatFailsGivesTheControllerBack() = runTest {
        panel.run { error("settings unreadable") }
        assertEquals(listOf("keep", "close", "hide"), said)
    }

    @Test
    fun aDaemonThatIsGoneTakesThePanelWithIt() = runTest {
        launch { panel.run {} }
        runCurrent()
        daemon = false
        advanceTimeBy(1_500)
        assertEquals("hide", said.last())
    }
}
