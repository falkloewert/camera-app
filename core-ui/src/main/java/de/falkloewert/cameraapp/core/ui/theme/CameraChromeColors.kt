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
    val overlayContainer: Color = Color(0xA6141414),
    val shutterRowScrim: Color = Color(0x99000000),
    val shutterContrastStroke: Color = Color(0x33FFFFFF),
    val cameraAccent: Color = Color(0xFFFFFFFF),
    val cameraOnAccent: Color = Color(0xFF000000),
    val primaryGlyph: Color = Color(0xFFFFFFFF),
    val secondaryGlyph: Color = Color(0xFFC4C7C5),
    val modeBarInactive: Color = Color(0xFF8E918F),
    val modeBarInactiveScrim: Color = Color(0xA6000000),
    val modeBarInactiveOnScrim: Color = Color(0xFFE2E5E2),
    val videoAccent: Color = Color(0xFFE53935),
    val levelerFocusSignal: Color = Color(0xFFFEE75C),
    val gridLine: Color = Color(0x40FFFFFF),
    val dockControlFill: Color = Color(0xFF333333),
    val sheetPanel: Color = Color(0xEB000000),
    val sheetButtonInactive: Color = Color(0xFF1F1F1F),
    val sheetButtonInactiveGlyph: Color = Color(0xFFE2E2E2),
    val sheetTabActive: Color = Color(0xFFFFFFFF),
    val sheetTabOnActive: Color = Color(0xFF1B1B1B),
    val sheetTabInactive: Color = Color(0xFF2A2A2A),
    val sheetTabOnInactive: Color = Color(0xFFE2E2E2),
    val sheetHandleOutline: Color = Color(0xFF919191),
    val proDivider: Color = Color(0xFF575757),
    val zoomWheelLabel: Color = Color(0x99FFFFFF),
)

val DefaultCameraChromeColors: CameraChromeColors = CameraChromeColors()

val LocalCameraChromeColors = staticCompositionLocalOf { DefaultCameraChromeColors }
