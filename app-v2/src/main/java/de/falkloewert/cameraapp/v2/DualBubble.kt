package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.DualLayout
import kotlin.math.roundToInt

/** Test tag of the bubble's touch area, for the acceptance UI walk. */
const val DUAL_BUBBLE_TAG = "DUAL_BUBBLE"

/**
 * Touch area over the selfie bubble, which CameraX draws into the preview itself (see [DualLayout]). Dragging
 * shows an outline under the finger; on release the bubble snaps to the nearest corner. A double tap swaps frame
 * and bubble like on the viewfinder.
 */
@Composable
internal fun DualBubble(
    corner: BubbleCorner,
    viewfinderWidth: Dp,
    viewfinderAspect: Float,
    onMove: (BubbleCorner) -> Unit,
    onDoubleTap: () -> Unit,
) {
    val viewfinderHeight = viewfinderWidth / viewfinderAspect
    val rect = DualLayout.bubble(corner, viewfinderAspect)
    var drag by remember(corner) { mutableStateOf<Offset?>(null) }
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val description = stringResource(R.string.dual_bubble)
    Box(
        Modifier
            .offset(viewfinderWidth * rect.left, viewfinderHeight * rect.top)
            .size(viewfinderWidth * rect.width, viewfinderHeight * rect.height)
            .offset { drag?.let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } ?: IntOffset.Zero }
            .then(
                if (drag != null) {
                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(percent = 50))
                } else {
                    Modifier
                },
            )
            .testTag(DUAL_BUBBLE_TAG)
            .semantics { contentDescription = description }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { currentOnDoubleTap() }) }
            .pointerInput(corner, viewfinderWidth, viewfinderAspect) {
                detectDragGestures(
                    onDragStart = { drag = Offset.Zero },
                    onDragEnd = {
                        val moved = drag ?: Offset.Zero
                        // Center of the dropped bubble in viewfinder fractions.
                        val x = rect.left + rect.width / 2 + moved.x / (viewfinderWidth.toPx())
                        val y = rect.top + rect.height / 2 + moved.y / (viewfinderHeight.toPx())
                        drag = null
                        currentOnMove(DualLayout.nearestCorner(x, y))
                    },
                    onDragCancel = { drag = null },
                ) { change, amount ->
                    change.consume()
                    drag = (drag ?: Offset.Zero) + amount
                }
            },
    )
}
