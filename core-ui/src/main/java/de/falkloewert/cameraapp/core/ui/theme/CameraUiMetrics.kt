package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Measured layout and component dimensions (`docs/DESIGN-SYSTEM.md` §6 and Issue #28).
 *
 * Vertical anchor distances are measured from the bottom edge of the portrait display so
 * dock, mode bar, shutter row, and zoom pill remain pinned without layout shifts.
 */
object CameraUiMetrics {
    // Top bar (§6.1)
    val TopBarHeight = 70.7.dp
    val TopBarChipAxisY = 42.9.dp
    val HeaderChipSize = 18.dp
    val HeaderChipCornerRadius = 2.dp

    // Zoom pill & wheel (§6.3)
    val ZoomPillWidth = 192.dp
    val ZoomPillHeight = 48.dp

    /** One stop's cell in the pill, also its touch target (the pill is [zoomPillWidth] wide for any number of stops). */
    val ZoomCellSize = 48.dp
    val ZoomActiveCircleDiameter = 44.dp
    val ZoomPillCenterFromBottom = 344.dp
    val ZoomWheelWidth = 300.dp
    val ZoomWheelEdgeFadeWidth = 40.dp
    val ZoomBadgeHeight = 28.dp

    /** The four stops of §6.3 give [ZoomPillWidth]; a pinch value or a missing stop changes the width by a cell. */
    fun zoomPillWidth(stops: Int): Dp = ZoomCellSize * stops

    // Shutter row (§6.4 & Issue #28)
    val ShutterRowCenterFromBottom = 241.dp
    val ShutterTouchTargetSize = 100.dp
    val ShutterOuterRingDiameter = 84.dp
    val ShutterPhotoCoreDiameter = 64.dp
    val ShutterVideoCoreDiameter = 62.dp
    val ShutterRecordingStopSize = 32.dp
    val ShutterRecordingStopCornerRadius = 8.dp
    val ShutterRowSideControlSize = 56.dp
    val ShutterRowSideControlCornerRadius = 12.dp
    val ShutterRowSideControlOffsetX = 124.dp

    // Mode carousel (§6.5)
    val ModeBarCenterFromBottom = 149.dp
    val ModeBarHeight = 48.dp

    // Bottom dock (§6.5)
    val DockCenterFromBottom = 85.dp
    val DockControlDiameter = 48.dp
    val PhotoVideoSwitchWidth = 92.dp
    val PhotoVideoSwitchHeight = 40.dp
}
