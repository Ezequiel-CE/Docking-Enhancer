package com.odininputmirror.data

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * [MirrorShell] backed by the stock firmware's PServerBinder service — root without su.
 *
 * Two properties of the service shape this implementation (both validated on-device):
 *  - It cannot service overlapping transacts, so every call is serialized behind [lock].
 *  - It returns only the FIRST line of a command's stdout and no exit code. [exec] therefore
 *    discards the reply, and [read] stages the command's full output through a world-readable
 *    file that the app reads back.
 *
 * Daemon launches go through [launchDaemon], never through [exec] with a trailing `&`: a directly
 * backgrounded child is SIGHUP'd when the transact returns, and so is a `setsid` session leader.
 * input_mirror exits cleanly on SIGHUP, so both look like a daemon that never started.
 */
internal class PServerShell(
    private val filesDir: File,
    private val pserver: PServerTransactor,
) : MirrorShell {
    constructor(context: Context, pserver: PServerTransactor = PServerExec.shared) : this(
        filesDir = context.applicationContext.filesDir,
        pserver = pserver,
    )

    override val isAvailable: Boolean get() = pserver.isAvailable

    override val isRegisteredButUnresponsive: Boolean get() = pserver.isRegisteredButUnresponsive

    override fun exec(command: String): Boolean = staged(command) { script ->
        transact("${bounded(script)} </dev/null >/dev/null 2>&1")
    } ?: false

    override fun read(command: String): String = staged(command) { script -> readFrom(script) }.orEmpty()

    override fun readScript(name: String, script: String): String {
        // Same write-then-rename as the launcher: a concurrent reader of the old file keeps its inode.
        val file = File(filesDir, name)
        val staging = File(filesDir, "$name.tmp")
        if (!write(staging, script + "\n")) return ""
        staging.setReadable(true, false)
        if (!staging.renameTo(file)) {
            staging.delete()
            return ""
        }
        return readFrom(file)
    }

    // Runs [script] and returns its whole stdout. A UNIQUE output file per call: read() runs
    // concurrently with the supervisor's own reads, and a shared file would let one call's output
    // clobber another's between the (locked) transact and the (unlocked) readText, or return a prior
    // call's content when a transact fails. On failure or empty output the file is simply not there,
    // which reads back as "". 644: the app only ever READS it back.
    private fun readFrom(script: File): String {
        val out = File(filesDir, "pserver_read_${seq.incrementAndGet()}.out")
        val outQ = out.absolutePath.shellQuote()
        return try {
            if (!transact("${bounded(script)} > $outQ 2>/dev/null; chmod 644 $outQ")) {
                ""
            } else {
                runCatching { out.readText() }.getOrDefault("")
            }
        } finally {
            out.delete()
        }
    }

    // The command goes in a script of its own rather than into the transacted line, so it can be run
    // under `timeout` without a second layer of quoting. Null when it could not be written.
    private fun <T> staged(command: String, run: (File) -> T): T? {
        val script = File(filesDir, "pserver_cmd_${seq.incrementAndGet()}.sh")
        return try {
            if (!write(script, command + "\n")) return null
            script.setReadable(true, false)
            run(script)
        } finally {
            script.delete()
        }
    }

    // The service answers only once the command ends, and every other caller waits behind it: one
    // command that never ends (a toybox tr spinning on a dead process's /proc entry did) froze the
    // supervisor and the UI for good. KILL, because a command stuck that way ignores nothing else
    // either. Only `sh` itself is killed; a child it leaves behind no longer holds the service, as
    // every command's output goes to a file or to /dev/null.
    private fun bounded(script: File): String = "timeout -s KILL $COMMAND_TIMEOUT_S sh ${script.absolutePath.shellQuote()}"

    override fun launchDaemon(command: String): Boolean {
        // Run the daemon in the FOREGROUND inside a script, then background the whole `sh`. A direct
        // `bin &` gets SIGHUP'd when the transact returns (input_mirror catches SIGHUP → exits); an
        // intermediate live `sh` keeps it alive. Do NOT use setsid — a session leader also gets
        // SIGHUP'd. Validated on-device.
        // Write to a temp file and atomically rename over the real script. A plain writeText would
        // truncate/rewrite the SAME inode a still-starting `sh` from a previous launch may be
        // mid-reading (sh reads its script incrementally) — the rename gives the new launch a fresh
        // inode while any old reader keeps its own.
        val launcher = File(filesDir, DAEMON_SCRIPT)
        val staging = File(filesDir, "$DAEMON_SCRIPT.tmp")
        if (!write(staging, "$command >/dev/null 2>&1\n")) return false
        staging.setReadable(true, false)
        staging.setExecutable(true, false)
        if (!staging.renameTo(launcher)) {
            // Same-directory rename should never fail; if it somehow does, fall back to the direct
            // write rather than not launching at all.
            if (!write(launcher, "$command >/dev/null 2>&1\n")) return false
            launcher.setReadable(true, false)
            launcher.setExecutable(true, false)
            staging.delete()
        }
        return transact("sh ${launcher.absolutePath.shellQuote()} </dev/null >/dev/null 2>&1 &")
    }

    // Full storage must cost the command, not the app: no caller expects an exception from here.
    private fun write(file: File, text: String): Boolean = runCatching { file.writeText(text) }
        .onFailure { AppLog.w(TAG, "Could not write ${file.name}", it) }
        .isSuccess

    // True when the transact reached the service (delivery only — PServer exposes no exit code).
    private fun transact(command: String): Boolean = lock.withLock {
        pserver.executeAsRoot(command)
            .onFailure { AppLog.w(TAG, "PServer transact failed", it) }
            .isSuccess
    }

    private companion object {
        const val TAG = "PServerShell"
        const val DAEMON_SCRIPT = "pserver_daemon.sh"
        // PServerBinder cannot handle concurrent transacts; serialize all callers process-wide.
        val lock = ReentrantLock()
        // Monotonic suffix for per-call staging files (unique within the process).
        val seq = AtomicLong(0)
        // Longest any one command may hold the service. The slowest legitimate one, stopping the
        // daemon, gives up after 1.5 s; an SDL scan takes a few.
        const val COMMAND_TIMEOUT_S = 15
    }
}
