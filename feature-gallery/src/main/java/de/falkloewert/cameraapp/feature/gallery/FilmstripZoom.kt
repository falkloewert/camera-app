package de.falkloewert.cameraapp.feature.gallery

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

/** Result of one frame tick in [FilmstripZoom]. */
internal data class ZoomTick(
    val zoomEntered: Boolean = false,
    val positionChanged: Boolean = false,
    val positionMs: Long = 0L,
)

/**
 * Pure state machine for the Apple-Photos-style expanding video filmstrip:
 * - At rest (`zoomProgress == 0`) the strip covers `[0, durationMs]`.
 * - Keeping the finger within [DWELL_RADIUS_DP] for [DWELL_TRIGGER_MS] zooms the strip smoothly into a finer window
 *   around the cursor while keeping the time under the cursor fixed (no lag, cursor always 1:1 with the finger).
 * - Touching inside [THUMB_DEAD_ZONE_DP] of the cursor preserves the exact frame via a grab offset; touching farther
 *   away jumps inside the *currently visible* window (also when re-grabbing mid-zoom-out).
 * - Pushing past the strip's left or right end (into the `‹`/`›` margin) pans the zoomed window smoothly while keeping
 *   [cursorFrac] clamped to `0..1`.
 * - Releasing zooms smoothly back out to `[0, durationMs]` along nested windows so [cursorFrac] stays in `0..1` at
 *   every intermediate frame.
 */
internal class FilmstripZoom {
    var durationMs: Long = 0L
        private set
    var zoomProgress: Double = 0.0
        private set
    var windowStartMs: Double = 0.0
        private set
    var visibleMs: Double = 0.0
        private set
    var positionDoubleMs: Double = 0.0
        private set
    var active: Boolean = false
        private set
    var zoomed: Boolean = false
        private set

    val positionMs: Long
        get() = positionDoubleMs.roundToLong().coerceIn(0L, durationMs.coerceAtLeast(0L))

    /** Visual cursor position on the strip, strictly inside `[0f, 1f]`. */
    val cursorFrac: Float
        get() = if (visibleMs <= 0.0) 0f else ((positionDoubleMs - windowStartMs) / visibleMs).toFloat().coerceIn(0f, 1f)

    /** True while a frame loop needs to advance dwell detection, zoom animation or edge scrolling. */
    val needsTick: Boolean
        get() = active || zoomProgress > 0.0

    /** True while the strip is zoomed in enough to fetch high-resolution zoomed frames and lock SlowMotionRow. */
    val isZoomedIn: Boolean
        get() = zoomProgress > 0.01

    /** True when zoom animation has finished and no edge scroll is running (safe to decode exact zoomed frames). */
    val settledZoom: Boolean
        get() = active && zoomed && zoomProgress >= 0.999 && edgeOvershootDp() == 0f

    private var trackWidthDp: Float = 0f
    private var fingerXDp: Float = 0f
    private var grabOffsetFrac: Float = 0f
    private var grabEstablished: Boolean = false
    private var dwellXDp: Float = 0f
    private var dwellMs: Long = 0L
    private var panOutRatio: Double = 0.0

    /** Syncs idle playback/step position from the player when the user is not touching the strip. */
    fun syncFromPlayer(positionMs: Long, durationMs: Long) {
        if (active) return
        val safeDur = durationMs.coerceAtLeast(0L)
        if (safeDur != this.durationMs) {
            this.durationMs = safeDur
            if (zoomProgress <= 0.0) {
                windowStartMs = 0.0
                visibleMs = safeDur.toDouble()
            } else {
                visibleMs = computeVisibleMs(zoomProgress).coerceAtLeast(0.0)
                windowStartMs = windowStartMs.coerceIn(0.0, max(0.0, safeDur - visibleMs))
            }
        }
        positionDoubleMs = positionMs.coerceIn(0L, safeDur).toDouble()
    }

    /** Resets everything when switching to a different video or cancelling on rotation. */
    fun reset(positionMs: Long = 0L, durationMs: Long = 0L) {
        val safeDur = durationMs.coerceAtLeast(0L)
        this.durationMs = safeDur
        zoomProgress = 0.0
        windowStartMs = 0.0
        visibleMs = safeDur.toDouble()
        positionDoubleMs = positionMs.coerceIn(0L, safeDur).toDouble()
        active = false
        zoomed = false
        grabOffsetFrac = 0f
        grabEstablished = false
        dwellMs = 0L
        panOutRatio = 0.0
    }

    /**
     * Finger landed on the strip at [downXDp] (relative to strip's left edge, width [trackWidthDp]).
     * Returns true if the touch landed outside [THUMB_DEAD_ZONE_DP] and immediately jumped to a new position.
     */
    fun down(downXDp: Float, trackWidthDp: Float, livePositionMs: Long, liveDurationMs: Long): Boolean {
        val safeDur = liveDurationMs.coerceAtLeast(0L)
        this.trackWidthDp = trackWidthDp
        if (this.durationMs != safeDur) {
            this.durationMs = safeDur
            if (zoomProgress <= 0.0) {
                windowStartMs = 0.0
                visibleMs = safeDur.toDouble()
            } else {
                visibleMs = computeVisibleMs(zoomProgress)
                windowStartMs = windowStartMs.coerceIn(0.0, max(0.0, safeDur - visibleMs))
            }
        } else if (zoomProgress <= 0.0) {
            windowStartMs = 0.0
            visibleMs = safeDur.toDouble()
        }
        positionDoubleMs = livePositionMs.coerceIn(0L, safeDur).toDouble()
        fingerXDp = downXDp
        dwellXDp = downXDp
        dwellMs = 0L
        active = true
        // Re-grabbing while zooming back out stays in zoom seamlessly.
        zoomed = zoomProgress > 0.0 && canZoom()

        if (safeDur <= 0L || trackWidthDp <= 0f || visibleMs <= 0.0) {
            grabOffsetFrac = 0f
            grabEstablished = true
            return false
        }

        val currentThumbXDp = cursorFrac * trackWidthDp
        return if (abs(downXDp - currentThumbXDp) > THUMB_DEAD_ZONE_DP) {
            grabOffsetFrac = 0f
            grabEstablished = true
            val frac = (downXDp / trackWidthDp).coerceIn(0f, 1f)
            positionDoubleMs = (windowStartMs + frac * visibleMs).coerceIn(0.0, safeDur.toDouble())
            true
        } else {
            // Inside dead zone: defer grab offset until drag actually begins or dwell-zoom triggers,
            // because a playing video keeps advancing the cursor while the finger rests.
            grabOffsetFrac = 0f
            grabEstablished = false
            false
        }
    }

    /**
     * Called once dragging crosses touch slop (after a dead-zone touch) so the grab offset locks to the live cursor
     * position without any jump.
     */
    fun beginDrag(livePositionMs: Long) {
        if (!active || grabEstablished) return
        lockGrabOffset(livePositionMs)
    }

    /** Updates finger X position during drag. Returns the new seek position in ms. */
    fun moveTo(nextFingerXDp: Float, livePositionMs: Long): Long {
        if (!active || durationMs <= 0L || trackWidthDp <= 0f) return positionMs
        fingerXDp = nextFingerXDp
        if (!grabEstablished) lockGrabOffset(livePositionMs)
        if (abs(nextFingerXDp - dwellXDp) > DWELL_RADIUS_DP) {
            dwellXDp = nextFingerXDp
            dwellMs = 0L
        }
        val frac = fingerToCursorFrac(nextFingerXDp)
        positionDoubleMs = (windowStartMs + frac * visibleMs).coerceIn(0.0, durationMs.toDouble())
        return positionMs
    }

    /** Advances dwell detection, zoom animation and past-edge auto-scroll by [dtMs]. */
    fun tick(dtMs: Long, livePositionMs: Long = positionMs): ZoomTick {
        if (dtMs <= 0L || durationMs <= 0L) return ZoomTick()
        var zoomEntered = false
        var positionChanged = false
        val beforeMs = positionMs

        if (active) {
            // 1. Dwell-to-zoom trigger (covers both holding still and slow dragging).
            if (!zoomed && canZoom()) {
                dwellMs += dtMs
                if (dwellMs >= DWELL_TRIGGER_MS) {
                    if (!grabEstablished) lockGrabOffset(livePositionMs)
                    zoomed = true
                    zoomEntered = true
                }
            }

            // 2. Smooth zoom-in: keep exact time under the cursor fixed across every frame.
            if (zoomed && zoomProgress < 1.0) {
                val oldVisible = visibleMs
                val anchorFrac = cursorFrac.toDouble()
                zoomProgress = (zoomProgress + dtMs / ZOOM_DURATION_MS).coerceAtMost(1.0)
                val newVisible = computeVisibleMs(zoomProgress)
                val maxStart = max(0.0, durationMs - newVisible)
                windowStartMs = (windowStartMs + anchorFrac * (oldVisible - newVisible)).coerceIn(0.0, maxStart)
                visibleMs = newVisible
                // Re-pin position inside the new window without drifting.
                positionDoubleMs = (windowStartMs + anchorFrac * visibleMs).coerceIn(0.0, durationMs.toDouble())
            }

            // 3. Edge auto-scroll only when the finger is pushed past the strip's left/right end.
            val overshoot = edgeOvershootDp()
            if (zoomed && overshoot != 0f) {
                val rate = (abs(overshoot) / EDGE_RAMP_DP).coerceIn(0f, 1f)
                val dir = if (overshoot < 0f) -1.0 else 1.0
                val panMs = dir * rate * (visibleMs * EDGE_WINDOWS_PER_SEC) * (dtMs / 1000.0)
                val maxStart = max(0.0, durationMs - visibleMs)
                val nextStart = (windowStartMs + panMs).coerceIn(0.0, maxStart)
                if (nextStart != windowStartMs) {
                    windowStartMs = nextStart
                    val edgeFrac = if (overshoot < 0f) 0.0 else 1.0
                    positionDoubleMs = (windowStartMs + edgeFrac * visibleMs).coerceIn(0.0, durationMs.toDouble())
                    positionChanged = positionMs != beforeMs
                }
            }
        } else if (zoomProgress > 0.0) {
            // Smooth zoom-out along nested windows: cursor stays strictly inside 0..1 on every frame.
            zoomProgress = (zoomProgress - dtMs / ZOOM_DURATION_MS).coerceAtLeast(0.0)
            visibleMs = computeVisibleMs(zoomProgress)
            val slack = max(0.0, durationMs - visibleMs)
            windowStartMs = (panOutRatio * slack).coerceIn(0.0, slack)
        }

        return ZoomTick(zoomEntered = zoomEntered, positionChanged = positionChanged || positionMs != beforeMs, positionMs = positionMs)
    }

    /** Finger lifted or gesture cancelled: starts nested zoom-out back to `[0, durationMs]`. */
    fun up() {
        if (!active) return
        active = false
        zoomed = false
        dwellMs = 0L
        val slack = durationMs - visibleMs
        panOutRatio = if (slack > 1e-6) (windowStartMs / slack).coerceIn(0.0, 1.0) else 0.0
    }

    private fun lockGrabOffset(livePositionMs: Long) {
        positionDoubleMs = livePositionMs.coerceIn(0L, durationMs).toDouble()
        val fingerFrac = if (trackWidthDp > 0f) (fingerXDp / trackWidthDp).coerceIn(0f, 1f) else 0f
        grabOffsetFrac = cursorFrac - fingerFrac
        grabEstablished = true
    }

    private fun fingerToCursorFrac(xDp: Float): Float {
        if (trackWidthDp <= 0f) return 0f
        return (xDp / trackWidthDp + grabOffsetFrac).coerceIn(0f, 1f)
    }

    /** Negative when effective cursor X is left of 0, positive when right of [trackWidthDp], 0 inside the strip. */
    private fun edgeOvershootDp(): Float {
        if (trackWidthDp <= 0f) return 0f
        val effectiveX = fingerXDp + grabOffsetFrac * trackWidthDp
        return when {
            effectiveX < 0f -> effectiveX
            effectiveX > trackWidthDp -> effectiveX - trackWidthDp
            else -> 0f
        }
    }

    private fun canZoom(): Boolean = durationMs >= MIN_ZOOM_DURATION_MS

    internal fun targetZoomedWindowMs(): Double =
        if (durationMs < MIN_ZOOM_DURATION_MS) durationMs.toDouble()
        else min(durationMs / MIN_ZOOM_FACTOR, MAX_ZOOMED_WINDOW_MS)

    private fun computeVisibleMs(progress: Double): Double {
        if (durationMs <= 0L) return 0.0
        val p = progress.coerceIn(0.0, 1.0)
        if (p <= 0.0) return durationMs.toDouble()
        val eased = 1.0 - (1.0 - p) * (1.0 - p) * (1.0 - p) // cubic ease-out
        val target = targetZoomedWindowMs().coerceIn(1.0, durationMs.toDouble())
        return durationMs.toDouble() * (target / durationMs.toDouble()).pow(eased)
    }

    companion object {
        const val THUMB_DEAD_ZONE_DP = 24f
        const val DWELL_RADIUS_DP = 14f
        const val DWELL_TRIGGER_MS = 380L
        const val ZOOM_DURATION_MS = 250.0 // matches Presence.FADE_MS
        const val MIN_ZOOM_DURATION_MS = 1_500L
        const val MIN_ZOOM_FACTOR = 3.0
        const val MAX_ZOOMED_WINDOW_MS = 4_000.0
        const val EDGE_RAMP_DP = 48f
        const val EDGE_WINDOWS_PER_SEC = 0.85
    }
}

/**
 * Picks a clean time step for overview/zoomed thumbnail quantization so minor duration updates (MediaStore -> player)
 * reuse the same cached frame buckets.
 */
internal fun frameBucketMs(visibleMs: Double, tileCount: Int): Long {
    if (visibleMs <= 0.0 || tileCount <= 0) return 500L
    val raw = visibleMs / (tileCount * 2.0)
    return BUCKETS_MS.firstOrNull { it >= raw } ?: BUCKETS_MS.last()
}

private val BUCKETS_MS = longArrayOf(50L, 100L, 200L, 250L, 500L, 1_000L, 2_000L, 5_000L, 10_000L, 30_000L, 60_000L)
