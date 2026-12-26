package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
 * it is grey; it still takes the tap, so the caller can say it.
 */
@Immutable
data class WheelCell(
    val label: String,
    val activeLabel: String = label,
    val description: String,
    val locked: String? = null,
    val tag: String? = null,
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
            .alpha(if (cell.locked != null) LOCKED_ALPHA else 1f),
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
 * [cells] that turn into a wheel of [steps] when dragged sideways (#217, #219): few big steps, the wheel jumps from one
 * to the next. [step] is the one that counts, [onStep] gets every new one while the finger moves. A cell need not have
 * a step of its own ([selected], [onCell] are up to the caller). [description] names it for TalkBack. [onTurning]: the wheel is open. Brings no surface, it
 * lives in a [MorphPill].
 */
@Composable
fun StepWheelPill(
    description: String,
    steps: List<String>,
    step: Int,
    onStep: (Int) -> Unit,
    cells: List<WheelCell>,
    selected: Int,
    onCell: (Int) -> Unit,
    onTurning: (Boolean) -> Unit,
    glyphAngle: State<Float>? = null,
) {
    // The last one reported, not the last one composed: a finger may go there and back within one frame.
    var reported by remember { mutableIntStateOf(step) }
    LaunchedEffect(step) { reported = step }
    fun turnTo(value: Float) {
        val next = value.roundToInt().coerceIn(steps.indices)
        if (next == reported) return
        reported = next
        onStep(next)
    }
    val turning by rememberUpdatedState(onTurning)
    WheelPill(
        scale = remember(steps.size) { StepScale(steps.size) },
        value = step.toFloat(),
        range = 0f..steps.lastIndex.toFloat(),
        onValue = ::turnTo,
        pinching = false,
        haptics = true,
        pillWidth = CameraUiMetrics.zoomPillWidth(cells.size),
        label = { value, _ -> steps[value.roundToInt().coerceIn(steps.indices)] },
        // Every step for TalkBack too, which cannot drag.
        modifier = Modifier.semantics {
            contentDescription = description
            stateDescription = steps[step]
            progressBarRangeInfo = ProgressBarRangeInfo(step.toFloat(), 0f..steps.lastIndex.toFloat(), steps.size - 2)
            setProgress { turnTo(it); true }
        },
        glyphAngle = glyphAngle,
    ) { adjusting, hidden ->
        DisposableEffect(adjusting) {
            turning(adjusting)
            onDispose { turning(false) }
        }
        // Like the zoom stops: standing still while they fade out under the opening wheel.
        var still by remember { mutableStateOf(cells to selected) }
        if (!adjusting || hidden) still = cells to selected
        WheelCells(still.first, still.second, onCell, glyphAngle, adjusting)
    }
}

/** A number changing to the active look and back, a little ahead of the gliding circle. */
private const val CELL_MS = 120
