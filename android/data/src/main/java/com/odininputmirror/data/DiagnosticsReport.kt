package com.odininputmirror.data

import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One plain-text file with everything needed to diagnose a report from hardware we do not have.
 *
 * Built for the bug that cannot be reproduced here: "my controller is not detected". Answering it
 * needs what the kernel sees (/proc/bus/input/devices), what Android sees (every input device, not
 * only the ones we kept, since the question is usually why one was dropped), what the app decided
 * from both, and what the daemon said when it ran. Each section is gathered on its own and a failure
 * in one is written into the report instead of losing the rest.
 *
 * Bluetooth addresses and serial numbers are masked before anything leaves the device: the report is
 * meant to be pasted into a public issue. See [maskAddresses].
 */
internal class DiagnosticsReport(
    private val graph: InputMirrorGraph,
    private val shell: MirrorShell,
    private val files: InputMirrorFiles,
) {
    fun build(appSummary: String): String {
        val report = buildString {
            line("Docking Enhancer diagnostics")
            line("Generated: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}")
            line(appSummary)
            section("Device") { deviceInfo() }
            section("Status") { status() }
            section("Controllers the app resolved") { resolvedControllers() }
            section("Android input devices") { androidInputDevices() }
            section("/proc/bus/input/devices") { procInputDevices() }
            section("Daemon output") { daemonLog() }
            section("App log") { AppLog.read().ifBlank { "(empty)" } }
        }
        return maskAddresses(report)
    }

    private fun deviceInfo(): String = buildString {
        line("Manufacturer: ${Build.MANUFACTURER}")
        line("Brand: ${Build.BRAND}")
        line("Model: ${Build.MODEL}")
        line("Device: ${Build.DEVICE}")
        line("Product: ${Build.PRODUCT}")
        line("Hardware: ${Build.HARDWARE}")
        line("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        line("Build: ${Build.DISPLAY}")
        line("Fingerprint: ${Build.FINGERPRINT}")
    }

    private fun status(): String = buildString {
        line("PServer available: ${graph.isSupportedDevice}")
        line("PServer registered but unresponsive: ${graph.isServiceUnresponsive}")
        line("Docked: ${runCatching { graph.dockStateRepository.isDockActive() }.getOrElse { "error: $it" }}")
        line("Mirror running: ${runCatching { graph.processRepository.isRunning() }.getOrElse { "error: $it" }}")
        line("Settings: ${graph.settingsRepository.getSettings()}")
    }

    private fun resolvedControllers(): String {
        val devices = graph.inputDeviceRepository.getConnectedControllers()
        if (devices.isEmpty()) return "(none)"
        return devices.joinToString("\n") { it.toString() }
    }

    // Every device, gamepad or not, kept or not: a pad the app ignored shows up here and nowhere
    // else, along with the sources and key/axis support that decided its fate.
    private fun androidInputDevices(): String = buildString {
        InputDevice.getDeviceIds().forEach { id ->
            val device = InputDevice.getDevice(id) ?: return@forEach
            line(
                "#$id \"${device.name}\" vendor=0x%04x product=0x%04x sources=0x%08x virtual=%s controllerNumber=%d".format(
                    device.vendorId,
                    device.productId,
                    device.sources,
                    device.isVirtual,
                    device.controllerNumber,
                ) + if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) " external=${device.isExternal}" else "",
            )
            val axes = device.motionRanges.map { MotionEvent.axisToString(it.axis).removePrefix("AXIS_") }.distinct()
            if (axes.isNotEmpty()) line("    axes: ${axes.joinToString(" ")}")
            val supported = device.hasKeys(*PROBE_KEYS.map { it.first }.toIntArray())
            val keys = PROBE_KEYS.filterIndexed { index, _ -> supported.getOrElse(index) { false } }
            if (keys.isNotEmpty()) line("    keys: ${keys.joinToString(" ") { it.second }}")
        }
    }

    private fun procInputDevices(): String {
        // Through the privileged shell when there is one, since the app's own domain may not be
        // allowed to read it; directly otherwise, which is the only way on an unsupported device.
        val viaShell = if (shell.isAvailable) shell.read("cat /proc/bus/input/devices") else ""
        if (viaShell.isNotBlank()) return viaShell.trimEnd()
        return runCatching { File("/proc/bus/input/devices").readText().trimEnd() }
            .getOrElse { "(unreadable: $it)" }
    }

    private fun daemonLog(): String {
        val text = listOf(files.previousDaemonLogFile, files.daemonLogFile)
            .filter { it.exists() }
            .joinToString("") { runCatching { it.readText() }.getOrDefault("") }
        return text.trimEnd().ifBlank { "(empty: the mirror has not been started since logging began)" }
    }

    private inline fun StringBuilder.section(title: String, body: () -> String) {
        line("")
        line("===== $title =====")
        line(runCatching(body).getOrElse { "(could not collect: $it)" }.trimEnd())
    }

    private fun StringBuilder.line(text: String) {
        append(text).append('\n')
    }

    companion object {
        private val MAC = Regex("(?i)\\b[0-9a-f]{2}([:-])[0-9a-f]{2}\\1[0-9a-f]{2}\\1[0-9a-f]{2}\\1[0-9a-f]{2}\\1[0-9a-f]{2}\\b")

        /**
         * Replace every address and serial with a mark, the address keeping its vendor prefix.
         *
         * The prefix still says what kind of radio it is, and the mark still lets a reader see that two
         * lines name the same controller, which is most of what the address is for in a diagnosis. It is
         * drawn anew for each report.
         */
        internal fun maskAddresses(text: String): String {
            val marks = Marks()
            // Serials go by where they appear, then everywhere else the same one does: the app log, the
            // saved settings and the daemon's pad line carry it too, in either case.
            val serials = SERIALS.flatMap { it.findAll(text) }.map { it.groupValues[1].trim() }
                .filterNot { it.isEmpty() || MAC.matches(it) }
                .map { it.lowercase() }.toSet()
                .sortedByDescending { it.length }
            var masked = SERIALS.fold(text) { current, pattern ->
                pattern.replace(current) { match ->
                    val serial = match.groupValues[1]
                    if (serial.isBlank() || serial.startsWith("#") || MAC.matches(serial.trim())) {
                        match.value
                    } else {
                        match.value.removeSuffix(serial) + marks.of(serial)
                    }
                }
            }
            // A very short one ("1", "0001") would also match things that are no serial.
            serials.filter { it.length >= MIN_SERIAL_ANYWHERE }.forEach { serial ->
                masked = masked.replace(serial, marks.of(serial), ignoreCase = true)
            }
            return MAC.replace(masked) { match -> match.value.take(9) + marks.of(match.value) }
        }

        // The kernel's "Uniq=" line, which runs to its end, and the ids the app makes of it ("uniq/x",
        // "054c:09cc/sn/x").
        private val SERIALS = listOf(Regex("(?im)^U: Uniq=(.*)$"), Regex("(?i)(?:\\bUniq=|\\buniq/|/sn/)([^\\s,)\"']+)"))
        private const val MIN_SERIAL_ANYWHERE = 6

        // One mark for each address or serial, however it is written.
        private class Marks {
            private val given = mutableMapOf<String, String>()
            private val random = SecureRandom()

            fun of(value: String): String = given.getOrPut(value.trim().lowercase().replace('-', ':')) {
                generateSequence { "#%06x".format(random.nextInt(1 shl 24)) }.first { it !in given.values }
            }
        }

        private val PROBE_KEYS = listOf(
            KeyEvent.KEYCODE_BUTTON_A to "A",
            KeyEvent.KEYCODE_BUTTON_B to "B",
            KeyEvent.KEYCODE_BUTTON_X to "X",
            KeyEvent.KEYCODE_BUTTON_Y to "Y",
            KeyEvent.KEYCODE_BUTTON_L1 to "L1",
            KeyEvent.KEYCODE_BUTTON_R1 to "R1",
            KeyEvent.KEYCODE_BUTTON_L2 to "L2",
            KeyEvent.KEYCODE_BUTTON_R2 to "R2",
            KeyEvent.KEYCODE_BUTTON_THUMBL to "L3",
            KeyEvent.KEYCODE_BUTTON_THUMBR to "R3",
            KeyEvent.KEYCODE_BUTTON_START to "START",
            KeyEvent.KEYCODE_BUTTON_SELECT to "SELECT",
            KeyEvent.KEYCODE_BUTTON_MODE to "MODE",
            KeyEvent.KEYCODE_BUTTON_1 to "BTN1",
            KeyEvent.KEYCODE_BUTTON_2 to "BTN2",
            KeyEvent.KEYCODE_DPAD_UP to "DPAD_UP",
            KeyEvent.KEYCODE_BACK to "BACK",
        )
    }
}
