package com.the1shenov.sakuta.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.the1shenov.sakuta.data.ThemeMode
import com.the1shenov.sakuta.ui.design.DarkSakutaPalette
import com.the1shenov.sakuta.ui.design.LightSakutaPalette
import com.the1shenov.sakuta.ui.design.LocalSakutaPalette
import com.the1shenov.sakuta.ui.design.SakutaShapes
import com.the1shenov.sakuta.ui.design.SakutaTypography
import com.the1shenov.sakuta.ui.design.toMaterialColorScheme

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
    val palette = if (isDark) DarkSakutaPalette else LightSakutaPalette
    CompositionLocalProvider(LocalSakutaPalette provides palette) {
        MaterialTheme(
            colorScheme = palette.toMaterialColorScheme(),
            typography = SakutaTypography,
            shapes = SakutaShapes,
            content = content,
        )
    }
}
