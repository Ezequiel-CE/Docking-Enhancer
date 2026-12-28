package com.odininputmirror.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.domain.profile.Shortcut
import com.odininputmirror.domain.profile.SideButton
import com.odininputmirror.ui.PromptGlyph
import com.odininputmirror.ui.promptFontFamily
import com.odininputmirror.ui.theme.Palette

/**
 * The PromptFont glyph for a control, as it is printed on a [family] pad.
 *
 * A [SlotIcon] is a place on the pad (A is the bottom button), so on a Nintendo pad the bottom one is
 * drawn as the B it says.
 */
internal fun glyphFor(icon: SlotIcon, family: PadFamily = PadFamily.XBOX): String =
    when (family) {
        PadFamily.XBOX -> null
        PadFamily.PLAYSTATION -> PLAYSTATION_GLYPHS[icon]
        PadFamily.NINTENDO -> NINTENDO_GLYPHS[icon]
    } ?: XBOX_GLYPHS.getValue(icon)

private val XBOX_GLYPHS: Map<SlotIcon, String> = mapOf(
    SlotIcon.A to PromptGlyph.A,
    SlotIcon.B to PromptGlyph.B,
    SlotIcon.X to PromptGlyph.X,
    SlotIcon.Y to PromptGlyph.Y,
    SlotIcon.LEFT_BUMPER to PromptGlyph.LEFT_BUMPER,
    SlotIcon.RIGHT_BUMPER to PromptGlyph.RIGHT_BUMPER,
    SlotIcon.LEFT_TRIGGER to PromptGlyph.LEFT_TRIGGER,
    SlotIcon.RIGHT_TRIGGER to PromptGlyph.RIGHT_TRIGGER,
    SlotIcon.DPAD_UP to PromptGlyph.DPAD_UP,
    SlotIcon.DPAD_DOWN to PromptGlyph.DPAD_DOWN,
    SlotIcon.DPAD_LEFT to PromptGlyph.DPAD_LEFT,
    SlotIcon.DPAD_RIGHT to PromptGlyph.DPAD_RIGHT,
    SlotIcon.LEFT_STICK_UP to PromptGlyph.LEFT_STICK_UP,
    SlotIcon.LEFT_STICK_DOWN to PromptGlyph.LEFT_STICK_DOWN,
    SlotIcon.LEFT_STICK_LEFT to PromptGlyph.LEFT_STICK_LEFT,
    SlotIcon.LEFT_STICK_RIGHT to PromptGlyph.LEFT_STICK_RIGHT,
    SlotIcon.LEFT_STICK_CLICK to PromptGlyph.LEFT_STICK_CLICK,
    SlotIcon.RIGHT_STICK_UP to PromptGlyph.RIGHT_STICK_UP,
    SlotIcon.RIGHT_STICK_DOWN to PromptGlyph.RIGHT_STICK_DOWN,
    SlotIcon.RIGHT_STICK_LEFT to PromptGlyph.RIGHT_STICK_LEFT,
    SlotIcon.RIGHT_STICK_RIGHT to PromptGlyph.RIGHT_STICK_RIGHT,
    SlotIcon.RIGHT_STICK_CLICK to PromptGlyph.RIGHT_STICK_CLICK,
    SlotIcon.VIEW to PromptGlyph.VIEW,
    SlotIcon.MENU to PromptGlyph.MENU,
)

private val PLAYSTATION_GLYPHS: Map<SlotIcon, String> = mapOf(
    SlotIcon.A to PromptGlyph.CROSS,
    SlotIcon.B to PromptGlyph.CIRCLE,
    SlotIcon.X to PromptGlyph.SQUARE,
    SlotIcon.Y to PromptGlyph.TRIANGLE,
    SlotIcon.LEFT_BUMPER to PromptGlyph.L1,
    SlotIcon.RIGHT_BUMPER to PromptGlyph.R1,
    SlotIcon.LEFT_TRIGGER to PromptGlyph.L2,
    SlotIcon.RIGHT_TRIGGER to PromptGlyph.R2,
    SlotIcon.VIEW to PromptGlyph.SHARE,
    SlotIcon.MENU to PromptGlyph.OPTIONS,
)

private val NINTENDO_GLYPHS: Map<SlotIcon, String> = mapOf(
    SlotIcon.A to PromptGlyph.B,
    SlotIcon.B to PromptGlyph.A,
    SlotIcon.X to PromptGlyph.Y,
    SlotIcon.Y to PromptGlyph.X,
    SlotIcon.LEFT_BUMPER to PromptGlyph.L,
    SlotIcon.RIGHT_BUMPER to PromptGlyph.R,
    SlotIcon.LEFT_TRIGGER to PromptGlyph.ZL,
    SlotIcon.RIGHT_TRIGGER to PromptGlyph.ZR,
    SlotIcon.VIEW to PromptGlyph.MINUS,
    SlotIcon.MENU to PromptGlyph.PLUS,
)

internal val SlotIcon.isStickDirection: Boolean
    get() = when (this) {
        SlotIcon.LEFT_STICK_UP, SlotIcon.LEFT_STICK_DOWN, SlotIcon.LEFT_STICK_LEFT, SlotIcon.LEFT_STICK_RIGHT,
        SlotIcon.RIGHT_STICK_UP, SlotIcon.RIGHT_STICK_DOWN, SlotIcon.RIGHT_STICK_LEFT, SlotIcon.RIGHT_STICK_RIGHT,
        -> true
        else -> false
    }

internal val Shortcut.title: String
    get() = when (this) {
        Shortcut.QUICK_MENU -> "Quick menu"
        Shortcut.BACK -> "Back"
        Shortcut.HOME -> "Home"
        Shortcut.RECENTS -> "Recent apps"
        Shortcut.MOUSE -> "Mouse mode"
        Shortcut.CLOSE_APP -> "Close app"
    }

/** How the button is pressed for it. */
internal val Shortcut.how: String
    get() = when (this) {
        Shortcut.MOUSE -> "Tap on / off"
        Shortcut.CLOSE_APP -> "Hold 3 s"
        else -> "Tap"
    }

/** What the control is called on a [family] pad. [short] is what fits printed on the drawing. */
internal fun padName(icon: SlotIcon, family: PadFamily = PadFamily.XBOX, short: Boolean = false): String = when (icon) {
    SlotIcon.A -> family.pick("A", "Cross", "B")
    SlotIcon.B -> family.pick("B", "Circle", "A")
    SlotIcon.X -> family.pick("X", "Square", "Y")
    SlotIcon.Y -> family.pick("Y", "Triangle", "X")
    SlotIcon.LEFT_BUMPER -> family.pick("LB", "L1", "L")
    SlotIcon.RIGHT_BUMPER -> family.pick("RB", "R1", "R")
    SlotIcon.LEFT_TRIGGER -> family.pick("LT", "L2", "ZL")
    SlotIcon.RIGHT_TRIGGER -> family.pick("RT", "R2", "ZR")
    SlotIcon.VIEW -> family.pick("Select", "Share", "Minus")
    SlotIcon.MENU -> family.pick("Start", "Options", "Plus")
    SlotIcon.LEFT_STICK_CLICK -> if (short) "L3" else "Left stick in"
    SlotIcon.RIGHT_STICK_CLICK -> if (short) "R3" else "Right stick in"
    SlotIcon.DPAD_UP -> "D-pad up"
    SlotIcon.DPAD_DOWN -> "D-pad down"
    SlotIcon.DPAD_LEFT -> "D-pad left"
    SlotIcon.DPAD_RIGHT -> "D-pad right"
    SlotIcon.LEFT_STICK_UP -> "Left stick up"
    SlotIcon.LEFT_STICK_DOWN -> "Left stick down"
    SlotIcon.LEFT_STICK_LEFT -> "Left stick left"
    SlotIcon.LEFT_STICK_RIGHT -> "Left stick right"
    SlotIcon.RIGHT_STICK_UP -> "Right stick up"
    SlotIcon.RIGHT_STICK_DOWN -> "Right stick down"
    SlotIcon.RIGHT_STICK_LEFT -> "Right stick left"
    SlotIcon.RIGHT_STICK_RIGHT -> "Right stick right"
}

private fun PadFamily.pick(xbox: String, playstation: String, nintendo: String): String = when (this) {
    PadFamily.XBOX -> xbox
    PadFamily.PLAYSTATION -> playstation
    PadFamily.NINTENDO -> nintendo
}

/** The colour a control is printed in: the face buttons keep theirs, everything else is one ink. */
internal fun printedColour(icon: SlotIcon, family: PadFamily = PadFamily.XBOX): Color = when (family) {
    PadFamily.XBOX -> when (icon) {
        SlotIcon.A -> Color(0xFF7ED65B)
        SlotIcon.B -> Color(0xFFFF7278)
        SlotIcon.X -> Color(0xFF6FA0FF)
        SlotIcon.Y -> Color(0xFFFFD04A)
        else -> Palette.textPrimary
    }
    PadFamily.PLAYSTATION -> when (icon) {
        SlotIcon.A -> Color(0xFF8FB4FF)
        SlotIcon.B -> Color(0xFFFF7278)
        SlotIcon.X -> Color(0xFFF29BD4)
        SlotIcon.Y -> Color(0xFF5FD6B5)
        else -> Palette.textPrimary
    }
    PadFamily.NINTENDO -> Palette.textPrimary
}

/** A control drawn as it is printed on the pad. */
@Composable
internal fun ControlGlyph(icon: SlotIcon, size: Dp, family: PadFamily = PadFamily.XBOX, modifier: Modifier = Modifier) {
    val name = padName(icon, family)
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Text(
            glyphFor(icon, family),
            // The font's line is taller than the box, and it centres every glyph 0.04 em below its middle.
            modifier = Modifier
                .wrapContentSize(unbounded = true)
                .offset(y = -size * 0.04f)
                .clearAndSetSemantics { contentDescription = name },
            color = printedColour(icon, family),
            fontFamily = promptFontFamily(),
            fontSize = size.value.sp,
            lineHeight = 1.2.em,
            maxLines = 1,
            softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.Visible,
        )
    }
}

/** A side button, as the label printed on one: the font has no glyph for them. */
@Composable
internal fun SideGlyph(button: SideButton, height: Dp) {
    Box(
        Modifier.height(height).background(Palette.textPrimary, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(button.name, color = Palette.screen, fontSize = (height.value * 0.66f).sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
