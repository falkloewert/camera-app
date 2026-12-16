package de.falkloewert.cameraapp.v2

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics

/*
 * One rule for controls that come and go (docs/DESIGN-SYSTEM.md §7 „Kommen und Gehen“, Falk 2026-12-16): nothing pops, every change
 * fades over FADE_MS. A short wait that ends by itself (countdown, night shot) dims the fixed controls at the bottom
 * ([Presence.DIMMED]); a recording and everything floating over the viewfinder fade away. New modes use these two
 * helpers instead of a bare `if`.
 */

/** How long controls take to fade in, out or to dimmed. */
internal const val FADE_MS = 250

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
 * screen, locked, while it fades out. Its space goes with it.
 */
@Composable
internal fun <T : Any> FadeAway(value: T?, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    AnimatedVisibility(
        visible = value != null,
        modifier = modifier,
        enter = fadeIn(tween(FADE_MS)),
        exit = fadeOut(tween(FADE_MS)),
    ) { Locked(value == null) { last?.let { content(it) } } }
}
