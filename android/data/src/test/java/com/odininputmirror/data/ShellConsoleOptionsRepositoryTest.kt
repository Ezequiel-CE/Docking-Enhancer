package com.odininputmirror.data

import com.odininputmirror.data.ShellConsoleOptionsRepository.Companion.CHARGING_SEPARATION
import com.odininputmirror.data.ShellConsoleOptionsRepository.Companion.SCREEN_OFF
import com.odininputmirror.data.ShellConsoleOptionsRepository.Companion.SEPARATION_OFF
import com.odininputmirror.data.ShellConsoleOptionsRepository.Companion.SEPARATION_ON
import com.odininputmirror.domain.model.ConsoleOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellConsoleOptionsRepositoryTest {
    /** A console whose settings follow the commands it is given. */
    private class Console(var probe: String = "screen\nbacklight\ncharging\ndone\n") : MirrorShell {
        val settings = mutableMapOf<String, String>()
        val commands = mutableListOf<String>()
        var probes = 0
        var deliver = true
        override val isAvailable = true
        override fun exec(command: String): Boolean {
            if (!deliver) return false
            commands += command
            Regex("settings put system (\\S+) (\\d+)").find(command)?.destructured?.let { (k, v) -> settings[k] = v }
            return true
        }
        override fun read(command: String): String = probe.also { probes++ }
        override fun launchDaemon(command: String) = true
    }

    private class Store : ChargingSeparationStore {
        override var wanted = false
        override var restoreOff = false
    }

    private val console = Console()
    private val store = Store()
    private fun repository() = ShellConsoleOptionsRepository(console, { console.settings[it] }, store)

    @Test
    fun anOptionTheConsoleLacksIsAbsent() {
        console.probe = "done\n"
        val repository = repository()
        assertEquals(ConsoleOptions(null, null), repository.options(true))
        repository.setChargingSeparation(true, docked = true)
        repository.setScreenOff(true, docked = true)
        repository.followDock(true)
        assertTrue(console.commands.isEmpty())
    }

    @Test
    fun showsWhatTheConsoleAlreadyHasOn() {
        console.settings += mapOf(SCREEN_OFF to "1", CHARGING_SEPARATION to "1")
        assertEquals(ConsoleOptions(true, true), repository().options(docked = false))
    }

    @Test
    fun supportIsProbedOnceButNotFromAFailedRead() {
        val repository = repository()
        console.probe = ""
        assertTrue(repository.options(false).isEmpty)
        console.probe = "charging\ndone\n"
        assertEquals(ConsoleOptions(null, false), repository.options(false))
        repository.options(false)
        assertEquals(2, console.probes)
    }

    @Test
    fun screenOffActsAtOnceOnlyInTheDock() {
        repository().setScreenOff(true, docked = false)
        assertEquals("settings put system $SCREEN_OFF 1", console.commands.single())
        repository().setScreenOff(false, docked = true)
        assertTrue(console.commands.last().endsWith("echo 0 > ${ShellConsoleOptionsRepository.BACKLIGHT}"))
    }

    @Test
    fun separationFollowsTheDockAndGivesBackWhatWasThere() {
        val repository = repository()
        repository.setChargingSeparation(true, docked = false)
        assertTrue(console.commands.isEmpty())
        assertEquals(true, repository.options(docked = false).chargingSeparation)

        repository.followDock(true)
        repository.followDock(true)
        assertEquals(listOf(SEPARATION_ON), console.commands)

        repository.followDock(false)
        repository.followDock(false)
        assertEquals(listOf(SEPARATION_ON, SEPARATION_OFF), console.commands)
        // Still wanted: the next dock does it again.
        repository.followDock(true)
        assertEquals(3, console.commands.size)
    }

    @Test
    fun separationTheUserAlreadyHadOnSurvivesTheDock() {
        console.settings[CHARGING_SEPARATION] = "1"
        store.wanted = true
        val repository = repository()
        repository.followDock(true)
        repository.followDock(false)
        assertTrue(console.commands.isEmpty())
    }

    @Test
    fun switchedOffInTheConsolesOwnMenuItStaysOffUntilTheNextDock() {
        store.wanted = true
        val repository = repository()
        repository.followDock(true)
        console.settings[CHARGING_SEPARATION] = "0"
        repository.followDock(true)
        assertEquals(1, console.commands.size)
        assertEquals(false, repository.options(docked = true).chargingSeparation)
    }

    @Test
    fun switchingOffTurnsItOffNowAndForgetsTheDock() {
        val repository = repository()
        repository.setChargingSeparation(true, docked = true)
        repository.setChargingSeparation(false, docked = true)
        assertEquals(listOf(SEPARATION_ON, SEPARATION_OFF), console.commands)
        assertFalse(store.wanted)
        repository.followDock(false)
        assertEquals(2, console.commands.size)
    }

    // The process can die in the dock; whoever runs next, out of it, still owes the restore.
    @Test
    fun theRestoreSurvivesARestart() {
        store.wanted = true
        repository().followDock(true)
        repository().followDock(false)
        assertEquals(SEPARATION_OFF, console.commands.last())
        assertFalse(store.restoreOff)
    }

    @Test
    fun aChangeThatDidNotLandIsAnError() {
        val repository = repository()
        repository.options(true)
        console.deliver = false
        assertThrows(IllegalStateException::class.java) { repository.setScreenOff(true, docked = true) }
        store.restoreOff = true
        assertThrows(IllegalStateException::class.java) { repository.followDock(false) }
        assertTrue(store.restoreOff)
    }

    // PServer was busy just as the console docked: the next ticks try again, a few times.
    @Test
    fun aSeparationThatDidNotLandIsTriedAgain() {
        store.wanted = true
        val repository = repository()
        repository.options(docked = false)
        console.deliver = false
        assertThrows(IllegalStateException::class.java) { repository.followDock(true) }
        console.deliver = true
        repository.followDock(true)
        repository.followDock(true)
        assertEquals(listOf(SEPARATION_ON), console.commands)
    }

    @Test
    fun aSeparationThatNeverLandsIsGivenUp() {
        store.wanted = true
        val repository = repository()
        repository.options(docked = false)
        console.deliver = false
        val failures = (1..20).count { runCatching { repository.followDock(true) }.isFailure }
        assertEquals(5, failures)
    }

    @Test
    fun aDockWhoseSupportCouldNotBeReadIsNotForgotten() {
        store.wanted = true
        console.probe = ""
        val repository = repository()
        repository.followDock(true)
        console.probe = "charging\ndone\n"
        repository.followDock(true)
        assertEquals(listOf(SEPARATION_ON), console.commands)
    }

    @Test
    fun brightnessReadsAsAndroidsOwnBarShowsIt() {
        val repository = repository()
        assertEquals(null, repository.brightness())
        val shown = mapOf("1" to 0, "22" to 50, "154" to 91, "255" to 100).map { (setting, _) ->
            console.settings["screen_brightness"] = setting
            repository.brightness()
        }
        assertEquals(listOf(0, 50, 91, 100), shown)
    }

    @Test
    fun brightnessIsWrittenInTheSettingsOwnRange() {
        listOf(0, 50, 100).forEach(repository()::setBrightness)
        assertEquals(listOf(1, 22, 255).map { "settings put system screen_brightness $it" }, console.commands)
        console.deliver = false
        assertThrows(IllegalStateException::class.java) { repository().setBrightness(40) }
    }

    @Test
    fun aBrightnessTheSettingCannotTellApartKeepsWhatWasAskedFor() {
        val repository = repository()
        (0..100).forEach { percent ->
            repository.setBrightness(percent)
            assertEquals(percent, repository.brightness(shown = percent))
        }
        assertEquals(100, repository.brightness(shown = 30))
    }
}
