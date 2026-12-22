package com.odininputmirror.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.TriggerCheck
import com.odininputmirror.domain.model.describe
import com.odininputmirror.ui.theme.Palette
import kotlinx.coroutines.delay

internal val ComboAction.title: String
    get() = when (this) {
        ComboAction.KILL_APP -> "Close app"
        ComboAction.MOUSE -> "Mouse mode"
        ComboAction.BACK -> "Back"
    }

private val ComboAction.gesture: String
    get() = when (this) {
        ComboAction.KILL_APP -> "hold for 3 seconds"
        ComboAction.MOUSE -> "hold for half a second"
        ComboAction.BACK -> "tap"
    }

@Composable
internal fun ComboSettingsSection(
    triggers: ComboTriggers,
    focusFor: Map<ComboAction, FocusRequester>,
    onChange: (ComboAction) -> Unit,
    onRestoreDefaults: () -> Unit,
) {
    SettingsSection(
        title = "Combos",
        description = "The external controller's buttons for each shortcut. Turn the shortcuts on or off on the main screen.",
    ) {
        ComboAction.entries.forEach { action ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(action.title, color = Palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "${triggers.of(action).describe()}, ${action.gesture}",
                        color = Palette.textSecondary,
                        fontSize = 13.sp,
                    )
                }
                SettingsButton(
                    "Change",
                    Palette.surfaceRaised,
                    onClick = { onChange(action) },
                    modifier = Modifier.focusRequester(focusFor.getValue(action)),
                )
            }
        }
        SettingsButton("Restore defaults", Palette.surface, onRestoreDefaults)
    }
}

/**
 * Takes the place of the settings while a shortcut is being changed, so the pad has one thing to
 * answer. While listening, the external controller reaches the app only through the capture: Cancel is
 * for touch and the handheld's own buttons.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun ComboCapturePanel(
    state: ComboCaptureState,
    onSave: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val inputModeManager = LocalInputModeManager.current
    var focused by remember { mutableStateOf(false) }
    // The buttons change with the state's kind, and the one holding the focus goes with them.
    LaunchedEffect(state::class) {
        repeat(24) { attempt ->
            // On the first pass it may still be the focus of a button that is going away.
            if (focused && attempt > 0) return@LaunchedEffect
            inputModeManager.requestInputMode(InputMode.Keyboard)
            runCatching { focus.requestFocus() }
            delay(50)
        }
    }
    Column(
        modifier = Modifier.fillMaxSize().padding(28.dp).onFocusChanged { focused = it.hasFocus },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (state) {
            is ComboCaptureState.Idle -> Unit
            is ComboCaptureState.Listening -> {
                val name = state.action.title
                val first = state.first
                Prompt(
                    title = when {
                        first != null -> "${ButtonNames.label(first)} + ?"
                        state.action.needsTwoButtons -> "$name: press two buttons together"
                        else -> "$name: press a button, or two together"
                    },
                    detail = when {
                        state.axisRejected -> "Triggers and the d-pad can't be used. Press another button."
                        first != null -> "$name needs two buttons. Press the second one."
                        else -> "Press them on the external controller, then let go."
                    },
                    warning = state.axisRejected,
                )
                Text("Cancels in ${state.secondsLeft} s", color = Palette.textMuted, fontSize = 13.sp)
                Spacer(Modifier.height(18.dp))
                SettingsButton("Cancel", Palette.surface, onCancel, Modifier.focusRequester(focus))
            }
            is ComboCaptureState.Captured -> {
                val check = state.check
                Prompt(
                    title = "${state.action.title}: ${state.trigger.describe()}",
                    detail = when (check) {
                        is TriggerCheck.UsedBy -> "Already used by ${check.action.title}. Choose other buttons."
                        TriggerCheck.SwallowsButton ->
                            "Games will stop receiving ${state.trigger.describe()} while Back is on. Use it anyway?"
                        else -> "To use it, ${state.action.gesture}."
                    },
                    warning = check != TriggerCheck.Ok,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (check is TriggerCheck.UsedBy) {
                        SettingsButton("Try again", Palette.accentSoft, onRetry, Modifier.focusRequester(focus))
                    } else {
                        SettingsButton(
                            if (check == TriggerCheck.SwallowsButton) "Use it anyway" else "Save",
                            Palette.accentSoft,
                            onSave,
                            Modifier.focusRequester(focus),
                        )
                        SettingsButton("Try again", Palette.surface, onRetry)
                    }
                    SettingsButton("Cancel", Palette.surface, onCancel)
                }
            }
            is ComboCaptureState.Failed -> {
                Prompt(title = state.action.title, detail = state.reason, warning = true)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsButton("Try again", Palette.accentSoft, onRetry, Modifier.focusRequester(focus))
                    SettingsButton("Cancel", Palette.surface, onCancel)
                }
            }
        }
    }
}

@Composable
private fun Prompt(title: String, detail: String, warning: Boolean) {
    Text(title, color = Palette.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    Spacer(Modifier.height(8.dp))
    Text(
        detail,
        color = if (warning) Palette.danger else Palette.textSecondary,
        fontSize = 15.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.widthIn(max = 480.dp),
    )
    Spacer(Modifier.height(18.dp))
}
