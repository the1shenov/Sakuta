package com.the1shenov.sakuta.ui.design

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.the1shenov.sakuta.R

/**
 * Embedded Inter Variable Font (OFL-1.1) with Cyrillic & tabular numeral (`tnum`) support.
 * Prevents Android OEM decorative/pixel system fonts from leaking into numbers or Latin text.
 */
@OptIn(ExperimentalTextApi::class)
val InterFontFamily: FontFamily = FontFamily(
    Font(
        resId = R.font.inter_variable,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(400)),
    ),
    Font(
        resId = R.font.inter_variable,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500)),
    ),
    Font(
        resId = R.font.inter_variable,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(600)),
    ),
    Font(
        resId = R.font.inter_variable,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700)),
    ),
)

@Immutable
data class SakutaPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val secondarySurface: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val tertiaryText: Color,
    val border: Color,
    val primaryAccent: Color,
    val onPrimaryAccent: Color,
    val balanceCard: Color,
    val balanceCardText: Color,
    val balanceCardMuted: Color,
    val balanceCardChipBg: Color,
    val glassFillProminent: Color,
    val glassFillModerate: Color,
    val glassFillSubtle: Color,
    val glassFillMinimal: Color,
    val glassSpecularTop: Color,
    val glassSpecularEdge: Color,
    val glassInnerShadow: Color,
    val divider: Color,
)

val DarkSakutaPalette = SakutaPalette(
    isDark = true,
    background = Color(0xFF000000),
    surface = Color(0xFF0A0A0A),
    secondarySurface = Color(0xFF111111),
    primaryText = Color(0xFFFFFFFF),
    secondaryText = Color(0xFFB5B5B5),
    tertiaryText = Color(0xFF8E8E8E),
    border = Color(0xFF242424),
    primaryAccent = Color(0xFFFFFFFF),
    onPrimaryAccent = Color(0xFF000000),
    balanceCard = Color(0xFFFFFFFF),
    balanceCardText = Color(0xFF000000),
    balanceCardMuted = Color(0xFF5C5C5C),
    balanceCardChipBg = Color(0xFFF0F0F2),
    glassFillProminent = Color(0xD90C0C0C),
    glassFillModerate = Color(0xE60B0B0B),
    glassFillSubtle = Color(0xCC0A0A0A),
    glassFillMinimal = Color(0xB3111111),
    glassSpecularTop = Color(0x38FFFFFF),
    glassSpecularEdge = Color(0x24FFFFFF),
    glassInnerShadow = Color(0x66000000),
    divider = Color(0xFF1C1C1C),
)

val LightSakutaPalette = SakutaPalette(
    isDark = false,
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFF6F6F7),
    secondarySurface = Color(0xFFECECEE),
    primaryText = Color(0xFF000000),
    secondaryText = Color(0xFF525252),
    tertiaryText = Color(0xFF737373),
    border = Color(0xFFE0E0E2),
    primaryAccent = Color(0xFF000000),
    onPrimaryAccent = Color(0xFFFFFFFF),
    balanceCard = Color(0xFF000000),
    balanceCardText = Color(0xFFFFFFFF),
    balanceCardMuted = Color(0xFFB5B5B5),
    balanceCardChipBg = Color(0xFF1C1C1E),
    glassFillProminent = Color(0xE6F4F4F6),
    glassFillModerate = Color(0xF0F6F6F8),
    glassFillSubtle = Color(0xE0F5F5F7),
    glassFillMinimal = Color(0xCCEFEFF1),
    glassSpecularTop = Color(0xCCFFFFFF),
    glassSpecularEdge = Color(0x33000000),
    glassInnerShadow = Color(0x14000000),
    divider = Color(0xFFE5E5E7),
)

val LocalSakutaPalette = staticCompositionLocalOf { DarkSakutaPalette }

object SakutaSpacing {
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 20.dp
    val xxl: Dp = 24.dp
    val navEdgePadding: Dp = 16.dp
    val listBottomPadding: Dp = 116.dp
}

object SakutaRadii {
    val chip: Dp = 16.dp
    val field: Dp = 16.dp
    val card: Dp = 22.dp
    val heroCard: Dp = 28.dp
    val sheet: Dp = 28.dp
    val navCapsule: Dp = 32.dp
}

object SakutaMotion {
    const val FAST_MS = 160
    const val STANDARD_MS = 220
    const val GENTLE_MS = 280
    const val PRESS_SCALE = 0.97f

    fun <T> tabSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    fun <T> pressSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMedium,
    )

    fun <T> standardTween() = tween<T>(durationMillis = STANDARD_MS)
}

val SakutaShapes = Shapes(
    small = RoundedCornerShape(SakutaRadii.chip),
    medium = RoundedCornerShape(SakutaRadii.card),
    large = RoundedCornerShape(SakutaRadii.heroCard),
    extraLarge = RoundedCornerShape(SakutaRadii.navCapsule),
)

/**
 * Unified Inter typography scale per S3.1 specification (respects system font scaling).
 */
val SakutaTypography = Typography(
    // Balance: 30–32sp SemiBold with tabular numerals
    headlineLarge = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 31.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.6).sp,
        fontFeatureSettings = "tnum",
    ),
    // Currency next to balance: 19sp Medium
    headlineSmall = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.2).sp,
    ),
    // App name & screen headers: 22sp SemiBold
    titleLarge = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
    ),
    // Card headers: 16sp SemiBold
    titleMedium = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp,
    ),
    // Operation amounts: 15sp Medium tabular
    titleSmall = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
    // Primary body text: 14sp Regular
    bodyLarge = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    // Secondary text: 12.5sp Regular
    bodyMedium = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
    ),
    // Quick action labels: 12sp Medium
    labelMedium = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
    // Bottom nav labels: 11sp Medium
    labelSmall = TextStyle(
        fontFamily = InterFontFamily,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
    ),
)

fun SakutaPalette.toMaterialColorScheme() = if (isDark) {
    darkColorScheme(
        primary = primaryAccent,
        onPrimary = onPrimaryAccent,
        primaryContainer = secondarySurface,
        onPrimaryContainer = primaryText,
        secondary = secondaryText,
        onSecondary = onPrimaryAccent,
        secondaryContainer = primaryAccent,
        onSecondaryContainer = onPrimaryAccent,
        background = background,
        onBackground = primaryText,
        surface = background,
        onSurface = primaryText,
        surfaceContainer = surface,
        surfaceContainerHigh = secondarySurface,
        surfaceVariant = secondarySurface,
        onSurfaceVariant = secondaryText,
        outline = border,
        error = primaryText,
        onError = onPrimaryAccent,
    )
} else {
    lightColorScheme(
        primary = primaryAccent,
        onPrimary = onPrimaryAccent,
        primaryContainer = secondarySurface,
        onPrimaryContainer = primaryText,
        secondary = secondaryText,
        onSecondary = onPrimaryAccent,
        secondaryContainer = primaryAccent,
        onSecondaryContainer = onPrimaryAccent,
        background = background,
        onBackground = primaryText,
        surface = background,
        onSurface = primaryText,
        surfaceContainer = surface,
        surfaceContainerHigh = secondarySurface,
        surfaceVariant = secondarySurface,
        onSurfaceVariant = secondaryText,
        outline = border,
        error = primaryText,
        onError = onPrimaryAccent,
    )
}

fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")
