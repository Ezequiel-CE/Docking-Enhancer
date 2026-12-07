package com.odininputmirror.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.ui.PromptGlyph
import com.odininputmirror.ui.promptFontFamily
import com.odininputmirror.ui.theme.Palette
import kotlinx.coroutines.delay

/** The PromptFont glyph for a control, as it is marked on the pad. */
internal fun glyphFor(icon: SlotIcon): String = when (icon) {
    SlotIcon.A -> PromptGlyph.A
    SlotIcon.B -> PromptGlyph.B
    SlotIcon.X -> PromptGlyph.X
    SlotIcon.Y -> PromptGlyph.Y
    SlotIcon.LEFT_BUMPER -> PromptGlyph.LEFT_BUMPER
    SlotIcon.RIGHT_BUMPER -> PromptGlyph.RIGHT_BUMPER
    SlotIcon.LEFT_TRIGGER -> PromptGlyph.LEFT_TRIGGER
    SlotIcon.RIGHT_TRIGGER -> PromptGlyph.RIGHT_TRIGGER
    SlotIcon.DPAD_UP -> PromptGlyph.DPAD_UP
    SlotIcon.DPAD_DOWN -> PromptGlyph.DPAD_DOWN
    SlotIcon.DPAD_LEFT -> PromptGlyph.DPAD_LEFT
    SlotIcon.DPAD_RIGHT -> PromptGlyph.DPAD_RIGHT
    SlotIcon.LEFT_STICK_UP -> PromptGlyph.LEFT_STICK_UP
    SlotIcon.LEFT_STICK_DOWN -> PromptGlyph.LEFT_STICK_DOWN
    SlotIcon.LEFT_STICK_LEFT -> PromptGlyph.LEFT_STICK_LEFT
    SlotIcon.LEFT_STICK_RIGHT -> PromptGlyph.LEFT_STICK_RIGHT
    SlotIcon.LEFT_STICK_CLICK -> PromptGlyph.LEFT_STICK_CLICK
    SlotIcon.RIGHT_STICK_UP -> PromptGlyph.RIGHT_STICK_UP
    SlotIcon.RIGHT_STICK_DOWN -> PromptGlyph.RIGHT_STICK_DOWN
    SlotIcon.RIGHT_STICK_LEFT -> PromptGlyph.RIGHT_STICK_LEFT
    SlotIcon.RIGHT_STICK_RIGHT -> PromptGlyph.RIGHT_STICK_RIGHT
    SlotIcon.RIGHT_STICK_CLICK -> PromptGlyph.RIGHT_STICK_CLICK
    SlotIcon.VIEW -> PromptGlyph.VIEW
    SlotIcon.MENU -> PromptGlyph.MENU
}

/**
 * A control drawn as it is marked on the pad. The face buttons keep the colours they are printed in;
 * everything else is one ink, or the accent when [lit].
 */
@Composable
internal fun ControlGlyph(icon: SlotIcon, size: Dp = 30.dp, fontSize: TextUnit = 26.sp, lit: Boolean = false) {
    val colour = if (lit) Palette.accent else printedColour(icon)
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(if (lit) Palette.accentSoft else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        Text(glyphFor(icon), color = colour, fontFamily = promptFontFamily(), fontSize = fontSize)
    }
}

/** The colour a control is printed in: the face buttons keep theirs, everything else is one ink. */
internal fun printedColour(icon: SlotIcon): Color = when (icon) {
    SlotIcon.A -> Color(0xFF6CC24A)
    SlotIcon.B -> Color(0xFFE5484D)
    SlotIcon.X -> Color(0xFF3E7BFA)
    SlotIcon.Y -> Color(0xFFF2C037)
    else -> Palette.textSecondary
}

/** A D-pad-reachable button for the profile screens. */
@Composable
internal fun ProfileButton(
    text: String,
    background: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Palette.focusBg else background)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Palette.focus else Palette.border,
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Put the D-pad's focus on [requester] when a screen opens.
 *
 * The handheld opens windows in Touch input mode, where requestFocus() is a silent no-op, so the mode
 * is left first and the request retried across a few frames until the node is placed.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun AnchorFocus(requester: FocusRequester, key: Any?, enabled: Boolean = true) {
    val inputModeManager = LocalInputModeManager.current
    LaunchedEffect(key, enabled) {
        if (!enabled) return@LaunchedEffect
        repeat(12) {
            inputModeManager.requestInputMode(InputMode.Keyboard)
            if (runCatching { requester.requestFocus() }.isSuccess) return@LaunchedEffect
            delay(40)
        }
    }
}

internal fun Modifier.anchoredBy(requester: FocusRequester): Modifier = focusRequester(requester)
