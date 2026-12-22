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

    /** From the top of the shutter's touch target to the pill. */
    val ZoomPillGap = 29.dp

    /** The four stops of §6.3 give 192 dp; a pinch value or a missing stop changes the width by a cell. */
    fun zoomPillWidth(stops: Int): Dp = ZoomCellSize * stops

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
}
