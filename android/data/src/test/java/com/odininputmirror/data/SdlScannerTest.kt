package com.odininputmirror.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SdlScannerTest {
    private class RecordingShell(private val output: String) : MirrorShell {
        val scripts = mutableListOf<Pair<String, String>>()
        override val isAvailable = true
        override fun exec(command: String) = true
        override fun read(command: String) = ""
        override fun readScript(name: String, script: String): String {
            scripts += name to script
            return output
        }
        override fun launchDaemon(command: String) = true
    }

    private val files = File("/data/user/0/com.odininputmirror/files")

    @Test
    fun noUsableBinaryMeansNoScan() {
        val shell = RecordingShell("pad\t...")
        val scanner = SdlScanner(shell, binary = { null }, cacheFile = File(files, "c"), heartbeatFile = File(files, "h"))

        assertEquals("", scanner.scan())
        assertTrue(shell.scripts.isEmpty())
    }

    @Test
    fun theScanRunsOnlyWhenTheDevicesChangeAndSkipsTheMirroredPad() {
        val shell = RecordingShell("listed")
        val scanner = SdlScanner(
            shell,
            binary = { File(files, "bin/input_mirror") },
            cacheFile = File(files, "sdl_scan.cache"),
            heartbeatFile = File(files, "input_mirror.heartbeat"),
        )

        assertEquals("listed", scanner.scan())
        val script = shell.scripts.single().second
        assertTrue(script.contains("B='/data/user/0/com.odininputmirror/files/bin/input_mirror'"))
        assertTrue(script.contains("\"${'$'}B\" --scan"))
        // The cache is reused while the hidraw nodes, USB devices, mirror pid and binary stay the same.
        assertTrue(script.contains("/sys/class/hidraw") && script.contains("/sys/bus/usb/devices"))
        // A pad switching mode keeps its node names (hidraw0, the same USB port) but comes back as a
        // new device: the signature follows each hidraw node's device and each USB device's number,
        // or the old mode's pad stays listed.
        assertTrue(script.contains("ls -l /sys/class/hidraw"))
        assertTrue(script.contains("/sys/bus/usb/devices/*/devnum"))
        assertTrue(script.contains("pidof input_mirror"))
        // The pad the mirror holds is named in its heartbeat; the scan leaves it alone.
        assertTrue(script.contains("'/data/user/0/com.odininputmirror/files/input_mirror.heartbeat'"))
        assertTrue(script.contains("--skip"))
        // ... and keeps its line from the previous answer, so the list never loses the pad it mirrors
        // while a restarted daemon has not written its heartbeat yet.
        assertTrue(script.contains("grep -F"))
        // The mirror's pid is the daemon's, never a scan's or a heal's; and the pad to skip is the one
        // its heartbeat names, which an evdev source SDL drives under auto has too.
        assertTrue(script.contains("--scan|--heal"))
        assertTrue(script.contains("cut -f2"))
        // The signature follows the pad the mirror holds, not the mirror's pid: a restart on the same
        // pad changes nothing a scan would answer, and must not cost a second of SDL.
        val sig = script.lines().single { it.trimStart().startsWith("sig=") }
        assertTrue(sig.contains("|${'$'}skip|"))
        assertFalse(sig.contains("${'$'}P"))
        // The mirror's argv is read through cat, never redirected into tr: toybox tr spins forever
        // on a /proc file whose process exits after the open (a mirror stopping mid-scan), and the
        // scan held every root command behind it, leaving the app on "Processing...".
        assertFalse(script.contains("< /proc/"))
    }
}
