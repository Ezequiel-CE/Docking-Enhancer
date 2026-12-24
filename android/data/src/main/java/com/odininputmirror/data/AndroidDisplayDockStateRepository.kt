package com.odininputmirror.data

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import com.odininputmirror.domain.repository.DockStateRepository

internal class AndroidDisplayDockStateRepository(
    context: Context,
    private val forceDockMode: Boolean = false,
) : DockStateRepository {
    private val displayManager = context.applicationContext.getSystemService(DisplayManager::class.java)

    override fun isDockActive(): Boolean {
        if (forceDockMode) {
            return true
        }

        return displayManager.displays.any { display ->
            isDockDisplay(display.displayId, display.state, display.flags, typeOf(display))
        }
    }

    // Display.getType() is public API only for the system; null where it cannot be read.
    private fun typeOf(display: Display): Int? = runCatching {
        Display::class.java.getMethod("getType").invoke(display) as? Int
    }.getOrNull()
}

/**
 * Whether a display means the handheld is docked: any screen but its own that is not off, unless an
 * app made it. A screen recorder, a streaming app or the developer options' simulated display add
 * one, and the mirror would start with nothing plugged in.
 *
 * Told by what a dock is surely not, so a real one reported in an unexpected way still counts.
 */
internal fun isDockDisplay(id: Int, state: Int, flags: Int, type: Int?): Boolean =
    id != Display.DEFAULT_DISPLAY &&
        state != Display.STATE_OFF &&
        type != TYPE_OVERLAY && type != TYPE_VIRTUAL &&
        flags and Display.FLAG_PRIVATE == 0

// Display.TYPE_*, hidden from apps.
private const val TYPE_OVERLAY = 4
private const val TYPE_VIRTUAL = 5
