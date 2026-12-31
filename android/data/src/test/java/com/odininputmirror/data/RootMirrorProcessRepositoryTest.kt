package com.odininputmirror.data

import com.odininputmirror.domain.model.Binding
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.PadBattery
import com.odininputmirror.domain.model.RumbleState
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RootMirrorProcessRepositoryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val now = 1_000_000L
    private lateinit var files: InputMirrorFiles
    private lateinit var settings: FakeSettingsRepository
    private lateinit var shell: RecordingShell
    private lateinit var procRoot: File
    private lateinit var repository: RootMirrorProcessRepository

    @Before
    fun setUp() {
        files = InputMirrorFiles(temp.newFolder("files")) { ByteArrayInputStream(FAKE_BINARY) }
        settings = FakeSettingsRepository()
        shell = RecordingShell()
        procRoot = temp.newFolder("proc")
        repository = RootMirrorProcessRepository(
            mirrorSettingsRepository = settings,
            files = files,
            shell = shell,
            nowMillis = { now },
            procRoot = procRoot,
        )
    }

    // -- isRunning: heartbeat ---------------------------------------------------

    @Test
    fun isRunningTrueWhenHeartbeatIsFresh() {
        writeHeartbeat(ageMs = 1_000L)

        assertTrue(repository.isRunning())
    }

    @Test
    fun isRunningFalseWhenHeartbeatIsStaleAndNoGraceApplies() {
        writeHeartbeat(ageMs = HEARTBEAT_STALE_MS + 1_000L)

        assertFalse(repository.isRunning())
    }

    @Test
    fun emptyHeartbeatFileIsNotFreshEvenWithRecentMtime() {
        // The daemon writes content on every beat; an empty file means it never actually beat
        // (e.g. a failed launch) and must not count as alive just because its mtime is recent.
        files.heartbeatFile.writeText("")
        files.heartbeatFile.setLastModified(now)

        assertFalse(repository.isRunning())
    }

    // -- isRunning: starting grace ----------------------------------------------

    @Test
    fun graceReportsRunningRightAfterStartBeforeAnyHeartbeat() {
        settings.state = MirrorSettings(expectedRunning = true, startedAt = now - 500L)

        assertTrue(repository.isRunning())
    }

    @Test
    fun graceExpiresAfterItsWindow() {
        settings.state = MirrorSettings(expectedRunning = true, startedAt = now - STARTING_GRACE_MS - 1L)

        assertFalse(repository.isRunning())
    }

    @Test
    fun zombieProcessDuringGraceClearsPidFileAndExpectedRunning() {
        settings.state = MirrorSettings(expectedRunning = true, startedAt = now - 500L)
        files.pidFile.writeText("123\n")
        writeProcStat(pid = 123, state = "Z")

        assertFalse(repository.isRunning())
        assertFalse(files.pidFile.exists())
        assertFalse(settings.state.expectedRunning)
    }

    @Test
    fun liveProcessDuringGraceReportsRunning() {
        settings.state = MirrorSettings(expectedRunning = true, startedAt = now - 500L)
        files.pidFile.writeText("123\n")
        writeProcStat(pid = 123, state = "S")

        assertTrue(repository.isRunning())
    }

    // -- start / stop -------------------------------------------------------------

    @Test
    fun startSendsDaemonOutputToItsLogAndMarksTheLaunch() {
        repository.start(
            MirrorStartRequest(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                homeAsBack = false,
                comboHoldKillApp = false,
                hideNodes = listOf("/dev/input/event11"),
            ),
        )

        val command = shell.launchedDaemons.single()
        // Inside a brace group, so the launcher's trailing `>/dev/null 2>&1` cannot override it.
        val log = files.daemonLogFile.absolutePath
        assertTrue(command.contains("--heartbeat-file '${files.heartbeatFile.absolutePath}' >>'$log' 2>&1; "))
        assertTrue(command.endsWith(">>'$log' 2>&1; }"))
        assertTrue(command.contains("{ nice -n -20 "))
        val header = files.daemonLogFile.readText()
        assertTrue(header.contains("start /dev/input/event9 -> /dev/input/event2 hide=/dev/input/event11"))
    }

    // Killed, it left the buttons down until the app noticed, 5 to 8 s later on the Odin.
    @Test
    fun launchScriptHealsSignalDeathsAndPendingRumbleRestores() {
        assumeTrue(runCatching { ProcessBuilder("sh", "-c", "exit 0").start().waitFor() == 0 }.getOrDefault(false))
        fun healsAfter(ending: String): Boolean {
            shell.launchedDaemons.clear()
            repository.start(MirrorStartRequest(source = "/dev/input/event9", target = "/dev/input/event2", homeAsBack = false, comboHoldKillApp = false))
            val launch = shell.launchedDaemons.single().substringAfter("; { ").let { "{ $it" }
                .replace(Regex("nice -n -20 '[^']*'"), "mirror").replace(Regex("'[^']*input_mirror' --heal"), "heal --heal")
                .replace(Regex(">>'[^']*' 2>&1"), "")
            val script = File(temp.root, "launch.sh")
            script.writeText("mirror() { sh -c '$ending'; }\nheal() { echo healed; }\n$launch\n")
            val process = ProcessBuilder("sh", script.invariantSeparatorsPath).redirectErrorStream(true).start()
            return process.inputStream.bufferedReader().readText().contains("healed")
        }
        assertTrue(healsAfter("kill -9 \$\$"))
        assertTrue(healsAfter("kill -6 \$\$"))
        assertFalse(healsAfter("exit 0"))
        assertFalse(healsAfter("exit 1"))

        // A failed restore leaves the original setting on disk even on an orderly exit.
        for (original in listOf("0", "1", "null")) {
            files.rumbleStateFile.writeText("$original\n")
            assertTrue(healsAfter("exit 0"))
            assertTrue(healsAfter("exit 1"))
        }
        files.rumbleStateFile.delete()
        assertFalse(healsAfter("exit 0"))
    }

    @Test
    fun daemonLogRotatesOnceItGrowsPastItsCap() {
        files.daemonLogFile.writeText("x".repeat(70 * 1024))

        files.prepareDaemonLog("=== next ===")

        assertTrue(files.previousDaemonLogFile.length() >= 70 * 1024L)
        assertEquals("=== next ===\n", files.daemonLogFile.readText())
    }

    @Test
    fun startExtractsBinaryAndLaunchesGuardedQuotedCommand() {
        repository.start(
            MirrorStartRequest(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                homeAsBack = true,
                comboHoldKillApp = true,
                virtualMouse = true,
            )
        )

        val binary = File(File(files.pidFile.parentFile, "bin"), "input_mirror")
        assertTrue(binary.exists())

        val command = shell.launchedDaemons.single()
        // The guard bails out only for a daemon already on THESE nodes, and stops any other. Both
        // halves matter: a reconnect gives the controller a new eventN, and skipping the launch
        // because some older daemon is alive is what left the mirror reporting healthy while
        // forwarding nothing.
        assertTrue(command.contains("[ \"\$2\" = '/dev/input/event9' ]"))
        assertTrue(command.contains("[ \"\$3\" = '/dev/input/event2' ]"))
        assertTrue(command.contains("kill -TERM \$p"))
        assertTrue(command.contains("'/dev/input/event9' '/dev/input/event2'"))
        assertTrue(command.contains(" --home-as-back"))
        assertTrue(command.contains(" --combo-hold-kill-app"))
        assertTrue(command.contains(" --virtual-mouse"))
        assertTrue(command.contains("--pid-file '${files.pidFile.absolutePath}'"))
        assertTrue(command.contains("--heartbeat-file '${files.heartbeatFile.absolutePath}'"))
        assertTrue(command.contains("--hidden-state-file '${files.hiddenStateFile.absolutePath}'"))
        assertTrue(command.contains("--config-file '${files.configFile.absolutePath}'"))
        assertTrue(command.contains("--control-fifo '${files.controlFifo.absolutePath}'"))
        // A daemon's argv is read through cat, never redirected into tr: toybox tr spins forever
        // on a /proc file whose process exits after the open, and that held every root command.
        assertFalse(command.contains("< /proc/"))
        assertTrue(command.contains("cat /proc/\$p/cmdline"))
    }

    @Test
    fun startWritesTheConfigTheDaemonWillRead() {
        repository.start(
            MirrorStartRequest(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                homeAsBack = true,
                comboHoldKillApp = false,
                virtualMouse = true,
                touchpadMouse = true,
                quickMenu = true,
                comboTriggers = ComboTriggers.DEFAULT.with(ComboAction.BACK, ComboTrigger(listOf(314, 304))),
                configGeneration = 3L,
            )
        )

        val config = files.configFile.readText()
        assertTrue(config.contains("\"generation\": 3"))
        assertTrue(config.contains("\"home_as_back\": true"))
        assertTrue(config.contains("\"combo_hold_kill_app\": false"))
        assertTrue(config.contains("\"virtual_mouse\": true"))
        assertTrue(config.contains("\"touchpad_mouse\": true"))
        assertTrue(config.contains("\"kill_app\": [314, 315]"))
        assertTrue(config.contains("\"mouse\": [314, 318]"))
        assertTrue(config.contains("\"back\": [314, 304]"))
        assertTrue(config.contains("\"quick_menu\": true"))
        assertTrue(config.contains("\"menu\": [314, 311]"))
        assertTrue(shell.launchedDaemons.single().contains(" --menu-file '${files.menuFile.absolutePath}'"))
    }

    /**
     * The flags in a request come from the snapshot the supervisor decided on. A toggle saved while
     * the launch was in flight has already advanced the stored generation; writing THAT number next
     * to the old flags had the daemon acknowledge a change it never received, so it was never pushed.
     */
    @Test
    fun startWritesTheRequestsGenerationNotTheLatestStoredOne() {
        settings.state = settings.state.copy(configGeneration = 8L)

        repository.start(
            MirrorStartRequest(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                homeAsBack = false,
                comboHoldKillApp = false,
                configGeneration = 7L,
            )
        )

        val config = files.configFile.readText()
        assertTrue(config.contains("\"generation\": 7"))
        assertFalse(config.contains("\"generation\": 8"))
    }

    /**
     * The launch script keeps a daemon already mirroring these nodes. Its heartbeat must survive the
     * start: the daemon reads a missing heartbeat as its owner telling it to leave.
     */
    @Test
    fun startLeavesTheHeartbeatForTheLaunchScriptToClear() {
        files.heartbeatFile.writeText("$now\n")
        files.pidFile.writeText("123\n")

        repository.start(
            MirrorStartRequest(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                homeAsBack = false,
                comboHoldKillApp = false,
            )
        )

        assertTrue(files.heartbeatFile.exists())
        assertTrue(files.pidFile.exists())
        val command = shell.launchedDaemons.single()
        val keep = command.indexOf("exit 0")
        val clear = command.indexOf(
            "rm -f '${files.pidFile.absolutePath}' '${files.heartbeatFile.absolutePath}'",
        )
        val launch = command.indexOf("nice -n -20")
        assertTrue("the stale files are never cleared: $command", clear >= 0)
        assertTrue("cleared before the keep-it guard: $command", keep in 0 until clear)
        assertTrue("cleared after the launch: $command", clear < launch)
    }

    @Test
    fun lateNodesGoToTheDaemonOneLineEach() {
        var sent = ""
        val live = RootMirrorProcessRepository(
            mirrorSettingsRepository = settings,
            files = files,
            shell = shell,
            nowMillis = { now },
            procRoot = procRoot,
            sendCommand = { _, command -> sent = command; true },
        )

        assertTrue(live.hideNodes(listOf("/dev/input/event12", "/dev/input/event3")))
        assertEquals("hide /dev/input/event12\nhide /dev/input/event3\n", sent)
        assertTrue(shell.executed.isEmpty())
    }

    @Test
    fun applyLiveSettingsRewritesTheConfigAndAsksForAReload() {
        var poked: File? = null
        val reloading = RootMirrorProcessRepository(
            mirrorSettingsRepository = settings,
            files = files,
            shell = shell,
            nowMillis = { now },
            procRoot = procRoot,
            sendCommand = { fifo, _ -> poked = fifo; true },
        )

        val delivered = reloading.applyLiveSettings(
            MirrorSettings(
                configGeneration = 9L,
                homeAsBack = true,
                virtualMouse = false,
                touchpadMouse = true,
                comboTriggers = ComboTriggers.DEFAULT.with(ComboAction.MOUSE, ComboTrigger(listOf(310, 311))),
            ),
            ControllerMapping(listOf(Binding(ControlRef.button(304), ControlRef.button(307)))),
        )

        assertTrue(delivered)
        assertEquals(files.controlFifo, poked)
        val config = files.configFile.readText()
        assertTrue(config.contains("\"generation\": 9"))
        assertTrue(config.contains("\"home_as_back\": true"))
        assertTrue(config.contains("\"virtual_mouse\": false"))
        assertTrue(config.contains("\"touchpad_mouse\": true"))
        assertTrue(config.contains("\"mouse\": [310, 311]"))
        assertTrue(config.contains("\"quick_menu\": false"))
        assertTrue(config.contains("\"bindings\": [[0, 304, 0, 0, 307, 0]]"))
        // The reload must never travel through PServer: that queue is serialized process-wide, and
        // keeping a toggle off it is the whole reason the fifo exists.
        assertTrue(shell.executed.isEmpty())
    }

    @Test
    fun appliedConfigGenerationReadsTheDaemonsAcknowledgement() {
        files.heartbeatFile.writeText("$now\ngeneration 12\n")
        files.heartbeatFile.setLastModified(now)

        assertEquals(12L, repository.appliedConfigGeneration())
    }

    @Test
    fun appliedConfigGenerationIsNullWhenTheDaemonNeverReportedOne() {
        // A daemon predating the ack: alive and beating, but with nothing to say about its config.
        files.heartbeatFile.writeText("$now\n")
        files.heartbeatFile.setLastModified(now)

        assertNull(repository.appliedConfigGeneration())
    }

    @Test
    fun heartbeatParsesRumble() {
        files.heartbeatFile.writeText("$now\ngeneration 12\nrumble no_ff\n")
        files.heartbeatFile.setLastModified(now)

        val beat = repository.readHeartbeat()
        assertEquals(12L, beat?.generation)
        assertEquals(RumbleState.NO_FF, beat?.rumble)
        assertEquals(RumbleState.OK, parseHeartbeat(listOf("1", "rumble ok")).rumble)
        assertEquals(RumbleState.OFF, parseHeartbeat(listOf("1", "rumble off")).rumble)
        // A daemon predating rumble, or a word this build doesn't know: nothing to report.
        assertNull(parseHeartbeat(listOf("1", "generation 3")).rumble)
        assertNull(parseHeartbeat(listOf("1", "rumble maybe")).rumble)
    }

    @Test
    fun heartbeatReadsTheInputDriver() {
        assertEquals("sdl ps4", parseHeartbeat(listOf("1", "generation 3", "input sdl ps4")).inputDriver)
        assertEquals("kernel", parseHeartbeat(listOf("1", "input kernel")).inputDriver)
        // A daemon predating the SDL driver says nothing about it.
        assertNull(parseHeartbeat(listOf("1", "generation 3", "rumble ok")).inputDriver)
    }

    @Test
    fun heartbeatReadsTheBattery() {
        assertEquals(PadBattery(62, charging = false), parseHeartbeat(listOf("1", "battery 62")).battery)
        assertEquals(PadBattery(100, charging = true), parseHeartbeat(listOf("1", "battery 100 charging")).battery)
        // An older daemon, a pad that does not say, or something that is not a level.
        assertNull(parseHeartbeat(listOf("1", "input kernel")).battery)
        assertNull(parseHeartbeat(listOf("1", "battery soon")).battery)
        assertNull(parseHeartbeat(listOf("1", "battery 300")).battery)
    }

    // Target kind 3 is the daemon's "nowhere" (BIND_NONE).
    @Test
    fun aSilencedButtonGoesToTheDaemonAsARowOfItsOwn() {
        val mapping = ControllerMapping(listOf(Binding(ControlRef.button(0x135), ControlRef.button(0x130))), silent = setOf(0x132))
        assertFalse(ControllerMapping(silent = setOf(0x132)).isEmpty)
        assertEquals("[0, 309, 0, 0, 304, 0], [0, 306, 0, 3, 0, 0]", mapping.configBindingRows())
    }

    @Test
    fun heartbeatNamesTheExtraButtons() {
        assertEquals(setOf(167, 712), parseHeartbeat(listOf("1", "extras 167 712")).extras)
        assertEquals(emptySet<Int>(), parseHeartbeat(listOf("1", "extras")).extras)
        // An older daemon, or a pad the kernel reads: nothing is known, which is not "none".
        assertNull(parseHeartbeat(listOf("1", "input kernel")).extras)
    }

    @Test
    fun heartbeatCarriesTheOpenPad() {
        val beat = parseHeartbeat(
            listOf(
                "1",
                "input sdl xbox360",
                "pad\tsdl:1-1.2.1:1.0#0\t045e:028e\t030000005e0400008e02000014010000\t\txbox360\t1\t/sys/devices/usb1/1-1/1-1.2/1-1.2.1\tXbox 360 Controller",
            ),
        )
        val pad = beat.openPad
        assertEquals("sdl:1-1.2.1:1.0#0", pad?.source)
        assertEquals("045e:028e", pad?.vendorProduct)
        assertEquals("030000005e0400008e02000014010000", pad?.guid)
        assertEquals("", pad?.serial)
        assertEquals("xbox360", pad?.driver)
        assertEquals(true, pad?.canRumble)
        assertEquals("/sys/devices/usb1/1-1/1-1.2/1-1.2.1", pad?.syspath)
        assertEquals("Xbox 360 Controller", pad?.name)
        // The kernel path reports no pad, and a short line is not a pad.
        assertNull(parseHeartbeat(listOf("1", "input kernel")).openPad)
        assertNull(parseHeartbeat(listOf("1", "pad\tsdl:x#0\t045e:028e")).openPad)
    }

    @Test
    fun configJsonCarriesRumble() {
        repository.start(
            MirrorStartRequest(
                source = "/dev/input/event20",
                target = "/dev/input/event5",
                homeAsBack = false,
                comboHoldKillApp = false,
                rumble = false,
                rumbleStrength = 40,
            ),
        )
        assertTrue(files.configFile.readText().contains("\"rumble\": false"))
        assertTrue(files.configFile.readText().contains("\"rumble_strength\": 40"))
        assertTrue(shell.launchedDaemons.single().contains("--rumble-state-file '${files.rumbleStateFile.absolutePath}'"))

        val live = RootMirrorProcessRepository(
            mirrorSettingsRepository = settings,
            files = files,
            shell = shell,
            nowMillis = { now },
            procRoot = procRoot,
            sendCommand = { _, _ -> true },
        )
        live.applyLiveSettings(MirrorSettings(configGeneration = 4L, rumble = true, rumbleStrength = 70), ControllerMapping())
        assertTrue(files.configFile.readText().contains("\"rumble\": true"))
        assertTrue(files.configFile.readText().contains("\"rumble_strength\": 70"))
    }

    @Test
    fun healRunsWithOnlyRumbleState() {
        // The daemon died with vibrate_input_devices at 1 and nothing hidden: the heal still runs.
        files.rumbleStateFile.writeText("null\n")

        repository.healOrphanedHideNodes()

        val command = shell.executed.single()
        assertTrue(command.contains(" --heal "))
        assertTrue(command.contains("--rumble-state-file '${files.rumbleStateFile.absolutePath}'"))
    }

    // A heartbeat from before the launch is the previous daemon's, not an answer from this one.
    @Test
    fun answeredSinceLaunchWantsAHeartbeatFromAfterTheLaunch() {
        files.heartbeatFile.writeText("${now - 500}\n")
        files.heartbeatFile.setLastModified(now - 500)

        repository.start(MirrorStartRequest(source = "/dev/input/event20", target = "/dev/input/event5", homeAsBack = false, comboHoldKillApp = false))
        assertFalse(repository.answeredSinceLaunch())

        files.heartbeatFile.writeText("$now\n")
        files.heartbeatFile.setLastModified(now)
        assertTrue(repository.answeredSinceLaunch())
    }

    @Test
    fun healRunsWithOnlyUsbState() {
        // The daemon died holding a USB pad it took from xpad: the heal hands it back.
        files.usbStateFile.writeText("1 7 0\n")

        repository.healOrphanedHideNodes()

        val command = shell.executed.single()
        assertTrue(command.contains(" --heal "))
        assertTrue(command.contains("--usb-state-file '${files.usbStateFile.absolutePath}'"))
    }

    @Test
    fun startPassesTheUsbStateFile() {
        repository.start(
            MirrorStartRequest(
                source = "usb:001:007:0",
                target = "/dev/input/event5",
                homeAsBack = false,
                comboHoldKillApp = false,
            ),
        )

        val command = shell.launchedDaemons.single()
        assertTrue(command.contains("'usb:001:007:0' '/dev/input/event5'"))
        assertTrue(command.contains("--usb-state-file '${files.usbStateFile.absolutePath}'"))
    }

    // A mirror busy for a few seconds reads as gone. What is done meanwhile must not make the previous
    // version's daemon, still alive, pass for this one's: nothing would ever replace it.
    @Test
    fun aHealPutsNoNewVersionOnARunningMirror() {
        previousVersionLeftItsDaemon()
        files.hiddenStateFile.writeText("/dev/input/event10 13 74\n")

        repository.healOrphanedHideNodes()

        assertFalse(repository.isRunningBinaryCurrent())
    }

    @Test
    fun aStartThatKeptThePreviousVersionsMirrorIsNotAnUpdate() {
        previousVersionLeftItsDaemon()

        // The launch script finds that daemon on the same nodes and leaves it there, beating again.
        repository.start(MirrorStartRequest(source = "/dev/input/event9", target = "/dev/input/event2", homeAsBack = false, comboHoldKillApp = false))
        writeHeartbeat(ageMs = 0L)

        assertFalse(repository.isRunningBinaryCurrent())
    }

    @Test
    fun onlyAMirrorReallyLaunchedCountsAsThisVersion() {
        repository.start(MirrorStartRequest(source = "/dev/input/event9", target = "/dev/input/event2", homeAsBack = false, comboHoldKillApp = false))

        val command = shell.launchedDaemons.single()
        val record = Regex("echo (\\w{64}) > '([^']+)'").find(command)!!
        assertTrue("recorded for a daemon that was kept: $command", command.indexOf("exit 0") < record.range.first)
        assertTrue("recorded after the launch: $command", record.range.first < command.indexOf("nice -n -20"))
        // Until the script gets there the new mirror is still on its way, not outdated.
        assertTrue(repository.isRunningBinaryCurrent())
        writeHeartbeat(ageMs = 0L)
        assertFalse(repository.isRunningBinaryCurrent())
        File(record.groupValues[2]).writeText(record.groupValues[1] + "\n")
        assertTrue(repository.isRunningBinaryCurrent())
    }

    private fun previousVersionLeftItsDaemon() {
        files.installedBinary.parentFile!!.mkdirs()
        files.installedBinary.writeText("previous version")
    }

    @Test
    fun healIsNoOpWhenNoHiddenStateFile() {
        repository.healOrphanedHideNodes()

        assertTrue(shell.executed.isEmpty())
    }

    @Test
    fun healIsNoOpWhenHiddenStateFileEmpty() {
        files.hiddenStateFile.writeText("")

        repository.healOrphanedHideNodes()

        assertTrue(shell.executed.isEmpty())
    }

    @Test
    fun healRunsDaemonHealModeWhenHiddenStateFilePresent() {
        files.hiddenStateFile.writeText("/dev/input/event10 13 74\n")

        repository.healOrphanedHideNodes()

        val command = shell.executed.single()
        assertTrue(command.contains(" --heal "))
        assertTrue(command.contains("--hidden-state-file '${files.hiddenStateFile.absolutePath}'"))
    }

    @Test
    fun startPassesHideNodeArgForEachHiddenNode() {
        repository.start(
            MirrorStartRequest(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                homeAsBack = false,
                comboHoldKillApp = false,
                hideNodes = listOf("/dev/input/event10", "/dev/input/event11"),
            )
        )

        val command = shell.launchedDaemons.single()
        assertTrue(command.contains("--hide-node '/dev/input/event10'"))
        assertTrue(command.contains("--hide-node '/dev/input/event11'"))
    }

    @Test
    fun startOmitsHideNodeArgWhenNoNodesToHide() {
        repository.start(
            MirrorStartRequest(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                homeAsBack = false,
                comboHoldKillApp = false,
            )
        )

        assertFalse(shell.launchedDaemons.single().contains("--hide-node"))
        assertFalse(shell.launchedDaemons.single().contains("--nintendo-layout"))
    }

    @Test
    fun startPassesNintendoLayoutWhenTheTargetIsInThatMode() {
        repository.start(
            MirrorStartRequest(
                source = "/dev/input/event9",
                target = "/dev/input/event2",
                homeAsBack = false,
                comboHoldKillApp = false,
                nintendoLayout = true,
            )
        )

        assertTrue(shell.launchedDaemons.single().contains(" --nintendo-layout"))
    }

    @Test
    fun startThrowsWhenLaunchCommandIsNotDelivered() {
        shell.deliver = false

        assertThrows(IllegalStateException::class.java) {
            repository.start(
                MirrorStartRequest(
                    source = "/dev/input/event9",
                    target = "/dev/input/event2",
                    homeAsBack = false,
                    comboHoldKillApp = false,
                )
            )
        }
    }

    @Test
    fun stopDeliversStopCommand() {
        repository.stop()

        assertEquals(listOf(STOP_MIRROR_COMMAND), shell.executed)
    }

    @Test
    fun stopThrowsWhenStopCommandIsNotDelivered() {
        shell.deliver = false

        assertThrows(IllegalStateException::class.java) { repository.stop() }
    }

    // -- helpers -------------------------------------------------------------------

    private fun writeHeartbeat(ageMs: Long) {
        files.heartbeatFile.writeText("$now\n")
        files.heartbeatFile.setLastModified(now - ageMs)
    }

    private fun writeProcStat(pid: Int, state: String) {
        val procDir = File(procRoot, pid.toString())
        procDir.mkdirs()
        File(procDir, "stat").writeText("$pid (input_mirror) $state 1 $pid $pid 0 -1\n")
    }

    @Test
    fun captureLogReadsMonitorLines() {
        assertEquals(CaptureResult.Forwarded(1, 305, 1), parseCaptureLine("out 1 305 1"))
        assertEquals(CaptureResult.Forwarded(3, 0, -42), parseCaptureLine("out 3 0 -42"))
        assertEquals(null, parseCaptureLine("out 3 x 1"))
        assertEquals(CaptureResult.AxisRange(0, -32768, 32767, 0), parseCaptureLine("range 0 -32768 32767 0"))
        assertEquals(null, parseCaptureLine("range 0 x 32767 0"))
    }

    @Test
    fun parsesWhatAChordStepReports() {
        assertEquals(CaptureResult.Chord(listOf(314, 305)), parseCaptureLine("chord 314 305"))
        assertEquals(CaptureResult.Chord(listOf(316)), parseCaptureLine("chord 316"))
        assertEquals(CaptureResult.ChordAxis, parseCaptureLine("chord_axis"))
        assertEquals(null, parseCaptureLine("chord x"))
    }

    private companion object {
        val FAKE_BINARY = "fake-binary".toByteArray()
    }

    // The clock went back after the last beat: a dead daemon would read as alive until it caught up.
    @Test
    fun aHeartbeatFromTheFutureIsNotFresh() {
        writeHeartbeat(ageMs = -60_000L)
        assertFalse(repository.isRunning())
        assertNull(repository.readHeartbeat())
        // A file system rounding up is no clock change.
        writeHeartbeat(ageMs = -500L)
        assertTrue(repository.isRunning())
    }

    @Test
    fun aStartInTheFutureHasNoGrace() {
        settings.state = MirrorSettings(expectedRunning = true, startedAt = now + 60_000L)
        assertFalse(repository.isRunning())
    }

    // Still opening its pad, a daemon can yet fail: alive, so nothing launches another, but no mirror.
    @Test
    fun aDaemonStillOpeningItsPadIsAliveButHasNotAnswered() {
        files.heartbeatFile.writeText("$now\nstate opening\ngeneration 3\n")
        files.heartbeatFile.setLastModified(now)
        assertTrue(repository.isRunning())
        assertFalse(repository.answeredSinceLaunch())
        assertNull(repository.appliedConfigGeneration())

        files.heartbeatFile.writeText("$now\nstate running\ngeneration 3\n")
        files.heartbeatFile.setLastModified(now)
        assertTrue(repository.answeredSinceLaunch())
        assertEquals(3L, repository.appliedConfigGeneration())
    }
}

private class FakeSettingsRepository(
    var state: MirrorSettings = MirrorSettings(),
) : MirrorSettingsRepository {
    override fun getSettings(): MirrorSettings = state

    override fun bumpConfigGeneration() {
        state = state.copy(configGeneration = state.configGeneration + 1)
    }

    override fun saveStarted(request: MirrorStartRequest, startedAt: Long) {
        state = state.copy(
            source = request.source,
            target = request.target,
            sourceGuid = request.sourceGuid,
            targetGuid = request.targetGuid,
            expectedRunning = true,
            startedAt = startedAt,
        )
    }

    override fun addStartedHideNodes(nodes: List<String>) {
        state = state.copy(startedHideNodes = state.startedHideNodes + nodes)
    }

    override fun setExpectedRunning(expectedRunning: Boolean) {
        state = state.copy(expectedRunning = expectedRunning)
    }

    override fun setHomeAsBackEnabled(enabled: Boolean) {
        state = state.copy(homeAsBack = enabled)
    }

    override fun setComboHoldKillAppEnabled(enabled: Boolean) {
        state = state.copy(comboHoldKillApp = enabled)
    }

    override fun setPopupMessagesEnabled(enabled: Boolean) {
        state = state.copy(popupMessages = enabled)
    }

    override fun setQuickMenuEnabled(enabled: Boolean) {
        state = state.copy(quickMenu = enabled)
    }

    override fun setTouchpadMouseEnabled(enabled: Boolean) {
        state = state.copy(touchpadMouse = enabled)
    }

    override fun setVirtualMouseEnabled(enabled: Boolean) {
        state = state.copy(virtualMouse = enabled)
    }

    override fun setRumbleStrength(percent: Int) {
        state = state.copy(rumbleStrength = percent)
    }

    override fun setRumbleEnabled(enabled: Boolean) {
        state = state.copy(rumble = enabled)
    }

    override fun setComboTrigger(action: ComboAction, trigger: ComboTrigger) {
        state = state.copy(
            comboTriggers = state.comboTriggers.with(action, trigger),
            configGeneration = state.configGeneration + 1,
        )
    }

    override fun resetComboTriggers() {
        state = state.copy(comboTriggers = ComboTriggers.DEFAULT, configGeneration = state.configGeneration + 1)
    }

    override fun setAutoMirrorEnabled(enabled: Boolean) {
        state = state.copy(autoMirrorEnabled = enabled)
    }

    override fun setManualInternalController(guid: String?) {
        state = state.copy(manualInternalGuid = guid)
    }

    override fun setManualExternalController(guid: String?, name: String?, id: String?) {
        state = state.copy(manualExternalGuid = guid, manualExternalName = name, manualExternalId = id)
    }

    override fun setFavoriteExternalController(id: String?, name: String?) {
        state = state.copy(favoriteExternalId = id, favoriteExternalName = name)
    }
}

private class RecordingShell : MirrorShell {
    var deliver = true
    val executed = mutableListOf<String>()
    val launchedDaemons = mutableListOf<String>()

    override val isAvailable: Boolean = true

    override fun exec(command: String): Boolean {
        executed += command
        return deliver
    }

    override fun read(command: String): String = ""

    override fun launchDaemon(command: String): Boolean {
        launchedDaemons += command
        return deliver
    }
}
