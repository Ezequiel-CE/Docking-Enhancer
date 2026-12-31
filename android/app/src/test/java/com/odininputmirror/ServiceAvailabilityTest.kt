package com.odininputmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceAvailabilityTest {
    private val waits = mutableListOf<Long>()
    private var probes = 0
    private var running = true

    private fun await(readyAt: Int = Int.MAX_VALUE, pending: () -> Boolean = { true }) =
        awaitMirrorService({ ++probes >= readyAt }, pending, { running }) { waits.add(it) }

    @Test
    fun availableAtStartupSkipsRecoveryChecks() {
        assertTrue(await(1) { error("unexpected file check") })
        assertTrue(waits.isEmpty())
    }

    @Test
    fun noRecordKeepsTheOriginalStartupBudget() {
        assertFalse(await { false })
        assertEquals(5, probes)
        assertEquals(List(4) { 6_000L }, waits)
    }

    @Test
    fun lateServiceAllowsRecoveryBeforeDiscovery() {
        assertTrue(await(7))
        assertEquals(listOf(12_000L, 24_000L), waits.drop(4))
        val events = mutableListOf<String>()
        readWithMirrorState({ false }, { events.add("recover") }) { events.add("scan") }
        assertEquals(listOf("recover", "scan"), events)
    }

    @Test
    fun permanentFailureHasABoundedWait() {
        assertFalse(await())
        assertEquals(9, probes)
        assertEquals(listOf(12_000L, 24_000L, 48_000L, 60_000L), waits.drop(4))
    }

    @Test
    fun completedCleanupStopsTheExtraWaits() {
        assertFalse(await { probes == 5 })
        assertEquals(6, probes)
    }

    @Test
    fun shutdownDuringAnExtraWaitPreventsAnotherProbe() {
        assertFalse(awaitMirrorService({ probes++; false }, { true }, { running }) {
            if (it == 12_000L) running = false
        })
        assertEquals(5, probes)
    }

    @Test
    fun interruptedSleepReachesTheSupervisor() {
        assertThrows(InterruptedException::class.java) {
            awaitMirrorService({ false }, { true }, { true }) {
                if (it == 12_000L) throw InterruptedException()
            }
        }
    }
}
