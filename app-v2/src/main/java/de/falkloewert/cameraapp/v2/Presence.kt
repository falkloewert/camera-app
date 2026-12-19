package de.falkloewert.cameraapp.v2

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkOut
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/*
 * One rule for controls that come and go (docs/DESIGN-SYSTEM.md §7 „Kommen und Gehen“, Falk 2026-12-16): nothing pops, every change
 * fades over FADE_MS. A short wait that ends by itself (countdown, night shot) dims the fixed controls at the bottom
 * ([Presence.DIMMED]); a recording and everything floating over the viewfinder fade away. New modes use these two
 * helpers instead of a bare `if`.
 */

/** How long controls take to fade in, out or to dimmed. */
internal const val FADE_MS = 250

/** How a control's space opens and closes: fast off, soft landing, like the demo in #160 (Falk 2026-12-16). */
internal val SLIDE_EASING = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Alpha of a dimmed control: still to be made out, clearly not tappable. */
internal const val DIMMED_ALPHA = 0.3f

/**
 * Alpha of a locked rail button (#160): ruled out by the mode, yet tappable and read by TalkBack, a tap says why.
 * Material's „disabled“, a little stronger than [DIMMED_ALPHA], which takes no tap.
 */
internal const val LOCKED_ALPHA = 0.38f

internal enum class Presence { SHOWN, DIMMED, GONE }

/**
 * A control with a fixed place (bottom bar): its space always stays, so nothing jumps. [Presence.DIMMED] and
 * [Presence.GONE] take no tap and are skipped by TalkBack and the UI walk; once faded out it is not placed at all, so
 * it no longer covers what lies below (the dual bubble).
 */
@Composable
internal fun Presence(presence: Presence, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val target = when (presence) {
        Presence.SHOWN -> 1f
        Presence.DIMMED -> DIMMED_ALPHA
        Presence.GONE -> 0f
    }
    val alpha by animateFloatAsState(target, tween(FADE_MS), label = "presence")
    val placed = presence != Presence.GONE || alpha > 0f
    Box(
        modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { if (placed) placeable.place(0, 0) }
            }
            .graphicsLayer { this.alpha = alpha },
    ) { Locked(presence != Presence.SHOWN, content) }
}

/**
 * [content] takes no tap and is skipped by TalkBack and the UI walk while [locked]: dimmed, or on its way out (a rail
 * button still fading must not start anything in a countdown).
 */
@Composable
internal fun Locked(locked: Boolean, content: @Composable () -> Unit) {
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
 * neighbours glide instead of jump (the rail, #160). Vertical keeps no clip: badges and the lock reason reach out of
 * their place on purpose, and the fade already hides what glides. Vertical holds the content to the right end: a label
 * shrinking at the same time leaves the place wider for a moment, centred the button would slip left (the rail's timer).
 */
@Composable
internal fun <T : Any> FadeAway(
    value: T?,
    modifier: Modifier = Modifier,
    slide: Orientation? = null,
    content: @Composable (T) -> Unit,
) {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    val fade = tween<Float>(FADE_MS)
    val size = tween<IntSize>(FADE_MS, easing = SLIDE_EASING)
    AnimatedVisibility(
        visible = value != null,
        modifier = modifier,
        enter = when (slide) {
            Orientation.Vertical -> fadeIn(fade) + expandIn(size, expandFrom = Alignment.TopEnd, clip = false) { IntSize(it.width, 0) }
            Orientation.Horizontal -> fadeIn(fade) + expandHorizontally(size, expandFrom = Alignment.End)
            null -> fadeIn(fade)
        },
        exit = when (slide) {
            Orientation.Vertical -> fadeOut(fade) + shrinkOut(size, shrinkTowards = Alignment.TopEnd, clip = false) { IntSize(it.width, 0) }
            Orientation.Horizontal -> fadeOut(fade) + shrinkHorizontally(size, shrinkTowards = Alignment.End)
            null -> fadeOut(fade)
        },
    ) { Locked(value == null) { last?.let { content(it) } } }
}

/** Slide over the dock, retaining the last panel with input locked until it leaves the screen. */
@Composable
internal fun <T : Any> SlideUp(
    value: T?,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    val motion = tween<IntOffset>(FADE_MS, easing = SLIDE_EASING)
    AnimatedVisibility(
        visible = value != null,
        modifier = modifier,
        enter = slideInVertically(motion) { it },
        exit = slideOutVertically(motion) { it },
    ) { Locked(value == null) { last?.let { content(it) } } }
}

/**
 * A full-width bar that glides down from behind its top edge as [progress] runs from 0 to 1, and back up again.
 * Its slot grows with the bar, so anything offset by the same [progress] stays in step.
 */
@Composable
internal fun TopSlideBar(progress: State<Float>, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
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
