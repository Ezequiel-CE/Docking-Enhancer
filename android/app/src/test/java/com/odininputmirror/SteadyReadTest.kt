package com.odininputmirror

import org.junit.Assert.assertEquals
import org.junit.Test

class SteadyReadTest {
    private fun run(vararg running: Boolean): Pair<Pair<String, Boolean>, Int> {
        val states = running.iterator()
        var reads = 0
        return readWithMirrorState({ states.next() }) { "list ${++reads}" } to reads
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
}
