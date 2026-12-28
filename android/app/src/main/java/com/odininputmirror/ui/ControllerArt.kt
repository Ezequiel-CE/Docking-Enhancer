package com.odininputmirror.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.domain.profile.ExtraRole
import com.odininputmirror.domain.profile.StickPositions
import com.odininputmirror.ui.profile.padName
import com.odininputmirror.ui.profile.printedColour
import com.odininputmirror.ui.theme.AppFont
import com.odininputmirror.ui.theme.Palette

// The controllers, drawn on a 640 x 500 sheet whose top edge is at -35 (the triggers stand above the
// body). Everything here is in that sheet's units.
private const val ART_WIDTH = 640f
private const val ART_HEIGHT = 500f
private const val ART_TOP = 35f

/** Where the parts of one family's controller sit. */
private class PadShape(
    body: String,
    val leftStick: Offset,
    val rightStick: Offset,
    val dpad: Offset,
    val face: Offset,
    /** How far a face button is from the middle of the four. */
    val faceReach: Float = 39f,
    /** The left trigger's middle; the right one mirrors it. */
    val shoulder: Float = 205f,
) {
    val body: Path = svgPath(body)
}

private val XBOX = PadShape(
    body = "M214 74C250 71 390 71 426 74C478 78 514 94 536 130C582 206 620 292 620 372C620 424 606 462 576 462" +
        "C560 462 550 454 538 442L470 374C458 362 446 356 428 356H212C194 356 182 362 170 374L102 442" +
        "C90 454 80 462 64 462C34 462 20 424 20 372C20 292 58 206 104 130C126 94 162 78 214 74Z",
    leftStick = Offset(164f, 176f),
    rightStick = Offset(396f, 274f),
    dpad = Offset(240f, 274f),
    face = Offset(473f, 181f),
)

private val PLAYSTATION = PadShape(
    body = "M150 84C170 74 200 74 218 80H422C440 74 470 74 490 84C520 92 540 110 552 140C586 220 616 300 620 384" +
        "C622 430 600 456 570 456C540 456 524 440 508 410L474 352C466 340 458 336 446 336H194C182 336 174 340 166 352" +
        "L132 410C116 440 100 456 70 456C40 456 18 430 20 384C24 300 54 220 88 140C100 110 120 92 150 84Z",
    leftStick = Offset(236f, 280f),
    rightStick = Offset(404f, 280f),
    dpad = Offset(148f, 180f),
    face = Offset(492f, 180f),
    shoulder = 170f,
)

private val NINTENDO = PadShape(
    body = "M196 78C260 68 380 68 444 78C500 84 540 100 560 140C596 214 622 300 620 380C618 430 596 458 566 456" +
        "C536 454 520 430 500 396C482 364 462 352 430 352H210C178 352 158 364 140 396C120 430 104 454 74 456" +
        "C44 458 22 430 20 380C18 300 44 214 80 140C100 100 140 84 196 78Z",
    leftStick = Offset(164f, 180f),
    rightStick = Offset(396f, 272f),
    dpad = Offset(244f, 272f),
    face = Offset(476f, 180f),
)

private val PadFamily.shape: PadShape
    get() = when (this) {
        PadFamily.XBOX -> XBOX
        PadFamily.PLAYSTATION -> PLAYSTATION
        PadFamily.NINTENDO -> NINTENDO
    }

// On the PlayStation controller.
private val TOUCHPAD_AT = Offset(234f, 94f)
private val TOUCHPAD_SIZE = Size(172f, 96f)

private val DPAD_ARM = svgPath("M-14 -40Q-14 -47 -7 -47H7Q14 -47 14 -40V-23L0 -7L-14 -23Z")
private val NINTENDO_GRIPS = svgPath("M58 196C104 240 138 300 160 366M582 196C536 240 502 300 480 366")

// The PlayStation symbols, around their button's middle.
private val TRIANGLE = svgPath("M0 -10L10 7H-10Z")
private val CIRCLE = svgPath("M-9 0A9 9 0 1 0 9 0A9 9 0 1 0 -9 0Z")
private val SQUARE = svgPath("M-8 -8H8V8H-8Z")
private val CROSS = svgPath("M-8 -8L8 8M8 -8L-8 8")

private val LEFT_STICK_WAYS = mapOf(
    SlotIcon.LEFT_STICK_UP to Offset(0f, -1f),
    SlotIcon.LEFT_STICK_DOWN to Offset(0f, 1f),
    SlotIcon.LEFT_STICK_LEFT to Offset(-1f, 0f),
    SlotIcon.LEFT_STICK_RIGHT to Offset(1f, 0f),
)
private val RIGHT_STICK_WAYS = mapOf(
    SlotIcon.RIGHT_STICK_UP to Offset(0f, -1f),
    SlotIcon.RIGHT_STICK_DOWN to Offset(0f, 1f),
    SlotIcon.RIGHT_STICK_LEFT to Offset(-1f, 0f),
    SlotIcon.RIGHT_STICK_RIGHT to Offset(1f, 0f),
)

/** The extra buttons a drawing has a place for, by the name each goes by. */
internal enum class ExtraSpot(val label: String) {
    L4("L4"),
    R4("R4"),
    L5("L5"),
    R5("R5"),
    TOUCHPAD(ExtraRole.TOUCHPAD.label),
    ;

    companion object {
        /** Null for one nobody knows the place of. */
        fun of(label: String): ExtraSpot? = entries.firstOrNull { it.label == label }
    }
}

internal enum class ExtraLook { IDLE, ASSIGNED, SELECTED }

/**
 * The connected controller, drawn the way its [family] looks. Only a picture: the controls in [lit]
 * light up in [light] and a lit stick leans that way, or follows [sticks] when it says where
 * they are. Nothing here takes focus, because a D-pad moving across a drawing goes wherever geometry
 * says rather than where the user meant.
 */
@Composable
internal fun ControllerDrawing(
    family: PadFamily,
    lit: Set<SlotIcon>,
    modifier: Modifier = Modifier,
    light: Color = Palette.focus,
    /** Controls the user changed: a green dot. */
    marked: Set<SlotIcon> = emptySet(),
    /** Breathe, for the one control being asked for. */
    pulsing: Boolean = false,
    /** Read while drawing, so a moving stick only draws the picture again. */
    sticks: () -> StickPositions? = { null },
    /** Its extra buttons, seen through it, with everything else dimmed; null to leave them out. */
    extras: Map<ExtraSpot, ExtraLook>? = null,
) {
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val glow = if (pulsing) {
        rememberInfiniteTransition(label = "prompt").animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
            label = "prompt-glow",
        ).value
    } else {
        1f
    }
    val shape = family.shape
    Canvas(
        modifier
            .aspectRatio(ART_WIDTH / ART_HEIGHT)
            .semantics { contentDescription = "Controller" },
    ) {
        scale(size.width / ART_WIDTH, pivot = Offset.Zero) {
            translate(top = ART_TOP) {
                PadPainter(this, family, shape, lit, lerp(Palette.part, light, glow), marked, measurer, sticks(), extras).paint()
            }
        }
    }
}

private class PadPainter(
    private val scope: DrawScope,
    private val family: PadFamily,
    private val shape: PadShape,
    private val lit: Set<SlotIcon>,
    private val light: Color,
    private val marked: Set<SlotIcon>,
    private val measurer: TextMeasurer,
    private val sticks: StickPositions?,
    private val extras: Map<ExtraSpot, ExtraLook>?,
) {
    fun paint() {
        if (extras == null) return standard()
        // Its bounds are the sheet's, which starts above the body.
        val sheet = Rect(0f, -ART_TOP, ART_WIDTH, ART_HEIGHT - ART_TOP)
        scope.drawIntoCanvas { canvas ->
            canvas.saveLayer(sheet, Paint().apply { alpha = 0.38f })
            standard()
            canvas.restore()
        }
        extras.forEach { (spot, look) -> extra(spot, look) }
    }

    private fun extra(spot: ExtraSpot, look: ExtraLook) = with(scope) {
        val fill = when (look) {
            ExtraLook.IDLE -> Palette.part
            ExtraLook.ASSIGNED -> Palette.custom
            ExtraLook.SELECTED -> Palette.focus
        }
        val edge = when (look) {
            ExtraLook.IDLE -> Palette.accent
            ExtraLook.ASSIGNED -> Palette.custom
            ExtraLook.SELECTED -> Palette.textPrimary
        }
        if (spot == ExtraSpot.TOUCHPAD) {
            if (family == PadFamily.PLAYSTATION) {
                drawRoundRect(fill, TOUCHPAD_AT, TOUCHPAD_SIZE, CornerRadius(14f))
                drawRoundRect(edge, TOUCHPAD_AT, TOUCHPAD_SIZE, CornerRadius(14f), style = Stroke(3f))
            }
            return@with
        }
        // On the grips, as if seen through the pad; a second pair goes beside the first, further in.
        val left = spot == ExtraSpot.L4 || spot == ExtraSpot.L5
        val first = spot == ExtraSpot.L4 || spot == ExtraSpot.R4
        val x = if (first) 118f else 168f
        val y = if (first) 318f else 300f
        translate(if (left) x else ART_WIDTH - x, y) {
            rotate(if (left) 24f else -24f, pivot = Offset.Zero) {
                drawRoundRect(fill, Offset(-15f, -60f), Size(30f, 120f), CornerRadius(15f))
                drawRoundRect(edge, Offset(-15f, -60f), Size(30f, 120f), CornerRadius(15f), style = Stroke(3f))
            }
        }
    }

    private fun standard() {
        shoulders()
        scope.drawPath(shape.body, Palette.surface)
        scope.drawPath(shape.body, Palette.accent, style = Stroke(3f))
        middle()
        stick(shape.leftStick, SlotIcon.LEFT_STICK_CLICK, LEFT_STICK_WAYS, sticks?.let { Offset(it.leftX, it.leftY) })
        stick(shape.rightStick, SlotIcon.RIGHT_STICK_CLICK, RIGHT_STICK_WAYS, sticks?.let { Offset(it.rightX, it.rightY) })
        dpad()
        face()
        marks()
    }

    private fun fill(icon: SlotIcon) = if (icon in lit) light else Palette.part
    private fun edge(icon: SlotIcon) = if (icon in lit) Palette.textPrimary else Palette.borderStrong
    private fun edgeWidth(icon: SlotIcon) = Stroke(if (icon in lit) 3f else 2f)

    private fun path(path: Path, icon: SlotIcon) {
        scope.drawPath(path, fill(icon))
        scope.drawPath(path, edge(icon), style = edgeWidth(icon))
    }

    private fun circle(icon: SlotIcon, at: Offset, radius: Float) {
        scope.drawCircle(fill(icon), radius, at)
        scope.drawCircle(edge(icon), radius, at, style = edgeWidth(icon))
    }

    private fun pill(icon: SlotIcon?, at: Offset, size: Size, corner: Float) {
        val radius = CornerRadius(corner)
        scope.drawRoundRect(icon?.let(::fill) ?: Palette.part, at, size, radius)
        scope.drawRoundRect(
            icon?.let(::edge) ?: Palette.borderStrong, at, size, radius,
            style = icon?.let(::edgeWidth) ?: Stroke(2f),
        )
    }

    private fun label(icon: SlotIcon, at: Offset, size: Float) {
        // The sheet is already scaled, so the text is measured in the sheet's own units.
        val style = TextStyle(
            color = if (icon in lit) Palette.screen else printedColour(icon, family),
            fontSize = with(scope) { size.toSp() },
            fontWeight = FontWeight.Bold,
            fontFamily = AppFont,
        )
        val text = measurer.measure(padName(icon, family, short = true), style, maxLines = 1, softWrap = false)
        scope.drawText(text, topLeft = at - Offset(text.size.width / 2f, text.size.height / 2f))
    }

    private fun shoulders() {
        listOf(
            Triple(shape.shoulder, SlotIcon.LEFT_TRIGGER, SlotIcon.LEFT_BUMPER),
            Triple(ART_WIDTH - shape.shoulder, SlotIcon.RIGHT_TRIGGER, SlotIcon.RIGHT_BUMPER),
        ).forEach { (x, trigger, bumper) ->
            // Rounder on top: a trigger seen from the front.
            val top = Path().apply {
                moveTo(x - 29f, -4f)
                cubicTo(x - 29f, -22f, x - 17f, -32f, x, -32f)
                cubicTo(x + 17f, -32f, x + 29f, -22f, x + 29f, -4f)
                lineTo(x + 29f, 8f)
                quadraticTo(x + 29f, 16f, x + 21f, 16f)
                lineTo(x - 21f, 16f)
                quadraticTo(x - 29f, 16f, x - 29f, 8f)
                close()
            }
            path(top, trigger)
            pill(bumper, Offset(x - 43f, 25f), Size(86f, 27f), 13.5f)
            label(trigger, Offset(x, -6f), 20f)
            label(bumper, Offset(x, 38.5f), 19f)
        }
    }

    /** The small buttons in the middle, and what each family has around them. */
    private fun middle() = with(scope) {
        val ink = Palette.textPrimary
        fun line(ax: Float, ay: Float, bx: Float, by: Float) =
            drawLine(ink, Offset(ax, ay), Offset(bx, by), strokeWidth = 2.5f, cap = StrokeCap.Round)
        fun spare(at: Offset, radius: Float) {
            drawCircle(Palette.part, radius, at)
            drawCircle(Palette.borderStrong, radius, at, style = Stroke(2f))
        }
        when (family) {
            PadFamily.XBOX -> {
                spare(Offset(320f, 122f), 22f)
                circle(SlotIcon.VIEW, Offset(278f, 182f), 13f)
                circle(SlotIcon.MENU, Offset(362f, 182f), 13f)
                drawRect(ink, Offset(272f, 177f), Size(8f, 7f), style = Stroke(2f))
                line(276f, 188f, 284f, 188f)
                line(284f, 188f, 284f, 181f)
                listOf(177f, 182f, 187f).forEach { line(357f, it, 367f, it) }
            }
            PadFamily.PLAYSTATION -> {
                pill(null, TOUCHPAD_AT, TOUCHPAD_SIZE, 14f)
                pill(SlotIcon.VIEW, Offset(207f, 104f), Size(13f, 30f), 6.5f)
                pill(SlotIcon.MENU, Offset(420f, 104f), Size(13f, 30f), 6.5f)
                spare(Offset(320f, 282f), 14f)
            }
            PadFamily.NINTENDO -> {
                drawPath(NINTENDO_GRIPS, Palette.partEdge, style = Stroke(3f))
                circle(SlotIcon.VIEW, Offset(254f, 122f), 13f)
                circle(SlotIcon.MENU, Offset(386f, 122f), 13f)
                line(249f, 122f, 259f, 122f)
                line(381f, 122f, 391f, 122f)
                line(386f, 117f, 386f, 127f)
                pill(null, Offset(273f, 162f), Size(20f, 20f), 4f)
                spare(Offset(358f, 172f), 12f)
            }
        }
    }

    private fun stick(at: Offset, click: SlotIcon, ways: Map<SlotIcon, Offset>, position: Offset?) {
        val leaning = ways.keys.any { it in lit }
        val lean = position ?: ways.filterKeys { it in lit }.values.fold(Offset.Zero, Offset::plus)
        // Both axes can be at their end at once; the cap stays in its round well.
        val cap = at + lean * (12f / maxOf(lean.getDistance(), 1f))
        scope.drawCircle(Palette.screen, 45f, at)
        scope.drawCircle(if (leaning) light else Palette.partEdge, 45f, at, style = Stroke(4f))
        circle(click, cap, 33f)
        scope.drawCircle(if (click in lit) Palette.screen else Palette.borderStrong, 20f, cap, style = Stroke(2f))
    }

    private fun dpad() = with(scope) {
        listOf(
            SlotIcon.DPAD_UP to 0f,
            SlotIcon.DPAD_RIGHT to 90f,
            SlotIcon.DPAD_DOWN to 180f,
            SlotIcon.DPAD_LEFT to 270f,
        ).forEach { (icon, turn) ->
            translate(shape.dpad.x, shape.dpad.y) {
                rotate(turn, pivot = Offset.Zero) { path(DPAD_ARM, icon) }
            }
        }
    }

    private fun facePlaces() = listOf(
        SlotIcon.Y to Offset(0f, -1f),
        SlotIcon.X to Offset(-1f, 0f),
        SlotIcon.B to Offset(1f, 0f),
        SlotIcon.A to Offset(0f, 1f),
    ).map { (icon, way) -> icon to shape.face + way * shape.faceReach }

    private fun face() = facePlaces().forEach { (icon, at) ->
        circle(icon, at, 20f)
        if (family == PadFamily.PLAYSTATION) {
            val symbol = when (icon) {
                SlotIcon.Y -> TRIANGLE
                SlotIcon.B -> CIRCLE
                SlotIcon.X -> SQUARE
                else -> CROSS
            }
            val ink = if (icon in lit) Palette.screen else printedColour(icon, family)
            scope.translate(at.x, at.y) {
                drawPath(symbol, ink, style = Stroke(3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        } else {
            label(icon, at, 20f)
        }
    }

    private fun marks() {
        val places = facePlaces().toMap() + mapOf(
            SlotIcon.LEFT_TRIGGER to Offset(shape.shoulder + 10f, -14f),
            SlotIcon.RIGHT_TRIGGER to Offset(ART_WIDTH - shape.shoulder + 10f, -14f),
            SlotIcon.LEFT_BUMPER to Offset(shape.shoulder + 25f, 44f),
            SlotIcon.RIGHT_BUMPER to Offset(ART_WIDTH - shape.shoulder + 25f, 44f),
            SlotIcon.LEFT_STICK_CLICK to shape.leftStick + Offset(10f, -10f),
            SlotIcon.RIGHT_STICK_CLICK to shape.rightStick + Offset(10f, -10f),
            SlotIcon.DPAD_UP to shape.dpad + Offset(-2f, -20f),
            SlotIcon.DPAD_DOWN to shape.dpad + Offset(-2f, 52f),
            SlotIcon.DPAD_LEFT to shape.dpad + Offset(-50f, 2f),
            SlotIcon.DPAD_RIGHT to shape.dpad + Offset(22f, 2f),
            SlotIcon.VIEW to viewPlace(),
            SlotIcon.MENU to viewPlace().let { Offset(ART_WIDTH - it.x, it.y) },
        )
        marked.forEach { icon ->
            val at = (places[icon] ?: return@forEach) + Offset(16f, -16f)
            scope.drawCircle(Palette.custom, 8f, at)
            scope.drawCircle(Palette.surface, 8f, at, style = Stroke(3f))
        }
    }

    private fun viewPlace(): Offset = when (family) {
        PadFamily.XBOX -> Offset(272f, 188f)
        PadFamily.PLAYSTATION -> Offset(204f, 122f)
        PadFamily.NINTENDO -> Offset(248f, 128f)
    }
}

/** The controller as a line drawing, beside its name. */
@Composable
internal fun ControllerIcon(family: PadFamily, color: Color, width: Dp = 150.dp) {
    val shape = family.shape
    Canvas(Modifier.width(width).aspectRatio(150f / 99f)) {
        scale(size.width / 150f, pivot = Offset.Zero) {
            val line = Stroke(4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val arm = 6f
            fun place(at: Offset) = Offset(7.8f + at.x * 0.21f, -1f + at.y * 0.21f)
            val bumper = 7.8f + shape.shoulder * 0.21f
            listOf(bumper, 150f - bumper).forEach { x ->
                drawLine(color, Offset(x - 6.5f, 3f), Offset(x + 6.5f, 3f), 4f, StrokeCap.Round)
            }
            translate(7.8f, -1f) {
                scale(0.21f, pivot = Offset.Zero) {
                    drawPath(shape.body, color, style = Stroke(4f / 0.21f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            drawCircle(color, 7.5f, place(shape.leftStick), style = line)
            drawCircle(color, 7.5f, place(shape.rightStick), style = line)
            val dpad = place(shape.dpad)
            drawLine(color, dpad - Offset(0f, arm), dpad + Offset(0f, arm), 4f, StrokeCap.Round)
            drawLine(color, dpad - Offset(arm, 0f), dpad + Offset(arm, 0f), 4f, StrokeCap.Round)
            val face = place(shape.face)
            listOf(Offset(0f, -7f), Offset(0f, 7f), Offset(-7f, 0f), Offset(7f, 0f)).forEach {
                drawCircle(color, 3.5f, face + it, style = Fill)
            }
        }
    }
}

/** The handheld: a screen with a stick on each side. */
@Composable
internal fun ConsoleIcon(color: Color) {
    Canvas(Modifier.width(190.dp).height(99.dp)) {
        scale(size.width / 190f, pivot = Offset.Zero) {
            val line = Stroke(4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawRoundRect(color, Offset(4f, 10f), Size(182f, 78f), CornerRadius(24f), style = line)
            drawRoundRect(color, Offset(46f, 20f), Size(98f, 58f), CornerRadius(4f), style = line)
            drawCircle(color, 8f, Offset(25f, 35f), style = line)
            drawCircle(color, 8f, Offset(165f, 62f), style = line)
            drawLine(color, Offset(25f, 56f), Offset(25f, 70f), 4f, StrokeCap.Round)
            drawLine(color, Offset(18f, 63f), Offset(32f, 63f), 4f, StrokeCap.Round)
            listOf(Offset(165f, 29f), Offset(165f, 43f), Offset(158f, 36f), Offset(172f, 36f)).forEach {
                drawCircle(color, 3.5f, it, style = Fill)
            }
        }
    }
}
