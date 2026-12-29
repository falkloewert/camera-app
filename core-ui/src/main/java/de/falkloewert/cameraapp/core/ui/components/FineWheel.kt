package de.falkloewert.cameraapp.core.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.ui.rotation.GlyphRotationEasing
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraTextStyles
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics

private const val MORPH_MS = 120
private const val MINOR_STROKE_ALPHA = 0.7f

/**
 * The fine wheel itself: evenly spaced [strokes] sliding under a fixed pointer, [position] (in strokes) in the middle,
 * faded out at both ends. A stroke with a [label] is a main mark. It knows nothing about what it measures.
 */
@Composable
fun FineWheel(
    position: Float,
    strokes: Iterable<Int>,
    label: (Int) -> String?,
    modifier: Modifier = Modifier,
    spacing: Dp = CameraUiMetrics.WheelStrokeSpacing,
    glyphAngle: State<Float>? = null,
) {
    val measurer = rememberTextMeasurer()
    val ink = CameraChromeColors.primaryGlyph
    val style = CameraTextStyles.zoomStop.copy(fontSize = 12.sp, color = ink)
    Canvas(
        modifier
            .requiredSize(CameraUiMetrics.WheelWidth, CameraUiMetrics.ZoomPillHeight)
            // Its own layer, so the fade at the ends only eats the scale.
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
    ) {
        val gap = spacing.toPx()
        val fade = CameraUiMetrics.WheelFade.toPx()
        val top = 8.dp.toPx()
        val labelY = 35.dp.toPx()
        for (stroke in strokes) {
            val x = center.x + (stroke - position) * gap
            if (x < -fade || x > size.width + fade) continue
            val text = label(stroke)
            if (text == null) {
                drawLine(ink.copy(alpha = MINOR_STROKE_ALPHA), Offset(x, top), Offset(x, top + 9.dp.toPx()), 0.75.dp.toPx())
            } else {
                drawLine(ink, Offset(x, top), Offset(x, top + 14.dp.toPx()), 1.5.dp.toPx())
                val layout = measurer.measure(text, style, softWrap = false, maxLines = 1)
                rotate(glyphAngle?.value ?: 0f, Offset(x, labelY)) {
                    drawText(layout, topLeft = Offset(x - layout.size.width / 2f, labelY - layout.size.height / 2f))
                }
            }
        }
        val edge = fade / size.width
        drawRect(
            Brush.horizontalGradient(0f to Color.Transparent, edge to Color.Black, 1f - edge to Color.Black, 1f to Color.Transparent),
            blendMode = BlendMode.DstIn,
        )
        val pointerTop = Offset(center.x, 6.dp.toPx())
        val pointerBottom = Offset(center.x, 24.dp.toPx())
        drawLine(ink.copy(alpha = 0.25f), pointerTop, pointerBottom, 6.dp.toPx(), StrokeCap.Round)
        drawLine(ink, pointerTop, pointerBottom, 2.dp.toPx(), StrokeCap.Round)
    }
}

/** Quick and without a bounce: a step jumps under the pointer, it does not wobble there. */
private val StepSpring = spring<Float>(stiffness = 3_000f)

/**
 * A [pill] of buttons that grows into the [FineWheel] while a finger drags it sideways or while [pinching], with the
 * exact value in a badge above, and folds back when let go (`docs/DESIGN-SYSTEM.md` §6.3). The badge lies outside the
 * layout, so nothing moves; a long one should not turn with the phone ([badgeAngle]). [pill] learns whether the wheel is wanted and whether it covers the pill completely. The surface is the [MorphPill] around it, neither this nor [pill] brings one. [haptics] off
 * (recording): no tick per stroke. [onRelease]: the finger let go of the wheel.
 */
@Composable
fun WheelPill(
    scale: Wheel,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValue: (Float) -> Unit,
    pinching: Boolean,
    haptics: Boolean,
    pillWidth: Dp,
    label: (value: Float, current: Boolean) -> String,
    modifier: Modifier = Modifier,
    glyphAngle: State<Float>? = null,
    badgeAngle: State<Float>? = glyphAngle,
    onRelease: () -> Unit = {},
    pill: @Composable (adjusting: Boolean, hidden: Boolean) -> Unit,
) {
    val view = LocalView.current
    var dragged by remember { mutableStateOf<Float?>(null) }
    val current = dragged ?: value
    val shown = pinching || dragged != null
    val morph = animateFloatAsState(if (shown) 1f else 0f, tween(MORPH_MS, easing = GlyphRotationEasing), label = "wheelMorph")
    val open by remember { derivedStateOf { morph.value > 0f } }
    val wheel = shown || open
    val hidden by remember { derivedStateOf { morph.value == 1f } }
    // Scale and stops share the same progress, also on a reversal. No second fade after closing.
    val last = remember { floatArrayOf(current) }
    LaunchedEffect(current, shown) {
        if (shown && haptics && scale.crossesStroke(last[0], current)) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        last[0] = current
    }

    val at = scale.position(current)
    val shownAt = if (scale.glides) animateFloatAsState(at, StepSpring, label = "wheelStep").value else at

    val latestValue by rememberUpdatedState(value)
    val latestRange by rememberUpdatedState(range)
    val latestOnValue by rememberUpdatedState(onValue)
    val latestOnRelease by rememberUpdatedState(onRelease)
    fun release() {
        dragged = null
        latestOnRelease()
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .pointerInput(scale) {
                    var position = 0f
                    detectHorizontalDragGestures(
                        onDragStart = {
                            position = scale.position(latestValue)
                            dragged = latestValue
                        },
                        onDragEnd = ::release,
                        onDragCancel = ::release,
                    ) { change, dx ->
                        // [dx] is a difference, so the pill growing under the finger does not count as a move.
                        change.consume()
                        val limits = latestRange
                        position = (position - dx / scale.spacing.toPx())
                            .coerceIn(scale.position(limits.start), scale.position(limits.endInclusive))
                        val next = scale.value(position).coerceIn(limits)
                        dragged = next
                        latestOnValue(next)
                    }
                }
                .layout { measurable, _ ->
                    val width = lerp(pillWidth, CameraUiMetrics.WheelWidth, morph.value).roundToPx()
                    val placeable = measurable.measure(Constraints.fixed(width, CameraUiMetrics.ZoomPillHeight.roundToPx()))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.requiredWidth(pillWidth).graphicsLayer { alpha = 1f - morph.value }) { pill(shown, hidden) }
            if (wheel) {
                FineWheel(
                    modifier = Modifier.graphicsLayer { alpha = morph.value },
                    position = shownAt,
                    strokes = scale.strokesIn(range),
                    label = { stroke -> scale.markAt(stroke)?.let { label(it, false) } },
                    spacing = scale.spacing,
                    glyphAngle = glyphAngle,
                )
            }
        }
        if (wheel) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = -(CameraUiMetrics.WheelBadgeHeight + CameraUiMetrics.WheelBadgeGap))
                    .height(CameraUiMetrics.WheelBadgeHeight)
                    .graphicsLayer {
                        alpha = morph.value
                        translationY = (1f - morph.value) * CameraUiMetrics.WheelBadgeGap.toPx()
                        rotationZ = badgeAngle?.value ?: 0f
                    }
                    .clip(CircleShape)
                    .background(CameraChromeColors.cameraAccent)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(current, true),
                    style = CameraTextStyles.zoomStop,
                    color = CameraChromeColors.cameraOnAccent,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
