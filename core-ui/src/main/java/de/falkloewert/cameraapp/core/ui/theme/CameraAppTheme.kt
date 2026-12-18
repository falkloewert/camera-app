package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/**
 * Always-dark Material 3 theme for the camera application (`docs/DESIGN-SYSTEM.md` §1–§3).
 *
 * Neutral black-and-white color scheme ([CameraBrandDarkColorScheme]), Roboto Flex type scale
 * ([CameraAppTypography]) and the M3 shape scale ([CameraAppShapes]). Intentionally omits DayNight
 * switching and system DynamicColors so viewfinder chrome and accents remain consistent across all
 * devices.
 */
@Composable
fun CameraAppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CameraBrandDarkColorScheme,
        typography = CameraAppTypography,
        shapes = CameraAppShapes,
        content = content,
    )
}
