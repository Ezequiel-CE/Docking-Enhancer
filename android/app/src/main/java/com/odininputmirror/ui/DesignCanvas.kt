package com.odininputmirror.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.odininputmirror.ui.theme.Palette
import kotlinx.coroutines.delay

private const val DESIGN_WIDTH = 1280f
private const val DESIGN_HEIGHT = 720f

/** How many pixels one unit of the sheet is on the screen a window without a [DesignCanvas] is on. */
@Composable
internal fun designScale(): Float {
    val screen = LocalContext.current.resources.displayMetrics
    return minOf(screen.widthPixels / DESIGN_WIDTH, screen.heightPixels / DESIGN_HEIGHT).coerceAtLeast(0.1f)
}

/**
 * Lays the app out on a 1280 x 720 sheet scaled to whatever screen it is on.
 *
 * The same screen is read on a 5 to 7 inch handheld and on a TV across the room, whose densities say
 * nothing useful about either: sized in ordinary dp, a layout that fits one spills off the other.
 * Inside, one dp (and one sp) is one unit of the sheet.
 */
@Composable
internal fun DesignCanvas(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Palette.screen).windowInsetsPadding(WindowInsets.safeDrawing)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scale = minOf(constraints.maxWidth / DESIGN_WIDTH, constraints.maxHeight / DESIGN_HEIGHT)
            CompositionLocalProvider(LocalDensity provides Density(scale.coerceAtLeast(0.1f), 1f), content = content)
        }
    }
}

/**
 * One screen of the app, with the controller's focus looked after.
 *
 * On a touchscreen handheld the window starts in touch mode, where requestFocus() does nothing, and a
 * D-pad with no focused control has nowhere to move from. So on entry, whenever [key] changes, and
 * whenever the focus is lost (its control left the screen), [anchor] is asked to put it somewhere.
 *
 * It retries until focus is OBSERVED here. What requestFocus() reports is not enough: it succeeds as
 * soon as the node exists, which is not the same as the focus having landed.
 *
 * Nothing on a screen may be disabled or lose its click while it can hold the focus: Compose drops the
 * focus, or crashes when the control has a focused child. Gate inside the click instead.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun FocusScreen(
    key: Any?,
    anchor: (attempt: Int) -> Unit,
    scroll: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    var hasFocus by remember { mutableStateOf(false) }
    // Bumped when the window gains focus, which is the earliest a request can take at launch.
    var windowTurn by remember { mutableStateOf(0) }
    val currentAnchor by rememberUpdatedState(anchor)
    val currentScroll by rememberUpdatedState(scroll)
    val inputMode = LocalInputModeManager.current
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current

    DisposableEffect(context) {
        val activity = context.findMainActivity()
        activity?.onWindowFocused = { windowTurn++ }
        activity?.scrollConsumer = { delta -> currentScroll?.invoke(delta) }
        onDispose {
            activity?.onWindowFocused = null
            activity?.scrollConsumer = null
        }
    }

    // Leaving a screen destroys the control that held the focus, and until it is cleared Compose still
    // points at it and refuses new requests.
    LaunchedEffect(key) {
        focusManager.clearFocus(force = true)
        hasFocus = false
    }
    LaunchedEffect(key, windowTurn, hasFocus) {
        if (hasFocus) return@LaunchedEffect
        repeat(24) { attempt ->
            inputMode.requestInputMode(InputMode.Keyboard)
            runCatching { currentAnchor(attempt) }
            delay(50)
            // Landing somewhere unexpected still beats landing nowhere.
            if (attempt >= 14) focusManager.moveFocus(FocusDirection.Down)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .onFocusChanged { hasFocus = it.hasFocus }
            .padding(start = 48.dp, end = 48.dp, top = 32.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        content = content,
    )
}
