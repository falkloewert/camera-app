package de.falkloewert.cameraapp.v2

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics

/** Distances from the window bottom. Opening the panel or hiding a control cannot move another row. */
internal class CameraFooter(navigation: Dp, labelHeight: Dp) {
    // The panel shares the mode and dock slots. Reserve the grip, tile, label gap and label even when closed.
    val panelHeight = maxOf(173.dp, navigation + 48.dp + 56.dp + 4.dp + labelHeight)
    val dockHeight = panelHeight - CameraUiMetrics.ModeBarHeight
    val shutterBottom = panelHeight + 18.dp
    val zoomBottom = shutterBottom + CameraUiMetrics.ShutterTouchTargetSize + CameraUiMetrics.ZoomPillGap
    val zoomTop = zoomBottom + CameraUiMetrics.ZoomPillHeight
}
