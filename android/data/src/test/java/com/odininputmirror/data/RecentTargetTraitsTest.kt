package com.odininputmirror.data

import com.odininputmirror.domain.model.ControllerDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Opening the Mapping screen waits for these: a whole listing of controllers can take three seconds. */
class RecentTargetTraitsTest {
    private var reads = 0
    private var now = 0L
    private val shell = object : MirrorShell by UnavailableShell {
        override fun read(command: String): String {
            reads++
            return ""
        }
    }
    private val repository = AndroidInputDeviceRepository(shell = shell, nowMs = { now })
    private val entries = listOf(
        AndroidInputDeviceRepository.ProcInputEntry(
            name = "Xbox Wireless Controller", handlers = listOf("event7"), path = "/dev/input/event7", eventName = "event7", bus = 3, vendorId = 0x2020, productId = 0x0112,
            keyBits = setOf(0x130), absBits = setOf(0, 1),
        ),
    )
    private val internal = ControllerDevice("Xbox Wireless Controller", "/dev/input/event7", "", 0, isInternal = true)

    @Test
    fun `a listing just made answers without asking the console again`() {
        repository.rememberInternal(entries, listOf(internal))
        now += 3_000
        assertEquals(setOf(0x130), repository.targetTraits()?.keys)
        assertEquals(0, reads)
    }

    @Test
    fun `an old one is not trusted`() {
        repository.rememberInternal(entries, listOf(internal))
        now += 11_000
        // Without a console behind it the new listing cannot finish here; that it was asked for is the point.
        runCatching { repository.targetTraits() }
        assertTrue(reads > 0)
    }

    @Test
    fun `a listing without the built-in controls forgets them`() {
        repository.rememberInternal(entries, listOf(internal))
        repository.rememberInternal(entries, emptyList())
        runCatching { repository.targetTraits() }
        assertTrue(reads > 0)
    }
}
