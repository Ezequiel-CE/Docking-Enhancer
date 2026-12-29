package com.odininputmirror.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class SavedOptionsTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val changes = MutableStateFlow(0)
    private var saved = 100
    private var shown = 0
    private val options = SavedOptions(scope, changes, read = { saved }, show = { shown = it })

    @After
    fun tearDown() = scope.cancel()

    // The quick menu changes the same settings while the Settings screen is there.
    @Test
    fun whatSomethingElseSavedIsShown() {
        assertEquals(100, shown)
        saved = 40
        changes.value++
        assertEquals(40, shown)
    }

    @Test
    fun aChangeBeingMadeIsNotPutBack() {
        val write = CompletableDeferred<Unit>()
        shown = 70
        scope.launch {
            options.changing {
                write.await()
                saved = 70
            }
        }
        changes.value++
        assertEquals(70, shown)
        write.complete(Unit)
        changes.value++
        assertEquals(70, shown)
    }

    @Test
    fun aChangeGivenUpLeavesTheSavedOneShowing() {
        val change = scope.launch { options.changing { CompletableDeferred<Unit>().await() } }
        change.cancel()
        saved = 30
        changes.value++
        assertEquals(30, shown)
    }
}
