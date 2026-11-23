package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.ui.components.ModeBarDefaults
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraUiTokensTest {

    @Test
    fun cameraChromeColorsMatchDesignSystemSection2_1() {
        val chrome = DefaultCameraChromeColors

        assertEquals(0xFF000000.toInt(), chrome.cameraChromeBackground.toArgb())
        assertEquals(0xA6141414.toInt(), chrome.overlayContainer.toArgb())
        assertEquals(0x99000000.toInt(), chrome.shutterRowScrim.toArgb())
        assertEquals(0xFFD3E8D8.toInt(), chrome.cameraAccent.toArgb())
        assertEquals(0xFF000000.toInt(), chrome.cameraOnAccent.toArgb())
        assertEquals(0xFFFFFFFF.toInt(), chrome.primaryGlyph.toArgb())
        assertEquals(0xFFC4C7C5.toInt(), chrome.secondaryGlyph.toArgb())
        assertEquals(0xFF8E918F.toInt(), chrome.modeBarInactive.toArgb())
        assertEquals(0xFFE53935.toInt(), chrome.videoAccent.toArgb())
        assertEquals(0xFFFEE75C.toInt(), chrome.levelerFocusSignal.toArgb())
        assertEquals(0x40FFFFFF.toInt(), chrome.gridLine.toArgb())
        assertEquals(0xFF333333.toInt(), chrome.dockControlFill.toArgb())
        assertEquals(0xEB000000.toInt(), chrome.sheetPanel.toArgb())
        assertEquals(0xFF1F1F1F.toInt(), chrome.sheetButtonInactive.toArgb())
        assertEquals(0xFFE2E2E2.toInt(), chrome.sheetButtonInactiveGlyph.toArgb())
        assertEquals(0xFFFFFFFF.toInt(), chrome.sheetTabActive.toArgb())
        assertEquals(0xFF1B1B1B.toInt(), chrome.sheetTabOnActive.toArgb())
        assertEquals(0xFF2A2A2A.toInt(), chrome.sheetTabInactive.toArgb())
        assertEquals(0xFFE2E2E2.toInt(), chrome.sheetTabOnInactive.toArgb())
        assertEquals(0xFF919191.toInt(), chrome.sheetHandleOutline.toArgb())
        assertEquals(0xFF575757.toInt(), chrome.proDivider.toArgb())
        assertEquals(0x99FFFFFF.toInt(), chrome.zoomWheelLabel.toArgb())
        assertTrue(chrome.shutterContrastStroke.alpha > 0f)
        assertTrue(chrome.modeBarInactiveScrim.alpha >= 0.5f)
    }

    @Test
    fun brandDarkColorSchemeMatchesDesignSystemSection2_2AndIconSection4() {
        val scheme = CameraBrandDarkColorScheme

        assertEquals(0xFFA8DAB5.toInt(), scheme.primary.toArgb())
        assertEquals(0xFF0E2917.toInt(), scheme.onPrimary.toArgb())
        assertEquals(0xFF20382A.toInt(), scheme.primaryContainer.toArgb())
        assertEquals(0xFFCBE9D3.toInt(), scheme.onPrimaryContainer.toArgb())
        assertEquals(0xFFB7CCB9.toInt(), scheme.secondary.toArgb())
        assertEquals(0xFF223526.toInt(), scheme.onSecondary.toArgb())
        assertEquals(0xFF111412.toInt(), scheme.background.toArgb())
        assertEquals(0xFF181C19.toInt(), scheme.surface.toArgb())
        assertEquals(0xFF242A26.toInt(), scheme.surfaceVariant.toArgb())
        assertEquals(0xFFE2E5E2.toInt(), scheme.onSurface.toArgb())
        assertEquals(0xFF9AA39C.toInt(), scheme.onSurfaceVariant.toArgb())
        assertEquals(0xFF3E4942.toInt(), scheme.outline.toArgb())
        assertEquals(0xFFFFB4AB.toInt(), scheme.error.toArgb())
        assertEquals(0xFF690005.toInt(), scheme.onError.toArgb())
        assertEquals(Color(0xFFE6F4EA).toArgb(), CameraBrandColors.IconSpecularGlint.toArgb())
    }

    @Test
    fun typographyMatchesDesignSystemSection3WeightsAndSizes() {
        val styles = DefaultCameraTextStyles

        assertEquals(24.sp, styles.sheetTitle.fontSize)
        assertEquals(FontWeight.SemiBold, styles.sheetTitle.fontWeight)
        assertEquals(18.sp, styles.sheetValue.fontSize)
        assertEquals(16.sp, styles.sheetTab.fontSize)
        assertEquals(FontWeight.Medium, styles.sheetTab.fontWeight)
        assertEquals(14.sp, styles.modeBarActive.fontSize)
        assertEquals(FontWeight.SemiBold, styles.modeBarActive.fontWeight)
        assertEquals(14.sp, styles.modeBarInactive.fontSize)
        assertEquals(FontWeight.Medium, styles.modeBarInactive.fontWeight)
        assertEquals(13.sp, styles.zoomStop.fontSize)
        assertEquals(FontWeight.SemiBold, styles.zoomStop.fontWeight)
        assertEquals(12.sp, styles.zoomWheelNumber.fontSize)
        assertEquals(RobotoFlexFontFamily, CameraAppTypography.bodyMedium.fontFamily)
    }

    @Test
    fun measuredComponentMetricsMatchDesignSystemAndIssue28() {
        assertEquals(84.dp, ShutterButtonDefaults.OuterRingDiameter)
        assertEquals(64.dp, ShutterButtonDefaults.PhotoCoreDiameter)
        assertEquals(62.dp, ShutterButtonDefaults.VideoCoreDiameter)
        assertEquals(32.dp, ShutterButtonDefaults.RecordingStopSize)
        assertEquals(8.dp, ShutterButtonDefaults.RecordingStopCornerRadius)
        assertEquals(100.dp, ShutterButtonDefaults.TouchTargetSize)

        assertEquals(32.dp, ModeBarDefaults.Height)
        assertEquals(40.dp, ModeBarDefaults.EdgeFadeWidth)
        assertEquals(192.dp, CameraUiMetrics.ZoomPillWidth)
        assertEquals(48.dp, CameraUiMetrics.ZoomPillHeight)
        assertEquals(44.dp, CameraUiMetrics.ZoomActiveCircleDiameter)
    }

    @Test
    fun modeBarDefaultsAreNonEmptyUniqueAndContainCoreModes() {
        val photoModes = ModeBarDefaults.DefaultPhotoModes
        val videoModes = ModeBarDefaults.DefaultVideoModes

        assertTrue(photoModes.isNotEmpty())
        assertTrue(videoModes.isNotEmpty())

        assertEquals(photoModes.size, photoModes.map { it.id }.toSet().size)
        assertEquals(videoModes.size, videoModes.map { it.id }.toSet().size)

        assertTrue(photoModes.all { it.id.isNotBlank() && it.label.isNotBlank() && it.enabled })
        assertTrue(videoModes.all { it.id.isNotBlank() && it.label.isNotBlank() && it.enabled })

        assertTrue(photoModes.any { it.id == ModeBarDefaults.MODE_PHOTO })
        assertTrue(photoModes.any { it.id == ModeBarDefaults.MODE_PANORAMA })
        assertTrue(videoModes.any { it.id == ModeBarDefaults.MODE_VIDEO })
    }
}
