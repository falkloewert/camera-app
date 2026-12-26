package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Measured layout and component dimensions (`docs/DESIGN-SYSTEM.md` §6 and Issue #28).
 */
object CameraUiMetrics {
    // Zoom pill (§6.3)
    val ZoomPillHeight = 48.dp

    /** One stop's cell in the pill, also its touch target (the pill is [zoomPillWidth] wide for any number of stops). */
    val ZoomCellSize = 48.dp
    val ZoomActiveCircleDiameter = 44.dp

    /** Widest a number may get in the circle, a wider one shrinks. */
    val WheelCellText = 40.dp

    /** From the top of the shutter's touch target to the pill. */
    val ZoomPillGap = 29.dp

    /** The four stops of §6.3 give 192 dp; only a stop the camera cannot reach takes a cell away. */
    fun zoomPillWidth(stops: Int): Dp = ZoomCellSize * stops

    // Fine wheel (§6.3, #269)
    val WheelWidth = 300.dp
    val WheelFade = 40.dp
    val WheelStrokeSpacing = 8.5.dp
    val WheelBadgeHeight = 28.dp
    val WheelBadgeGap = 12.dp

    // Shutter row (§6.4 & Issue #28)
    val ShutterTouchTargetSize = 100.dp
    val ShutterOuterRingDiameter = 84.dp
    val ShutterPhotoCoreDiameter = 64.dp
    val ShutterVideoCoreDiameter = 62.dp

    /** Mode symbol on the red core in slow motion and time lapse (#270). */
    val ShutterModeGlyphSize = 30.dp
    val ShutterRecordingStopSize = 32.dp
    val ShutterRecordingStopCornerRadius = 8.dp

    // Mode carousel (§6.5)
    val ModeBarHeight = 48.dp

    /**
     * Material 3 disabled opacity (38 %): the disabled shutter, locked controls of rail and Pro panel (#160),
     * dimmed Filmchen tools and choices.
     */
    const val DisabledAlpha: Float = 0.38f
}
