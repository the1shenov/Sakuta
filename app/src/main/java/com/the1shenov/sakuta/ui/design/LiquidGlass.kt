package com.the1shenov.sakuta.ui.design

import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class GlassIntensity {
    /** Filters, compact pills, toggles. */
    MINIMAL,
    /** Standard cards on AMOLED black / white canvas. */
    SUBTLE,
    /** Bottom sheets & menus. */
    MODERATE,
    /** Floating bottom navigation capsule. */
    PROMINENT,
}

/**
 * Checks Android's global animator duration scale so reduced-motion users aren't forced into animations.
 */
@Composable
fun rememberAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }.getOrDefault(true)
    }
}

/**
 * Native Jetpack Compose iOS Liquid Glass surface:
 * - Translucent neutral monochrome base (never blurs child text).
 * - Specular top/side grazing light rim hugging the continuous rounded corners.
 * - Soft top mist reflection + subtle bottom inner shadow for glass depth.
 * - Soft outer shadow for floating elevation where appropriate.
 * - High-performance hardware-friendly drawWithContent fallback across all API levels (26–36).
 */
@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = SakutaRadii.card,
    intensity: GlassIntensity = GlassIntensity.SUBTLE,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val shape = RoundedCornerShape(cornerRadius)

    val fillColor = when (intensity) {
        GlassIntensity.PROMINENT -> palette.glassFillProminent
        GlassIntensity.MODERATE -> palette.glassFillModerate
        GlassIntensity.SUBTLE -> palette.glassFillSubtle
        GlassIntensity.MINIMAL -> palette.glassFillMinimal
    }
    val topHighlightAlpha = when (intensity) {
        GlassIntensity.PROMINENT -> if (palette.isDark) 0.28f else 0.90f
        GlassIntensity.MODERATE -> if (palette.isDark) 0.22f else 0.80f
        GlassIntensity.SUBTLE -> if (palette.isDark) 0.14f else 0.65f
        GlassIntensity.MINIMAL -> if (palette.isDark) 0.10f else 0.50f
    }
    val sheenAlpha = when (intensity) {
        GlassIntensity.PROMINENT -> if (palette.isDark) 0.08f else 0.35f
        GlassIntensity.MODERATE -> if (palette.isDark) 0.05f else 0.25f
        GlassIntensity.SUBTLE -> if (palette.isDark) 0.03f else 0.16f
        GlassIntensity.MINIMAL -> 0f
    }
    val elevationDp = when (intensity) {
        GlassIntensity.PROMINENT -> if (palette.isDark) 18.dp else 14.dp
        GlassIntensity.MODERATE -> if (palette.isDark) 14.dp else 10.dp
        GlassIntensity.SUBTLE -> 0.dp
        GlassIntensity.MINIMAL -> 0.dp
    }
    val borderStrokeDp = when (intensity) {
        GlassIntensity.PROMINENT -> 1.15.dp
        GlassIntensity.MODERATE -> 1.05.dp
        GlassIntensity.SUBTLE -> 0.85.dp
        GlassIntensity.MINIMAL -> 0.75.dp
    }

    val shadowModifier = if (elevationDp > 0.dp) {
        Modifier.shadow(
            elevation = elevationDp,
            shape = shape,
            ambientColor = Color.Black.copy(alpha = if (palette.isDark) 0.75f else 0.14f),
            spotColor = Color.Black.copy(alpha = if (palette.isDark) 0.85f else 0.18f),
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(shadowModifier)
            .clip(shape)
            .background(fillColor)
            .drawWithContent {
                drawContent()
                val radiusPx = cornerRadius.toPx().coerceAtMost(size.minDimension / 2f)
                val strokePx = borderStrokeDp.toPx()

                // 1. Subtle top grazing light mist inside the glass surface.
                if (sheenAlpha > 0f) {
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            0f to Color.White.copy(alpha = sheenAlpha),
                            0.36f to Color.Transparent,
                            1f to palette.glassInnerShadow.copy(alpha = if (palette.isDark) 0.20f else 0.04f),
                        ),
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                    )
                }

                // 2. Crisp specular rim light wrapping top & side curves.
                val rimTopColor = if (palette.isDark) {
                    Color.White.copy(alpha = topHighlightAlpha)
                } else {
                    Color.White.copy(alpha = topHighlightAlpha)
                }
                val rimSideColor = if (palette.isDark) {
                    Color.White.copy(alpha = topHighlightAlpha * 0.36f)
                } else {
                    Color.Black.copy(alpha = 0.10f)
                }
                val rimBottomColor = if (palette.isDark) {
                    Color.White.copy(alpha = topHighlightAlpha * 0.18f)
                } else {
                    Color.Black.copy(alpha = 0.14f)
                }

                drawRoundRect(
                    brush = Brush.linearGradient(
                        0.0f to rimTopColor,
                        0.32f to rimSideColor,
                        0.72f to rimBottomColor,
                        1.0f to rimSideColor,
                        start = Offset(0f, 0f),
                        end = Offset(size.width * 0.35f, size.height),
                    ),
                    topLeft = Offset(strokePx / 2f, strokePx / 2f),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    cornerRadius = CornerRadius(
                        (radiusPx - strokePx / 2f).coerceAtLeast(0f),
                        (radiusPx - strokePx / 2f).coerceAtLeast(0f),
                    ),
                    style = Stroke(width = strokePx),
                )
            },
        content = content,
    )
}

/**
 * Tactile iOS press scale (0.97x) + gentle haptic click respecting system animator settings.
 */
fun Modifier.pressScaleClickable(
    enabled: Boolean = true,
    haptic: Boolean = true,
    scaleOnPress: Float = SakutaMotion.PRESS_SCALE,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val animationsEnabled = rememberAnimationsEnabled()
    val hapticFeedback = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled && animationsEnabled) scaleOnPress else 1f,
        animationSpec = SakutaMotion.pressSpring(),
        label = "pressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            onClick = {
                if (haptic) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
        )
}
