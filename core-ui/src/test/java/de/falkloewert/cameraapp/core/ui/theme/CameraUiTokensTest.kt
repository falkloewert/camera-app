package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
    fun brandDarkColorSchemeIsTheGeneratedM3SchemeOfTheSageSeed() {
        val scheme = CameraBrandDarkColorScheme

        // Spot checks against SchemeTonalSpot(seed #A8DAB5, dark, contrast 0): tone 80/20/30/90 rules.
        assertEquals(0xFFA8DAB5.toInt(), CameraBrandColors.Seed.toArgb())
        assertEquals(0xFF95D5A8.toInt(), scheme.primary.toArgb())
        assertEquals(0xFF00391D.toInt(), scheme.onPrimary.toArgb())
        assertEquals(0xFF0F512F.toInt(), scheme.primaryContainer.toArgb())
        assertEquals(0xFFB0F1C3.toInt(), scheme.onPrimaryContainer.toArgb())
        assertEquals(0xFF384B3D.toInt(), scheme.secondaryContainer.toArgb())
        assertEquals(0xFF0F1511.toInt(), scheme.surface.toArgb())
        assertEquals(scheme.surface.toArgb(), scheme.background.toArgb())
        assertEquals(0xFF1C211C.toInt(), scheme.surfaceContainer.toArgb())
        assertEquals(0xFF8B938A.toInt(), scheme.outline.toArgb())
        assertEquals(0xFFFFB4AB.toInt(), scheme.error.toArgb())
        assertEquals(Color(0xFFE6F4EA).toArgb(), CameraBrandColors.IconSpecularGlint.toArgb())
    }

    @Test
    fun brandDarkColorSchemeRolePairsMeetWcagAaContrast() {
        val s = CameraBrandDarkColorScheme
        val pairs = mapOf(
            "primary" to (s.primary to s.onPrimary),
            "primaryContainer" to (s.primaryContainer to s.onPrimaryContainer),
            "secondary" to (s.secondary to s.onSecondary),
            "secondaryContainer" to (s.secondaryContainer to s.onSecondaryContainer),
            "tertiary" to (s.tertiary to s.onTertiary),
            "tertiaryContainer" to (s.tertiaryContainer to s.onTertiaryContainer),
            "error" to (s.error to s.onError),
            "errorContainer" to (s.errorContainer to s.onErrorContainer),
            "surface" to (s.surface to s.onSurface),
            "surfaceVariant" to (s.surfaceVariant to s.onSurfaceVariant),
            "surfaceContainerHighest" to (s.surfaceContainerHighest to s.onSurface),
            "inverseSurface" to (s.inverseSurface to s.inverseOnSurface),
        )
        pairs.forEach { (name, pair) ->
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue("$name contrast $ratio < 4.5", ratio >= 4.5f)
        }
    }

    @Test
    fun typographyIsTheCompleteM3ScaleInRobotoFlex() {
        val t = CameraAppTypography

        assertEquals(57.sp, t.displayLarge.fontSize)
        assertEquals(64.sp, t.displayLarge.lineHeight)
        assertEquals(24.sp, t.headlineSmall.fontSize)
        assertEquals(22.sp, t.titleLarge.fontSize)
        assertEquals(16.sp, t.titleMedium.fontSize)
        assertEquals(FontWeight.Medium, t.titleMedium.fontWeight)
        assertEquals(16.sp, t.bodyLarge.fontSize)
        assertEquals(FontWeight.Normal, t.bodyLarge.fontWeight)
        assertEquals(14.sp, t.bodyMedium.fontSize)
        assertEquals(14.sp, t.labelLarge.fontSize)
        assertEquals(FontWeight.Medium, t.labelLarge.fontWeight)
        assertEquals(11.sp, t.labelSmall.fontSize)
        listOf(
            t.displayLarge, t.displayMedium, t.displaySmall, t.headlineLarge, t.headlineMedium, t.headlineSmall,
            t.titleLarge, t.titleMedium, t.titleSmall, t.bodyLarge, t.bodyMedium, t.bodySmall,
            t.labelLarge, t.labelMedium, t.labelSmall,
        ).forEach { assertEquals(RobotoFlexFontFamily, it.fontFamily) }
    }

    @Test
    fun cameraSpecificTextStylesKeepTheirMeasuredSizes() {
        val styles = DefaultCameraTextStyles

        assertEquals(13.sp, styles.zoomStop.fontSize)
        assertEquals(FontWeight.SemiBold, styles.zoomStop.fontWeight)
        assertEquals(12.sp, styles.zoomWheelNumber.fontSize)
    }

    @Test
    fun shapesAndSpacingFollowTheM3Scale() {
        assertEquals(CornerSize(4.dp), CameraAppShapes.extraSmall.topStart)
        assertEquals(CornerSize(12.dp), CameraAppShapes.medium.topStart)
        assertEquals(CornerSize(28.dp), CameraAppShapes.extraLarge.topStart)
        assertEquals(48.dp, CameraSpacing.MinTouchTarget)
        assertEquals(16.dp, CameraSpacing.Md)
    }

    private fun contrastRatio(a: Color, b: Color): Float {
        val hi = maxOf(a.luminance(), b.luminance())
        val lo = minOf(a.luminance(), b.luminance())
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test
    fun measuredComponentMetricsMatchDesignSystemAndIssue28() {
        assertEquals(84.dp, ShutterButtonDefaults.OuterRingDiameter)
        assertEquals(64.dp, ShutterButtonDefaults.PhotoCoreDiameter)
        assertEquals(62.dp, ShutterButtonDefaults.VideoCoreDiameter)
        assertEquals(32.dp, ShutterButtonDefaults.RecordingStopSize)
        assertEquals(8.dp, ShutterButtonDefaults.RecordingStopCornerRadius)
        assertEquals(100.dp, ShutterButtonDefaults.TouchTargetSize)

        assertEquals(CameraSpacing.MinTouchTarget, ModeBarDefaults.Height)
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
