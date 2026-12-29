package com.the1shenov.sakuta.ui.design

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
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
        GlassIntensity.PROMINENT -> if (palette.isDark) 0.20f else 0.85f
        GlassIntensity.MODERATE -> if (palette.isDark) 0.16f else 0.78f
        GlassIntensity.SUBTLE -> if (palette.isDark) 0.12f else 0.65f
        GlassIntensity.MINIMAL -> if (palette.isDark) 0.09f else 0.50f
    }
    val sheenAlpha = when (intensity) {
        GlassIntensity.PROMINENT -> if (palette.isDark) 0.055f else 0.30f
        GlassIntensity.MODERATE -> if (palette.isDark) 0.040f else 0.22f
        GlassIntensity.SUBTLE -> if (palette.isDark) 0.028f else 0.14f
        GlassIntensity.MINIMAL -> 0f
    }
    val elevationDp = when (intensity) {
        GlassIntensity.PROMINENT -> if (palette.isDark) 16.dp else 12.dp
        GlassIntensity.MODERATE -> if (palette.isDark) 12.dp else 8.dp
        GlassIntensity.SUBTLE -> 0.dp
        GlassIntensity.MINIMAL -> 0.dp
    }
    val borderStrokeDp = when (intensity) {
        GlassIntensity.PROMINENT -> 0.95.dp
        GlassIntensity.MODERATE -> 0.85.dp
        GlassIntensity.SUBTLE -> 0.75.dp
        GlassIntensity.MINIMAL -> 0.65.dp
    }

    val shadowModifier = if (elevationDp > 0.dp) {
        Modifier.shadow(
            elevation = elevationDp,
            shape = shape,
            ambientColor = Color.Black.copy(alpha = if (palette.isDark) 0.70f else 0.12f),
            spotColor = Color.Black.copy(alpha = if (palette.isDark) 0.80f else 0.16f),
        )
    } else {
        Modifier
    }

    val directionalBrush = Brush.verticalGradient(
        0f to palette.glassCardTop.copy(alpha = fillColor.alpha),
        1f to fillColor,
    )

    Box(
        modifier = modifier
            .then(shadowModifier)
            .clip(shape)
            .background(directionalBrush)
            .drawWithContent {
                drawContent()
                val radiusPx = cornerRadius.toPx().coerceAtMost(size.minDimension / 2f)
                val strokePx = borderStrokeDp.toPx()

                // 1. Delicate top grazing sheen inside the cold-graphite glass surface.
                if (sheenAlpha > 0f) {
                    val sheenTint = if (palette.isDark) Color(0xFFE6F0FF) else Color.White
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            0f to sheenTint.copy(alpha = sheenAlpha),
                            0.32f to Color.Transparent,
                            1f to palette.glassInnerShadow.copy(alpha = if (palette.isDark) 0.16f else 0.03f),
                        ),
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                    )
                }

                // 2. Thin cold-tinted specular rim (0.65–0.95dp), never overblown pure white.
                val rimTint = if (palette.isDark) Color(0xFFDCE7F8) else Color.White
                val rimTopColor = rimTint.copy(alpha = topHighlightAlpha)
                val rimSideColor = if (palette.isDark) {
                    rimTint.copy(alpha = topHighlightAlpha * 0.42f)
                } else {
                    Color(0xFF151B24).copy(alpha = 0.09f)
                }
                val rimBottomColor = if (palette.isDark) {
                    rimTint.copy(alpha = topHighlightAlpha * 0.22f)
                } else {
                    Color(0xFF151B24).copy(alpha = 0.13f)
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
 * Lightweight cold-graphite glass surface for keypad keys & compact round buttons:
 * - Softer than card glass, zero per-key blur.
 * - Distinct #1C2430 idle fill and #293444 press state in dark mode (adapted for light mode).
 * - Crisp 0.7dp edge + delicate top glint + tactile haptic click respecting system animator scale.
 */
@Composable
fun LiquidGlassKeySurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    enabled: Boolean = true,
    haptic: Boolean = true,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = LocalSakutaPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val animationsEnabled = rememberAnimationsEnabled()
    val hapticFeedback = LocalHapticFeedback.current
    val shape = RoundedCornerShape(cornerRadius)

    val targetFill = if (isPressed && enabled) palette.glassKeyPressed else palette.glassKey
    val bgColor by animateColorAsState(
        targetValue = targetFill,
        animationSpec = if (animationsEnabled) tween(90) else androidx.compose.animation.core.snap(),
        label = "keyFill",
    )
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled && animationsEnabled) 0.965f else 1f,
        animationSpec = SakutaMotion.pressSpring(),
        label = "keyScale",
    )

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bgColor)
            .drawWithContent {
                drawContent()
                val radiusPx = cornerRadius.toPx().coerceAtMost(size.minDimension / 2f)
                val strokePx = 0.75.dp.toPx()
                val rimTint = if (palette.isDark) Color(0xFFDCE7F8) else Color(0xFF151B24)
                val topAlpha = if (palette.isDark) (if (isPressed) 0.22f else 0.13f) else 0.10f
                val bottomAlpha = if (palette.isDark) 0.05f else 0.14f
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0f to rimTint.copy(alpha = topAlpha),
                        1f to rimTint.copy(alpha = bottomAlpha),
                    ),
                    topLeft = Offset(strokePx / 2f, strokePx / 2f),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    cornerRadius = CornerRadius(
                        (radiusPx - strokePx / 2f).coerceAtLeast(0f),
                        (radiusPx - strokePx / 2f).coerceAtLeast(0f),
                    ),
                    style = Stroke(width = strokePx),
                )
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
            ),
        contentAlignment = contentAlignment,
        content = content,
    )
}

/**
 * Tactile iOS press scale supporting mutually exclusive short click and long press
 * (via Compose `combinedClickable`, so both gestures can never fire together).
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.pressScaleCombinedClickable(
    enabled: Boolean = true,
    haptic: Boolean = true,
    scaleOnPress: Float = SakutaMotion.PRESS_SCALE,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val animationsEnabled = rememberAnimationsEnabled()
    val hapticFeedback = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled && animationsEnabled) scaleOnPress else 1f,
        animationSpec = SakutaMotion.pressSpring(),
        label = "combinedPressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .combinedClickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            onClick = {
                if (haptic) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
            onLongClick = {
                if (haptic) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                onLongClick()
            },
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
