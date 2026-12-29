package com.odininputmirror.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.TriggerCheck
import com.odininputmirror.domain.model.describe
import com.odininputmirror.domain.model.savable
import com.odininputmirror.ui.profile.title
import com.odininputmirror.ui.theme.Palette

internal val ComboAction.title: String
    get() = when (this) {
        ComboAction.KILL_APP -> "Close app"
        ComboAction.MOUSE -> "Mouse mode"
        ComboAction.BACK -> "Back"
        ComboAction.MENU -> "Quick menu"
    }

internal val ComboAction.gesture: String
    get() = when (this) {
        ComboAction.KILL_APP -> "Hold for 3 seconds"
        ComboAction.MOUSE -> "Hold for half a second"
        ComboAction.BACK -> "Tap"
        ComboAction.MENU -> "Hold for half a second"
    }

private val ComboAction.does: String
    get() = when (this) {
        ComboAction.KILL_APP -> "close the app"
        ComboAction.MOUSE -> "turn on the mouse"
        ComboAction.BACK -> "go back"
        ComboAction.MENU -> "open the quick menu"
    }

/**
 * A shortcut's new buttons, asked of the controller itself. While it listens the controller reaches
 * the app only through the capture: Cancel is for touch and the console's own buttons.
 */
@Composable
internal fun ChangeButtonsScreen(
    state: ComboCaptureState,
    triggers: ComboTriggers,
    onSave: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val action = when (state) {
        is ComboCaptureState.Idle -> return
        is ComboCaptureState.Listening -> state.action
        is ComboCaptureState.Captured -> state.action
        is ComboCaptureState.Failed -> state.action
    }
    // The buttons change with the kind of state, and the one holding the focus goes with them.
    FocusScreen(key = state::class, anchor = { focus.requestFocus() }) {
        ScreenTitle("Change buttons")
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                when {
                    state is ComboCaptureState.Failed -> "The controller can't be read"
                    action.needsTwoButtons -> "Press the two buttons that ${action.does}"
                    else -> "Press what should ${action.does}"
                },
                fontSize = 48.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            when (state) {
                is ComboCaptureState.Listening -> BigKeys(
                    listOfNotNull(state.first).map(ButtonNames::label),
                    if (action.needsTwoButtons) 2 else 1,
                )
                is ComboCaptureState.Captured -> BigKeys(state.trigger.codes.map(ButtonNames::label), state.trigger.codes.size)
                else -> Unit
            }
            Text(
                detail(state, action),
                modifier = Modifier.widthIn(max = 900.dp),
                color = if (state.isWarning()) Palette.danger else Palette.textSecondary,
                fontSize = 22.sp,
                lineHeight = 31.sp,
                textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val check = (state as? ComboCaptureState.Captured)?.check
                val savable = check?.savable == true
                if (savable) {
                    AppButton(
                        if (check == TriggerCheck.Ok) "Save" else "Use it anyway",
                        onSave,
                        Modifier.focusRequester(focus),
                    )
                }
                if (state !is ComboCaptureState.Listening) {
                    AppButton(
                        "Try again",
                        onRetry,
                        if (savable) Modifier else Modifier.focusRequester(focus),
                        quiet = savable,
                    )
                }
                AppButton(
                    "Cancel",
                    onCancel,
                    if (state is ComboCaptureState.Listening) Modifier.focusRequester(focus) else Modifier,
                    quiet = true,
                )
            }
        }
        FootNote(
            "Now: ${triggers.of(action).describe()}." +
                if (state is ComboCaptureState.Listening) " Games don't receive anything while this screen listens." else "",
        )
    }
}

private fun ComboCaptureState.isWarning(): Boolean = when (this) {
    is ComboCaptureState.Listening -> axisRejected
    is ComboCaptureState.Captured -> check != TriggerCheck.Ok
    is ComboCaptureState.Failed -> true
    is ComboCaptureState.Idle -> false
}

private fun detail(state: ComboCaptureState, action: ComboAction): String = when (state) {
    is ComboCaptureState.Listening -> when {
        state.axisRejected -> "Triggers and the d-pad can't be used. Press another button."
        state.first != null -> "Now the second one. Cancels in ${state.secondsLeft} s."
        action.needsTwoButtons -> "On your controller, both together. Cancels in ${state.secondsLeft} s."
        else -> "On your controller, one button or two together. Cancels in ${state.secondsLeft} s."
    }
    is ComboCaptureState.Captured -> when (val check = state.check) {
        TriggerCheck.Ok -> "${action.gesture} to ${action.does}."
        TriggerCheck.SwallowsButton -> swallows(state.trigger)
        is TriggerCheck.SharedWith ->
            "${ButtonNames.label(check.code)} is already used by ${check.action.title}. Both can run." +
                if (state.trigger.codes.size == 1) " ${swallows(state.trigger)}" else ""
        // The shortcut takes the press, and Back is the only one that waits for it to come through.
        is TriggerCheck.HasShortcut ->
            "${ButtonNames.label(check.code)} is already a shortcut for ${check.shortcut.title}" +
                if (action == ComboAction.BACK) ", so Back won't work." else ". Both can run."
        TriggerCheck.NeedsTwoButtons -> "${action.title} needs two buttons."
        is TriggerCheck.UsedBy -> "${check.action.title} already uses them. Choose others."
    }
    is ComboCaptureState.Failed -> state.reason
    is ComboCaptureState.Idle -> ""
}

private fun swallows(trigger: ComboTrigger) = "Games stop receiving ${trigger.describe()} while Back is on."

@Composable
private fun BigKeys(names: List<String>, count: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        repeat(count) { index ->
            if (index > 0) Text("+", color = Palette.textSecondary, fontSize = 36.sp)
            val name = names.getOrNull(index)
            Box(
                modifier = Modifier
                    .width(210.dp)
                    .height(104.dp)
                    .clip(CircleShape)
                    .background(if (name != null) Palette.surface else Palette.screen)
                    .border(4.dp, if (name != null) Palette.accent else Palette.border, CircleShape)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    name ?: "?",
                    color = if (name != null) Palette.textPrimary else Palette.textDim,
                    fontSize = if ((name?.length ?: 0) > 8) 24.sp else 36.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}
