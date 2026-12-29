package com.odininputmirror.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Keeps a screen on the options that are saved, whoever saves them: the quick menu changes some of them
 * over the very screen that shows them. Read again at each of [changes]. All on the scope's one thread.
 */
internal class SavedOptions<T>(
    scope: CoroutineScope,
    changes: Flow<*>,
    private val read: suspend () -> T,
    private val show: (T) -> Unit,
) {
    // Changes the screen already shows and has not finished saving.
    private var unsaved = 0
    private var made = 0

    init {
        scope.launch {
            changes.collect {
                val before = made
                val saved = read()
                if (unsaved == 0 && made == before) show(saved)
            }
        }
    }

    /** Runs [save], the screen keeping what it shows until it is done. */
    suspend fun changing(save: suspend () -> Unit) {
        unsaved++
        made++
        try {
            save()
        } finally {
            unsaved--
        }
    }
}
