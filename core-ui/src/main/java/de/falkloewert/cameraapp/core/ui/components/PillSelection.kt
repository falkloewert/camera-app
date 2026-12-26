package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.launch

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

/**
 * The one selection circle of a [MorphPill] (#374): it glides from the old choice to the new one while the contents
 * change around it, instead of two circles cross-fading. [at] counts cells from the middle, all contents share that.
 */
internal class PillCircle {
    var at = Animatable(0f)
    var users = 0
}

/** [live]: this content is the one the pill turns into, it leads the circle; a leaving one only follows. */
internal class PillCircleUse(val circle: PillCircle, val live: Boolean)

internal val LocalPillCircle = compositionLocalOf<PillCircleUse?> { null }

/** Cell [index] of [count] as distance from the pill's middle, in cells; and back. */
internal fun cellFromMiddle(index: Float, count: Int): Float = index + 0.5f - count / 2f
internal fun cellAtMiddle(distance: Float, count: Int): Float = distance - 0.5f + count / 2f

/**
 * Position for [pillSelectionCircle], gliding to cell [selected] with [PillSelectionSpring], a second change in flight
 * redirects it. With [follow] it stands there at once (under the zoom wheel, where nobody sees it).
 */
@Composable
fun pillSelection(selected: Int, count: Int, follow: Boolean = false): () -> Float {
    val use = LocalPillCircle.current ?: remember { PillCircleUse(PillCircle(), live = true) }
    val circle = use.circle
    // No circle on screen: start in place, before the first frame.
    val at = remember(circle) {
        if (circle.users == 0) circle.at = Animatable(cellFromMiddle(selected.toFloat(), count))
        circle.at
    }
    DisposableEffect(circle) {
        circle.users++
        onDispose { circle.users-- }
    }
    val target by rememberUpdatedState(cellFromMiddle(selected.toFloat(), count).takeIf { use.live && selected >= 0 })
    val snaps by rememberUpdatedState(follow)
    LaunchedEffect(circle) {
        snapshotFlow { target }.collect { to ->
            if (to != null) launch { if (snaps) at.snapTo(to) else at.animateTo(to, PillSelectionSpring) }
        }
    }
    return { cellAtMiddle(at.value, count) }
}
