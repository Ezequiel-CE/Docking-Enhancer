package com.odininputmirror.quickmenu

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LevelWriterTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private var now = 0L
    private val written = mutableListOf<Int>()
    private var gate = CompletableDeferred<Unit>()
    private val writer = LevelWriter(scope, { now }) { percent ->
        written += percent
        gate.await()
    }

    @After
    fun stop() = scope.cancel()

    @Test
    fun `while one is being written only the last of the rest is kept`() {
        listOf(10, 20, 30, 40).forEach(writer::set)
        assertEquals(listOf(10), written)
        gate.complete(Unit)
        assertEquals(listOf(10, 40), written)
    }

    @Test
    fun `what the console says is not believed until the change has settled`() {
        assertFalse(writer.busy)
        writer.set(10)
        now = 60_000
        assertTrue(writer.busy)
        gate.complete(Unit)
        assertTrue(writer.busy)
        now += LevelWriter.SETTLE_MS
        assertFalse(writer.busy)
    }
}
