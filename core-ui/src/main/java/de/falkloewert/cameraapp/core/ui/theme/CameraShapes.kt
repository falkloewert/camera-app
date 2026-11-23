package de.falkloewert.cameraapp.core.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Material 3 shape scale (corner radii 4 / 8 / 12 / 16 / 28 dp). */
val CameraAppShapes: Shapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Material 3 spacing steps on the 4 dp grid, plus the minimum touch target. */
object CameraSpacing {
    val Xs: Dp = 4.dp
    val Sm: Dp = 8.dp
    val Md: Dp = 16.dp
    val Lg: Dp = 24.dp
    val Xl: Dp = 32.dp

    /** Minimum size of every interactive element (Material accessibility guidance). */
    val MinTouchTarget: Dp = 48.dp
}
