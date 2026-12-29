package com.odininputmirror.data

import com.odininputmirror.data.MenuEvent.Closed
import com.odininputmirror.data.MenuEvent.Key
import com.odininputmirror.data.MenuEvent.Opened
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QuickMenuChannelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val sent = mutableListOf<String>()
    private val files by lazy { InputMirrorFiles(folder.root, makeFifo = {}, isFifo = { true }) { "".byteInputStream() } }

    private fun channel() = QuickMenuChannel(files, UnavailableShell, "app") { _, command -> sent.add(command) }

    @Test
    fun `each event is read once, in order`() {
        val channel = channel()
        assertEquals(emptyList<MenuEvent>(), channel.read())
        files.menuFile.writeText("open 100\ndown 1\n")
        assertEquals(listOf(Opened, Key(MenuKey.DOWN, true)), channel.read())
        files.menuFile.appendText("down 0\na 1")
        assertEquals(listOf(Key(MenuKey.DOWN, false)), channel.read())
        files.menuFile.appendText("\nclose\n")
        assertEquals(listOf(Key(MenuKey.A, true), Closed), channel.read())
        assertEquals(emptyList<MenuEvent>(), channel.read())
    }

    @Test
    fun `a menu opened again starts over, even one as long`() {
        val channel = channel()
        files.menuFile.writeText("open 100\nclose\n")
        channel.read()
        files.menuFile.writeText("open 200\nb 1\n")
        assertEquals(listOf(Opened, Key(MenuKey.B, true)), channel.read())
    }

    @Test
    fun `what a dead process left is not replayed`() {
        files.menuFile.writeText("open 100\na 1\n")
        val channel = channel()
        assertEquals(emptyList<MenuEvent>(), channel.read())
        files.menuFile.appendText("close\n")
        assertEquals(listOf(Closed), channel.read())
    }

    @Test
    fun `unknown lines are skipped`() {
        val channel = channel()
        files.menuFile.writeText("open 1\nturbo 1\nup 1\n")
        assertEquals(listOf(Opened, Key(MenuKey.UP, true)), channel.read())
    }

    @Test
    fun `the daemon is told in its own words`() {
        val channel = channel()
        channel.keep()
        channel.close()
        assertEquals(listOf("menu keep\n", "menu close\n"), sent)
    }
}
