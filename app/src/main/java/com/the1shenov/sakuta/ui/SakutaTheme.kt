package com.the1shenov.sakuta.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Dark-first Sakuta palette: true black base, crisp white text, crimson red accent, neutral grays.
// Contrast ratios checked for WCAG AA (>= 4.5:1 normal text, >= 3:1 large text).
private val DarkColors = darkColorScheme(
    primary = Color(0xFFD32F2F),            // Crimson red accent (4.99:1 with white text)
    onPrimary = Color(0xFFFFFFFF),          // White on red (>= 4.5:1)
    primaryContainer = Color(0xFF4A1214),
    onPrimaryContainer = Color(0xFFFFDAD6),
    secondary = Color(0xFFBDBDBD),          // Light gray secondary
    onSecondary = Color(0xFF121212),
    background = Color(0xFF000000),         // True black
    onBackground = Color(0xFFFFFFFF),       // White text
    surface = Color(0xFF000000),            // True black
    onSurface = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFF141414),   // Elevated gray-black card
    surfaceContainerHigh = Color(0xFF1C1C1C),
    surfaceVariant = Color(0xFF1E1E1E),     // Card / field container gray
    onSurfaceVariant = Color(0xFFB3B3B3),   // Gray secondary text (>= 9:1 on #000/#141414)
    outline = Color(0xFF525252),            // Subtle gray border
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF1F0000),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFFC62828),            // Deep red accent (>= 5.6:1 with white)
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDAD6),
    onPrimaryContainer = Color(0xFF410002),
    secondary = Color(0xFF4A4A4A),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFFAFAFA),
    onBackground = Color(0xFF111111),
    surface = Color(0xFFFAFAFA),
    onSurface = Color(0xFF111111),
    surfaceVariant = Color(0xFFEAEAEA),
    onSurfaceVariant = Color(0xFF525252),
    outline = Color(0xFF767676),
    error = Color(0xFFB71C1C),
    onError = Color(0xFFFFFFFF),
)

private val SakutaTypography = Typography(
    headlineLarge = TextStyle(
        fontSize = 32.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
)

@Composable
fun SakutaTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = SakutaTypography,
        content = content,
    )
}
