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
    val glassCard: Color,
    val glassCardTop: Color,
    val glassKey: Color,
    val glassKeyPressed: Color,
    val glassSpecularTop: Color,
    val glassSpecularEdge: Color,
    val glassInnerShadow: Color,
    val divider: Color,
)

// Opt-in surfaces for Home, the operation editor and bottom navigation.
internal object Graphite {
    val cardTop = Color(0xFF181E25)
    val cardBottom = Color(0xFF101419)
    val keyTop = Color(0xFF202731)
    val keyBottom = Color(0xFF171D24)
    val pressed = Color(0xFF343C46)
    val glint = Color(0xFFE0F0FF)
}

val DarkSakutaPalette = SakutaPalette(
    isDark = true,
    background = Color(0xFF000000),
    surface = Color(0xFF151B24),
    secondarySurface = Color(0xFF1C2430),
    primaryText = Color(0xFFFFFFFF),
    secondaryText = Color(0xFFBCC4CF),
    tertiaryText = Color(0xFF8B95A3),
    border = Color(0xFF283242),
    primaryAccent = Color(0xFFFFFFFF),
    onPrimaryAccent = Color(0xFF000000),
    balanceCard = Color(0xFFFFFFFF),
    balanceCardText = Color(0xFF000000),
    balanceCardMuted = Color(0xFF56606E),
    balanceCardChipBg = Color(0xFFEDF1F5),
    glassFillProminent = Color(0xE8141A23),
    glassFillModerate = Color(0xEB151B24),
    glassFillSubtle = Color(0xE0151B24),
    glassFillMinimal = Color(0xCC1A222E),
    glassCard = Color(0xFF151B24),
    glassCardTop = Color(0xFF1B2330),
    glassKey = Color(0xFF1C2430),
    glassKeyPressed = Color(0xFF293444),
    glassSpecularTop = Color(0x28E2ECFF),
    glassSpecularEdge = Color(0x1AC8D6EB),
    glassInnerShadow = Color(0x52000000),
    divider = Color(0xFF232C3A),
)

val LightSakutaPalette = SakutaPalette(
    isDark = false,
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFF3F6FA),
    secondarySurface = Color(0xFFE9EEF5),
    primaryText = Color(0xFF0B0E14),
    secondaryText = Color(0xFF4B5563),
    tertiaryText = Color(0xFF6B7280),
    border = Color(0xFFD5DDE8),
    primaryAccent = Color(0xFF0B0E14),
    onPrimaryAccent = Color(0xFFFFFFFF),
    balanceCard = Color(0xFF0B0E14),
    balanceCardText = Color(0xFFFFFFFF),
    balanceCardMuted = Color(0xFFBCC4CF),
    balanceCardChipBg = Color(0xFF1C2430),
    glassFillProminent = Color(0xF0F1F4F9),
    glassFillModerate = Color(0xF2F3F6FA),
    glassFillSubtle = Color(0xE8F3F6FA),
    glassFillMinimal = Color(0xDCEAF0F7),
    glassCard = Color(0xFFF3F6FA),
    glassCardTop = Color(0xFFFAFCFF),
    glassKey = Color(0xFFE9EEF5),
    glassKeyPressed = Color(0xFFD7E0EC),
    glassSpecularTop = Color(0xCCFFFFFF),
    glassSpecularEdge = Color(0x24151B24),
    glassInnerShadow = Color(0x100B0E14),
    divider = Color(0xFFDDE4EE),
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
