package com.odininputmirror.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odininputmirror.ui.theme.Palette

/**
 * The guided mapping: one control at a time, filled by a press on the external controller.
 *
 * Every button here is for the handheld's own pad: the external one is answering the prompt, and the
 * first thing it pressed to reach a button would be captured instead. Back cancels without saving.
 */
@Composable
fun MappingWizardScreen(
    state: WizardUiState,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
) {
    BackHandler { onCancel() }
    val firstButton = remember { FocusRequester() }
    AnchorFocus(firstButton, state.open)

    Box(modifier = Modifier.fillMaxSize().background(Palette.screen)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 20.dp),
        ) {
            Text("Map ${state.controllerName}", color = Palette.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Press each control on the external controller when asked. Skip keeps what it does now.",
                color = Palette.textSecondary,
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(16.dp))

            val blocker = state.blocker
            val step = state.current
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                when {
                    blocker != null -> Text(blocker, color = Palette.textSecondary, fontSize = 15.sp)
                    step != null -> {
                        Text(
                            "${state.wizard.index + 1} of ${state.steps.size}",
                            color = Palette.textMuted,
                            fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { state.wizard.index.toFloat() / state.steps.size.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth(0.5f),
                            color = Palette.accent,
                            trackColor = Palette.surface,
                        )
                        Spacer(Modifier.height(24.dp))
                        ControlGlyph(step.icon, size = 96.dp, fontSize = 80.sp)
                        Spacer(Modifier.height(16.dp))
                        Text(step.prompt, color = Palette.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (step.role in state.wizard.captured) "Set — press again to change it, or Skip to keep it." else "Not set yet.",
                            color = Palette.textMuted,
                            fontSize = 13.sp,
                        )
                        state.wizard.notice?.let {
                            Spacer(Modifier.height(10.dp))
                            Text(it, color = Palette.danger, fontSize = 14.sp)
                        }
                    }
                    else -> Text("Saving…", color = Palette.textSecondary, fontSize = 15.sp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (blocker == null) {
                    ProfileButton("Back", Palette.surface, onBack, Modifier.anchoredBy(firstButton))
                    ProfileButton("Skip", Palette.surface, onSkip)
                    ProfileButton("Done — leave the rest", Palette.accentSoft, onFinish)
                    ProfileButton("Cancel", Palette.dangerSoft, onCancel)
                } else {
                    ProfileButton("Close", Palette.surface, onCancel, Modifier.anchoredBy(firstButton))
                }
            }
        }
    }
}
