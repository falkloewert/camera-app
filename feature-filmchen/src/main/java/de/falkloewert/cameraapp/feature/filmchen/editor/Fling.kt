package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animateDecay
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The timeline gliding on after a fast swipe (#336). A slower one stops where the finger leaves it, so the line can be
 * put on an exact place. Any touch in the editor stops the glide.
 *
 * [glide] moves the timeline by a way in px, false = its end is reached; [end] finishes the pan the swipe began.
 */
internal class Fling(
    private val scope: CoroutineScope,
    private val decay: DecayAnimationSpec<Float>,
    private val minVelocity: Float,
    private val glide: (Float) -> Boolean,
    private val end: () -> Unit,
) {
    private var job: Job? = null

    /** The latest touch stopped a glide: it only holds the timeline and neither selects nor sorts. */
    var caught = false
        private set

    /** The finger left the timeline at [velocity] px/s. */
    fun release(velocity: Float) {
        if (abs(velocity) < minVelocity) {
            end()
            return
        }
        job = scope.launch {
            var last = 0f
            AnimationState(0f, velocity).animateDecay(decay) {
                if (!glide(value - last)) cancelAnimation()
                last = value
            }
            job = null
            end()
        }
    }

    /** A finger came down somewhere in the editor. */
    fun touch() {
        val running = job
        caught = running != null
        if (running == null) return
        running.cancel()
        job = null
        end()
    }
}
