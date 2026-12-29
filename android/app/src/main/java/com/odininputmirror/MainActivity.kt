package com.odininputmirror

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.viewmodel.compose.viewModel
import com.odininputmirror.ui.MirrorScreen
import com.odininputmirror.ui.MirrorViewModel
import com.odininputmirror.ui.ShortcutKeys
import com.odininputmirror.ui.theme.DockingEnhancerTheme
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    // The Compose screen registers how to anchor gamepad focus. We invoke it once the window gains
    // focus because FocusRequester.requestFocus() silently no-ops while the window is unfocused —
    // which is why focus never landed on launch until a button press handed it out by default.
    var onWindowFocused: (() -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())

    private var hatDirection = 0
    private val hatRepeat = object : Runnable {
        override fun run() {
            if (hatDirection != 0) {
                sendDpadTap(hatDirection)
                handler.postDelayed(this, HAT_REPEAT_MS)
            }
        }
    }

    // Asked for once, never insisted on. A denial costs the status notification and nothing else —
    // the supervisor and the mirror run either way — so there is no prompt to re-raise and no
    // reason to block the UI on the answer.
    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        setContent {
            DockingEnhancerTheme {
                val vm: MirrorViewModel = viewModel(factory = MirrorViewModel.factory(applicationContext))
                MirrorScreen(viewModel = vm)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return
        }
        val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Make the app fully gamepad-drivable, the way a handheld user expects:
    //  - The LEFT analog stick moves focus between the interactive controls (push it in any of the
    //    four directions to walk through the cards, switches, and button).
    //  - The D-pad (reported as hat axes by most controllers) does the same thing, so either input
    //    works. Both are translated into D-pad key events that Compose's focus system understands.
    // The right stick does nothing: every screen fits, so there is nothing to scroll.
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.action == MotionEvent.ACTION_MOVE) {
            handleFocusNav(event)
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    // Drive focus from whichever directional input is engaged — the D-pad hat or the left stick
    // pushed past its (larger) travel threshold. A direction only fires once per "push": it taps
    // immediately, then auto-repeats while held, and resets when the input returns to center.
    private fun handleFocusNav(event: MotionEvent) {
        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val leftX = event.getAxisValue(MotionEvent.AXIS_X)
        val leftY = event.getAxisValue(MotionEvent.AXIS_Y)
        // Prefer the hat when it is engaged; otherwise read the left stick past its threshold.
        val x = if (abs(hatX) >= 0.5f) hatX else leftX.takeIf { abs(it) >= STICK_FOCUS_THRESHOLD } ?: 0f
        val y = if (abs(hatY) >= 0.5f) hatY else leftY.takeIf { abs(it) >= STICK_FOCUS_THRESHOLD } ?: 0f
        val direction = when {
            y <= -0.5f -> KeyEvent.KEYCODE_DPAD_UP
            y >= 0.5f -> KeyEvent.KEYCODE_DPAD_DOWN
            x <= -0.5f -> KeyEvent.KEYCODE_DPAD_LEFT
            x >= 0.5f -> KeyEvent.KEYCODE_DPAD_RIGHT
            else -> 0
        }
        if (direction == hatDirection) return
        handler.removeCallbacks(hatRepeat)
        hatDirection = direction
        if (direction != 0) {
            sendDpadTap(direction)
            handler.postDelayed(hatRepeat, HAT_INITIAL_MS)
        }
    }

    private val shortcutKeys = ShortcutKeys()

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        shortcutKeys.take(event.keyCode, event.action == KeyEvent.ACTION_DOWN) || super.dispatchKeyEvent(event)

    private fun sendDpadTap(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        // In at the top of the window, the way a real key arrives.
        window.decorView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        window.decorView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        shortcutKeys.forget()
        if (hasFocus) onWindowFocused?.invoke()
    }

    // Tell the supervisor whether the device list is being watched. Visible (started) → it keeps
    // enumerating controllers so the UI stays live; hidden (stopped) → undocked, it can skip that
    // privileged PServer call. onStart/onStop (not onResume/onPause) so a transient dialog or the
    // recents overlay doesn't blank the list.
    override fun onStart() {
        super.onStart()
        MirrorStateStore.setUiVisible(true)
    }

    override fun onStop() {
        super.onStop()
        MirrorStateStore.setUiVisible(false)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(hatRepeat)
        hatDirection = 0
    }

    companion object {
        // A firm push, so a resting or drifting stick can't skip focus between controls.
        private const val STICK_FOCUS_THRESHOLD = 0.6f
        private const val HAT_INITIAL_MS = 350L
        private const val HAT_REPEAT_MS = 140L
    }
}
