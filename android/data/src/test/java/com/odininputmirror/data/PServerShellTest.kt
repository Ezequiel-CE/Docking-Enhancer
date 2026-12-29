package com.odininputmirror.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PServerShellTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun readReturnsThisCallsOwnOutput() {
        val shell = PServerShell(temp.root, FakeTransactor { inner -> "OUT:$inner" })

        assertEquals("OUT:hello", shell.read("hello"))
        assertEquals("OUT:world", shell.read("world"))
    }

    @Test
    fun eachReadUsesAUniqueStagingFile() {
        val fake = FakeTransactor { "x" }
        val shell = PServerShell(temp.root, fake)

        shell.read("a"); shell.read("b"); shell.read("c")

        // The core fix: no shared file, so concurrent callers can't clobber one another.
        assertEquals(3, fake.writtenPaths.size)
        assertEquals(3, fake.writtenPaths.toSet().size)
    }

    @Test
    fun readReturnsEmptyWhenTransactFails() {
        val shell = PServerShell(temp.root, FakeTransactor(succeed = false) { "unwritten" })

        assertEquals("", shell.read("cmd"))
    }

    @Test
    fun failedReadDoesNotLeakAPriorCallsOutput() {
        // The exact regression: with the old shared staging file a failed transact left the previous
        // call's content in place and read() returned it as if fresh. Unique files make it "" instead.
        val fake = FakeTransactor { "FIRST" }
        val shell = PServerShell(temp.root, fake)

        assertEquals("FIRST", shell.read("cmd1"))
        fake.succeed = false
        assertEquals("", shell.read("cmd2"))
    }

    @Test
    fun readScriptHandsTheServiceOnlyAShortCommand() {
        val fake = FakeTransactor { inner -> "ran:$inner" }
        val shell = PServerShell(temp.root, fake)
        val script = "for i in a b; do echo \"\$i|x\"; done"

        val out = shell.readScript("scan.sh", script)

        val file = File(temp.root, "scan.sh")
        assertEquals("ran:$script", out)
        assertEquals(script + "\n", file.readText())
        assertTrue(fake.commands.single().startsWith("timeout -s KILL 15 sh '${file.absolutePath}' > "))
    }

    // Storage full, or gone: every caller already copes with a command that did not run.
    @Test
    fun aCommandThatCannotBeWrittenFailsInsteadOfThrowing() {
        val fake = FakeTransactor { "x" }
        val shell = PServerShell(File(temp.root, "missing"), fake)

        assertEquals("", shell.read("a"))
        assertEquals("", shell.readScript("scan.sh", "a"))
        assertEquals(false, shell.exec("a"))
        assertEquals(false, shell.launchDaemon("a"))
        assertTrue(fake.commands.isEmpty())
    }

    // One command that never ends (a toybox tr spinning on a dead process's /proc entry did) held
    // the service, and every command queued behind it, forever: the UI sat on "Processing..." and the
    // supervisor stopped ticking. Every command the service runs to completion is now bounded.
    @Test
    fun everyCommandTheServiceWaitsOnIsBounded() {
        val fake = FakeTransactor { "x" }
        val shell = PServerShell(temp.root, fake)

        shell.read("cat /proc/1/cmdline | tr x y")
        shell.exec("kill -TERM 1")

        assertEquals(2, fake.commands.size)
        fake.commands.forEach { assertTrue(it, it.startsWith("timeout -s KILL 15 sh '")) }
        // The command itself is staged in a script, never spliced into the line: quoting stays intact.
        fake.commands.forEach { assertTrue(it, !it.contains("cat /proc") && !it.contains("kill -TERM")) }
    }

    @Test
    fun execDeletesItsStagedScript() {
        val shell = PServerShell(temp.root, FakeTransactor { "x" })

        shell.exec("true")
        shell.read("true")

        val leftovers = temp.root.listFiles { f -> f.name.startsWith("pserver_cmd_") } ?: emptyArray()
        assertTrue("staged scripts should be cleaned up, found ${leftovers.map { it.name }}", leftovers.isEmpty())
    }

    @Test
    fun readDeletesItsStagingFile() {
        val shell = PServerShell(temp.root, FakeTransactor { "data" })

        shell.read("cmd")

        val leftovers = temp.root.listFiles { f -> f.name.startsWith("pserver_read_") } ?: emptyArray()
        assertTrue("staging files should be cleaned up, found ${leftovers.map { it.name }}", leftovers.isEmpty())
    }
}

/**
 * Simulates PServerBinder: runs nothing, but finds the script the command hands to `sh` and the
 * `> '<path>'` redirect, and writes the (simulated) output of that script there, as the real
 * service's shell would.
 */
private class FakeTransactor(
    var succeed: Boolean = true,
    private val output: (innerCommand: String) -> String,
) : PServerTransactor {
    val writtenPaths = mutableListOf<String>()
    val commands = mutableListOf<String>()

    override val isAvailable: Boolean = true

    override fun executeAsRoot(command: String): Result<String?> {
        commands += command
        if (!succeed) return Result.failure(IllegalStateException("transact failed"))
        val script = Regex(" sh '([^']*)' ").find(command)?.groupValues?.get(1)
        val path = Regex(" > '([^']*)'").find(command)?.groupValues?.get(1)
        if (path != null && script != null) {
            writtenPaths += path
            File(path).writeText(output(File(script).readText().trimEnd('\n')))
        }
        return Result.success(null)
    }
}
