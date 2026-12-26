package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkOut
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import kotlin.math.roundToInt

/*
 * One rule for controls that come and go (docs/DESIGN-SYSTEM.md §7 „Kommen und Gehen“, Falk 2026-12-16): nothing pops, every change
 * fades over FADE_MS. A short wait that ends by itself (countdown, night shot) dims the fixed controls at the bottom
 * ([Presence.DIMMED]); a recording and everything floating over the viewfinder fade away. New modes use these two
 * helpers instead of a bare `if`.
 */

/** How long controls take to fade in, out or to dimmed. */
const val FADE_MS = 250

/** A switch turning on or off under the finger: at once, only the edge taken off (Falk 2026-12-23). */
const val TAP_MS = 80

/** How a control's space opens and closes: fast off, soft landing, like the demo in #160 (Falk 2026-12-16). */
val SLIDE_EASING = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Alpha of a dimmed control: still to be made out, clearly not tappable. */
internal const val DIMMED_ALPHA = 0.3f

/**
 * Alpha of a locked rail button (#160): ruled out by the mode, yet tappable and read by TalkBack, a tap says why.
 * Material's „disabled“, a little stronger than [DIMMED_ALPHA], which takes no tap.
 */
const val LOCKED_ALPHA = CameraUiMetrics.DisabledAlpha

enum class Presence { SHOWN, DIMMED, GONE }

/**
 * A control with a fixed place (bottom bar): its space always stays, so nothing jumps. [Presence.DIMMED] and
 * [Presence.GONE] take no tap and are skipped by TalkBack and the UI walk; once faded out it is not placed at all, so
 * it no longer covers what lies below (the dual bubble).
 */
@Composable
fun Presence(presence: Presence, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val target = when (presence) {
        Presence.SHOWN -> 1f
        Presence.DIMMED -> DIMMED_ALPHA
        Presence.GONE -> 0f
    }
    val alphaState = animateFloatAsState(target, tween(FADE_MS), label = "presence")
    val currentPresence = rememberUpdatedState(presence)
    val placed = remember {
        derivedStateOf { currentPresence.value != Presence.GONE || alphaState.value > 0f }
    }
    Box(
        modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { if (placed.value) placeable.place(0, 0) }
            }
            .graphicsLayer { this.alpha = alphaState.value },
    ) { Locked(presence != Presence.SHOWN, content) }
}

/**
 * [content] takes no tap and is skipped by TalkBack and the UI walk while [locked]: dimmed, or on its way out (a rail
 * button still fading must not start anything in a countdown).
 */
@Composable
fun Locked(locked: Boolean, content: @Composable () -> Unit) {
    Box(if (locked) Modifier.clearAndSetSemantics {} else Modifier) {
        content()
        // On top, so taps end here and never reach the control below.
        if (locked) {
            Box(
                Modifier.matchParentSize().pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                },
            )
        }
    }
}

/**
 * A control floating over the viewfinder: shown while [value] is not null, fades in and away; the last value stays on
 * screen, locked, while it fades out. Its space goes with it, at once, or along [slide] in the same time, so the
 * neighbours glide instead of jump (the rail, #160). The fade preserves rounded labels, and badges and lock reasons
 * can extend beyond their bounds. Vertical holds the content to the right end: a label
 * shrinking at the same time leaves the place wider for a moment, centred the button would slip left (the rail's timer).
 */
@Composable
fun <T : Any> FadeAway(
    value: T?,
    modifier: Modifier = Modifier,
    slide: Orientation? = null,
    durationMs: Int = FADE_MS,
    content: @Composable (T) -> Unit,
) {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    val size = tween<IntSize>(durationMs, easing = SLIDE_EASING)
    AnimatedVisibility(
        visible = value != null,
        modifier = modifier,
        enter = when (slide) {
            Orientation.Vertical -> expandIn(size, expandFrom = Alignment.TopEnd, clip = false) { IntSize(it.width, 0) }
            Orientation.Horizontal -> expandHorizontally(size, expandFrom = Alignment.End, clip = false)
            null -> EnterTransition.None
        },
        exit = when (slide) {
            Orientation.Vertical -> shrinkOut(size, shrinkTowards = Alignment.TopEnd, clip = false) { IntSize(it.width, 0) }
            Orientation.Horizontal -> shrinkHorizontally(size, shrinkTowards = Alignment.End, clip = false)
            null -> ExitTransition.None
        },
    ) {
        // Not fadeIn/fadeOut: their layer draws offscreen at the shrinking size and cut off the left end of a name
        // pill while it faded (Falk 2026-12-19). Alpha per draw call needs no layer bounds.
        val alpha = transition.animateFloat({ tween(durationMs) }, label = "fade") { if (it == EnterExitState.Visible) 1f else 0f }
        Box(Modifier.fadeAlpha { alpha.value }) { Locked(value == null) { last?.let { content(it) } } }
    }
}

/** Alpha without an offscreen layer, so content reaching past its bounds (labels, badges, reasons) is never cut off. */
fun Modifier.fadeAlpha(alpha: () -> Float) = graphicsLayer {
    this.alpha = alpha()
    compositingStrategy = CompositingStrategy.ModulateAlpha
}

/**
 * A full-width bar that glides down from behind its top edge as [progress] runs from 0 to 1, and back up again.
 * Its slot grows with the bar, so anything offset by the same [progress] stays in step.
 */
@Composable
fun TopSlideBar(progress: State<Float>, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .clipToBounds()
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minHeight = 0))
                val shown = (placeable.height * progress.value).roundToInt().coerceIn(0, placeable.height)
                layout(placeable.width, shown) {
                    placeable.place(0, shown - placeable.height)
                }
            },
    ) { content() }
}
