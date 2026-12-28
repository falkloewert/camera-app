package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ExperimentalComposeApi
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.monotonicFrameClock
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Glide of the strip under the pill (`docs/DESIGN-SYSTEM.md` §7). */
internal val ModeSnap = tween<Float>(300, easing = CubicBezierEasing(0.2f, 0f, 0.2f, 1f))

/**
 * Where the strip of [ModeBar] stands and which mode was chosen last (#328). The user's choice leads: the strip glides
 * at once and the camera follows. Only when the glide is over and the app still shows another mode was the choice
 * refused, then the strip goes there. Keep one state above all screens with a mode bar, so a glide
 * survives the change from the camera to a guided series and back.
 */
@Stable
class ModeBarState internal constructor(private val scope: CoroutineScope) {
    /** In steps of the mode list, fractional while moving. */
    internal var position by mutableFloatStateOf(0f)
        private set

    private var ids: List<String> = emptyList()
    private var locked = -1
    private var active = 0
    private var target = 0
    private var enabled = true
    private var select: (String) -> Unit = {}

    /** The user's choice is under way: what the app reports meanwhile may be an earlier tap. */
    private var choosing = false
    private var dragging = false
    private var motion: Job? = null

    /** What the app shows, after every composition of the bar on screen. */
    internal fun update(ids: List<String>, activeId: String, enabled: Boolean, select: (String) -> Unit, locked: Int = -1) {
        this.select = select
        this.enabled = enabled
        active = ids.indexOf(activeId)
        if (ids != this.ids || locked != this.locked) {
            this.locked = locked
            // Other lens or world: another strip, nothing to glide from.
            this.ids = ids
            motion?.cancel()
            choosing = false
            dragging = false
            target = active
            position = active.toFloat()
        } else if (!choosing && !dragging && target != active) {
            target = active
            glide()
        }
    }

    /** Every tap counts, however soon after the last one (Falk 2026-12-24). */
    internal fun choose(index: Int) {
        if (!enabled || index !in ids.indices || index == target) return
        if (index == locked) return select(ids[index]) // Explain without moving the strip.
        target = index
        choosing = true
        glide()
        select(ids[index])
    }

    internal fun dragStarted() {
        motion?.cancel()
        dragging = true
    }

    internal fun dragBy(steps: Float) {
        position = (position + steps).coerceIn(0f, ids.lastIndex.coerceAtLeast(0).toFloat())
    }

    /** [fling] is the direction of a quick release, 0 lets the nearest mode win. The camera changes once it has settled. */
    internal fun dragStopped(fling: Int) {
        if (!dragging) return
        dragging = false
        val before = target
        target = when {
            !enabled -> active
            fling > 0 -> ceil(position).toInt()
            fling < 0 -> floor(position).toInt()
            else -> position.roundToInt()
        }
        if (target == locked) {
            // Continue past a rear-only mode in the direction of travel.
            val next = locked + (locked - before).compareTo(0)
            target = if (next in ids.indices) next else before
        }
        choosing = true
        glide(selectAtEnd = target != before && enabled)
    }

    /** Returns once no glide is under way. A new one started meanwhile counts too. */
    suspend fun awaitRest() {
        while (true) motion?.takeIf { it.isActive }?.join() ?: return
    }

    @OptIn(ExperimentalComposeApi::class)
    private fun glide(selectAtEnd: Boolean = false) {
        motion?.cancel()
        motion = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val end = target.toFloat()
            if (position != end) {
                withContext(SteadyClock(coroutineContext.monotonicFrameClock)) {
                    animate(position, end, animationSpec = ModeSnap) { value, _ -> position = value }
                }
            }
            if (selectAtEnd) select(ids[target])
            // The app needs a moment to show the new mode, usually far less than the glide.
            repeat(CONFIRM_FRAMES) { withFrameNanos { } }
            choosing = false
            if (target != active) {
                target = active
                glide()
            }
        }
    }

    private companion object {
        const val CONFIRM_FRAMES = 3
    }
}

/**
 * A long frame, like the one in which the screen answers the first tap after the start, holds the glide up instead of
 * making it leap (#374).
 */
private class SteadyClock(private val frames: MonotonicFrameClock) : MonotonicFrameClock {
    private var last = 0L
    private var time = 0L

    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = frames.withFrameNanos { now ->
        time = if (last == 0L) now else time + (now - last).coerceAtMost(MAX_STEP_NANOS)
        last = now
        onFrame(time)
    }

    private companion object {
        /** Two frames at 60 Hz. */
        const val MAX_STEP_NANOS = 34_000_000L
    }
}

@Composable
fun rememberModeBarState(): ModeBarState {
    val scope = rememberCoroutineScope()
    return remember(scope) { ModeBarState(scope) }
}
