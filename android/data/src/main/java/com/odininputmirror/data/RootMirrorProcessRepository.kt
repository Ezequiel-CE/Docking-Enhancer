package com.odininputmirror.data

import android.system.Os
import android.system.OsConstants
import com.odininputmirror.domain.model.CaptureKind
import com.odininputmirror.domain.model.CaptureRead
import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.ControllerMapping
import com.odininputmirror.domain.model.DaemonHeartbeat
import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest
import com.odininputmirror.domain.model.PadBattery
import com.odininputmirror.domain.model.RumbleState
import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class RootMirrorProcessRepository(
    private val mirrorSettingsRepository: MirrorSettingsRepository,
    private val files: InputMirrorFiles,
    private val shell: MirrorShell = UnavailableShell,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val procRoot: File = File("/proc"),
    // Injected like the shell above: android.system.Os is a stub on the JVM, and this path deserves
    // to stay unit-testable.
    private val sendCommand: (File, String) -> Boolean = ::writeControlCommand,
) : MirrorProcessRepository {

    override fun isRunningBinaryCurrent(): Boolean {
        // Launched by this process and not up yet: the script has not got to recording it.
        if (launchedAt != 0L && !answeredSinceLaunch()) return true
        return runCatching {
            // No record: launched by a version that kept none.
            files.launchedBinaryFile.takeIf { it.exists() }?.readText()?.trim() == files.bundledBinaryId
        }.getOrDefault(true)
    }

    override fun start(request: MirrorStartRequest) {
        launchedAt = nowMillis()
        val binary = files.ensureBinaryInstalled()

        // Hand the daemon its config up front so a fresh start and a hot reload read the same
        // document. The command-line flags below stay as the fallback the daemon uses when the file
        // is missing or unreadable — they are what the e2e harness drives it with.
        //
        // The generation comes from the request, not from a fresh read of the settings: the flags
        // below were taken from the snapshot the decision was made on, and pairing them with a newer
        // generation would have the daemon acknowledge a toggle it never received.
        files.writeConfig(
            configJson(
                generation = request.configGeneration,
                homeAsBack = request.homeAsBack,
                comboHoldKillApp = request.comboHoldKillApp,
                virtualMouse = request.virtualMouse,
                touchpadMouse = request.touchpadMouse,
                quickMenu = request.quickMenu,
                rumble = request.rumble,
                rumbleStrength = request.rumbleStrength,
                triggers = request.comboTriggers,
                mapping = request.mapping,
            ),
        )
        files.ensureControlFifo()
        // Ours before the script, which runs as root, writes it: a file of root's could not be read back.
        if (!files.launchedBinaryFile.exists()) files.launchedBinaryFile.writeText("")

        val configArg = " --config-file ${files.configFile.absolutePath.shellQuote()}"
        val controlFifoArg = " --control-fifo ${files.controlFifo.absolutePath.shellQuote()}"
        val captureArg = " --capture-file ${files.captureFile.absolutePath.shellQuote()}"
        val menuArg = " --menu-file ${files.menuFile.absolutePath.shellQuote()}"
        val homeAsBackArg = if (request.homeAsBack) " --home-as-back" else ""
        val comboHoldKillAppArg = if (request.comboHoldKillApp) " --combo-hold-kill-app" else ""
        val virtualMouseArg = if (request.virtualMouse) " --virtual-mouse" else ""
        val nintendoLayoutArg = if (request.nintendoLayout) " --nintendo-layout" else ""
        val hideNodeArgs = request.hideNodes.joinToString("") { " --hide-node ${it.shellQuote()}" }
        val hiddenStateArg = " --hidden-state-file ${files.hiddenStateFile.absolutePath.shellQuote()}" +
            " --rumble-state-file ${files.rumbleStateFile.absolutePath.shellQuote()}" +
            " --usb-state-file ${files.usbStateFile.absolutePath.shellQuote()}"
        val pidFileArg = " --pid-file ${files.pidFile.absolutePath.shellQuote()}"
        val heartbeatFileArg = " --heartbeat-file ${files.heartbeatFile.absolutePath.shellQuote()}"
        // Foreground invocation only; launchDaemon backgrounds it appropriately per backend. The
        // binary writes (and chmods) its own pid/heartbeat files via --pid-file/--heartbeat-file,
        // so no `echo $! > pidfile` bookkeeping is needed here.
        //
        //
        // Its output is appended to the daemon log. The braces are what make that stick: the launcher
        // sends the whole line to /dev/null afterwards, and a redirect INSIDE the group is applied
        // after the group's own, so it wins for the daemon alone.
        val invocation =
            "nice -n -20 ${binary.absolutePath.shellQuote()} ${request.source.shellQuote()} ${request.target.shellQuote()}$homeAsBackArg$comboHoldKillAppArg$virtualMouseArg$nintendoLayoutArg$hideNodeArgs$hiddenStateArg$configArg$controlFifoArg$captureArg$menuArg$pidFileArg$heartbeatFileArg"
        //
        // A mirror that dies by a signal leaves its buttons down on the handheld's own pad. The app would
        // only notice seconds later, so the script heals it at once; the daemon's own lock keeps that
        // from a mirror that has taken its place.
        val log = ">>${files.daemonLogFile.absolutePath.shellQuote()} 2>&1"
        // Even a normal exit can leave a failed rumble restore behind. Retry while the
        // launcher is still alive, independently of the app and its next supervisor tick.
        val pendingRumble = files.rumbleStateFile.absolutePath.shellQuote()
        val launch = "{ $invocation $log; { [ \$? -gt 128 ] || [ -s $pendingRumble ]; } && ${healCommand(binary)} $log; }"
        files.prepareDaemonLog(
            "=== ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(nowMillis()))} " +
                "start ${request.source} -> ${request.target}" +
                (if (request.hideNodes.isEmpty()) "" else " hide=${request.hideNodes.joinToString(",")}") +
                (if (request.nintendoLayout) " nintendo-layout" else "") +
                " ===",
        )

        // Only skip the launch for a daemon already mirroring THESE nodes.
        //
        // The old guard skipped for any live input_mirror at all, which turned a reconnect into a
        // dead mirror: the controller comes back as a different eventN, the supervisor asks for the
        // new one, and the guard sees the previous daemon — still alive, holding a file descriptor to
        // a node that no longer exists — and quietly does nothing. Nobody was wrong and nothing
        // worked. Matching on the argument list makes "already running" mean what it should, and
        // stops the stale one so its replacement can take the grab.
        val command = buildString {
            append("for p in \$(pidof input_mirror 2>/dev/null); do ")
            // The daemon's own argv, where $1 is the binary and $2/$3 are the source and target it
            // opened. Compared exactly rather than by pattern: a substring match would call a daemon
            // on /dev/input/event1 a match for a request for event10.
            // Through cat: toybox tr, fed a /proc file whose process exits after the open, spins
            // forever, and holds every root command behind it.
            append("set -- \$(cat /proc/\$p/cmdline 2>/dev/null | tr '\\0' ' '); ")
            append("[ \"\$2\" = ${request.source.shellQuote()} ] && ")
            append("[ \"\$3\" = ${request.target.shellQuote()} ] && exit 0; ")
            append("kill -TERM \$p 2>/dev/null; ")
            append("done; ")
            // Give a daemon we just signalled time to restore what it hid and drop its grab, or the
            // replacement races it for the EVIOCGRAB and loses.
            append("i=0; while pidof input_mirror >/dev/null 2>&1 && [ \$i -lt 20 ]; do sleep 0.1; i=\$((i+1)); done; ")
            // Clear the previous run's pid and heartbeat only now, on the path that really launches.
            // Doing it in the app, before the guard above, also deleted the heartbeat of the daemon
            // the guard decides to keep — and that daemon reads a missing heartbeat as its owner
            // telling it to leave, so the "kept" mirror shut itself down five seconds later.
            append("rm -f ${files.pidFile.absolutePath.shellQuote()} ${files.heartbeatFile.absolutePath.shellQuote()}; ")
            append("echo ${files.bundledBinaryId} > ${files.launchedBinaryFile.absolutePath.shellQuote()}; ")
            append(launch)
        }
        if (!shell.launchDaemon(command)) {
            throw IllegalStateException("PServer could not deliver the mirror launch command")
        }
    }

    // Restore any node a crashed/killed daemon left hidden (its /dev node unlinked but never
    // restored), so the external controller reappears and the supervisor can start a fresh mirror,
    // and the vibration setting it switched, so the handheld vibrates again. Cheap no-op when there's
    // nothing to heal — only reaches PServer when a state file is present and non-empty. Runs the
    // daemon in its [--heal] mode, which restores and clears the files.
    override fun healOrphanedHideNodes() {
        val stateFile = files.hiddenStateFile
        val rumbleFile = files.rumbleStateFile
        val hiddenOwed = stateFile.exists() && stateFile.length() > 0L
        val rumbleOwed = rumbleFile.exists()
        val usbFile = files.usbStateFile
        val usbOwed = usbFile.exists()
        if (!hiddenOwed && !rumbleOwed && !usbOwed) {
            return
        }
        val binary = files.ensureBinaryInstalled()
        // Never heal while a daemon is alive. isRunning() judges liveness by heartbeat freshness, so
        // a mirror starved of CPU for a few seconds reads as dead — healing on that would recreate
        // the very node it still has hidden and hand the framework a duplicate pad mid-session. The
        // daemon restores its own nodes on exit, so a live one is never the orphan we are after.
        shell.exec(
            "pidof input_mirror >/dev/null 2>&1 && exit 0; ${healCommand(binary)}"
        )
    }

    private fun healCommand(binary: File) =
        "${binary.absolutePath.shellQuote()} --heal --hidden-state-file ${files.hiddenStateFile.absolutePath.shellQuote()}" +
            " --rumble-state-file ${files.rumbleStateFile.absolutePath.shellQuote()}" +
            " --usb-state-file ${files.usbStateFile.absolutePath.shellQuote()}"

    override fun stop() {
        if (!shell.exec(STOP_MIRROR_COMMAND)) {
            throw IllegalStateException("PServer could not deliver the mirror stop command")
        }
    }

    override fun isRunning(): Boolean {
        val settings = mirrorSettingsRepository.getSettings()
        val startingGrace = settings.expectedRunning &&
            nowMillis() - settings.startedAt in 0 until STARTING_GRACE_MS
        if (isHeartbeatFresh()) {
            return true
        }
        if (!startingGrace) {
            return false
        }

        val pid = runCatching { files.pidFile.readText().trim().toIntOrNull() }.getOrNull()
            ?: return startingGrace
        val procDir = File(procRoot, pid.toString())
        if (!procDir.exists()) {
            return startingGrace
        }

        val state = readProcessState(pid)
        if (state == "Z") {
            files.pidFile.delete()
            mirrorSettingsRepository.setExpectedRunning(false)
            return false
        }

        return true
    }

    override fun clearProcessFiles() {
        files.clearProcessFiles()
    }

    // Write the document first, then poke: the daemon only re-reads on the poke, so the file is
    // always complete by the time it looks. Both halves stay clear of PServer — the app owns the
    // config and the fifo — which is what keeps a toggle off the serialized transaction queue.
    override fun applyLiveSettings(settings: MirrorSettings, mapping: ControllerMapping): Boolean {
        files.writeConfig(
            configJson(
                generation = settings.configGeneration,
                homeAsBack = settings.homeAsBack,
                comboHoldKillApp = settings.comboHoldKillApp,
                virtualMouse = settings.virtualMouse,
                touchpadMouse = settings.touchpadMouse,
                quickMenu = settings.quickMenu,
                rumble = settings.rumble,
                rumbleStrength = settings.rumbleStrength,
                triggers = settings.comboTriggers,
                mapping = mapping,
            ),
        )
        return sendCommand(files.ensureControlFifo(), RELOAD_COMMAND)
    }

    override fun hideNodes(nodes: List<String>): Boolean =
        sendCommand(files.ensureControlFifo(), nodes.joinToString("") { "$HIDE_COMMAND$it\n" })

    override fun beginCapture(kind: CaptureKind): Boolean {
        val command = when (kind) {
            CaptureKind.BUTTON -> CAPTURE_BUTTON_COMMAND
            CaptureKind.STICK -> CAPTURE_STICK_COMMAND
            CaptureKind.CHORD -> CAPTURE_CHORD_COMMAND
        }
        return sendCommand(files.ensureControlFifo(), command)
    }

    override fun endCapture(): Boolean = sendCommand(files.ensureControlFifo(), CAPTURE_OFF_COMMAND)

    override fun beginMonitor(): Boolean = sendCommand(files.ensureControlFifo(), MONITOR_ON_COMMAND)

    override fun endMonitor(): Boolean = sendCommand(files.ensureControlFifo(), MONITOR_OFF_COMMAND)

    override fun testRumble(): Boolean = sendCommand(files.ensureControlFifo(), RUMBLE_TEST_COMMAND)

    override fun clearCaptures() {
        files.captureFile.delete()
    }

    // The log is append-only and the caller carries the offset, so two presses in quick succession
    // both survive — which a single-value file the daemon rewrote would not manage.
    override fun readCaptures(offset: Long): CaptureRead {
        val file = files.captureFile
        val length = if (file.exists()) file.length() else 0L
        // A shorter file than we last read means it was cleared under us (a new wizard run); start
        // over rather than seeking past the end.
        val start = if (offset > length) 0L else offset
        if (length <= start) {
            return CaptureRead(offset = length)
        }

        val bytes = runCatching {
            file.inputStream().use { stream ->
                // position(), not skip(): skip is free to move fewer bytes than asked, and a short
                // one here would misalign this offset and every offset derived from it afterwards.
                stream.channel.position(start)
                stream.readBytes()
            }
        }.getOrNull() ?: return CaptureRead(offset = start)

        // Only whole lines: a line still being appended is picked up on the next read. The cut is
        // found in BYTES because that is what the offset counts — measuring the decoded string would
        // drift by one per multi-byte character the moment the log stopped being pure ASCII.
        val lastNewline = bytes.lastIndexOf('\n'.code.toByte())
        if (lastNewline < 0) {
            return CaptureRead(offset = start)
        }

        val results = bytes.decodeToString(0, lastNewline)
            .lineSequence()
            .mapNotNull { parseCaptureLine(it) }
            .toList()
        // Advanced even when nothing parsed, so a line this build doesn't understand is stepped over
        // rather than re-read forever.
        return CaptureRead(results = results, offset = start + lastNewline + 1)
    }

    // Nothing while the pad is still being opened: the daemon is not listening to its fifo yet.
    override fun appliedConfigGeneration(): Long? = readHeartbeat()?.takeUnless { it.opening }?.generation

    // When the latest start() began. The launch script deletes the old heartbeat and the new daemon
    // writes its own, so one modified since then is this daemon's.
    @Volatile
    private var launchedAt = 0L

    // A launch "after" now is one from before the clock was set back; any fresh beat answers it.
    override fun answeredSinceLaunch(): Boolean =
        readHeartbeat()?.opening == false &&
            (launchedAt > nowMillis() || files.heartbeatFile.lastModified() >= launchedAt)

    override fun readHeartbeat(): DaemonHeartbeat? {
        if (!isHeartbeatFresh()) {
            return null
        }
        return runCatching { files.heartbeatFile.useLines { parseHeartbeat(it.toList()) } }.getOrNull()
    }

    private fun isHeartbeatFresh(): Boolean {
        val heartbeatFile = files.heartbeatFile
        // An empty file means the daemon touched nothing yet (or never started); treat it as not
        // running rather than trusting a fresh mtime.
        if (!heartbeatFile.exists() || heartbeatFile.length() == 0L) {
            return false
        }

        return nowMillis() - heartbeatFile.lastModified() in -HEARTBEAT_FUTURE_MS..HEARTBEAT_STALE_MS
    }

    private fun readProcessState(pid: Int): String? {
        return runCatching {
            val stat = File(procRoot, "$pid/stat").readText()
            val stateStart = stat.lastIndexOf(") ") + 2
            stat.substring(stateStart).trim().split(Regex("\\s+")).firstOrNull()
        }.getOrNull()
    }
}

// One line of the daemon's capture log. Unknown verbs are ignored rather than treated as an error,
// so an older app talking to a newer daemon skips what it doesn't understand instead of failing.
internal fun parseCaptureLine(line: String): CaptureResult? {
    val parts = line.trim().split(' ').filter { it.isNotBlank() }
    return when {
        parts.size == 2 && parts[0] == "button" ->
            parts[1].toIntOrNull()?.let { CaptureResult.Button(it) }

        parts.size == 3 && parts[0] == "axis_button" -> {
            val code = parts[1].toIntOrNull()
            val sign = parts[2].toIntOrNull()
            if (code != null && sign != null) CaptureResult.AxisButton(code, sign) else null
        }

        parts.size == 5 && parts[0] == "stick" -> {
            val values = parts.drop(1).map { it.toIntOrNull() }
            if (values.any { it == null }) {
                null
            } else {
                CaptureResult.Stick(values[0]!!, values[1]!!, values[2]!!, values[3]!!)
            }
        }

        parts.size in 2..3 && parts[0] == "chord" -> {
            val codes = parts.drop(1).map { it.toIntOrNull() }
            if (codes.any { it == null }) null else CaptureResult.Chord(codes.filterNotNull())
        }

        parts == listOf("chord_axis") -> CaptureResult.ChordAxis

        parts.size == 4 && parts[0] == "out" -> {
            val values = parts.drop(1).map { it.toIntOrNull() }
            if (values.any { it == null }) null else CaptureResult.Forwarded(values[0]!!, values[1]!!, values[2]!!)
        }

        parts.size == 5 && parts[0] == "range" -> {
            val values = parts.drop(1).mapNotNull { it.toIntOrNull() }
            if (values.size != 4) null else CaptureResult.AxisRange(values[0], values[1], values[2], values[3])
        }

        else -> null
    }
}

// The heartbeat past its first line: "key value" pairs. Unknown keys and values are skipped, so an
// older app reading a newer daemon just sees less.
internal fun parseHeartbeat(lines: List<String>): DaemonHeartbeat {
    fun valueOf(prefix: String) = lines.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()
    return DaemonHeartbeat(
        generation = valueOf(GENERATION_PREFIX)?.toLongOrNull(),
        rumble = when (valueOf(RUMBLE_PREFIX)) {
            "ok" -> RumbleState.OK
            "no_ff" -> RumbleState.NO_FF
            "off" -> RumbleState.OFF
            else -> null
        },
        inputDriver = valueOf(INPUT_PREFIX)?.takeIf { it.isNotEmpty() },
        openPad = lines.firstNotNullOfOrNull { parseSdlPadLine(it) },
        opening = valueOf(STATE_PREFIX) == "opening",
        battery = valueOf(BATTERY_PREFIX)?.let(::parseBattery),
        extras = valueOf(EXTRAS_PREFIX)?.split(' ')?.mapNotNull { it.toIntOrNull() }?.toSet(),
    )
}

// "62" or "62 charging".
private fun parseBattery(value: String): PadBattery? {
    val parts = value.split(' ')
    val percent = parts[0].toIntOrNull()?.takeIf { it in 0..100 } ?: return null
    return PadBattery(percent, charging = parts.getOrNull(1) == "charging")
}

// An empty binding table is written out rather than omitted: the daemon rebuilds its table from
// whatever the document names, so leaving the key out clears the mapping instead of keeping it.
//
// Every value here is a boolean or a number the app itself produced, so there is nothing to escape
// and no reason to pull in a JSON library for four fields. The daemon reads it with a scanner of
// matching simplicity.
private fun configJson(
    generation: Long,
    homeAsBack: Boolean,
    comboHoldKillApp: Boolean,
    virtualMouse: Boolean,
    touchpadMouse: Boolean,
    quickMenu: Boolean,
    rumble: Boolean,
    rumbleStrength: Int,
    triggers: ComboTriggers,
    mapping: ControllerMapping,
): String = """
    {
      "generation": $generation,
      "home_as_back": $homeAsBack,
      "combo_hold_kill_app": $comboHoldKillApp,
      "virtual_mouse": $virtualMouse,
      "touchpad_mouse": $touchpadMouse,
      "quick_menu": $quickMenu,
      "rumble": $rumble,
      "rumble_strength": $rumbleStrength,
      "triggers": {
        "kill_app": ${triggers.killApp.codes},
        "mouse": ${triggers.mouse.codes},
        "back": ${triggers.back.codes},
        "menu": ${triggers.menu.codes}
      },
      "mapping": {
        "bindings": [${mapping.configBindingRows()}]
      }
    }
""".trimIndent()

/**
 * Ask the daemon to re-read its config.
 *
 * O_NONBLOCK is the load-bearing part: opening a fifo for writing normally blocks until a reader
 * shows up, so a daemon that has died would hang whoever toggled a switch, forever. Non-blocking
 * turns "nobody is listening" into an immediate failure, which is exactly the signal the caller
 * needs to fall back to a restart.
 */
internal fun writeControlCommand(fifo: File, command: String): Boolean {
    val descriptor = runCatching {
        Os.open(fifo.absolutePath, OsConstants.O_WRONLY or OsConstants.O_NONBLOCK, 0)
    }.getOrNull() ?: return false

    return try {
        // Well under PIPE_BUF, so the kernel delivers it as one indivisible chunk and the daemon
        // never reads half a command.
        val payload = command.toByteArray()
        Os.write(descriptor, payload, 0, payload.size)
        true
    } catch (_: Exception) {
        false
    } finally {
        runCatching { Os.close(descriptor) }
    }
}
