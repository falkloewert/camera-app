package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.pageLeft
import androidx.compose.ui.semantics.pageRight
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Pure UI descriptor for one selectable entry in [ModeBar].
 */
@Immutable
data class CameraModeItem(
    val id: String,
    val label: String,
    val lockReason: String? = null,
)

/**
 * Constants and canonical mode presets for [ModeBar] (`docs/DESIGN-SYSTEM.md` §6.5).
 */
object ModeBarDefaults {
    /** The 32 dp label sits inside a full 48 dp touch target. */
    val Height = CameraUiMetrics.ModeBarHeight

    const val MODE_PHOTO = "photo"
    const val MODE_NIGHT = "night"
    const val MODE_ASTRO = "astro"
    const val MODE_VIDEO = "video"
    const val MODE_SLOW_MOTION = "slow_motion"
    const val MODE_TIME_LAPSE = "time_lapse"

    val DefaultPhotoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_PHOTO, label = "Foto"),
        CameraModeItem(id = MODE_NIGHT, label = "Nacht"),
        CameraModeItem(id = MODE_ASTRO, label = "Astro"),
    )

    val DefaultVideoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_VIDEO, label = "Video"),
        CameraModeItem(id = MODE_SLOW_MOTION, label = "Zeitlupe"),
        CameraModeItem(id = MODE_TIME_LAPSE, label = "Zeitraffer"),
    )
}

/** Between two labels, whatever their length. A little tighter than Google Camera, so that the mode after a long name still shows. */
private val LabelGap = 36.dp

/** Where the strip fades out at both ends. */
private val EdgeFade = 24.dp

/** Per second. A quicker release goes on to the next mode in its direction. */
private val FLING = 400.dp

/**
 * Middles of the labels on one strip with the same [gap] between all of them. The eye skips a small raised sign at the
 * end of a label: the gap already starts [tails] before that end.
 */
internal fun modeLabelCenters(widths: List<Int>, gap: Float, tails: List<Int> = widths.map { 0 }): List<Float> {
    var left = 0f
    return widths.mapIndexed { i, width -> (left + width / 2f).also { left += width + gap - tails[i] } }
}

/** [values] of the modes read at a [position] between two of them. */
internal fun modeValueAt(values: List<Float>, position: Float): Float {
    val at = position.coerceIn(0f, values.lastIndex.toFloat())
    val index = at.toInt()
    return lerp(values[index], values.getOrElse(index + 1) { values[index] }, at - index)
}

/** Pixels from the mode at [position] to the next one in the direction of a drag. */
internal fun modePitch(centers: List<Float>, position: Float, forward: Boolean): Float {
    val from = (if (forward) floor(position).toInt() else ceil(position).toInt() - 1).coerceIn(0, centers.lastIndex - 1)
    return centers[from + 1] - centers[from]
}

/**
 * The label [x] pixels right of the bar's middle. The gap belongs to the labels, half to each side. Beyond the ends the
 * outermost label counts: a quick finger still aims at the place that label has just left.
 */
internal fun modeLabelAt(centers: List<Float>, widths: List<Int>, gap: Float, position: Float, x: Float): Int {
    val at = modeValueAt(centers, position) + x
    return centers.indices.firstOrNull { at <= centers[it] + (widths[it] + gap) / 2f } ?: centers.lastIndex
}

/**
 * A single strip of labels that moves through a fixed pill. A tap or swipe moves it at once, see [ModeBarState]. A
 * change from the camera (lens, world or dual) re-centers without selecting a mode a second time.
 */
@Composable
fun ModeBar(
    modes: List<CameraModeItem>,
    selectedModeId: String,
    onModeSelected: (CameraModeItem) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    state: ModeBarState = rememberModeBarState(),
) {
    if (modes.none { it.id == selectedModeId }) return
    // Keep glyph metrics constant during the swipe.
    val labelStyle = MaterialTheme.typography.titleMedium
    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val gap = with(LocalDensity.current) { LabelGap.toPx() }
    val fling = with(LocalDensity.current) { FLING.toPx() }
    val widths = remember(modes, labelStyle, measurer) {
        modes.map { measurer.measure(it.label, labelStyle, maxLines = 1).size.width }
    }
    val pillWidths = remember(widths) { widths.map(Int::toFloat) }
    val centers = remember(widths, gap) {
        val tails = modes.mapIndexed { i, mode ->
            if (mode.label.endsWith('°')) widths[i] - measurer.measure(mode.label.dropLast(1), labelStyle, maxLines = 1).size.width else 0
        }
        modeLabelCenters(widths, gap, tails)
    }
    val canChoose = enabled && modes.size > 1
    val locked = modes.indexOfFirst { it.lockReason != null }
    SideEffect {
        state.update(modes.map { it.id }, selectedModeId, canChoose, locked = locked, select = { id ->
            modes.find { it.id == id }?.let(onModeSelected)
        })
    }
    // A bar that leaves under the finger gets no end of the drag.
    DisposableEffect(state) { onDispose { state.dragStopped(0) } }
    Box(
        modifier.fillMaxWidth().height(ModeBarDefaults.Height).selectableGroup()
            .semantics {
                if (canChoose) {
                    val index = modes.indexOfFirst { it.id == selectedModeId }
                    (index - 1 downTo 0).firstOrNull { it != locked }?.let { left -> pageLeft { state.choose(left); true } }
                    (index + 1..modes.lastIndex).firstOrNull { it != locked }?.let { right -> pageRight { state.choose(right); true } }
                }
            }
            .draggable(
                rememberDraggableState { delta ->
                    if (delta != 0f) state.dragBy(-delta / modePitch(centers, state.position, forward = delta < 0f))
                },
                Orientation.Horizontal,
                enabled = canChoose && modes.count { it.lockReason == null } > 1,
                onDragStarted = { state.dragStarted() },
                onDragStopped = { velocity ->
                    state.dragStopped(if (abs(velocity) < fling) 0 else if (velocity < 0f) 1 else -1)
                },
            )
            // The bar takes the taps, not the labels: a label gliding away under the finger would lose its tap.
            .pointerInput(state, centers, canChoose) {
                if (!canChoose) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val index = modeLabelAt(centers, widths, gap, state.position, down.position.x - size.width / 2f)
                    val up = waitForUpOrCancellation()
                    if (up != null) {
                        up.consume()
                        state.choose(index)
                    }
                }
            }
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val edge = (EdgeFade.toPx() / size.width).coerceAtMost(0.5f)
                val mask = Brush.horizontalGradient(
                    0f to Color.Transparent, edge to Color.Black, 1f - edge to Color.Black, 1f to Color.Transparent,
                )
                val height = maxOf(32.dp.toPx(), labelStyle.lineHeight.toPx()).coerceAtMost(size.height)
                val radius = CornerRadius(height / 2)
                val padding = 36.dp.toPx()
                onDrawWithContent {
                    drawContent()
                    val pill = Size((modeValueAt(pillWidths, state.position) + padding).coerceAtMost(size.width), height)
                    val origin = Offset(center.x - pill.width / 2, center.y - height / 2)
                    // Tint only the part of each glyph inside the pill, then put the fill behind it.
                    drawRoundRect(colors.onSecondary, origin, pill, radius, blendMode = BlendMode.SrcAtop)
                    drawRoundRect(colors.secondary, origin, pill, radius, blendMode = BlendMode.DstOver)
                    drawRect(mask, blendMode = BlendMode.DstIn)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        modes.forEachIndexed { index, mode ->
            key(mode.id) {
                Box(
                    Modifier.fillMaxHeight().wrapContentWidth(unbounded = true)
                        .graphicsLayer { translationX = centers[index] - modeValueAt(centers, state.position) }
                        .testTag("mode_${mode.id}")
                        .semantics(mergeDescendants = true) {
                            contentDescription = mode.lockReason ?: mode.label
                            role = Role.RadioButton
                            selected = mode.id == selectedModeId
                            if (canChoose) onClick { state.choose(index); true } else disabled()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        mode.label, Modifier.padding(horizontal = LabelGap / 2),
                        maxLines = 1, softWrap = false,
                        style = labelStyle.copy(shadow = Shadow(Color.Black.copy(alpha = 0.4f), blurRadius = 4f)),
                        color = if (mode.lockReason == null) colors.primary else colors.primary.copy(alpha = CameraUiMetrics.DisabledAlpha),
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun ModeBarDarkPreview() {
    CameraAppTheme {
        ModeBar(
            modes = ModeBarDefaults.DefaultVideoModes,
            selectedModeId = ModeBarDefaults.MODE_VIDEO,
            onModeSelected = {},
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFFFFFFFF)
@Composable
private fun ModeBarBrightViewfinderPreview() {
    CameraAppTheme {
        ModeBar(
            modes = ModeBarDefaults.DefaultPhotoModes,
            selectedModeId = ModeBarDefaults.MODE_PHOTO,
            onModeSelected = {},
        )
    }
}
