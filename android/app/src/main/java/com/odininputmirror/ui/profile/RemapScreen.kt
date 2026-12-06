package com.odininputmirror.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.describeChoice
import com.odininputmirror.domain.profile.roleLabel
import com.odininputmirror.ui.theme.Palette

/**
 * Preferences between controls: "A does: B". Navigated with either pad, since nothing is captured.
 * Back closes an open choice list first, then leaves (saving).
 */
@Composable
fun RemapScreen(
    state: RemapUiState,
    onPickRow: (GamepadRole) -> Unit,
    onPick: (RoleTarget) -> Unit,
    onCancelPick: () -> Unit,
    onPreset: (Remaps) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit,
) {
    BackHandler { if (state.picking != null) onCancelPick() else onClose() }
    val firstRow = remember { FocusRequester() }
    val firstChoice = remember { FocusRequester() }
    AnchorFocus(firstRow, state.rows.size, enabled = state.picking == null)
    AnchorFocus(firstChoice, state.picking, enabled = state.picking != null)

    Box(modifier = Modifier.fillMaxSize().background(Palette.screen)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 20.dp),
        ) {
            Text("Remap ${state.controllerName}", color = Palette.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Choose what each control does. This sits on top of the controller's profile.",
                color = Palette.textSecondary,
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(16.dp))
            val blocker = state.blocker
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (blocker != null) {
                    Text(blocker, color = Palette.textSecondary, fontSize = 15.sp)
                } else {
                    state.rows.forEachIndexed { index, role ->
                        RemapRow(
                            role = role,
                            target = state.remaps.targetOf(role),
                            onClick = { onPickRow(role) },
                            modifier = if (index == 0) Modifier.anchoredBy(firstRow) else Modifier,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            ) {
                ProfileButton("Swap A/B and X/Y", Palette.surface, { onPreset(Remaps.swapFaceButtons()) })
                ProfileButton("D-pad as left stick", Palette.surface, { onPreset(Remaps.dpadAsLeftStick()) })
                ProfileButton("Reset", Palette.dangerSoft, onReset)
                ProfileButton("Done", Palette.accentSoft, onClose)
            }
        }

        val picking = state.picking
        if (picking != null) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0xCC000000)),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Palette.surface)
                        .padding(20.dp),
                ) {
                    Text("${roleLabel(picking)} does:", color = Palette.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(12.dp))
                    Column(
                        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.choices.forEachIndexed { index, choice ->
                            ProfileButton(
                                describeChoice(choice),
                                if (choice == state.remaps.targetOf(picking)) Palette.accentSoft else Palette.screen,
                                { onPick(choice) },
                                (if (index == 0) Modifier.anchoredBy(firstChoice) else Modifier).fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemapRow(role: GamepadRole, target: RoleTarget, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val remapped = target != RoleTarget(role)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Palette.focusBg else Palette.surface)
            .border(if (focused) 2.dp else 1.dp, if (focused) Palette.focus else Palette.border, RoundedCornerShape(10.dp))
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(roleLabel(role), color = Palette.textPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(
            if (remapped) "does: ${describeChoice(target)}" else "unchanged",
            color = if (remapped) Palette.custom else Palette.textMuted,
            fontSize = 13.sp,
            fontWeight = if (remapped) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
