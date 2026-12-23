package com.odininputmirror.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.odininputmirror.R

object Palette {
    val screen = Color(0xFF0A1A3A)
    val surface = Color(0xFF13295A)
    val surfaceRaised = Color(0xFF1E3C7E)
    val border = Color(0xFF2C4A8C)
    val borderStrong = Color(0xFF7F9DDB)
    val textPrimary = Color(0xFFF3F7FF)
    val textSecondary = Color(0xFFB4C6EA)
    // For what is there but does nothing right now: the mirror's options with no mirror running.
    val textDim = Color(0xFF93A9D8)
    val borderDim = Color(0xFF3F5A96)
    val accent = Color(0xFF5AA2FF)
    val switchOn = Color(0xFF2F7BFF)
    // Where the controller is. Nothing else on any screen is orange, so the eye finds it at once.
    val focus = Color(0xFFFFA24A)
    val focusBg = Color(0xFF1E3C7E)
    val danger = Color(0xFFFF7E86)
    // Something the user changed themselves: a mapping, a button.
    val custom = Color(0xFF4ADE80)
    val customSoft = Color(0xFF123F3A)
    val favorite = Color(0xFFFFD45C)
    // The controller drawing.
    val part = Color(0xFF2A478A)
    val partEdge = Color(0xFF3A5796)
}

/** Barlow (`third-party/barlow/NOTICE.md`), the one typeface of the app; PromptFont draws the buttons. */
val AppFont: FontFamily = FontFamily(
    Font(R.font.barlow_regular, FontWeight.Normal),
    Font(R.font.barlow_medium, FontWeight.Medium),
    Font(R.font.barlow_semibold, FontWeight.SemiBold),
    Font(R.font.barlow_bold, FontWeight.Bold),
)

private val DarkColors = darkColorScheme(
    primary = Palette.accent,
    onPrimary = Palette.textPrimary,
    background = Palette.screen,
    onBackground = Palette.textPrimary,
    surface = Palette.surface,
    onSurface = Palette.textPrimary,
    surfaceVariant = Palette.surfaceRaised,
    onSurfaceVariant = Palette.textSecondary,
    outline = Palette.border,
    error = Palette.danger,
)

@Composable
fun DockingEnhancerTheme(
    @Suppress("UNUSED_PARAMETER") darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = DarkColors,
        typography = Typography(),
    ) {
        // A plain style: Material's own sets a line height that would squash the larger titles.
        CompositionLocalProvider(
            LocalTextStyle provides TextStyle(fontFamily = AppFont, color = Palette.textPrimary),
            content = content,
        )
    }
}
