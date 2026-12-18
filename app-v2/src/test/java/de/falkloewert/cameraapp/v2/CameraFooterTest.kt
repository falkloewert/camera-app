package de.falkloewert.cameraapp.v2

import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraFooterTest {
    @Test
    fun dockAndPanelShareOneFootprintWithGestureAndButtonNavigation() {
        for (inset in listOf(0.dp, 24.dp, 48.dp)) {
            val footer = CameraFooter(inset, 16.dp)
            assertEquals(125.dp, footer.dockHeight)
            assertEquals(149.dp, footer.dockHeight + CameraUiMetrics.ModeBarHeight / 2)
            assertEquals(173.dp, footer.panelHeight)
            assertEquals(241.dp, footer.shutterBottom + CameraUiMetrics.ShutterTouchTargetSize / 2)
            assertEquals(344.dp, footer.zoomBottom + CameraUiMetrics.ZoomPillHeight / 2)
        }
    }

    @Test
    fun largeLabelsClearNavigationEvenBeforeOpeningThePanel() {
        val footer = CameraFooter(48.dp, 32.dp)
        assertEquals(188.dp, footer.panelHeight)
        assertEquals(18.dp, footer.shutterBottom - footer.panelHeight)
        assertEquals(29.dp, footer.zoomBottom - footer.shutterBottom - CameraUiMetrics.ShutterTouchTargetSize)
    }
}
