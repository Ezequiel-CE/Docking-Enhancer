package com.odininputmirror

import org.junit.Assert.assertEquals
import org.junit.Test

class SteadyReadTest {
    private fun run(vararg running: Boolean): Pair<Pair<String, Boolean>, Int> {
        val states = running.iterator()
        var reads = 0
        return readWithMirrorState({ states.next() }, {}) { "list ${++reads}" } to reads
    }

    @Test
    fun aMirrorThatEndedDuringTheReadMakesItReadAgain() {
        assertEquals(("list 2" to false) to 2, run(true, false))
    }

    @Test
    fun otherwiseOneReadIsEnough() {
        assertEquals(("list 1" to true) to 1, run(true, true))
        assertEquals(("list 1" to false) to 1, run(false, false))
        assertEquals(("list 1" to true) to 1, run(false, true))
    }

    @Test
    fun recoveryPrecedesDiscoveryEvenWhenTheScanFails() {
        val events = mutableListOf<String>()
        runCatching {
            readWithMirrorState({ false }, { events.add("heal") }) {
                events.add("scan")
                error("scan failed")
            }
        }
        assertEquals(listOf("heal", "scan"), events)
    }

    @Test
    fun recoveryWaitsForTheMirrorToExitAndPrecedesTheRescan() {
        fun eventsAfterScan(stillRunning: Boolean): List<String> {
            val events = mutableListOf<String>()
            val states = listOf(true, stillRunning).iterator()
            readWithMirrorState({ states.next() }, { events.add("heal") }) { events.add("scan") }
            return events
        }
        assertEquals(listOf("scan"), eventsAfterScan(true))
        assertEquals(listOf("scan", "heal", "scan"), eventsAfterScan(false))
    }
}
