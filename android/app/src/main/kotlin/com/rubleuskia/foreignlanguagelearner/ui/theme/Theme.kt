package com.rubleuskia.foreignlanguagelearner.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily

internal val DarkColors = darkColorScheme(
    primary = EditorialColors.DarkAccent,
    onPrimary = EditorialColors.DarkBackground,
    primaryContainer = EditorialColors.DarkSurfaceRaised,
    onPrimaryContainer = EditorialColors.DarkAccent,
    secondary = EditorialColors.DarkSecondaryText,
    onSecondary = EditorialColors.DarkBackground,
    secondaryContainer = EditorialColors.DarkSurfaceRaised,
    onSecondaryContainer = EditorialColors.DarkText,
    background = EditorialColors.DarkBackground,
    onBackground = EditorialColors.DarkText,
    surface = EditorialColors.DarkSurface,
    onSurface = EditorialColors.DarkText,
    surfaceVariant = EditorialColors.DarkSurfaceRaised,
    onSurfaceVariant = EditorialColors.DarkSecondaryText,
    surfaceContainer = EditorialColors.DarkSurface,
    surfaceContainerLow = EditorialColors.DarkBackground,
    surfaceContainerHigh = EditorialColors.DarkSurfaceRaised,
    inverseSurface = EditorialColors.LightSurfaceRaised,
    inverseOnSurface = EditorialColors.LightText,
    inversePrimary = EditorialColors.LightAccent,
    outline = EditorialColors.DarkOutline,
    outlineVariant = EditorialColors.DarkSurfaceRaised,
)

internal val LightColors = lightColorScheme(
    primary = EditorialColors.LightAccent,
    onPrimary = EditorialColors.LightSurface,
    primaryContainer = EditorialColors.LightSurfaceRaised,
    onPrimaryContainer = EditorialColors.LightAccent,
    secondary = EditorialColors.LightSecondaryText,
    onSecondary = EditorialColors.LightSurface,
    secondaryContainer = EditorialColors.LightSurfaceRaised,
    onSecondaryContainer = EditorialColors.LightText,
    background = EditorialColors.LightBackground,
    onBackground = EditorialColors.LightText,
    surface = EditorialColors.LightSurface,
    onSurface = EditorialColors.LightText,
    surfaceVariant = EditorialColors.LightSurfaceRaised,
    onSurfaceVariant = EditorialColors.LightSecondaryText,
    surfaceContainer = EditorialColors.LightSurface,
    surfaceContainerLow = EditorialColors.LightBackground,
    surfaceContainerHigh = EditorialColors.LightSurfaceRaised,
    inverseSurface = EditorialColors.DarkSurfaceRaised,
    inverseOnSurface = EditorialColors.DarkText,
    inversePrimary = EditorialColors.DarkAccent,
    outline = EditorialColors.LightOutline,
    outlineVariant = EditorialColors.LightSurfaceRaised,
)

/** Serif headings and titles, as in the iOS app; body text keeps the default sans-serif until the reader arrives. */
private val EditorialTypography: Typography = Typography().let { base ->
    base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = FontFamily.Serif),
        displayMedium = base.displayMedium.copy(fontFamily = FontFamily.Serif),
        displaySmall = base.displaySmall.copy(fontFamily = FontFamily.Serif),
        headlineLarge = base.headlineLarge.copy(fontFamily = FontFamily.Serif),
        headlineMedium = base.headlineMedium.copy(fontFamily = FontFamily.Serif),
        headlineSmall = base.headlineSmall.copy(fontFamily = FontFamily.Serif),
        titleLarge = base.titleLarge.copy(fontFamily = FontFamily.Serif),
        titleMedium = base.titleMedium.copy(fontFamily = FontFamily.Serif),
        titleSmall = base.titleSmall.copy(fontFamily = FontFamily.Serif),
    )
}

@Composable
fun ForeignLanguageLearnerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = EditorialTypography,
        content = content,
    )
}
