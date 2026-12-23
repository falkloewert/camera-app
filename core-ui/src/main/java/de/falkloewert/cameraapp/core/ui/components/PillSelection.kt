package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/** Spring for a selection circle gliding between fixed cells of a pill (#284, #288). */
val PillSelectionSpring: SpringSpec<Float> = spring(dampingRatio = 0.81f, stiffness = 780f)

/**
 * Draws a [color] selection disc of [radius] at [position] (cell index, fractional while gliding) over the content
 * of this pill. The content is isolated on an offscreen layer and the disc blends with Difference, so white labels
 * turn dark only where the disc covers them, even halfway between two cells. [position] is read while drawing, so
 * gliding does not recompose the pill.
 */
fun Modifier.pillSelectionCircle(position: () -> Float, count: Int, radius: Dp, color: Color): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (count <= 0) return@drawWithContent
            val r = radius.toPx()
            val x = pillCircleCenter(position(), count, size.width, r, layoutDirection == LayoutDirection.Rtl)
            drawCircle(color, r, Offset(x, center.y), blendMode = BlendMode.Difference)
        }

/** Keep the spring's slight overshoot inside the pill, including after a fast reversal. */
fun pillCircleCenter(position: Float, count: Int, width: Float, radius: Float, rtl: Boolean): Float {
    if (count <= 0 || width <= 0f) return 0f
    val x = (position + 0.5f) * width / count
    val inset = minOf(radius, width / 2)
    return (if (rtl) width - x else x).coerceIn(inset, width - inset)
}
