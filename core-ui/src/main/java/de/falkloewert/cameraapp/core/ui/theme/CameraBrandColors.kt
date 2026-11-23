package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Material 3 sage-on-dark brand palette (`docs/DESIGN-SYSTEM.md` §2.2 & §4 / Issue #16).
 * Used across non-viewfinder screens (Filmchen, full settings, editors) and app branding.
 */
object CameraBrandColors {
    val Primary = Color(0xFFA8DAB5)
    val OnPrimary = Color(0xFF0E2917)
    val PrimaryContainer = Color(0xFF20382A)
    val OnPrimaryContainer = Color(0xFFCBE9D3)
    val Secondary = Color(0xFFB7CCB9)
    val OnSecondary = Color(0xFF223526)
    val Background = Color(0xFF111412)
    val Surface = Color(0xFF181C19)
    val SurfaceVariant = Color(0xFF242A26)
    val OnSurface = Color(0xFFE2E5E2)
    val OnSurfaceVariant = Color(0xFF9AA39C)
    val Outline = Color(0xFF3E4942)
    val Error = Color(0xFFFFB4AB)
    val OnError = Color(0xFF690005)
    val IconSpecularGlint = Color(0xFFE6F4EA)
}

/**
 * Fixed dark Material 3 color scheme for the v2 application.
 * Dynamic colors and light mode are intentionally disabled (`docs/DESIGN-SYSTEM.md` §1.1).
 */
val CameraBrandDarkColorScheme: ColorScheme = darkColorScheme(
    primary = CameraBrandColors.Primary,
    onPrimary = CameraBrandColors.OnPrimary,
    primaryContainer = CameraBrandColors.PrimaryContainer,
    onPrimaryContainer = CameraBrandColors.OnPrimaryContainer,
    secondary = CameraBrandColors.Secondary,
    onSecondary = CameraBrandColors.OnSecondary,
    background = CameraBrandColors.Background,
    onBackground = CameraBrandColors.OnSurface,
    surface = CameraBrandColors.Surface,
    onSurface = CameraBrandColors.OnSurface,
    surfaceVariant = CameraBrandColors.SurfaceVariant,
    onSurfaceVariant = CameraBrandColors.OnSurfaceVariant,
    outline = CameraBrandColors.Outline,
    error = CameraBrandColors.Error,
    onError = CameraBrandColors.OnError,
)
