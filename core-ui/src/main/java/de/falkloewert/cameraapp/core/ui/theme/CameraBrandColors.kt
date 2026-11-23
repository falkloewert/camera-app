package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Material 3 dark palette from the sage seed [Seed] (`docs/DESIGN-SYSTEM.md` §2.2, Issue #39).
 *
 * Computed once with the reference implementation `@material/material-color-utilities` 0.4.0:
 * `SchemeTonalSpot(Hct.fromInt(Seed), isDark = true, contrastLevel = 0.0)`, each role read through
 * `MaterialDynamicColors`. The values are constants on purpose: no runtime color generation, no
 * Dynamic Color. To change the seed, recompute with that library and replace the block below.
 */
object CameraBrandColors {
    /** Sage accent of the app icon ring, the seed of the whole scheme. */
    val Seed = Color(0xFFA8DAB5)
    val IconSpecularGlint = Color(0xFFE6F4EA)

    val Primary = Color(0xFF95D5A8)
    val OnPrimary = Color(0xFF00391D)
    val PrimaryContainer = Color(0xFF0F512F)
    val OnPrimaryContainer = Color(0xFFB0F1C3)
    val InversePrimary = Color(0xFF2C6A45)
    val Secondary = Color(0xFFB6CCB9)
    val OnSecondary = Color(0xFF223527)
    val SecondaryContainer = Color(0xFF384B3D)
    val OnSecondaryContainer = Color(0xFFD1E8D4)
    val Tertiary = Color(0xFFA3CDDA)
    val OnTertiary = Color(0xFF023640)
    val TertiaryContainer = Color(0xFF214C57)
    val OnTertiaryContainer = Color(0xFFBEEAF7)
    val Background = Color(0xFF0F1511)
    val OnBackground = Color(0xFFDFE4DD)
    val Surface = Color(0xFF0F1511)
    val OnSurface = Color(0xFFDFE4DD)
    val SurfaceVariant = Color(0xFF414942)
    val OnSurfaceVariant = Color(0xFFC0C9BF)
    val SurfaceTint = Color(0xFF95D5A8)
    val InverseSurface = Color(0xFFDFE4DD)
    val InverseOnSurface = Color(0xFF2C322D)
    val Error = Color(0xFFFFB4AB)
    val OnError = Color(0xFF690005)
    val ErrorContainer = Color(0xFF93000A)
    val OnErrorContainer = Color(0xFFFFDAD6)
    val Outline = Color(0xFF8B938A)
    val OutlineVariant = Color(0xFF414942)
    val Scrim = Color(0xFF000000)
    val SurfaceBright = Color(0xFF353B36)
    val SurfaceDim = Color(0xFF0F1511)
    val SurfaceContainer = Color(0xFF1C211C)
    val SurfaceContainerHigh = Color(0xFF262B27)
    val SurfaceContainerHighest = Color(0xFF313631)
    val SurfaceContainerLow = Color(0xFF181D19)
    val SurfaceContainerLowest = Color(0xFF0A0F0B)
    val PrimaryFixed = Color(0xFFB0F1C3)
    val PrimaryFixedDim = Color(0xFF95D5A8)
    val OnPrimaryFixed = Color(0xFF00210F)
    val OnPrimaryFixedVariant = Color(0xFF0F512F)
    val SecondaryFixed = Color(0xFFD1E8D4)
    val SecondaryFixedDim = Color(0xFFB6CCB9)
    val OnSecondaryFixed = Color(0xFF0C1F13)
    val OnSecondaryFixedVariant = Color(0xFF384B3D)
    val TertiaryFixed = Color(0xFFBEEAF7)
    val TertiaryFixedDim = Color(0xFFA3CDDA)
    val OnTertiaryFixed = Color(0xFF001F26)
    val OnTertiaryFixedVariant = Color(0xFF214C57)
}

/**
 * Fixed dark Material 3 color scheme of the v2 application, every role set explicitly.
 * Dynamic colors and light mode are intentionally disabled (`docs/DESIGN-SYSTEM.md` §1.1).
 */
val CameraBrandDarkColorScheme: ColorScheme = darkColorScheme(
    primary = CameraBrandColors.Primary,
    onPrimary = CameraBrandColors.OnPrimary,
    primaryContainer = CameraBrandColors.PrimaryContainer,
    onPrimaryContainer = CameraBrandColors.OnPrimaryContainer,
    inversePrimary = CameraBrandColors.InversePrimary,
    secondary = CameraBrandColors.Secondary,
    onSecondary = CameraBrandColors.OnSecondary,
    secondaryContainer = CameraBrandColors.SecondaryContainer,
    onSecondaryContainer = CameraBrandColors.OnSecondaryContainer,
    tertiary = CameraBrandColors.Tertiary,
    onTertiary = CameraBrandColors.OnTertiary,
    tertiaryContainer = CameraBrandColors.TertiaryContainer,
    onTertiaryContainer = CameraBrandColors.OnTertiaryContainer,
    background = CameraBrandColors.Background,
    onBackground = CameraBrandColors.OnBackground,
    surface = CameraBrandColors.Surface,
    onSurface = CameraBrandColors.OnSurface,
    surfaceVariant = CameraBrandColors.SurfaceVariant,
    onSurfaceVariant = CameraBrandColors.OnSurfaceVariant,
    surfaceTint = CameraBrandColors.SurfaceTint,
    inverseSurface = CameraBrandColors.InverseSurface,
    inverseOnSurface = CameraBrandColors.InverseOnSurface,
    error = CameraBrandColors.Error,
    onError = CameraBrandColors.OnError,
    errorContainer = CameraBrandColors.ErrorContainer,
    onErrorContainer = CameraBrandColors.OnErrorContainer,
    outline = CameraBrandColors.Outline,
    outlineVariant = CameraBrandColors.OutlineVariant,
    scrim = CameraBrandColors.Scrim,
    surfaceBright = CameraBrandColors.SurfaceBright,
    surfaceDim = CameraBrandColors.SurfaceDim,
    surfaceContainer = CameraBrandColors.SurfaceContainer,
    surfaceContainerHigh = CameraBrandColors.SurfaceContainerHigh,
    surfaceContainerHighest = CameraBrandColors.SurfaceContainerHighest,
    surfaceContainerLow = CameraBrandColors.SurfaceContainerLow,
    surfaceContainerLowest = CameraBrandColors.SurfaceContainerLowest,
    primaryFixed = CameraBrandColors.PrimaryFixed,
    primaryFixedDim = CameraBrandColors.PrimaryFixedDim,
    onPrimaryFixed = CameraBrandColors.OnPrimaryFixed,
    onPrimaryFixedVariant = CameraBrandColors.OnPrimaryFixedVariant,
    secondaryFixed = CameraBrandColors.SecondaryFixed,
    secondaryFixedDim = CameraBrandColors.SecondaryFixedDim,
    onSecondaryFixed = CameraBrandColors.OnSecondaryFixed,
    onSecondaryFixedVariant = CameraBrandColors.OnSecondaryFixedVariant,
    tertiaryFixed = CameraBrandColors.TertiaryFixed,
    tertiaryFixedDim = CameraBrandColors.TertiaryFixedDim,
    onTertiaryFixed = CameraBrandColors.OnTertiaryFixed,
    onTertiaryFixedVariant = CameraBrandColors.OnTertiaryFixedVariant,
)
