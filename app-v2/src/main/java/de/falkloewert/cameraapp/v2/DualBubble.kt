package de.falkloewert.cameraapp.v2

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.input.pointer.PointerEventPass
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
import de.falkloewert.cameraapp.core.camera.BubbleBorderColor
import de.falkloewert.cameraapp.core.camera.BubbleCorner
import de.falkloewert.cameraapp.core.camera.BubbleRect
import de.falkloewert.cameraapp.core.camera.BubbleSize
import de.falkloewert.cameraapp.core.camera.BubbleStyle
import de.falkloewert.cameraapp.core.camera.DualLayout
import de.falkloewert.cameraapp.core.ui.components.FadeAway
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
 * Selection of the dual bubble (Issue #70): while [selected], [BubbleControls] show its handle and arrows. It ends
 * [SELECTION_TIMEOUT_MS] after the last [touch], not while a finger [hold]s a control.
 */
@Stable
internal class BubbleSelection {
    var selected by mutableStateOf(false)
        private set
    internal var touched by mutableIntStateOf(0)
        private set
    internal var held by mutableStateOf(false)
        private set

    fun select(on: Boolean) {
        selected = on
        touched++
    }

    fun touch() {
        touched++
    }

    fun hold(on: Boolean) {
        held = on
        if (!on) touched++
    }
}

/** A [BubbleSelection] that lets go on its own after [SELECTION_TIMEOUT_MS]. */
@Composable
internal fun rememberBubbleSelection(): BubbleSelection {
    val selection = remember { BubbleSelection() }
    LaunchedEffect(selection.selected, selection.touched, selection.held) {
        if (selection.selected && !selection.held) {
            delay(SELECTION_TIMEOUT_MS)
            selection.select(false)
        }
    }
    return selection
}

/** Reports [onHold] true while any finger is down on the element, whatever gesture uses it. */
private fun Modifier.holding(onHold: (Boolean) -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        onHold(true)
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
            } while (event.changes.any { it.pressed })
        } finally {
            onHold(false)
        }
    }
}

/**
 * Touch area over the selfie bubble, which CameraX draws into the preview itself (see [DualLayout]). At rest it
 * sits where the engine draws it, in [corner]. The bubble follows the finger live ([onDrag], center in viewfinder
 * fractions), a tick marks when another corner becomes the nearest, and on release it springs into that corner
 * ([onMove] once it rests); [onMoving] tells when it leaves and reaches its rest. A double tap swaps frame and
 * bubble like on the viewfinder. A pinch with both fingers on the bubble steps its [size] ([onResize], a tick per
 * step, none while [recording]: the microphone would hear it). A tap toggles its [selection] (Issue #70), which
 * [BubbleControls] show above the camera controls; moving or swapping the bubble ends it.
 */
@Composable
internal fun DualBubble(
    corner: BubbleCorner,
    size: BubbleSize,
    style: BubbleStyle,
    looks: Set<BubbleStyle>,
    borderColor: BubbleBorderColor,
    selection: BubbleSelection,
    recording: Boolean,
    viewfinderWidth: Dp,
    viewfinderAspect: Float,
    onDrag: (x: Float, y: Float) -> Unit,
    onMove: (BubbleCorner) -> Unit,
    onResize: (BubbleSize) -> Unit,
    onStyle: (BubbleStyle) -> Unit,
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
    val currentRecording by rememberUpdatedState(recording)
    fun tick() {
        if (!currentRecording) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val select = stringResource(R.string.dual_bubble_select)
    val description = stringResource(R.string.dual_bubble)
    val larger = stringResource(R.string.dual_bubble_larger)
    val smaller = stringResource(R.string.dual_bubble_smaller)
    val previousLook = stringResource(R.string.dual_bubble_style_previous)
    val nextLook = stringResource(R.string.dual_bubble_style_next)
    val currentStyle by rememberUpdatedState(style)
    val currentLooks by rememberUpdatedState(looks)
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
            .then(if (moving && style.border) Modifier.border(MovingOutline, Color(borderColor.argb), RoundedCornerShape(percent = (style.cornerRatio * 50).roundToInt())) else Modifier)
            .testTag(DUAL_BUBBLE_TAG)
            .semantics {
                contentDescription = description
                // The pinch for TalkBack.
                customActions = listOf(
                    CustomAccessibilityAction(larger) { resize(currentSize, 1) != currentSize },
                    CustomAccessibilityAction(smaller) { resize(currentSize, -1) != currentSize },
                ) + if (looks.size < 2) emptyList() else listOf(
                    // Like the arrows: gone with only one look to show.
                    CustomAccessibilityAction(nextLook) {
                        currentOnStyle(currentStyle.steppedIn(currentLooks, 1))
                        true
                    },
                    CustomAccessibilityAction(previousLook) {
                        currentOnStyle(currentStyle.steppedIn(currentLooks, -1))
                        true
                    },
                )
                onClick(select) {
                    selection.select(!selection.selected)
                    true
                }
            }
            // A tap waits for the double tap's window, which keeps swapping frame and bubble; it toggles what the
            // selection was when the finger came down, so a timeout in that window does not select it again.
            .pointerInput(Unit) {
                var wasSelected = false
                detectTapGestures(
                    onPress = { wasSelected = selection.selected },
                    onTap = { selection.select(!wasSelected) },
                    onDoubleTap = {
                        selection.select(false)
                        currentOnDoubleTap()
                    },
                )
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
                            selection.select(false)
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
                            tick()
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
                            if (target != sized) tick()
                            sized = target
                            selection.touch()
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    )
}

/**
 * Handle and arrows of the [selection]ed bubble in [corner], in a viewfinder of [viewfinderWidth] laid over the
 * camera controls (the bubble's bottom corners lie behind them): the handle sits on its rounded corner toward the
 * viewfinder middle and steps the [size] as it is pulled in or out, the arrows sit on its side toward the middle
 * (above a bubble in a bottom corner) and step the [style] through the ticked [looks]. No tick while [recording].
 * They fade in and away with [visible] (Presence.kt).
 */
@Composable
internal fun BubbleControls(
    visible: Boolean,
    corner: BubbleCorner,
    size: BubbleSize,
    style: BubbleStyle,
    looks: Set<BubbleStyle>,
    selection: BubbleSelection,
    recording: Boolean,
    viewfinderWidth: Dp,
    viewfinderAspect: Float,
    onResize: (BubbleSize) -> Unit,
    onStyle: (BubbleStyle) -> Unit,
) {
    val viewfinderHeight = viewfinderWidth / viewfinderAspect
    val rect = DualLayout.bubble(corner, size, viewfinderAspect)
    val right = corner == BubbleCorner.TOP_RIGHT || corner == BubbleCorner.BOTTOM_RIGHT
    val bottom = corner == BubbleCorner.BOTTOM_LEFT || corner == BubbleCorner.BOTTOM_RIGHT
    val innerX = if (right) rect.left else rect.right
    val innerY = if (bottom) rect.top else rect.bottom
    val haptics = LocalHapticFeedback.current
    val currentSize by rememberUpdatedState(size)
    val currentOnResize by rememberUpdatedState(onResize)
    val currentRecording by rememberUpdatedState(recording)
    // Steps from a fast second tap build on the first, the state comes back a frame later.
    var shownStyle by remember { mutableStateOf(style) }
    LaunchedEffect(style) { shownStyle = style }
    val currentLooks by rememberUpdatedState(looks)
    fun stepStyle(steps: Int) {
        shownStyle = shownStyle.steppedIn(currentLooks, steps)
        onStyle(shownStyle)
        selection.touch()
    }
    val handle = stringResource(R.string.dual_bubble_handle)
    // Each fades at its own place: locked while fading out, they cover nothing else of the viewfinder.
    val present = true.takeIf { visible }
    FadeAway(
        present,
        Modifier
            .offset {
                val width = rect.width * viewfinderWidth.toPx()
                val height = rect.height * viewfinderHeight.toPx()
                // On the rounding, not on the corner of the frame around it: 45° into the arc.
                val inset = style.cornerRatio * minOf(width, height) / 2f * (1f - 1f / kotlin.math.sqrt(2f))
                val half = (ControlTarget / 2).toPx()
                IntOffset(
                    (innerX * viewfinderWidth.toPx() + (if (right) inset else -inset) - half).roundToInt(),
                    (innerY * viewfinderHeight.toPx() + (if (bottom) inset else -inset) - half).roundToInt(),
                )
            },
    ) {
        Box(
            Modifier
                .size(ControlTarget)
                .testTag(Control.BUBBLE_SIZE.name)
                .semantics { contentDescription = handle }
                // From the first touch on, so the selection cannot time out under a finger still within touch slop.
                .holding(selection::hold)
                .pointerInput(corner, viewfinderWidth, viewfinderHeight) {
                    var grabbed = currentSize
                    // Its own count, as the state comes back a frame later.
                    var shown = currentSize
                    var inward = 0f
                    detectDragGestures(
                        onDragStart = {
                            grabbed = currentSize
                            shown = grabbed
                            inward = 0f
                        },
                    ) { change, amount ->
                        change.consume()
                        // The bubble grows from its corner by the same fraction of width and height.
                        val x = (if (right) -amount.x else amount.x) / viewfinderWidth.toPx()
                        val y = (if (bottom) -amount.y else amount.y) / viewfinderHeight.toPx()
                        inward += (x + y) / 2f
                        val target = DualLayout.handleSize(grabbed, inward, shown)
                        if (target != shown) {
                            shown = target
                            currentOnResize(target)
                            if (!currentRecording) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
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
    }
    // One look alone leaves nothing to step to (the settings sheet ticks the looks).
    FadeAway(
        present.takeIf { looks.size > 1 },
        Modifier.offset {
            val width = (ControlTarget * 2 + ArrowGap).toPx()
            val x = ((rect.left + rect.width / 2f) * viewfinderWidth.toPx() - width / 2f)
                .coerceIn(0f, (viewfinderWidth.toPx() - width).coerceAtLeast(0f))
            val gap = (ControlTarget / 2).toPx()
            val y = innerY * viewfinderHeight.toPx() + if (bottom) -gap - ControlTarget.toPx() else gap
            IntOffset(x.roundToInt(), y.roundToInt())
        },
    ) {
        Row(
            Modifier
                .testTag(Control.BUBBLE_LOOK.name)
                .holding(selection::hold),
            horizontalArrangement = Arrangement.spacedBy(ArrowGap),
        ) {
            StyleArrow(R.drawable.ic_chevron_left, R.string.dual_bubble_style_previous) { stepStyle(-1) }
            StyleArrow(R.drawable.ic_chevron_right, R.string.dual_bubble_style_next) { stepStyle(1) }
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
