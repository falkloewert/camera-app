package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Viewfinder and camera-chrome color tokens measured from the Pixel reference specification
 * (`docs/DESIGN-SYSTEM.md` §2.1).
 *
 * All values are fixed for the always-dark camera surface (no DayNight, no DynamicColors).
 */
object CameraChromeColors {
    val cameraChromeBackground = Color(0xFF000000)
    val overlayContainer = Color(0xB81F1F1F)
    val shutterRowScrim = Color(0x99000000)
    val shutterContrastStroke = Color(0x33FFFFFF)
    val cameraAccent = Color(0xFFFFFFFF)
    val cameraOnAccent = Color(0xFF000000)
    val primaryGlyph = Color(0xFFFFFFFF)
    val videoAccent = Color(0xFFE53935)
    val levelerFocusSignal = Color(0xFFFEE75C)
}
