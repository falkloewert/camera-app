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
val CameraBrandDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF1B1B1B),
    primaryContainer = Color(0xFFD4D4D4),
    onPrimaryContainer = Color(0xFF000000),
    inversePrimary = Color(0xFF5E5E5E),
    secondary = Color(0xFFC6C6C6),
    onSecondary = Color(0xFF1B1B1B),
    secondaryContainer = Color(0xFF474747),
    onSecondaryContainer = Color(0xFFE2E2E2),
    tertiary = Color(0xFFE2E2E2),
    onTertiary = Color(0xFF1B1B1B),
    tertiaryContainer = Color(0xFF919191),
    onTertiaryContainer = Color(0xFF000000),
    background = Color(0xFF131313),
    onBackground = Color(0xFFE2E2E2),
    surface = Color(0xFF131313),
    onSurface = Color(0xFFE2E2E2),
    surfaceVariant = Color(0xFF474747),
    onSurfaceVariant = Color(0xFFC6C6C6),
    surfaceTint = Color(0xFFC6C6C6),
    inverseSurface = Color(0xFFE2E2E2),
    inverseOnSurface = Color(0xFF303030),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF919191),
    outlineVariant = Color(0xFF474747),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF393939),
    surfaceDim = Color(0xFF131313),
    surfaceContainer = Color(0xFF1F1F1F),
    surfaceContainerHigh = Color(0xFF2A2A2A),
    surfaceContainerHighest = Color(0xFF353535),
    surfaceContainerLow = Color(0xFF1B1B1B),
    surfaceContainerLowest = Color(0xFF0E0E0E),
    primaryFixed = Color(0xFF5E5E5E),
    primaryFixedDim = Color(0xFF474747),
    onPrimaryFixed = Color(0xFFFFFFFF),
    onPrimaryFixedVariant = Color(0xFFE2E2E2),
    secondaryFixed = Color(0xFFC6C6C6),
    secondaryFixedDim = Color(0xFFABABAB),
    onSecondaryFixed = Color(0xFF1B1B1B),
    onSecondaryFixedVariant = Color(0xFF3B3B3B),
    tertiaryFixed = Color(0xFF5E5E5E),
    tertiaryFixedDim = Color(0xFF474747),
    onTertiaryFixed = Color(0xFFFFFFFF),
    onTertiaryFixedVariant = Color(0xFFE2E2E2),
)
