package com.odininputmirror.data

import java.io.File

/** A button of the quick menu, named as the daemon writes it. */
enum class MenuKey { UP, DOWN, LEFT, RIGHT, A, B }

/** What the daemon says of the quick menu. */
sealed interface MenuEvent {
    data object Opened : MenuEvent

    data class Key(val key: MenuKey, val down: Boolean) : MenuEvent

    /** The controller closed it, or the daemon did. */
    data object Closed : MenuEvent
}

/** What the panel tells the daemon. All of it BLOCKS. */
interface MenuLink {
    /** The panel is still up. False when no daemon is listening. */
    fun keep(): Boolean

    fun close(): Boolean

    /** Let the app draw over a game, which Android otherwise asks of the user. */
    fun allowOverlay(): Boolean
}

/**
 * The quick menu's side of the daemon. While it is open the daemon keeps the controller from the game
 * and writes its presses to [file]; the app draws the panel, says so with [keep], and ends it with
 * [close]. Not for two threads at once.
 */
class QuickMenuChannel internal constructor(
    private val files: InputMirrorFiles,
    private val shell: MirrorShell,
    private val packageName: String,
    private val sendCommand: (File, String) -> Boolean = ::writeControlCommand,
) : MenuLink {
    val file: File get() = files.menuFile

    private var opening: String? = null
    private var taken = 0

    init {
        // A menu left open by a process that died is over by the time anyone could draw it.
        read()
    }

    /** What happened since the last call. BLOCKS on a file read. */
    fun read(): List<MenuEvent> {
        val text = runCatching { file.readText() }.getOrDefault("")
        // A line still being written waits for the next read.
        val lines = text.substringBeforeLast('\n', "").lines().filter { it.isNotEmpty() }
        val first = lines.firstOrNull() ?: return emptyList()
        // The first line carries when it opened: another one, another menu.
        if (first != opening || lines.size < taken) {
            opening = first
            taken = 0
        }
        return lines.drop(taken).mapNotNull(::parse).also { taken = lines.size }
    }

    private fun parse(line: String): MenuEvent? {
        val (word, value) = line.split(' ', limit = 2) + ""
        return when (word) {
            "open" -> MenuEvent.Opened
            "close" -> MenuEvent.Closed
            else -> MenuKey.entries.firstOrNull { it.name.equals(word, ignoreCase = true) }
                ?.let { MenuEvent.Key(it, down = value.trim().startsWith("1")) }
        }
    }

    override fun keep(): Boolean = sendCommand(files.controlFifo, MENU_KEEP_COMMAND)

    override fun close(): Boolean = sendCommand(files.controlFifo, MENU_CLOSE_COMMAND)

    override fun allowOverlay(): Boolean = shell.exec("appops set $packageName SYSTEM_ALERT_WINDOW allow")
}
