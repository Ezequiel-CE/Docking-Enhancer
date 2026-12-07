package com.odininputmirror.ui.profile

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.ui.promptFontFamily
import com.odininputmirror.ui.theme.Palette

/** Width over height of the drawn pad. */
private const val PAD_ASPECT = 1.6f

/** Where each control sits on the drawn pad, as fractions of its width and height. */
private data class Spot(val x: Float, val y: Float, val small: Boolean = false)

private val LEFT_STICK = Offset(0.25f, 0.38f)
private val RIGHT_STICK = Offset(0.635f, 0.64f)
private val DPAD = Offset(0.365f, 0.64f)
private val FACE = Offset(0.75f, 0.38f)
private const val STICK_DX = 0.072f
private const val STICK_DY = 0.118f
private const val FACE_DX = 0.072f
private const val FACE_DY = 0.118f
private const val DPAD_DX = 0.058f
private const val DPAD_DY = 0.095f

private val SPOTS: Map<SlotIcon, Spot> = mapOf(
    SlotIcon.LEFT_TRIGGER to Spot(0.16f, 0.06f),
    SlotIcon.LEFT_BUMPER to Spot(0.29f, 0.08f),
    SlotIcon.RIGHT_BUMPER to Spot(0.71f, 0.08f),
    SlotIcon.RIGHT_TRIGGER to Spot(0.84f, 0.06f),
    SlotIcon.VIEW to Spot(0.435f, 0.36f, small = true),
    SlotIcon.MENU to Spot(0.565f, 0.36f, small = true),
    SlotIcon.LEFT_STICK_CLICK to Spot(LEFT_STICK.x, LEFT_STICK.y),
    SlotIcon.LEFT_STICK_UP to Spot(LEFT_STICK.x, LEFT_STICK.y - STICK_DY, small = true),
    SlotIcon.LEFT_STICK_DOWN to Spot(LEFT_STICK.x, LEFT_STICK.y + STICK_DY, small = true),
    SlotIcon.LEFT_STICK_LEFT to Spot(LEFT_STICK.x - STICK_DX, LEFT_STICK.y, small = true),
    SlotIcon.LEFT_STICK_RIGHT to Spot(LEFT_STICK.x + STICK_DX, LEFT_STICK.y, small = true),
    SlotIcon.RIGHT_STICK_CLICK to Spot(RIGHT_STICK.x, RIGHT_STICK.y),
    SlotIcon.RIGHT_STICK_UP to Spot(RIGHT_STICK.x, RIGHT_STICK.y - STICK_DY, small = true),
    SlotIcon.RIGHT_STICK_DOWN to Spot(RIGHT_STICK.x, RIGHT_STICK.y + STICK_DY, small = true),
    SlotIcon.RIGHT_STICK_LEFT to Spot(RIGHT_STICK.x - STICK_DX, RIGHT_STICK.y, small = true),
    SlotIcon.RIGHT_STICK_RIGHT to Spot(RIGHT_STICK.x + STICK_DX, RIGHT_STICK.y, small = true),
    SlotIcon.DPAD_UP to Spot(DPAD.x, DPAD.y - DPAD_DY),
    SlotIcon.DPAD_DOWN to Spot(DPAD.x, DPAD.y + DPAD_DY),
    SlotIcon.DPAD_LEFT to Spot(DPAD.x - DPAD_DX, DPAD.y),
    SlotIcon.DPAD_RIGHT to Spot(DPAD.x + DPAD_DX, DPAD.y),
    SlotIcon.Y to Spot(FACE.x, FACE.y - FACE_DY),
    SlotIcon.A to Spot(FACE.x, FACE.y + FACE_DY),
    SlotIcon.X to Spot(FACE.x - FACE_DX, FACE.y),
    SlotIcon.B to Spot(FACE.x + FACE_DX, FACE.y),
)

/** How one control on the drawn pad should look right now. */
internal enum class SpotState { IDLE, LIT, PROMPT, DIMMED }

/**
 * The controller, drawn: every control the console's pad has, where it sits on a pad.
 *
 * It is both the live view (controls light as the console receives them) and the way to pick a
 * control to change: each one takes D-pad focus, and focus is what the side panel describes. A
 * press on the focused control only selects it, because during the live view the external pad's own
 * presses arrive here too, and testing A must not trigger anything.
 */
@Composable
internal fun PadDiagram(
    icons: List<SlotIcon>,
    stateOf: (SlotIcon) -> SpotState,
    /** Controls that act as something else, or were captured in this mapping: marked with a dot. */
    marked: Set<SlotIcon>,
    onFocus: (SlotIcon) -> Unit,
    firstFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.aspectRatio(PAD_ASPECT), contentAlignment = Alignment.TopStart) {
        val w = maxWidth
        val h = maxHeight
        PadBody(Modifier.fillMaxSize())
        val first = icons.firstOrNull { it == SlotIcon.A } ?: icons.firstOrNull()
        icons.forEach { icon ->
            val spot = SPOTS[icon] ?: return@forEach
            val size = if (spot.small) w * 0.058f else w * 0.074f
            PadControl(
                icon = icon,
                state = stateOf(icon),
                marked = icon in marked,
                size = size,
                onFocus = { onFocus(icon) },
                modifier = Modifier
                    .offset(x = w * spot.x - size / 2, y = h * spot.y - size / 2)
                    .then(if (icon == first) Modifier.focusRequester(firstFocus) else Modifier),
            )
        }
    }
}

/** The silhouette: shoulders, body, grips, and the wells the sticks and pads sit in. */
@Composable
private fun PadBody(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        fun p(x: Float, y: Float) = Offset(w * x, h * y)

        // Shoulders sit behind the body, so only their top edge shows.
        listOf(0.14f, 0.62f).forEach { x ->
            drawRoundRect(
                color = Palette.surfaceRaised,
                topLeft = p(x, 0.03f),
                size = Size(w * 0.24f, h * 0.2f),
                cornerRadius = CornerRadius(w * 0.03f),
            )
        }

        val body = Path().apply {
            moveTo(w * 0.22f, h * 0.15f)
            lineTo(w * 0.78f, h * 0.15f)
            cubicTo(w * 0.93f, h * 0.15f, w * 0.99f, h * 0.42f, w * 0.99f, h * 0.66f)
            cubicTo(w * 0.99f, h * 0.92f, w * 0.93f, h * 0.99f, w * 0.86f, h * 0.99f)
            cubicTo(w * 0.79f, h * 0.99f, w * 0.75f, h * 0.90f, w * 0.69f, h * 0.86f)
            cubicTo(w * 0.61f, h * 0.81f, w * 0.39f, h * 0.81f, w * 0.31f, h * 0.86f)
            cubicTo(w * 0.25f, h * 0.90f, w * 0.21f, h * 0.99f, w * 0.14f, h * 0.99f)
            cubicTo(w * 0.07f, h * 0.99f, w * 0.01f, h * 0.92f, w * 0.01f, h * 0.66f)
            cubicTo(w * 0.01f, h * 0.42f, w * 0.07f, h * 0.15f, w * 0.22f, h * 0.15f)
            close()
        }
        drawPath(
            body,
            brush = Brush.verticalGradient(listOf(Palette.surfaceRaised, Palette.surface), startY = h * 0.15f, endY = h),
        )
        drawPath(body, color = Palette.border, style = Stroke(width = 1.5.dp.toPx()))

        // Wells: where the sticks travel and the D-pad and face buttons sit.
        val well = Palette.screen.copy(alpha = 0.7f)
        drawCircle(well, radius = w * 0.105f, center = p(LEFT_STICK.x, LEFT_STICK.y))
        drawCircle(well, radius = w * 0.105f, center = p(RIGHT_STICK.x, RIGHT_STICK.y))
        drawCircle(well, radius = w * 0.088f, center = p(DPAD.x, DPAD.y))
        drawCircle(well, radius = w * 0.11f, center = p(FACE.x, FACE.y))
    }
}

@Composable
private fun PadControl(
    icon: SlotIcon,
    state: SpotState,
    marked: Boolean,
    size: Dp,
    onFocus: () -> Unit,
    modifier: Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onFocus() }

    // The prompt breathes so the eye finds it; nothing else on this screen moves on its own.
    val pulse = if (state == SpotState.PROMPT) {
        val transition = rememberInfiniteTransition(label = "prompt")
        transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
            label = "prompt-alpha",
        ).value
    } else {
        0f
    }
    val fill by animateColorAsState(
        when (state) {
            SpotState.LIT -> Palette.accent.copy(alpha = 0.32f)
            SpotState.PROMPT -> Palette.accent.copy(alpha = 0.18f)
            else -> if (focused) Palette.focusBg else Color.Transparent
        },
        animationSpec = tween(if (state == SpotState.LIT) 40 else 160),
        label = "control-fill",
    )

    Box(
        modifier = modifier
            .size(size)
            .alpha(if (state == SpotState.DIMMED) 0.3f else 1f)
            .drawBehind {
                if (state == SpotState.LIT) {
                    drawCircle(
                        Brush.radialGradient(
                            listOf(Palette.accent.copy(alpha = 0.45f), Color.Transparent),
                            center = center,
                            radius = this.size.minDimension * 0.95f,
                        ),
                        radius = this.size.minDimension * 0.95f,
                    )
                }
                if (state == SpotState.PROMPT) {
                    drawCircle(
                        Palette.accent.copy(alpha = pulse),
                        radius = this.size.minDimension * 0.62f,
                        style = Stroke(width = 3.dp.toPx()),
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(fill)
                .border(
                    width = if (focused) 2.dp else 0.dp,
                    color = if (focused) Palette.focus else Color.Transparent,
                    shape = CircleShape,
                )
                .clickable(interactionSource = interaction, indication = null) { onFocus() },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                glyphFor(icon),
                color = when (state) {
                    SpotState.LIT, SpotState.PROMPT -> Palette.textPrimary
                    else -> printedColour(icon)
                },
                fontFamily = promptFontFamily(),
                fontSize = (size.value * 0.74f).sp,
            )
        }
        if (marked) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(size * 0.24f)
                    .clip(RoundedCornerShape(50))
                    .background(Palette.custom),
            )
        }
    }
}
