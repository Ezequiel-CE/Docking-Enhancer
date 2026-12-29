package com.odininputmirror.quickmenu

import com.odininputmirror.data.AppLog
import com.odininputmirror.data.MenuLink
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * One opening of the menu, seen from the app. The daemon keeps the controller from the game for as long as
 * this says the panel is there, so however it cannot be there, the daemon is told at once.
 */
internal class MenuPanel(
    private val link: MenuLink,
    /** The screen is on and not locked: behind either, a panel nobody sees would hold the controller. */
    private val usable: () -> Boolean,
    /** False when Android does not let the app draw. */
    private val draw: () -> Boolean,
    private val hide: () -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Until the panel is over. Cancelled when the daemon, or the user, ended it: they know. */
    suspend fun run(prepare: suspend () -> Unit) {
        if (!usable()) {
            AppLog.i(TAG, "Not opened: the screen is off or locked")
            tell { close() }
            return
        }
        try {
            if (tell { keep() }) {
                prepare()
                if (shown()) keepUp() else AppLog.w(TAG, "Android does not let the app draw the quick menu")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLog.w(TAG, "The quick menu failed", failure)
        }
        tell { close() }
        hide()
    }

    private suspend fun shown(): Boolean {
        if (draw()) return true
        tell { allowOverlay() }
        // The permission takes a moment to reach this process.
        repeat(DRAW_TRIES) {
            if (draw()) return true
            delay(DRAW_RETRY_MS)
        }
        return false
    }

    private suspend fun keepUp() {
        while (usable() && tell { keep() }) delay(KEEP_MS)
    }

    private suspend fun tell(what: MenuLink.() -> Boolean): Boolean = withContext(io) { link.what() }

    private companion object {
        const val TAG = "QuickMenu"
        const val KEEP_MS = 1000L
        const val DRAW_TRIES = 10
        const val DRAW_RETRY_MS = 100L
    }
}
