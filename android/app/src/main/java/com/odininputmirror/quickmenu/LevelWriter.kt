package com.odininputmirror.quickmenu

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Writes one level as it is moved. A held button or a finger moves it faster than the console takes it, so
 * while one value is being written only the last of those that follow is kept.
 */
internal class LevelWriter(
    scope: CoroutineScope,
    private val now: () -> Long,
    private val write: suspend (percent: Int) -> Unit,
) {
    private val wanted = Channel<Int>(Channel.CONFLATED)
    private var last = 0
    private var busyUntil = Long.MIN_VALUE

    /** What the console says of the level is older than what was asked for. */
    val busy: Boolean get() = now() < busyUntil

    init {
        scope.launch {
            for (percent in wanted) {
                write(percent)
                if (percent == last) busyUntil = now() + SETTLE_MS
            }
        }
    }

    fun set(percent: Int) {
        busyUntil = Long.MAX_VALUE
        last = percent
        wanted.trySend(percent)
    }

    internal companion object {
        const val SETTLE_MS = 500L
    }
}
