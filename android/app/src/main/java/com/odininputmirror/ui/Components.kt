package com.odininputmirror.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.ui.profile.ControlGlyph
import com.odininputmirror.ui.theme.Palette

/** Anything the controller can land on: it fills and gets a thick orange edge while it is there. */
@Composable
internal fun FocusBox(
    onClick: () -> Unit,
    shape: Shape,
    modifier: Modifier = Modifier,
    background: Color = Color.Transparent,
    edge: BorderStroke = BorderStroke(0.dp, Color.Transparent),
    contentAlignment: Alignment = Alignment.Center,
    role: Role = Role.Button,
    onFocus: () -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onFocus() }
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (focused) Palette.focusBg else background)
            .border(if (focused) BorderStroke(4.dp, Palette.focus) else edge, shape)
            .clickable(interactionSource = interaction, indication = null, role = role, onClick = onClick),
        contentAlignment = contentAlignment,
        content = content,
    )
}

@Composable
internal fun AppButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** For the way out or the less likely choice: no fill. */
    quiet: Boolean = false,
    onFocus: () -> Unit = {},
) {
    FocusBox(
        onClick = onClick,
        shape = CircleShape,
        modifier = modifier.height(48.dp),
        background = if (quiet) Color.Transparent else Palette.surfaceRaised,
        edge = BorderStroke(2.dp, Palette.borderStrong),
        onFocus = onFocus,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 24.dp),
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/** Only the picture: the row or card around it is what gets pressed. */
@Composable
internal fun SwitchMark(on: Boolean, dim: Boolean = false) {
    val fill = when {
        !on -> Palette.screen
        dim -> Palette.border
        else -> Palette.switchOn
    }
    val knob = when {
        !on -> if (dim) Palette.borderDim else Palette.borderStrong
        dim -> Palette.textDim
        else -> Palette.textPrimary
    }
    Box(
        modifier = Modifier
            .width(60.dp)
            .height(34.dp)
            .clip(CircleShape)
            .background(fill)
            .border(2.dp, if (on) fill else knob, CircleShape)
            .padding(6.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(knob))
    }
}

internal fun Modifier.switchState(on: Boolean): Modifier = semantics { stateDescription = if (on) "On" else "Off" }

/** A switch on its own, for a line that has other things on it. */
@Composable
internal fun SwitchButton(name: String, on: Boolean, onToggle: () -> Unit) {
    FocusBox(
        onClick = onToggle,
        shape = CircleShape,
        modifier = Modifier.size(width = 76.dp, height = 50.dp).switchState(on).semantics { contentDescription = name },
        role = Role.Switch,
    ) { SwitchMark(on) }
}

/** An option that works with or without a mirror, so it is never dimmed. */
@Composable
internal fun SwitchRow(
    name: String,
    does: String,
    on: Boolean,
    onFocus: () -> Unit = {},
    onToggle: () -> Unit,
) {
    FocusBox(
        onClick = onToggle,
        shape = CardShape,
        modifier = Modifier.fillMaxWidth().height(76.dp).switchState(on),
        background = Palette.surface,
        role = Role.Switch,
        onFocus = onFocus,
    ) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(does, color = Palette.textSecondary, fontSize = 17.sp, maxLines = 1)
            }
            SwitchMark(on)
        }
    }
}

/** A button of the controller, as a keycap. */
@Composable
internal fun KeyCap(text: String, dim: Boolean = false) {
    Box(
        modifier = Modifier
            .height(36.dp)
            .defaultMinSize(minWidth = 44.dp)
            .clip(CircleShape)
            .background(Palette.screen)
            .border(2.dp, if (dim) Palette.borderDim else Palette.borderStrong, CircleShape)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (dim) Palette.textDim else Palette.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
internal fun KeyCaps(names: List<String>, dim: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        names.forEachIndexed { index, name ->
            if (index > 0) Text("+", color = if (dim) Palette.textDim else Palette.textSecondary, fontSize = 18.sp)
            KeyCap(name, dim)
        }
    }
}

/** The bottom line: what the confirm and back buttons do here, each drawn as it is on a [family] pad. */
@Composable
internal fun Hints(family: PadFamily, confirm: String, back: String = "Back") {
    Row(
        modifier = Modifier.height(36.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(32.dp),
    ) {
        listOf(SlotIcon.A to confirm, SlotIcon.B to back).forEach { (button, does) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ControlGlyph(button, 32.dp, family)
                Text(does, color = Palette.textSecondary, fontSize = 18.sp)
            }
        }
    }
}

/** The bottom line where the controller's buttons are being listened to instead. */
@Composable
internal fun FootNote(text: String) {
    Box(Modifier.height(36.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, color = Palette.textSecondary, fontSize = 18.sp)
    }
}

@Composable
internal fun ScreenTitle(text: String, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text,
            modifier = Modifier.weight(1f),
            fontSize = 36.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        trailing()
    }
}

@Composable
internal fun CustomMappingTag() {
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(CircleShape)
            .background(Palette.customSoft)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(Palette.custom))
        Text("Custom mapping", color = Palette.custom, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

internal val CardShape = RoundedCornerShape(18.dp)

internal fun svgPath(data: String): Path = PathParser().parsePathString(data).toPath()

private val STAR = svgPath("M12 2.6l2.9 6 6.6.9-4.8 4.6 1.2 6.5L12 17.4l-5.9 3.2 1.2-6.5L2.5 9.5l6.6-.9z")

// Material's settings icon.
private val GEAR = svgPath(
    "M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58c.18-.14.23-.41.12-.61l-1.92-3.32c-.12-.22" +
        "-.37-.29-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54c-.04-.24-.24-.41-.48-.41h-3.84c-.24 0-.43.17" +
        "-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96c-.22-.08-.47 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61" +
        "l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58c-.18.14-.23.41-.12.61l1.92 3.32c.12.22.37.29.59.22" +
        "l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13" +
        "-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6" +
        "-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z",
)

@Composable
private fun Icon24(path: Path, color: Color, size: Dp, outline: Boolean = false) {
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, pivot = Offset.Zero) {
            if (outline) {
                drawPath(path, color, style = Stroke(width = 2f, join = StrokeJoin.Round))
            } else {
                drawPath(path, color)
            }
        }
    }
}

@Composable
internal fun GearButton(onClick: () -> Unit, modifier: Modifier = Modifier, onFocus: () -> Unit = {}) {
    FocusBox(
        onClick = onClick,
        shape = CircleShape,
        modifier = modifier.size(52.dp).semantics { contentDescription = "Settings" },
        edge = BorderStroke(2.dp, Palette.borderStrong),
        onFocus = onFocus,
    ) { Icon24(GEAR, Palette.textPrimary, 28.dp) }
}

@Composable
internal fun FavoriteStar(on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, onFocus: () -> Unit = {}) {
    FocusBox(
        onClick = onClick,
        shape = CircleShape,
        modifier = modifier
            .size(44.dp)
            .semantics { contentDescription = if (on) "Remove favorite" else "Make favorite" },
        onFocus = onFocus,
    ) { Icon24(STAR, if (on) Palette.favorite else Palette.textPrimary, 28.dp, outline = !on) }
}

/** A switch and what it does on one line. [dim] while it does nothing: it can still be set, for when it does. */
@Composable
internal fun SwitchLine(name: String, does: String, on: Boolean, dim: Boolean, onFocus: () -> Unit, onToggle: () -> Unit) {
    FocusBox(
        onClick = onToggle,
        shape = CardShape,
        modifier = Modifier.fillMaxWidth().height(52.dp).switchState(on),
        background = if (dim) Color.Transparent else Palette.surface,
        edge = BorderStroke(if (dim) 4.dp else 0.dp, Palette.surface),
        role = Role.Switch,
        onFocus = onFocus,
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(name, color = if (dim) Palette.textDim else Palette.textPrimary, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(does, Modifier.weight(1f), color = if (dim) Palette.textDim else Palette.textSecondary, fontSize = 18.sp, maxLines = 1)
            SwitchMark(on, dim)
        }
    }
}
