package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraTextStyles
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import kotlin.math.roundToInt

/**
 * One button of the pill a wheel grows out of: [label] beside the white circle, [activeLabel] in it. [locked] says why
 * it is grey; it still takes the tap, so the caller can say it. [ringed]: a grey ring that stays wherever the white
 * circle goes, for the value something has by itself.
 */
@Immutable
data class WheelCell(
    val label: String,
    val activeLabel: String = label,
    val description: String,
    val locked: String? = null,
    val tag: String? = null,
    val ringed: Boolean = false,
)

/** The buttons of zoom and step wheels (`docs/DESIGN-SYSTEM.md` §6.3); [selected] -1: none, the circle shrinks away. */
@Composable
internal fun WheelCells(
    cells: List<WheelCell>,
    selected: Int,
    onClick: (Int) -> Unit,
    glyphAngle: State<Float>?,
    adjusting: Boolean,
) {
    // Under the wheel the circle follows at once, so on release it stands at the actual value without replaying the
    // drag.
    val position = pillSelection(selected, cells.size, follow = adjusting)
    val radius by animateDpAsState(
        if (selected < 0) 0.dp else CameraUiMetrics.ZoomActiveCircleDiameter / 2,
        tween(CELL_MS),
        label = "wheelCircle",
    )
    Row(
        modifier = Modifier
            .width(CameraUiMetrics.zoomPillWidth(cells.size))
            .height(CameraUiMetrics.ZoomPillHeight)
            .selectableGroup()
            .pillSelectionCircle(position = position, count = cells.size, radius = radius, color = CameraChromeColors.cameraAccent),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        cells.forEachIndexed { index, cell -> Cell(cell, index == selected, glyphAngle) { onClick(index) } }
    }
}

@Composable
private fun Cell(cell: WheelCell, selected: Boolean, glyphAngle: State<Float>?, onClick: () -> Unit) {
    // The circle's arrival: the number grows and its × fades in with it instead of jumping.
    val growth = animateFloatAsState(if (selected) 1f else 0f, tween(CELL_MS), label = "cellGrowth")
    Box(
        modifier = Modifier
            .size(CameraUiMetrics.ZoomCellSize)
            .then(cell.tag?.let { Modifier.testTag(it) } ?: Modifier)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics {
                contentDescription = cell.description
                cell.locked?.let { stateDescription = it }
            }
            .alpha(if (cell.locked != null) LOCKED_ALPHA else 1f)
            .then(if (cell.ringed) Modifier.padding(RING_INSET).border(1.5.dp, CameraChromeColors.primaryGlyph.copy(alpha = 0.5f), CircleShape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(selected, animationSpec = tween(CELL_MS), label = "cellLabel") { active ->
            Box(Modifier.size(CameraUiMetrics.ZoomCellSize), contentAlignment = Alignment.Center) {
                Text(
                    text = if (active) cell.activeLabel else cell.label,
                    modifier = Modifier
                        .wrapContentWidth(unbounded = true)
                        .graphicsLayer {
                            rotationZ = glyphAngle?.value ?: 0f
                            // Keep even wide values ("1800×") inside the disc, at larger system font scales too.
                            val full = if (size.width > 0f) {
                                (CameraUiMetrics.WheelCellText.toPx() / size.width).coerceIn(0.7f, 1.12f)
                            } else {
                                1f
                            }
                            val rest = full.coerceAtMost(1f)
                            val scale = rest + (full - rest) * growth.value
                            scaleX = scale
                            scaleY = scale
                        },
                    style = CameraTextStyles.zoomStop,
                    // Inactive stops white like Google Camera: grey dropped to about 3:1 over a bright viewfinder.
                    color = CameraChromeColors.primaryGlyph,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * [cells] that turn into a wheel when dragged sideways (#217, #219, #377), jumping from step to step. [marks] are the
 * steps with a big stroke and what stands under it, the others only show in the [badge]. [step] is the one that counts
 * or the nearest to it, [onStep] gets every new one of the [allowed] while the finger moves. A cell need not have a step
 * of its own ([selected], [onCell] are up to the caller); without a selected one the first move already sets the step.
 * [wayOut]: step 0 is no number, see [StepScale]. [onRelease] comes after the last [onStep] of a drag.
 * [description] and [state] are for TalkBack. Brings no surface, it lives in a [MorphPill].
 */
@Composable
fun StepWheelPill(
    description: String,
    state: String,
    count: Int,
    marks: Map<Int, String>,
    badge: (Int) -> String,
    step: Int,
    allowed: IntRange,
    onStep: (Int) -> Unit,
    cells: List<WheelCell>,
    selected: Int,
    onCell: (Int) -> Unit,
    glyphAngle: State<Float>? = null,
    wayOut: Boolean = true,
    onRelease: () -> Unit = {},
) {
    // The last one reported, not the last one composed: a finger may go there and back within one frame.
    var reported by remember { mutableIntStateOf(-1) }
    LaunchedEffect(step, selected) { reported = if (selected < 0) -1 else step }
    fun turnTo(value: Float) {
        val next = value.roundToInt().coerceIn(allowed)
        if (next == reported) return
        reported = next
        onStep(next)
    }
    val range = allowed.first.toFloat()..allowed.last.toFloat()
    WheelPill(
        scale = remember(count, marks.keys, wayOut) { StepScale(count, marks.keys, wayOut) },
        value = step.toFloat(),
        range = range,
        onValue = ::turnTo,
        pinching = false,
        haptics = true,
        pillWidth = CameraUiMetrics.zoomPillWidth(cells.size),
        label = { value, current -> value.roundToInt().let { if (current) badge(it) else marks[it].orEmpty() } },
        // Every step for TalkBack too, which cannot drag.
        modifier = Modifier.semantics {
            contentDescription = description
            stateDescription = state
            progressBarRangeInfo = ProgressBarRangeInfo(step.toFloat(), range, (allowed.last - allowed.first - 1).coerceAtLeast(0))
            setProgress { turnTo(it); onRelease(); true }
        },
        glyphAngle = glyphAngle,
        badgeAngle = null,
        onRelease = onRelease,
    ) { adjusting, hidden ->
        // Like the zoom stops: standing still while they fade out under the opening wheel.
        var still by remember { mutableStateOf(cells to selected) }
        if (!adjusting || hidden) still = cells to selected
        WheelCells(still.first, still.second, onCell, glyphAngle, adjusting)
    }
}

/** As wide as the white circle. */
private val RING_INSET = (CameraUiMetrics.ZoomCellSize - CameraUiMetrics.ZoomActiveCircleDiameter) / 2

/** A number changing to the active look and back, a little ahead of the gliding circle. */
private const val CELL_MS = 120
