package de.falkloewert.cameraapp.v2

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleRect
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.BubbleStyle
import de.falkloewert.cameraapp.core.camera.DualLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Test tag of the bubble's touch area, for the acceptance UI walk. */
const val DUAL_BUBBLE_TAG = "DUAL_BUBBLE"

/** Spring of the bubble snapping into its corner: a short, slightly bouncy settle. */
private val snapSpring = spring<Offset>(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)

/** Outline of the bubble while it moves, about the border CameraX draws (`DualLayout.BORDER_RATIO`), in its shape. */
private val MovingOutline = 2.dp

/** A selected bubble lets go of its handle and arrows after this long without a touch on them. */
private const val SELECTION_TIMEOUT_MS = 3_000L

/** Touch target of the handle and of each arrow (Material minimum). */
private val ControlTarget = 48.dp

/** Drawn dot of the handle. */
private val HandleDot = 16.dp

/** Gap between the two arrows. */
private val ArrowGap = 8.dp

private fun BubbleRect.center() = Offset(left + width / 2f, top + height / 2f)

/**
 * Touch area over the selfie bubble, which CameraX draws into the preview itself (see [DualLayout]). At rest it
 * sits where the engine draws it, in [corner]. The bubble follows the finger live ([onDrag], center in viewfinder
 * fractions), a tick marks when another corner becomes the nearest, and on release it springs into that corner
 * ([onMove] once it rests); [onMoving] tells when it leaves and reaches its rest. A double tap swaps frame and
 * bubble like on the viewfinder. A pinch with both fingers on the bubble steps its [size] ([onResize], a tick per
 * step). A tap [selected]s it ([onSelect]): then a handle at its corner toward the middle steps the size and
 * two arrows step its [style] ([onStyle]); the selection ends after [SELECTION_TIMEOUT_MS] without a touch on them,
 * on another tap on the bubble or when it moves (Issue #70).
 */
@Composable
internal fun DualBubble(
    corner: BubbleCorner,
    size: BubbleSize,
    style: BubbleStyle,
    selected: Boolean,
    viewfinderWidth: Dp,
    viewfinderAspect: Float,
    onDrag: (x: Float, y: Float) -> Unit,
    onMove: (BubbleCorner) -> Unit,
    onResize: (BubbleSize) -> Unit,
    onStyle: (BubbleStyle) -> Unit,
    onSelect: (Boolean) -> Unit,
    onDoubleTap: () -> Unit,
    onMoving: (Boolean) -> Unit,
) {
    val viewfinderHeight = viewfinderWidth / viewfinderAspect
    val rest = DualLayout.bubble(corner, size, viewfinderAspect).center()
    // Only while a finger drags it or it springs: at rest the state decides, so touch area and drawn bubble never
    // drift apart (a move cut short by a rebind or a new frame lands where the engine draws it).
    var moving by remember { mutableStateOf(false) }
    val currentOnMoving by rememberUpdatedState(onMoving)
    LaunchedEffect(moving) { currentOnMoving(moving) }
    // Gone mid-move (dual ended): nothing moves any more.
    DisposableEffect(Unit) { onDispose { currentOnMoving(false) } }
    // Outlives a restart of the drag block (new size), so a spring cut short by a new drag sees it.
    var dragging by remember { mutableStateOf(false) }
    val center = remember { Animatable(rest, Offset.VectorConverter) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val currentRest by rememberUpdatedState(rest)
    // Read by the gesture blocks, which outlive a new size: a restart per step would end the pinch after one.
    val currentSize by rememberUpdatedState(size)
    val currentOnResize by rememberUpdatedState(onResize)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val currentSelected by rememberUpdatedState(selected)
    val currentOnSelect by rememberUpdatedState(onSelect)
    // Bumped by every touch on the selected bubble's controls, which starts the timeout over; a held handle stops it.
    var touched by remember { mutableIntStateOf(0) }
    var handleHeld by remember { mutableStateOf(false) }
    LaunchedEffect(selected, touched, handleHeld) {
        if (selected && !handleHeld) {
            delay(SELECTION_TIMEOUT_MS)
            currentOnSelect(false)
        }
    }
    val select = stringResource(R.string.dual_bubble_select)
    val description = stringResource(R.string.dual_bubble)
    val larger = stringResource(R.string.dual_bubble_larger)
    val smaller = stringResource(R.string.dual_bubble_smaller)
    val previousLook = stringResource(R.string.dual_bubble_style_previous)
    val nextLook = stringResource(R.string.dual_bubble_style_next)
    val currentStyle by rememberUpdatedState(style)
    val currentOnStyle by rememberUpdatedState(onStyle)
    fun resize(from: BubbleSize, steps: Int): BubbleSize {
        val target = from.stepped(steps)
        if (target != from) currentOnResize(target)
        return target
    }
    Box(
        Modifier
            .offset {
                val shown = if (moving) center.value else rest
                val rect = DualLayout.bubbleAt(shown.x, shown.y, size, viewfinderAspect)
                IntOffset((rect.left * viewfinderWidth.toPx()).roundToInt(), (rect.top * viewfinderHeight.toPx()).roundToInt())
            }
            .size(viewfinderWidth * size.scale, viewfinderHeight * size.scale)
            // The camera picture follows a frame or more late (camera pipeline); the outline shows at once where the
            // finger has the bubble.
            .then(if (moving) Modifier.border(MovingOutline, Color.White, RoundedCornerShape(percent = (style.cornerRatio * 50).roundToInt())) else Modifier)
            .testTag(DUAL_BUBBLE_TAG)
            .semantics {
                contentDescription = description
                // The pinch for TalkBack.
                customActions = listOf(
                    CustomAccessibilityAction(larger) { resize(currentSize, 1) != currentSize },
                    CustomAccessibilityAction(smaller) { resize(currentSize, -1) != currentSize },
                    CustomAccessibilityAction(nextLook) {
                        currentOnStyle(currentStyle.stepped(1))
                        true
                    },
                    CustomAccessibilityAction(previousLook) {
                        currentOnStyle(currentStyle.stepped(-1))
                        true
                    },
                )
                onClick(select) {
                    currentOnSelect(!currentSelected)
                    true
                }
            }
            // A tap waits for the double tap's window, which keeps swapping frame and bubble.
            .pointerInput(Unit) {
                detectTapGestures(onTap = { currentOnSelect(!currentSelected) }, onDoubleTap = { currentOnDoubleTap() })
            }
            .pointerInput(viewfinderWidth, viewfinderAspect) {
                var position = currentRest
                var nearest = corner
                fun release() {
                    dragging = false
                    val target = DualLayout.nearestCorner(position.x, position.y)
                    scope.launch {
                        var landed = false
                        try {
                            center.animateTo(DualLayout.bubble(target, currentSize, viewfinderAspect).center(), snapSpring) {
                                currentOnDrag(value.x, value.y)
                            }
                            landed = true
                            currentOnMove(target)
                        } finally {
                            // Cut short by anything but a new drag: back to where the state says.
                            if (!dragging) {
                                if (!landed) currentOnDrag(currentRest.x, currentRest.y)
                                moving = false
                            }
                        }
                    }
                }
                // A new size restarts this block mid-drag without end or cancel: the bubble still lands in a corner.
                try {
                    detectDragGestures(
                        onDragStart = {
                            // Grabbed at rest or in flight: it goes on from where it is shown.
                            position = if (moving) center.value else currentRest
                            nearest = DualLayout.nearestCorner(position.x, position.y)
                            dragging = true
                            moving = true
                            currentOnSelect(false)
                            scope.launch { center.snapTo(position) }
                        },
                        onDragEnd = ::release,
                        onDragCancel = ::release,
                    ) { change, amount ->
                        change.consume()
                        val moved = position + Offset(amount.x / viewfinderWidth.toPx(), amount.y / viewfinderHeight.toPx())
                        position = DualLayout.bubbleAt(moved.x, moved.y, currentSize, viewfinderAspect).center()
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
            }
            // Last, so it sees the moves first: once a second finger is down it consumes them, which cancels the
            // drag (the bubble springs back into its corner) and the double tap.
            .pointerInput(Unit) {
                awaitEachGesture {
                    var zoom = 1f
                    // Its own count, as the state comes back a frame later.
                    var sized = currentSize
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } < 2) continue
                        zoom *= event.calculateZoom()
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                        val steps = DualLayout.pinchSteps(zoom)
                        // While the cancelled drag springs back its target and the engine's resting corner differ;
                        // the pinch so far counts once it rests.
                        if (steps != 0 && !moving) {
                            // Each step starts over, so the size does not flicker around the threshold.
                            zoom = 1f
                            val target = resize(sized, steps)
                            if (target != sized) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            sized = target
                            touched++
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    )
    if (selected && !moving) {
        BubbleControls(
            rect = DualLayout.bubble(corner, size, viewfinderAspect),
            corner = corner,
            size = size,
            style = style,
            viewfinderWidth = viewfinderWidth,
            viewfinderHeight = viewfinderHeight,
            onResize = { target ->
                currentOnResize(target)
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            },
            onStyle = onStyle,
            onHeld = { handleHeld = it },
            onTouched = { touched++ },
        )
    }
}

/**
 * Handle and arrows of the selected bubble at [rect] in [corner]: the handle sits on its corner toward the
 * viewfinder middle and steps the [size] as it is pulled in or out, the arrows sit on its side toward the middle
 * (above a bubble in a bottom corner, whose lower part lies behind the controls) and step the [style].
 */
@Composable
private fun BubbleControls(
    rect: BubbleRect,
    corner: BubbleCorner,
    size: BubbleSize,
    style: BubbleStyle,
    viewfinderWidth: Dp,
    viewfinderHeight: Dp,
    onResize: (BubbleSize) -> Unit,
    onStyle: (BubbleStyle) -> Unit,
    onHeld: (Boolean) -> Unit,
    onTouched: () -> Unit,
) {
    val right = corner == BubbleCorner.TOP_RIGHT || corner == BubbleCorner.BOTTOM_RIGHT
    val bottom = corner == BubbleCorner.BOTTOM_LEFT || corner == BubbleCorner.BOTTOM_RIGHT
    val innerX = if (right) rect.left else rect.right
    val innerY = if (bottom) rect.top else rect.bottom
    val currentSize by rememberUpdatedState(size)
    val currentOnResize by rememberUpdatedState(onResize)
    val currentOnHeld by rememberUpdatedState(onHeld)
    val currentOnTouched by rememberUpdatedState(onTouched)
    val handle = stringResource(R.string.dual_bubble_handle)
    Box(
        Modifier
            .offset {
                val half = (ControlTarget / 2).roundToPx()
                IntOffset(
                    (innerX * viewfinderWidth.toPx()).roundToInt() - half,
                    (innerY * viewfinderHeight.toPx()).roundToInt() - half,
                )
            }
            .size(ControlTarget)
            .testTag(Control.BUBBLE_SIZE.name)
            .semantics { contentDescription = handle }
            .pointerInput(corner, viewfinderWidth, viewfinderHeight) {
                var grabbed = currentSize
                var inward = 0f
                try {
                    detectDragGestures(
                        onDragStart = {
                            grabbed = currentSize
                            inward = 0f
                            currentOnHeld(true)
                        },
                        onDragEnd = { currentOnHeld(false) },
                        onDragCancel = { currentOnHeld(false) },
                    ) { change, amount ->
                        change.consume()
                        // The bubble grows from its corner by the same fraction of width and height.
                        val x = (if (right) -amount.x else amount.x) / viewfinderWidth.toPx()
                        val y = (if (bottom) -amount.y else amount.y) / viewfinderHeight.toPx()
                        inward += (x + y) / 2f
                        val target = DualLayout.handleSize(grabbed, inward)
                        if (target != currentSize) currentOnResize(target)
                    }
                } finally {
                    currentOnHeld(false)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(HandleDot)
                .background(Color.White, CircleShape)
                .border(2.dp, Color.Black.copy(alpha = 0.4f), CircleShape),
        )
    }
    Row(
        Modifier.testTag(Control.BUBBLE_LOOK.name).offset {
            val width = (ControlTarget * 2 + ArrowGap).toPx()
            val x = ((rect.left + rect.width / 2f) * viewfinderWidth.toPx() - width / 2f)
                .coerceIn(0f, (viewfinderWidth.toPx() - width).coerceAtLeast(0f))
            val gap = (ControlTarget / 2).toPx()
            val y = innerY * viewfinderHeight.toPx() + if (bottom) -gap - ControlTarget.toPx() else gap
            IntOffset(x.roundToInt(), y.roundToInt())
        },
        horizontalArrangement = Arrangement.spacedBy(ArrowGap),
    ) {
        StyleArrow(R.drawable.ic_chevron_left, R.string.dual_bubble_style_previous) {
            onStyle(style.stepped(-1))
            currentOnTouched()
        }
        StyleArrow(R.drawable.ic_chevron_right, R.string.dual_bubble_style_next) {
            onStyle(style.stepped(1))
            currentOnTouched()
        }
    }
}

@Composable
private fun StyleArrow(icon: Int, label: Int, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(ControlTarget),
        colors = IconButtonDefaults.iconButtonColors(containerColor = overlayContainer(), contentColor = Color.White),
    ) {
        Icon(painter = painterResource(icon), contentDescription = stringResource(label))
    }
}
