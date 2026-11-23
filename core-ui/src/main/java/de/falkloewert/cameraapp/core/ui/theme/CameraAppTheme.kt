package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable

/**
 * Always-dark Material 3 theme for the camera application (`docs/DESIGN-SYSTEM.md` §1–§3).
 *
 * Color scheme from the sage seed ([CameraBrandDarkColorScheme]), Roboto Flex type scale
 * ([CameraAppTypography]) and the M3 shape scale ([CameraAppShapes]). Intentionally omits DayNight
 * switching and system DynamicColors so viewfinder chrome and sage brand accents remain consistent
 * across all devices.
 */
@Composable
fun CameraAppTheme(
    chromeColors: CameraChromeColors = DefaultCameraChromeColors,
    textStyles: CameraTextStyles = DefaultCameraTextStyles,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalCameraChromeColors provides chromeColors,
        LocalCameraTextStyles provides textStyles,
    ) {
        MaterialTheme(
            colorScheme = CameraBrandDarkColorScheme,
            typography = CameraAppTypography,
            shapes = CameraAppShapes,
            content = content,
        )
    }
}

/**
 * Convenience accessor for camera-specific design tokens inside [CameraAppTheme].
 */
object CameraAppTheme {
    val chromeColors: CameraChromeColors
        @Composable
        @ReadOnlyComposable
        get() = LocalCameraChromeColors.current

    val textStyles: CameraTextStyles
        @Composable
        @ReadOnlyComposable
        get() = LocalCameraTextStyles.current
}
