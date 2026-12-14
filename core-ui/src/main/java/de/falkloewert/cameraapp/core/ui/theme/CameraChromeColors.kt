package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Viewfinder and camera-chrome color tokens measured from the Pixel reference specification
 * (`docs/DESIGN-SYSTEM.md` §2.1).
 *
 * All values are fixed for the always-dark camera surface (no DayNight, no DynamicColors).
 */
@Immutable
data class CameraChromeColors(
    val cameraChromeBackground: Color = Color(0xFF000000),
    val overlayContainer: Color = Color(0xB81F1F1F),
    val shutterRowScrim: Color = Color(0x99000000),
    val shutterContrastStroke: Color = Color(0x33FFFFFF),
    val cameraAccent: Color = Color(0xFFFFFFFF),
    val cameraOnAccent: Color = Color(0xFF000000),
    val primaryGlyph: Color = Color(0xFFFFFFFF),
    val videoAccent: Color = Color(0xFFE53935),
    val levelerFocusSignal: Color = Color(0xFFFEE75C),
)

val DefaultCameraChromeColors: CameraChromeColors = CameraChromeColors()

val LocalCameraChromeColors = staticCompositionLocalOf { DefaultCameraChromeColors }
