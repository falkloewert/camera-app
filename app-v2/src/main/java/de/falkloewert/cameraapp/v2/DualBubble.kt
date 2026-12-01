package de.falkloewert.cameraapp.v2

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleRect
import de.falkloewert.cameraapp.core.camera.DualLayout
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Test tag of the bubble's touch area, for the acceptance UI walk. */
const val DUAL_BUBBLE_TAG = "DUAL_BUBBLE"

/** Spring of the bubble snapping into its corner: a short, slightly bouncy settle. */
private val snapSpring = spring<Offset>(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)

private fun BubbleRect.center() = Offset(left + width / 2f, top + height / 2f)

/**
 * Touch area over the selfie bubble, which CameraX draws into the preview itself (see [DualLayout]). The bubble
 * follows the finger live ([onDrag], center in viewfinder fractions), a tick marks when another corner becomes
 * the nearest, and on release it springs into that corner ([onMove] once it rests). A double tap swaps frame and
 * bubble like on the viewfinder.
 */
@Composable
internal fun DualBubble(
    corner: BubbleCorner,
    viewfinderWidth: Dp,
    viewfinderAspect: Float,
    onDrag: (x: Float, y: Float) -> Unit,
    onMove: (BubbleCorner) -> Unit,
    onDoubleTap: () -> Unit,
) {
    val viewfinderHeight = viewfinderWidth / viewfinderAspect
    val center = remember { Animatable(DualLayout.bubble(corner, viewfinderAspect).center(), Offset.VectorConverter) }
    // A corner or frame from elsewhere (mode change, restored state): jump there, unless the bubble is moving.
    LaunchedEffect(corner, viewfinderWidth, viewfinderAspect) {
        if (!center.isRunning) center.snapTo(DualLayout.bubble(corner, viewfinderAspect).center())
    }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val description = stringResource(R.string.dual_bubble)
    Box(
        Modifier
            .offset {
                val rect = DualLayout.bubbleAt(center.value.x, center.value.y, viewfinderAspect)
                IntOffset((rect.left * viewfinderWidth.toPx()).roundToInt(), (rect.top * viewfinderHeight.toPx()).roundToInt())
            }
            .size(viewfinderWidth * DualLayout.BUBBLE_SCALE, viewfinderHeight * DualLayout.BUBBLE_SCALE)
            .testTag(DUAL_BUBBLE_TAG)
            .semantics { contentDescription = description }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { currentOnDoubleTap() }) }
            .pointerInput(viewfinderWidth, viewfinderAspect) {
                var position = center.value
                var nearest = DualLayout.nearestCorner(position.x, position.y)
                fun release() {
                    val target = DualLayout.nearestCorner(position.x, position.y)
                    scope.launch {
                        center.animateTo(DualLayout.bubble(target, viewfinderAspect).center(), snapSpring) {
                            currentOnDrag(value.x, value.y)
                        }
                        currentOnMove(target)
                    }
                }
                var dragging = false
                // A new size restarts this block mid-drag without end or cancel: the bubble still lands in a corner.
                try {
                    detectDragGestures(
                        onDragStart = {
                            dragging = true
                            // Grabbed in flight: it goes on from where it is.
                            position = center.value
                            nearest = DualLayout.nearestCorner(position.x, position.y)
                            scope.launch { center.stop() }
                        },
                        onDragEnd = {
                            dragging = false
                            release()
                        },
                        onDragCancel = {
                            dragging = false
                            release()
                        },
                    ) { change, amount ->
                        change.consume()
                        val moved = position + Offset(amount.x / viewfinderWidth.toPx(), amount.y / viewfinderHeight.toPx())
                        position = DualLayout.bubbleAt(moved.x, moved.y, viewfinderAspect).center()
                        scope.launch { center.snapTo(position) }
                        currentOnDrag(position.x, position.y)
                        val now = DualLayout.nearestCorner(position.x, position.y)
                        if (now != nearest) {
                            nearest = now
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                } finally {
                    if (dragging) release()
                }
            },
    )
}
