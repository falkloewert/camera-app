package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Neutral black-and-white Material 3 dark palette (`docs/DESIGN-SYSTEM.md` §2.2, Issue #16).
 *
 * Computed once with the reference implementation `@material/material-color-utilities` 0.4.0:
 * `SchemeMonochrome(Hct.fromInt(0xFF000000), isDark = true, contrastLevel = 0.0)`, each role read
 * through `MaterialDynamicColors`. The values are constants on purpose: no runtime color generation,
 * no Dynamic Color. A later brand color replaces this block with e.g. `SchemeTonalSpot(seed)`.
 */
object CameraBrandColors {
    val Primary = Color(0xFFFFFFFF)
    val OnPrimary = Color(0xFF1B1B1B)
    val PrimaryContainer = Color(0xFFD4D4D4)
    val OnPrimaryContainer = Color(0xFF000000)
    val InversePrimary = Color(0xFF5E5E5E)
    val Secondary = Color(0xFFC6C6C6)
    val OnSecondary = Color(0xFF1B1B1B)
    val SecondaryContainer = Color(0xFF474747)
    val OnSecondaryContainer = Color(0xFFE2E2E2)
    val Tertiary = Color(0xFFE2E2E2)
    val OnTertiary = Color(0xFF1B1B1B)
    val TertiaryContainer = Color(0xFF919191)
    val OnTertiaryContainer = Color(0xFF000000)
    val Background = Color(0xFF131313)
    val OnBackground = Color(0xFFE2E2E2)
    val Surface = Color(0xFF131313)
    val OnSurface = Color(0xFFE2E2E2)
    val SurfaceVariant = Color(0xFF474747)
    val OnSurfaceVariant = Color(0xFFC6C6C6)
    val SurfaceTint = Color(0xFFC6C6C6)
    val InverseSurface = Color(0xFFE2E2E2)
    val InverseOnSurface = Color(0xFF303030)
    val Error = Color(0xFFFFB4AB)
    val OnError = Color(0xFF690005)
    val ErrorContainer = Color(0xFF93000A)
    val OnErrorContainer = Color(0xFFFFDAD6)
    val Outline = Color(0xFF919191)
    val OutlineVariant = Color(0xFF474747)
    val Scrim = Color(0xFF000000)
    val SurfaceBright = Color(0xFF393939)
    val SurfaceDim = Color(0xFF131313)
    val SurfaceContainer = Color(0xFF1F1F1F)
    val SurfaceContainerHigh = Color(0xFF2A2A2A)
    val SurfaceContainerHighest = Color(0xFF353535)
    val SurfaceContainerLow = Color(0xFF1B1B1B)
    val SurfaceContainerLowest = Color(0xFF0E0E0E)
    val PrimaryFixed = Color(0xFF5E5E5E)
    val PrimaryFixedDim = Color(0xFF474747)
    val OnPrimaryFixed = Color(0xFFFFFFFF)
    val OnPrimaryFixedVariant = Color(0xFFE2E2E2)
    val SecondaryFixed = Color(0xFFC6C6C6)
    val SecondaryFixedDim = Color(0xFFABABAB)
    val OnSecondaryFixed = Color(0xFF1B1B1B)
    val OnSecondaryFixedVariant = Color(0xFF3B3B3B)
    val TertiaryFixed = Color(0xFF5E5E5E)
    val TertiaryFixedDim = Color(0xFF474747)
    val OnTertiaryFixed = Color(0xFFFFFFFF)
    val OnTertiaryFixedVariant = Color(0xFFE2E2E2)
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
