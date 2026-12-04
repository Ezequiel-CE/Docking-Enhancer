package com.odininputmirror.data

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's own history, kept on disk so a user can hand it over when something goes wrong.
 *
 * Logcat alone is no use for that: it needs a computer and adb, it rolls over in minutes, and the
 * people who hit a problem on hardware we do not own are exactly the ones without either. Every line
 * still goes to logcat too, so nothing changes for a debugging session.
 *
 * Two files of at most [MAX_BYTES] each: when the current one fills, it becomes the previous one and
 * the oldest history goes. That bounds the disk cost while keeping enough to cover a docking session.
 * Writes are synchronous and serialized: they are rare (state changes, not ticks) and tiny.
 */
object AppLog {
    private const val MAX_BYTES = 256 * 1024L
    private const val FILE_NAME = "app.log"

    @Volatile
    private var dir: File? = null
    private val lock = Any()
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    /** Where the log lives. Safe to call more than once; until it is called, lines go to logcat only. */
    fun init(logDir: File) {
        logDir.mkdirs()
        dir = logDir
    }

    fun i(tag: String, message: String) {
        Log.i(tag, message)
        append("I", tag, message, null)
    }

    fun w(tag: String, message: String, error: Throwable? = null) {
        Log.w(tag, message, error)
        append("W", tag, message, error)
    }

    /** Everything kept, oldest first. Empty when nothing was logged or logging never started. */
    fun read(): String = synchronized(lock) {
        val logDir = dir ?: return ""
        listOf(File(logDir, "$FILE_NAME.1"), File(logDir, FILE_NAME))
            .filter { it.exists() }
            .joinToString("") { runCatching { it.readText() }.getOrDefault("") }
    }

    fun clear() {
        synchronized(lock) {
            val logDir = dir ?: return
            File(logDir, FILE_NAME).delete()
            File(logDir, "$FILE_NAME.1").delete()
        }
    }

    private fun append(level: String, tag: String, message: String, error: Throwable?) {
        val logDir = dir ?: return
        // Only the throwable's own description, not its stack: the stack is in logcat, and in a report
        // a user pastes into an issue it is mostly noise. The cause chain is what says what happened.
        val cause = generateSequence(error) { it.cause }
            .take(3)
            .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
        val line = buildString {
            synchronized(stamp) { append(stamp.format(Date())) }
            append(' ').append(level).append(' ').append(tag).append(": ").append(message)
            if (cause.isNotEmpty()) append(" [").append(cause).append(']')
            append('\n')
        }
        // Never let the log break what it is recording.
        runCatching {
            synchronized(lock) {
                val current = File(logDir, FILE_NAME)
                if (current.length() > MAX_BYTES) {
                    val previous = File(logDir, "$FILE_NAME.1")
                    previous.delete()
                    current.renameTo(previous)
                }
                current.appendText(line)
            }
        }
    }
}
