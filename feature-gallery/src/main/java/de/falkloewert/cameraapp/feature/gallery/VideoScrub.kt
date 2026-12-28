package de.falkloewert.cameraapp.feature.gallery

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Scrubbing precision gear controlled by how far the finger is lifted vertically above the bar:
 * [NORMAL] on the bar (horizontal speed sets precision), [SLOW] and [FINE] at fixed reduced scales.
 */
internal enum class ScrubGear { NORMAL, SLOW, FINE }

/** Result of one pointer move inside a [ScrubSession]. */
internal data class ScrubMove(
    val positionMs: Long,
    val gear: ScrubGear,
    val gearChanged: Boolean,
)

/**
 * Stateful math for one gallery video scrub gesture:
 * - Touching within [THUMB_DEAD_ZONE_DP] of the thumb keeps the exact frame; touching farther away jumps there first.
 * - On the bar ([ScrubGear.NORMAL]), dragging slowly smoothly reduces speed on a logarithmic curve, while reaching the
 *   bar ends always reaches 0% and 100%.
 * - Lifting the finger vertically above the bar locks into fixed [ScrubGear.SLOW] or [ScrubGear.FINE] gears (ignoring
 *   horizontal speed so the shown gear label always matches the actual sensitivity).
 * - Position accumulates in [Double] milliseconds so fine movements never stall from integer rounding.
 */
internal class ScrubSession(
    val durationMs: Long,
    val trackWidthDp: Float,
    startPositionMs: Long,
    downXDp: Float,
    private val anchorYDp: Float,
) {
    private val baseMsPerDp: Double = if (trackWidthDp > 0f && durationMs > 0L) durationMs.toDouble() / trackWidthDp else 0.0

    /** Strictly monotonic scales: 0 < fineScale < slowScale <= 0.5 < 1.0 (for any positive duration and width). */
    val fineScale: Double = if (baseMsPerDp <= 0.0) 1.0 else (FINE_TARGET_MS_PER_DP / baseMsPerDp).coerceIn(MIN_FINE_SCALE, MAX_FINE_SCALE)
    val slowScale: Double = if (baseMsPerDp <= 0.0) 1.0 else min(0.5, sqrt(fineScale))
    val barSlowScale: Double = if (baseMsPerDp <= 0.0) 1.0 else (BAR_SLOW_TARGET_MS_PER_DP / baseMsPerDp).coerceIn(fineScale, MAX_FINE_SCALE)

    var gear: ScrubGear = ScrubGear.NORMAL
        private set

    var positionDoubleMs: Double
        private set

    val positionMs: Long
        get() = positionDoubleMs.roundToLong().coerceIn(0L, durationMs.coerceAtLeast(0L))

    /** True when the initial touch jumped outside the thumb dead zone. */
    val jumpedOnDown: Boolean

    private var smoothedSpeedDpPerSec: Double? = null

    init {
        val clampedStart = startPositionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        if (durationMs <= 0L || trackWidthDp <= 0f) {
            positionDoubleMs = clampedStart.toDouble()
            jumpedOnDown = false
        } else {
            val thumbXDp = (clampedStart.toDouble() / durationMs) * trackWidthDp
            if (abs(downXDp - thumbXDp) > THUMB_DEAD_ZONE_DP) {
                positionDoubleMs = (downXDp / trackWidthDp).coerceIn(0f, 1f).toDouble() * durationMs
                jumpedOnDown = true
            } else {
                positionDoubleMs = clampedStart.toDouble()
                jumpedOnDown = false
            }
        }
    }

    /**
     * Advances the session by one pointer sample. [fingerXDp] is relative to the track's left edge, [fingerYDp] is in
     * the same vertical coordinate space as [anchorYDp] (smaller Y = higher on screen), [dxDp] is the horizontal step
     * since the previous sample, [dtMs] is the elapsed time since the previous sample.
     */
    fun move(fingerXDp: Float, fingerYDp: Float, dxDp: Float, dtMs: Long): ScrubMove {
        if (durationMs <= 0L || trackWidthDp <= 0f) {
            return ScrubMove(0L, gear, gearChanged = false)
        }
        val liftDp = (anchorYDp - fingerYDp).coerceAtLeast(0f)
        val nextGear = nextScrubGear(gear, liftDp)
        val changed = nextGear != gear
        gear = nextGear

        if (dtMs > 0L) {
            val instant = abs(dxDp).toDouble() / (dtMs / 1000.0)
            smoothedSpeedDpPerSec = smoothedSpeedDpPerSec?.let { prev ->
                val alpha = 1.0 - exp(-dtMs / VELOCITY_TAU_MS)
                prev + alpha * (instant - prev)
            } ?: instant
        }

        val maxMs = durationMs.toDouble()
        when (gear) {
            ScrubGear.NORMAL -> {
                if (fingerXDp <= 0f) {
                    positionDoubleMs = 0.0
                } else if (fingerXDp >= trackWidthDp) {
                    positionDoubleMs = maxMs
                } else if (dxDp != 0f) {
                    val speed = smoothedSpeedDpPerSec ?: FAST_SPEED_DP_S
                    val scale = velocityScale(speed, barSlowScale)
                    val u = ((speed - SLOW_SPEED_DP_S) / (FAST_SPEED_DP_S - SLOW_SPEED_DP_S)).coerceIn(0.0, 1.0)
                    val catchUp = edgeCatchUp(fingerXDp, dxDp, u)
                    positionDoubleMs = (positionDoubleMs + dxDp * baseMsPerDp * scale * catchUp).coerceIn(0.0, maxMs)
                }
            }
            ScrubGear.SLOW -> {
                positionDoubleMs = (positionDoubleMs + dxDp * baseMsPerDp * slowScale).coerceIn(0.0, maxMs)
            }
            ScrubGear.FINE -> {
                positionDoubleMs = (positionDoubleMs + dxDp * baseMsPerDp * fineScale).coerceIn(0.0, maxMs)
            }
        }
        return ScrubMove(positionMs, gear, changed)
    }

    /** Gently closes any lag between finger and thumb when moving briskly toward a track end in [ScrubGear.NORMAL]. */
    private fun edgeCatchUp(fingerXDp: Float, dxDp: Float, fastFraction: Double): Double {
        if (fastFraction <= 0.5) return 1.0
        val thumbXDp = (positionDoubleMs / durationMs) * trackWidthDp
        val prevFingerXDp = (fingerXDp - dxDp).coerceIn(0f, trackWidthDp)
        val raw = when {
            dxDp > 0f && prevFingerXDp > thumbXDp -> {
                val restFinger = (trackWidthDp - prevFingerXDp).toDouble().coerceAtLeast(1.0)
                val restThumb = (trackWidthDp - thumbXDp).coerceAtLeast(0.0)
                (restThumb / restFinger).coerceIn(1.0, MAX_CATCHUP_FACTOR)
            }
            dxDp < 0f && prevFingerXDp < thumbXDp -> {
                val restFinger = prevFingerXDp.toDouble().coerceAtLeast(1.0)
                val restThumb = thumbXDp.coerceAtLeast(0.0)
                (restThumb / restFinger).coerceIn(1.0, MAX_CATCHUP_FACTOR)
            }
            else -> 1.0
        }
        val blend = (fastFraction - 0.5) * 2.0
        return 1.0 + (raw - 1.0) * blend
    }

    companion object {
        const val THUMB_DEAD_ZONE_DP = 24f
        const val SLOW_LIFT_ENTER_DP = 64f
        const val SLOW_LIFT_EXIT_DP = 54f
        const val FINE_LIFT_ENTER_DP = 128f
        const val FINE_LIFT_EXIT_DP = 118f
        const val SLOW_SPEED_DP_S = 20.0
        const val FAST_SPEED_DP_S = 140.0
        const val VELOCITY_TAU_MS = 80.0
        const val FINE_TARGET_MS_PER_DP = 15.0
        const val BAR_SLOW_TARGET_MS_PER_DP = 30.0
        const val MAX_FINE_SCALE = 0.25
        const val MIN_FINE_SCALE = 0.002
        const val MAX_CATCHUP_FACTOR = 2.0
    }
}

/** Next vertical gear with 10 dp hysteresis at both thresholds. */
internal fun nextScrubGear(current: ScrubGear, liftDp: Float): ScrubGear = when (current) {
    ScrubGear.NORMAL -> when {
        liftDp >= ScrubSession.FINE_LIFT_ENTER_DP -> ScrubGear.FINE
        liftDp >= ScrubSession.SLOW_LIFT_ENTER_DP -> ScrubGear.SLOW
        else -> ScrubGear.NORMAL
    }
    ScrubGear.SLOW -> when {
        liftDp >= ScrubSession.FINE_LIFT_ENTER_DP -> ScrubGear.FINE
        liftDp < ScrubSession.SLOW_LIFT_EXIT_DP -> ScrubGear.NORMAL
        else -> ScrubGear.SLOW
    }
    ScrubGear.FINE -> when {
        liftDp < ScrubSession.SLOW_LIFT_EXIT_DP -> ScrubGear.NORMAL
        liftDp < ScrubSession.FINE_LIFT_EXIT_DP -> ScrubGear.SLOW
        else -> ScrubGear.FINE
    }
}

/**
 * Logarithmic smoothstep mapping from horizontal drag speed ([ScrubSession.SLOW_SPEED_DP_S]..[ScrubSession.FAST_SPEED_DP_S])
 * onto [barSlowScale]..1.0 so changes feel perceptually even across short and long videos.
 */
internal fun velocityScale(speedDpPerSec: Double, barSlowScale: Double): Double {
    val minScale = barSlowScale.coerceIn(ScrubSession.MIN_FINE_SCALE, 1.0)
    if (minScale >= 1.0) return 1.0
    val t = ((speedDpPerSec - ScrubSession.SLOW_SPEED_DP_S) / (ScrubSession.FAST_SPEED_DP_S - ScrubSession.SLOW_SPEED_DP_S)).coerceIn(0.0, 1.0)
    val smooth = t * t * (3.0 - 2.0 * t)
    return exp(ln(minScale) * (1.0 - smooth)).coerceIn(minScale, 1.0)
}
