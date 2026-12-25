package com.jua.colab.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = NovaViolet,
    onPrimary = OnBrandGradient,
    primaryContainer = NovaVioletContainer,
    onPrimaryContainer = NovaVioletOnContainer,
    secondary = McpCyan,
    onSecondary = OnAquaGradient,
    secondaryContainer = McpCyanContainer,
    onSecondaryContainer = McpCyanText,
    tertiary = ColabAmber,
    onTertiary = Color(0xFF3A2400),
    tertiaryContainer = ColabAmberDark,
    onTertiaryContainer = Color(0xFFFFE7B3),
    background = ObsidianBg,
    onBackground = ObsidianOnSurface,
    surface = ObsidianSurface,
    onSurface = ObsidianOnSurface,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = ObsidianOnSurfaceVariant,
    surfaceContainerLowest = ObsidianSurfaceLowest,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceContainer,
    surfaceContainerHigh = ObsidianSurfaceContainerHigh,
    surfaceContainerHighest = ObsidianSurfaceHigh,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineVariant,
    error = StatusRed,
    onError = Color(0xFF2B0608),
    errorContainer = StatusRedContainer,
    onErrorContainer = Color(0xFFFECACA),
    inverseSurface = ObsidianOnSurface,
    inverseOnSurface = ObsidianBg,
    scrim = Color.Black
)

private val LightColorScheme = lightColorScheme(
    primary = LightVioletPrimary,
    onPrimary = Color.White,
    primaryContainer = LightVioletContainer,
    onPrimaryContainer = LightVioletOnContainer,
    secondary = LightAquaSecondary,
    onSecondary = Color.White,
    secondaryContainer = LightAquaContainer,
    onSecondaryContainer = LightAquaOnContainer,
    tertiary = LightAmberTertiary,
    onTertiary = Color.White,
    tertiaryContainer = LightAmberContainer,
    onTertiaryContainer = LightAmberOnContainer,
    background = LightCanvas,
    onBackground = Color(0xFF171226),
    surface = LightSurface,
    onSurface = Color(0xFF171226),
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFBFAFF),
    surfaceContainer = LightSurfaceContainer,
    surfaceContainerHigh = LightSurfaceContainerHigh,
    surfaceContainerHighest = Color(0xFFDDD7F2),
    outline = LightOutline,
    outlineVariant = Color(0xFFE9E4F7),
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    inverseSurface = Color(0xFF171226),
    inverseOnSurface = Color(0xFFF6F4FD),
    scrim = Color.Black
)

val ColabShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun ColabMcpTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = ColabTypography,
        shapes = ColabShapes,
        content = content
    )
}
