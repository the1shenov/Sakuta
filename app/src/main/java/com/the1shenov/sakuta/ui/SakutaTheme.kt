package com.the1shenov.sakuta.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.the1shenov.sakuta.data.ThemeMode

@Immutable
data class SakutaSemanticColors(
    /** High-contrast primary/expense amount text on surface (>= 4.5:1). */
    val accentText: Color,
    /** High-contrast positive/income amount text (>= 4.5:1). */
    val positiveText: Color,
    /** Crisp iOS-style hairline border on pure black/white surfaces. */
    val cardBorder: Color,
    /** Inverted Hero balance card background (pure white in dark mode, pure black in light mode). */
    val heroBackground: Color,
    /** Content color inside the Hero balance card. */
    val heroContent: Color,
    /** Secondary muted text inside the Hero balance card. */
    val heroMuted: Color,
    /** Pill chip unselected background inside Hero card. */
    val heroChipSurface: Color,
    /** Floating iOS pill navigation bar container. */
    val navPillBackground: Color,
)

val LocalSakutaColors = staticCompositionLocalOf {
    DarkSemanticColors
}

// Pure OLED Black & Crisp White monochrome iOS-style palette.
// Contrast ratios: #FFFFFF on #000000 = 21:1, #A8A8A8 on #000000 = 8.8:1 (WCAG AAA).
private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFFFFF),            // Pure white primary actions/buttons
    onPrimary = Color(0xFF000000),          // Pure black text on white buttons (21:1)
    primaryContainer = Color(0xFF141414),
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFFD4D4D4),
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFFFFFFFF), // Selected chip fill: pure white
    onSecondaryContainer = Color(0xFF000000),
    background = Color(0xFF000000),         // True OLED black (zero gray/purple tint)
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF000000),            // True OLED black
    onSurface = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFF080808),   // Deep obsidian card (stays visually true black)
    surfaceContainerHigh = Color(0xFF101010),
    surfaceVariant = Color(0xFF0E0E0E),
    onSurfaceVariant = Color(0xFFA8A8A8),   // Clean monochrome secondary label (8.8:1)
    outline = Color(0xFF262626),            // Razor-thin iOS dark hairline border
    error = Color(0xFFFFFFFF),              // Strictly black & white palette
    onError = Color(0xFF000000),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF000000),            // Pure black primary actions/buttons
    onPrimary = Color(0xFFFFFFFF),          // Pure white text on black buttons (21:1)
    primaryContainer = Color(0xFFEDEDED),
    onPrimaryContainer = Color(0xFF000000),
    secondary = Color(0xFF262626),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFF000000),
    onSecondaryContainer = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),         // Pure crisp white
    onBackground = Color(0xFF000000),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF000000),
    surfaceContainer = Color(0xFFF7F7F7),
    surfaceContainerHigh = Color(0xFFEFEFEF),
    surfaceVariant = Color(0xFFF2F2F2),
    onSurfaceVariant = Color(0xFF525252),   // 7.8:1 on white
    outline = Color(0xFFD9D9D9),
    error = Color(0xFF000000),
    onError = Color(0xFFFFFFFF),
)

private val DarkSemanticColors = SakutaSemanticColors(
    accentText = Color(0xFFFFFFFF),         // Pure white on pure black (21:1)
    positiveText = Color(0xFFFFFFFF),       // Pure white on pure black (21:1)
    cardBorder = Color(0xFF1F1F1F),         // Crisp thin hairline on #000000
    heroBackground = Color(0xFFFFFFFF),     // Iconic iOS pure white Hero card on #000000
    heroContent = Color(0xFF000000),
    heroMuted = Color(0xFF525252),
    heroChipSurface = Color(0xFFF0F0F0),
    navPillBackground = Color(0xFF0A0A0A),
)

private val LightSemanticColors = SakutaSemanticColors(
    accentText = Color(0xFF000000),
    positiveText = Color(0xFF000000),
    cardBorder = Color(0xFFE0E0E0),
    heroBackground = Color(0xFF000000),     // Inverted pure black Hero card on #FFFFFF
    heroContent = Color(0xFFFFFFFF),
    heroMuted = Color(0xFFB3B3B3),
    heroChipSurface = Color(0xFF1C1C1C),
    navPillBackground = Color(0xFFF7F7F7),
)

private val SakutaShapes = Shapes(
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val SakutaTypography = Typography(
    headlineLarge = TextStyle(
        fontSize = 32.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    ),
)

@Composable
fun SakutaTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit,
) {
    val isDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val semanticColors = if (isDark) DarkSemanticColors else LightSemanticColors
    CompositionLocalProvider(LocalSakutaColors provides semanticColors) {
        MaterialTheme(
            colorScheme = if (isDark) DarkColors else LightColors,
            typography = SakutaTypography,
            shapes = SakutaShapes,
            content = content,
        )
    }
}
