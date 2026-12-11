package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.data.model.AppThemeMode
import com.example.data.model.ColorMixLevel

private val DreamChaserDarkScheme = darkColorScheme(
    primary = DreamDarkPrimary,
    onPrimary = DreamDarkOnPrimary,
    primaryContainer = DreamDarkPrimaryContainer,
    onPrimaryContainer = DreamDarkOnPrimaryContainer,
    secondary = DreamDarkSecondary,
    onSecondary = DreamDarkOnSecondary,
    secondaryContainer = DreamDarkSecondaryContainer,
    onSecondaryContainer = DreamDarkOnSecondaryContainer,
    tertiary = DreamDarkTertiary,
    onTertiary = DreamDarkOnTertiary,
    tertiaryContainer = DreamDarkTertiaryContainer,
    onTertiaryContainer = DreamDarkOnTertiaryContainer,
    error = DreamDarkError,
    onError = DreamDarkOnError,
    errorContainer = DreamDarkErrorContainer,
    onErrorContainer = DreamDarkOnErrorContainer,
    background = DreamDarkCanvas,
    onBackground = DreamDarkInk,
    surface = DreamDarkSurface,
    onSurface = DreamDarkInk,
    surfaceVariant = DreamDarkContainer,
    onSurfaceVariant = DreamDarkInkMuted,
    surfaceContainerLowest = DreamDarkCanvas,
    surfaceContainerLow = DreamDarkSurface,
    surfaceContainer = DreamDarkContainer,
    surfaceContainerHigh = DreamDarkContainerHigh,
    surfaceContainerHighest = DreamDarkContainerHighest,
    outline = DreamDarkOutline,
    outlineVariant = DreamDarkOutlineSubtle
)

private val DreamChaserLightScheme = lightColorScheme(
    primary = DreamLightPrimary,
    onPrimary = DreamLightOnPrimary,
    primaryContainer = DreamLightPrimaryContainer,
    onPrimaryContainer = DreamLightOnPrimaryContainer,
    secondary = DreamLightSecondary,
    onSecondary = DreamLightOnSecondary,
    secondaryContainer = DreamLightSecondaryContainer,
    onSecondaryContainer = DreamLightOnSecondaryContainer,
    tertiary = DreamLightTertiary,
    onTertiary = DreamLightOnTertiary,
    tertiaryContainer = DreamLightTertiaryContainer,
    onTertiaryContainer = DreamLightOnTertiaryContainer,
    error = DreamLightError,
    onError = DreamLightOnError,
    errorContainer = DreamLightErrorContainer,
    onErrorContainer = DreamLightOnErrorContainer,
    background = DreamLightCanvas,
    onBackground = DreamLightInk,
    surface = DreamLightSurface,
    onSurface = DreamLightInk,
    surfaceVariant = DreamLightContainer,
    onSurfaceVariant = DreamLightInkMuted,
    surfaceContainerLowest = DreamLightCanvas,
    surfaceContainerLow = DreamLightSurface,
    surfaceContainer = DreamLightContainer,
    surfaceContainerHigh = DreamLightContainerHigh,
    surfaceContainerHighest = DreamLightContainerHighest,
    outline = DreamLightOutline,
    outlineVariant = DreamLightOutlineSubtle
)

private val StreamBridgeShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun resolveIsDarkTheme(themeMode: AppThemeMode): Boolean {
    return when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.SOFT_LIGHT -> false
        AppThemeMode.CALM_DARK -> true
    }
}

/**
 * Perceptually mixes Dream Chaser's warm rose-plum palette with Android 12+ Material You
 * dynamic wallpaper colors, keeping mint-emerald live telemetry (`tertiary`) legible.
 */
private fun blendWithMaterialYou(
    base: ColorScheme,
    dynamic: ColorScheme,
    weight: Float
): ColorScheme {
    val w = weight.coerceIn(0f, 1f)
    if (w <= 0.01f) return base
    val surfaceMix = (w * 0.85f).coerceIn(0f, 0.78f)
    val accentMix = (w * 0.72f).coerceIn(0f, 0.72f)
    val telemetryMix = (w * 0.16f).coerceIn(0f, 0.16f) // Keep mint-green live stats unmistakable

    return base.copy(
        primary = lerp(base.primary, dynamic.primary, accentMix),
        onPrimary = lerp(base.onPrimary, dynamic.onPrimary, accentMix),
        primaryContainer = lerp(base.primaryContainer, dynamic.primaryContainer, accentMix),
        onPrimaryContainer = lerp(base.onPrimaryContainer, dynamic.onPrimaryContainer, accentMix),
        secondary = lerp(base.secondary, dynamic.secondary, accentMix * 0.75f),
        onSecondary = lerp(base.onSecondary, dynamic.onSecondary, accentMix * 0.75f),
        secondaryContainer = lerp(base.secondaryContainer, dynamic.secondaryContainer, accentMix * 0.75f),
        onSecondaryContainer = lerp(base.onSecondaryContainer, dynamic.onSecondaryContainer, accentMix * 0.75f),
        tertiary = lerp(base.tertiary, dynamic.tertiary, telemetryMix),
        onTertiary = lerp(base.onTertiary, dynamic.onTertiary, telemetryMix),
        tertiaryContainer = lerp(base.tertiaryContainer, dynamic.tertiaryContainer, telemetryMix),
        onTertiaryContainer = lerp(base.onTertiaryContainer, dynamic.onTertiaryContainer, telemetryMix),
        background = lerp(base.background, dynamic.background, surfaceMix),
        onBackground = lerp(base.onBackground, dynamic.onBackground, surfaceMix),
        surface = lerp(base.surface, dynamic.surface, surfaceMix),
        onSurface = lerp(base.onSurface, dynamic.onSurface, surfaceMix),
        surfaceVariant = lerp(base.surfaceVariant, dynamic.surfaceVariant, surfaceMix),
        onSurfaceVariant = lerp(base.onSurfaceVariant, dynamic.onSurfaceVariant, surfaceMix),
        surfaceContainerLowest = lerp(base.surfaceContainerLowest, dynamic.surfaceContainerLowest, surfaceMix),
        surfaceContainerLow = lerp(base.surfaceContainerLow, dynamic.surfaceContainerLow, surfaceMix),
        surfaceContainer = lerp(base.surfaceContainer, dynamic.surfaceContainer, surfaceMix),
        surfaceContainerHigh = lerp(base.surfaceContainerHigh, dynamic.surfaceContainerHigh, surfaceMix),
        surfaceContainerHighest = lerp(base.surfaceContainerHighest, dynamic.surfaceContainerHighest, surfaceMix),
        outline = lerp(base.outline, dynamic.outline, surfaceMix),
        outlineVariant = lerp(base.outlineVariant, dynamic.outlineVariant, surfaceMix)
    )
}

@Composable
fun StreamBridgeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    useMaterialYou: Boolean = true,
    colorMixLevel: ColorMixLevel = ColorMixLevel.BALANCED,
    content: @Composable () -> Unit
) {
    val baseScheme = if (darkTheme) DreamChaserDarkScheme else DreamChaserLightScheme
    val colorScheme = if (
        useMaterialYou &&
        colorMixLevel.dynamicWeight > 0f &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    ) {
        val context = LocalContext.current
        val dynamicScheme = if (darkTheme) {
            dynamicDarkColorScheme(context)
        } else {
            dynamicLightColorScheme(context)
        }
        blendWithMaterialYou(
            base = baseScheme,
            dynamic = dynamicScheme,
            weight = colorMixLevel.dynamicWeight
        )
    } else {
        baseScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = StreamBridgeTypography,
        shapes = StreamBridgeShapes,
        content = content
    )
}
