package de.falkloewert.cameraapp.feature.gallery

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Result of a move or idle tick inside [FineScrubSession]. */
internal data class ScrubStep(
    val positionMs: Long,
    val stripOpen: Boolean,
    val stripToggled: Boolean = false,
    val preloadDue: Boolean = false,
    val positionChanged: Boolean = false,
)

/**
 * Pure state machine for one gallery video scrub gesture combining:
 * - Normal mode: 1:1 Material 3 slider scrubbing via piecewise-linear anchor mapping ([mapAnchoredSlider]) so the thumb
 *   never jumps, never runs backward against the finger, and always reaches 0 and [durationMs].
 * - Fine filmstrip mode: opens after dwelling [DWELL_TRIGGER_MS] within [DWELL_RADIUS_DP] (for videos >=
 *   [MIN_STRIP_DURATION_MS]); moving right advances time at fine scale (`fineVisibleMs / stripWidthDp`), pushing past
 *   the slider ends auto-scrolls continuously, and a deliberate brisk swipe ([EXIT_SWIPE_DP] net within
 *   [EXIT_WINDOW_MS]) exits back to the normal slider without lifting the finger.
 */
internal class FineScrubSession(
    val durationMs: Long,
    val sliderWidthDp: Float,
    val stripWidthDp: Float,
    startPositionMs: Long,
    downXDp: Float,
    startTimeMs: Long,
) {
    /** Visible time span of the floating filmstrip when open. */
    val fineVisibleMs: Double =
        if (durationMs < MIN_STRIP_DURATION_MS) durationMs.toDouble()
        else min(durationMs / MIN_ZOOM_FACTOR, MAX_FINE_WINDOW_MS)

    val canOpenStrip: Boolean = durationMs >= MIN_STRIP_DURATION_MS && stripWidthDp > 0f && sliderWidthDp > 0f

    var stripOpen: Boolean = false
        private set

    var positionDoubleMs: Double
        private set

    val positionMs: Long
        get() = positionDoubleMs.roundToLong().coerceIn(0L, durationMs.coerceAtLeast(0L))

    /** True if the initial touch landed outside [THUMB_DEAD_ZONE_DP] and jumped immediately. */
    val jumpedOnDown: Boolean

    /** True once the dwell pre-warm point ([PRELOAD_DWELL_MS]) has been reached so frames decode ahead of opening. */
    var preloadStarted: Boolean = false
        private set

    private var anchorFingerDp: Float = downXDp.coerceIn(0f, sliderWidthDp.coerceAtLeast(0f))
    private var anchorThumbDp: Float = 0f
    private var anchorLocked: Boolean = false
    private var fingerXDp: Float = downXDp
    private var dwellXDp: Float = downXDp
    private var dwellStartMs: Long = startTimeMs
    private var lastTickMs: Long = startTimeMs

    // Sliding window of recent samples for brisk-swipe exit detection inside the open filmstrip.
    private val recent = ArrayDeque<Sample>()

    init {
        val clamped = startPositionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        if (durationMs <= 0L || sliderWidthDp <= 0f) {
            positionDoubleMs = clamped.toDouble()
            jumpedOnDown = false
            anchorLocked = true
        } else {
            val thumbDp = thumbDpOf(clamped.toDouble())
            if (abs(downXDp - thumbDp) > THUMB_DEAD_ZONE_DP) {
                val clampedX = downXDp.coerceIn(0f, sliderWidthDp)
                positionDoubleMs = (clampedX / sliderWidthDp).toDouble() * durationMs
                anchorFingerDp = clampedX
                anchorThumbDp = clampedX
                anchorLocked = true
                jumpedOnDown = true
            } else {
                positionDoubleMs = clamped.toDouble()
                anchorLocked = false
                jumpedOnDown = false
            }
        }
    }

    /** Locks the slider anchor once dragging crosses touch slop after a dead-zone touch. */
    fun beginDrag(livePositionMs: Long) {
        if (!anchorLocked) lockSliderAnchor(livePositionMs)
    }

    /** Processes a horizontal pointer move at [nextFingerXDp] and monotonic [uptimeMs]. */
    fun moveTo(nextFingerXDp: Float, uptimeMs: Long, livePositionMs: Long): ScrubStep {
        if (durationMs <= 0L || sliderWidthDp <= 0f) return ScrubStep(0L, stripOpen)
        val beforeMs = positionMs
        val dxDp = nextFingerXDp - fingerXDp
        fingerXDp = nextFingerXDp
        lastTickMs = max(lastTickMs, uptimeMs)

        if (!stripOpen) {
            if (!anchorLocked) lockSliderAnchor(livePositionMs)
            val thumbDp = mapAnchoredSlider(nextFingerXDp, anchorFingerDp, anchorThumbDp, sliderWidthDp)
            positionDoubleMs = (thumbDp / sliderWidthDp).toDouble() * durationMs
            if (abs(nextFingerXDp - dwellXDp) > DWELL_RADIUS_DP) {
                dwellXDp = nextFingerXDp
                dwellStartMs = uptimeMs
                preloadStarted = false
                return ScrubStep(positionMs, stripOpen = false, positionChanged = positionMs != beforeMs)
            }
            if (!canOpenStrip) return ScrubStep(positionMs, stripOpen = false, positionChanged = positionMs != beforeMs)
            val heldMs = (uptimeMs - dwellStartMs).coerceAtLeast(0L)
            var preloadDue = false
            if (!preloadStarted && heldMs >= PRELOAD_DWELL_MS) {
                preloadStarted = true
                preloadDue = true
            }
            if (heldMs >= DWELL_TRIGGER_MS) {
                stripOpen = true
                recent.clear()
                recent.addLast(Sample(uptimeMs, nextFingerXDp))
                return ScrubStep(
                    positionMs = positionMs,
                    stripOpen = true,
                    stripToggled = true,
                    preloadDue = preloadDue,
                    positionChanged = positionMs != beforeMs,
                )
            }
            return ScrubStep(positionMs, stripOpen = false, preloadDue = preloadDue, positionChanged = positionMs != beforeMs)
        }

        // Filmstrip open: advance time 1:1 with the fine strip scale (right = forward, same direction as slider).
        val msPerDp = if (stripWidthDp > 0f) fineVisibleMs / stripWidthDp else 0.0
        positionDoubleMs = (positionDoubleMs + dxDp * msPerDp).coerceIn(0.0, durationMs.toDouble())

        // Record sliding 100 ms displacement window to detect a deliberate brisk swipe out of the filmstrip.
        recent.addLast(Sample(uptimeMs, nextFingerXDp))
        val cutoff = uptimeMs - EXIT_WINDOW_MS
        while (recent.size > 1 && recent.first().timeMs < cutoff) recent.removeFirst()

        if (shouldExitBySwipe()) {
            stripOpen = false
            recent.clear()
            // Re-anchor smoothly at current finger & thumb position with zero jump, reset dwell timer.
            anchorFingerDp = nextFingerXDp.coerceIn(0f, sliderWidthDp)
            anchorThumbDp = thumbDpOf(positionDoubleMs)
            anchorLocked = true
            dwellXDp = nextFingerXDp
            dwellStartMs = uptimeMs
            preloadStarted = false
            return ScrubStep(
                positionMs = positionMs,
                stripOpen = false,
                stripToggled = true,
                positionChanged = positionMs != beforeMs,
            )
        }

        return ScrubStep(positionMs, stripOpen = true, positionChanged = positionMs != beforeMs)
    }

    /**
     * Advances time-based logic when no pointer move arrived (called on ~16 ms timeout):
     * - Pre-warm keyframes after [PRELOAD_DWELL_MS]
     * - Open filmstrip after [DWELL_TRIGGER_MS]
     * - Edge auto-scroll when the finger is pushed outside `[0, sliderWidthDp]` while the filmstrip is open.
     */
    fun tick(uptimeMs: Long, livePositionMs: Long): ScrubStep {
        if (durationMs <= 0L || sliderWidthDp <= 0f) return ScrubStep(0L, stripOpen)
        val dtMs = (uptimeMs - lastTickMs).coerceIn(0L, MAX_TICK_DT_MS)
        lastTickMs = max(lastTickMs, uptimeMs)
        val beforeMs = positionMs

        if (!stripOpen) {
            if (!canOpenStrip) return ScrubStep(positionMs, stripOpen = false)
            val heldMs = (uptimeMs - dwellStartMs).coerceAtLeast(0L)
            var preloadDue = false
            if (!preloadStarted && heldMs >= PRELOAD_DWELL_MS) {
                preloadStarted = true
                preloadDue = true
            }
            if (heldMs >= DWELL_TRIGGER_MS) {
                if (!anchorLocked) lockSliderAnchor(livePositionMs)
                stripOpen = true
                recent.clear()
                recent.addLast(Sample(uptimeMs, fingerXDp))
                return ScrubStep(
                    positionMs = positionMs,
                    stripOpen = true,
                    stripToggled = true,
                    preloadDue = preloadDue,
                    positionChanged = positionMs != beforeMs,
                )
            }
            return ScrubStep(positionMs, stripOpen = false, preloadDue = preloadDue)
        }

        // Filmstrip open: auto-scroll if finger is pushed past the slider's left or right end.
        val overshoot = edgeOvershootDp()
        if (overshoot != 0f && dtMs > 0L) {
            val rate = (abs(overshoot) / EDGE_RAMP_DP).coerceIn(0f, 1f)
            val dir = if (overshoot < 0f) -1.0 else 1.0
            val panMs = dir * rate * (fineVisibleMs * EDGE_WINDOWS_PER_SEC) * (dtMs / 1000.0)
            positionDoubleMs = (positionDoubleMs + panMs).coerceIn(0.0, durationMs.toDouble())
        }
        return ScrubStep(positionMs, stripOpen = true, positionChanged = positionMs != beforeMs)
    }

    private fun shouldExitBySwipe(): Boolean {
        if (recent.size < 2) return false
        val first = recent.first()
        val last = recent.last()
        val spanMs = last.timeMs - first.timeMs
        if (spanMs <= 0L) return false
        val netDx = last.xDp - first.xDp
        if (abs(netDx) < EXIT_SWIPE_DP) return false
        // Require consistent direction: total reversal must not dominate net displacement.
        var path = 0f
        var prev = first.xDp
        for (i in 1 until recent.size) {
            val cur = recent[i].xDp
            path += abs(cur - prev)
            prev = cur
        }
        return path <= abs(netDx) * 1.25f
    }

    private fun lockSliderAnchor(livePositionMs: Long) {
        positionDoubleMs = livePositionMs.coerceIn(0L, durationMs).toDouble()
        anchorFingerDp = fingerXDp.coerceIn(0f, sliderWidthDp)
        anchorThumbDp = thumbDpOf(positionDoubleMs)
        anchorLocked = true
    }

    private fun thumbDpOf(ms: Double): Float =
        if (durationMs <= 0L) 0f else ((ms / durationMs) * sliderWidthDp).toFloat().coerceIn(0f, sliderWidthDp)

    private fun edgeOvershootDp(): Float = when {
        fingerXDp < 0f -> fingerXDp
        fingerXDp > sliderWidthDp -> fingerXDp - sliderWidthDp
        else -> 0f
    }

    private data class Sample(val timeMs: Long, val xDp: Float)

    companion object {
        const val THUMB_DEAD_ZONE_DP = 24f
        const val DWELL_RADIUS_DP = 14f
        const val PRELOAD_DWELL_MS = 120L
        const val DWELL_TRIGGER_MS = 380L
        const val MIN_STRIP_DURATION_MS = 1_500L
        const val MIN_ZOOM_FACTOR = 3.0
        const val MAX_FINE_WINDOW_MS = 5_000.0
        const val EXIT_WINDOW_MS = 100L
        const val EXIT_SWIPE_DP = 48f
        const val EDGE_RAMP_DP = 48f
        const val EDGE_WINDOWS_PER_SEC = 0.85
        private const val MAX_TICK_DT_MS = 64L
    }
}

/**
 * Stateless piecewise-linear mapping from finger X to thumb X on `[0, width]` anchored at `(anchorFinger, anchorThumb)`:
 * - No jump at `x == anchorFinger` (`result == anchorThumb`).
 * - Strictly monotonic (positive slope everywhere, never moves backward against the finger).
 * - Always reaches `0` and `width` (even when `anchorFinger` is near an edge, guarded by 24 dp denominator floor).
 */
internal fun mapAnchoredSlider(x: Float, anchorFinger: Float, anchorThumb: Float, width: Float): Float {
    if (width <= 0f) return 0f
    val raw = if (x >= anchorFinger) {
        anchorThumb + (x - anchorFinger) * (width - anchorThumb) / max(width - anchorFinger, ANCHOR_EDGE_FLOOR_DP)
    } else {
        anchorThumb - (anchorFinger - x) * anchorThumb / max(anchorFinger, ANCHOR_EDGE_FLOOR_DP)
    }
    return raw.coerceIn(0f, width)
}

/**
 * Alpha-fade strength (`0f..1f`) on one end of the floating filmstrip based on how many dp of video continue past that
 * edge: `0f` as soon as the true start/end of the video is inside or flush with the strip, ramping smoothly over 40 dp.
 */
internal fun edgeFadeStrength(overflowMs: Double, msPerDp: Double, fadeDp: Float = EDGE_FADE_DP): Float {
    if (overflowMs <= 0.0 || msPerDp <= 0.0 || fadeDp <= 0f) return 0f
    return ((overflowMs / msPerDp) / fadeDp).toFloat().coerceIn(0f, 1f)
}

internal const val ANCHOR_EDGE_FLOOR_DP = 24f
internal const val EDGE_FADE_DP = 40f
