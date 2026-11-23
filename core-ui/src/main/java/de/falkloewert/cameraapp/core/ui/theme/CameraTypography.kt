package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.ui.R

/**
 * Roboto Flex variable font family bundled under SIL Open Font License 1.1
 * (see `roboto_flex_OFL.txt` in repository root and `docs/DESIGN-SYSTEM.md` §3).
 *
 * Used by the Material 3 type scale [CameraAppTypography] and the camera-specific [CameraTextStyles].
 */
@OptIn(ExperimentalTextApi::class)
val RobotoFlexFontFamily: FontFamily = FontFamily(
    Font(
        resId = R.font.roboto_flex,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(FontWeight.Normal.weight),
        ),
    ),
    Font(
        resId = R.font.roboto_flex,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(FontWeight.Medium.weight),
        ),
    ),
    Font(
        resId = R.font.roboto_flex,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(FontWeight.SemiBold.weight),
        ),
    ),
    Font(
        resId = R.font.roboto_flex,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(FontWeight.Bold.weight),
        ),
    ),
)

/**
 * Camera-specific text styles that the Material 3 type scale does not cover
 * (`docs/DESIGN-SYSTEM.md` §3). Everything else uses `MaterialTheme.typography`.
 */
@Immutable
data class CameraTextStyles(
    val zoomStop: TextStyle = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 16.sp,
    ),
    val zoomWheelNumber: TextStyle = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    val headerChip: TextStyle = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 9.sp,
        lineHeight = 9.sp,
    ),
)

val DefaultCameraTextStyles: CameraTextStyles = CameraTextStyles()

val LocalCameraTextStyles = staticCompositionLocalOf { DefaultCameraTextStyles }

private fun m3(size: Int, line: Int, weight: FontWeight, tracking: Double) = TextStyle(
    fontFamily = RobotoFlexFontFamily,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.sp,
)

/** Complete Material 3 type scale (baseline sizes, line heights and tracking) set in Roboto Flex. */
val CameraAppTypography: Typography = Typography(
    displayLarge = m3(57, 64, FontWeight.Normal, -0.25),
    displayMedium = m3(45, 52, FontWeight.Normal, 0.0),
    displaySmall = m3(36, 44, FontWeight.Normal, 0.0),
    headlineLarge = m3(32, 40, FontWeight.Normal, 0.0),
    headlineMedium = m3(28, 36, FontWeight.Normal, 0.0),
    headlineSmall = m3(24, 32, FontWeight.Normal, 0.0),
    titleLarge = m3(22, 28, FontWeight.Normal, 0.0),
    titleMedium = m3(16, 24, FontWeight.Medium, 0.15),
    titleSmall = m3(14, 20, FontWeight.Medium, 0.1),
    bodyLarge = m3(16, 24, FontWeight.Normal, 0.5),
    bodyMedium = m3(14, 20, FontWeight.Normal, 0.25),
    bodySmall = m3(12, 16, FontWeight.Normal, 0.4),
    labelLarge = m3(14, 20, FontWeight.Medium, 0.1),
    labelMedium = m3(12, 16, FontWeight.Medium, 0.5),
    labelSmall = m3(11, 16, FontWeight.Medium, 0.5),
)
