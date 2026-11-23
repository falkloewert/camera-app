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
 * Emphasized camera controls use weight 600 ([FontWeight.SemiBold]) rather than 700,
 * while inactive labels and tabs use weight 500 ([FontWeight.Medium]).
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
 * Domain-specific camera typography tokens from `docs/DESIGN-SYSTEM.md` §3.
 */
@Immutable
data class CameraTextStyles(
    val sheetTitle: TextStyle = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    ),
    val sheetValue: TextStyle = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    val sheetTab: TextStyle = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    val modeBarActive: TextStyle = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    val modeBarInactive: TextStyle = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    val sheetLabel: TextStyle = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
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

/**
 * Material 3 typography scale wired to [RobotoFlexFontFamily] and aligned with
 * `docs/DESIGN-SYSTEM.md` §3.
 */
val CameraAppTypography: Typography = Typography(
    headlineSmall = DefaultCameraTextStyles.sheetTitle,
    titleLarge = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    titleMedium = DefaultCameraTextStyles.sheetValue,
    titleSmall = DefaultCameraTextStyles.sheetTab,
    bodyLarge = TextStyle(
        fontFamily = RobotoFlexFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = DefaultCameraTextStyles.sheetLabel,
    bodySmall = DefaultCameraTextStyles.zoomWheelNumber,
    labelLarge = DefaultCameraTextStyles.modeBarActive,
    labelMedium = DefaultCameraTextStyles.zoomStop,
    labelSmall = DefaultCameraTextStyles.zoomWheelNumber,
)
