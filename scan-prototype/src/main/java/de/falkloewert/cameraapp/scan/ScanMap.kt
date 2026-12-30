package de.falkloewert.cameraapp.scan

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlin.math.*

@Composable
internal fun ScanMap(plan: FloorPlan, modifier: Modifier) {
    val signal = CameraChromeColors.levelerFocusSignal
    Canvas(
        modifier.background(CameraChromeColors.overlayContainer, CircleShape).padding(6.dp),
        contentDescription = stringResource(R.string.coverage, plan.partial.countOneBits(), plan.enough.countOneBits()),
    ) {
        val radius = size.minDimension / 2
        val reach = 6f
        val scale = (radius - 9.dp.toPx()) / reach
        fun place(p: PlanPoint) = center + Offset(p.x - plan.eye.x, p.z - plan.eye.z) * scale
        val wallPixels = plan.walls.filter { it.distance(plan.eye) <= reach }.map { place(it) }
        drawPoints(wallPixels, PointMode.Points, Color.White.copy(alpha = .55f), 2.dp.toPx(), StrokeCap.Round)
        val step = 360f / SECTORS
        for (i in 0 until SECTORS) {
            val measured = plan.enough and (1 shl i) != 0
            val seen = plan.partial and (1 shl i) != 0
            val color = when {
                measured -> Color.White
                seen -> Color.White.copy(alpha = .52f)
                else -> Color.White.copy(alpha = .22f)
            }
            val stroke = if (seen) 4.dp else 1.dp
            if (i == plan.gap) {
                val angle = (i * 2 * PI / SECTORS).toFloat()
                drawCircle(signal, 2.dp.toPx(), center + Offset(sin(angle), -cos(angle)) * (radius - 5.dp.toPx()))
            }
            drawArc(color, i * step - 90 - step / 2 + 2, step - 4, false, style = Stroke(stroke.toPx()))
        }
        val angle = plan.heading ?: return@Canvas
        val direction = Offset(sin(angle), -cos(angle))
        val side = Offset(-direction.y, direction.x)
        val arrow = Path().apply {
            fun vertex(along: Float, across: Float) = center + (direction * along + side * across) * density
            val tip = vertex(10f, 0f)
            val left = vertex(-6f, -6f)
            val right = vertex(-6f, 6f)
            moveTo(tip.x, tip.y)
            lineTo(left.x, left.y)
            lineTo(center.x - 2 * direction.x * density, center.y - 2 * direction.y * density)
            lineTo(right.x, right.y)
            close()
        }
        drawPath(arrow, Color.Black, style = Stroke(2.dp.toPx()))
        drawPath(arrow, signal)
    }
}
