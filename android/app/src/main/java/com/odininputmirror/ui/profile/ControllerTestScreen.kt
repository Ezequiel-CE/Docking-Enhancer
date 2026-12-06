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

/** The live test view: every control of the internal pad, lit while the external pad drives it. */
@Composable
fun ControllerTestScreen(
    state: TestUiState,
    onMap: () -> Unit,
    onRemap: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onForget: () -> Unit,
    onClose: () -> Unit,
) {
    BackHandler { onClose() }
    val closeFocus = remember { FocusRequester() }
    AnchorFocus(closeFocus, state.open)

    Box(modifier = Modifier.fillMaxSize().background(Palette.screen)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 20.dp),
        ) {
            Text("Test ${state.controllerName}", color = Palette.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Use the external controller. Each control lights up as the handheld receives it.",
                color = Palette.textSecondary,
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(20.dp))
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val blocker = state.blocker
                if (blocker != null) {
                    Text(blocker, color = Palette.textSecondary, fontSize = 15.sp)
                } else {
                    state.slots.groupBy { it.group }.forEach { (group, slots) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                group.uppercase(),
                                color = Palette.textMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.fillMaxWidth(0.22f),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                slots.forEach { ControlGlyph(it.icon, size = 44.dp, fontSize = 34.sp, lit = it.icon in state.lit) }
                            }
                        }
                    }
                }
            }
            state.message?.let {
                Text(it, color = Palette.textSecondary, fontSize = 13.sp)
                Spacer(Modifier.height(10.dp))
            }
            // Two rows: what to do with the profile, then where to go. Seven buttons in one row do not
            // fit a handheld screen.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
            ) {
                ProfileButton("Copy profile", Palette.surface, onCopy)
                ProfileButton("Paste profile", Palette.surface, onPaste)
                ProfileButton("Forget my profile", Palette.dangerSoft, onForget)
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
            ) {
                ProfileButton("Map controls", Palette.accentSoft, onMap)
                ProfileButton("Remap buttons", Palette.surface, onRemap)
                ProfileButton("Close", Palette.surface, onClose, Modifier.anchoredBy(closeFocus))
            }
        }
    }
}
