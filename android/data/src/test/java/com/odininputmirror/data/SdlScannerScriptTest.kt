package com.odininputmirror.data

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Runs the scan script against a stand-in daemon. Needs a `sh`; skipped where there is none. */
class SdlScannerScriptTest {
    @get:Rule
    val temp = TemporaryFolder()

    private inner class RealShell : MirrorShell {
        override val isAvailable = true
        override fun exec(command: String) = true
        override fun read(command: String) = ""
        override fun launchDaemon(command: String) = true
        override fun readScript(name: String, script: String): String {
            val file = File(temp.root, name).apply { writeText(script + "\n") }
            val process = ProcessBuilder("sh", file.invariantSeparatorsPath)
                .redirectError(File(temp.root, "stderr")).start()
            val out = process.inputStream.bufferedReader().readText()
            process.waitFor(20, TimeUnit.SECONDS)
            return out
        }
    }

    // A pad whose handshake outlasts the first scan was listed as absent until something was replugged.
    @Test
    fun eachChangeIsScannedTwiceThenLeftAlone() {
        assumeTrue(runCatching { ProcessBuilder("sh", "-c", "exit 0").start().waitFor() == 0 }.getOrDefault(false))
        val count = File(temp.root, "count").apply { writeText("") }
        val daemon = File(temp.root, "daemon").apply {
            writeText("#!/bin/sh\necho x >> '${count.invariantSeparatorsPath}'\nwc -l < '${count.invariantSeparatorsPath}' | tr -d ' '\n")
            setExecutable(true)
        }
        val scanner = SdlScanner(RealShell(), { daemon }, File(temp.root, "cache"), File(temp.root, "beat"))
        assertEquals("1", scanner.scan().trim())
        assertEquals("2", scanner.scan().trim())
        assertEquals("2", scanner.scan().trim())
        assertEquals("2", scanner.scan().trim())
    }

    // A running mirror's pad keeps its line, whatever its name and serial are made of.
    @Test
    fun theHeldPadsLineIsKeptAsItIs() {
        assumeTrue(runCatching { ProcessBuilder("sh", "-c", "exit 0").start().waitFor() == 0 }.getOrDefault(false))
        val line = "pad\tsdl:/dev/hidraw0#0\t054c:09cc\tguid\tser\\tial\tps4\t1\t/sys\tA\\nB \\c pad"
        val daemon = File(temp.root, "daemon").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        val beat = File(temp.root, "beat").apply { writeText("$line\n") }
        // Android's sh reads backslashes in echo; the one here may not.
        val prelude = "pidof() { printf '1\\n'; }\necho() { printf '%b\\n' \"\$*\"; }\n"
        val shell = object : MirrorShell by RealShell() {
            override fun readScript(name: String, script: String) = RealShell().readScript(name, prelude + script)
        }
        assertEquals(line, SdlScanner(shell, { daemon }, File(temp.root, "cache"), beat).scan().trim())
    }
}
