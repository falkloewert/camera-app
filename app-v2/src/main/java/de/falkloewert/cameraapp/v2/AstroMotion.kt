package de.falkloewert.cameraapp.v2

import kotlin.math.abs

/** Rotation rate at which the phone no longer counts as resting (rad/s, ~3.4 °/s). */
internal const val ASTRO_STILL_OMEGA = 0.06f

/** Linear acceleration allowed while resting (m/s², deviation from gravity). */
internal const val ASTRO_STILL_ACCEL = 0.35f

/** Rotation rate that counts as a real shake during the exposure (rad/s). */
internal const val ASTRO_SHAKE_OMEGA = 0.45f

/** Linear acceleration that counts as a real shake during the exposure (m/s²). */
internal const val ASTRO_SHAKE_ACCEL = 2.5f

/** How long the phone must rest before the 3 s countdown starts. */
internal const val ASTRO_STILL_CONFIRM_MS = 600L

/** How long a shake stays shown after the last strong motion sample. */
internal const val ASTRO_SHAKE_HOLD_MS = 1_500L

/** Smoothing of raw sensor readings: one jittery sample must not flip the state. */
private const val SMOOTHING = 0.35f

data class AstroMotionReading(val moving: Boolean, val shaking: Boolean, val stillForMs: Long)

/**
 * Turns raw gyroscope (angular rate magnitude) and accelerometer (deviation from 1 g) readings into the three
 * astro motion decisions (#224): resting long enough for the countdown, moving inside the countdown, and a real
 * shake during the exposure. Pure and clock-injected for JVM tests.
 */
class AstroMotionFilter(
    private val stillOmega: Float = ASTRO_STILL_OMEGA,
    private val stillAccel: Float = ASTRO_STILL_ACCEL,
    private val shakeOmega: Float = ASTRO_SHAKE_OMEGA,
    private val shakeAccel: Float = ASTRO_SHAKE_ACCEL,
    private val stillConfirmMs: Long = ASTRO_STILL_CONFIRM_MS,
    private val shakeHoldMs: Long = ASTRO_SHAKE_HOLD_MS,
) {
    private var omega = 0f
    private var accel = 0f
    private var stillSince: Long? = null
    private var lastShakeAt: Long? = null

    fun reset() {
        omega = 0f
        accel = 0f
        stillSince = null
        lastShakeAt = null
    }

    /** One sensor sample at [nowMs]; [omega] in rad/s, [accel] as |a| - 1 g in m/s². */
    fun update(omega: Float, accel: Float, nowMs: Long): AstroMotionReading {
        this.omega += (omega.coerceAtLeast(0f) - this.omega) * SMOOTHING
        this.accel += (abs(accel) - this.accel) * SMOOTHING
        val moving = this.omega > stillOmega || this.accel > stillAccel
        if (moving) {
            stillSince = null
        } else if (stillSince == null) {
            stillSince = nowMs
        }
        if (this.omega > shakeOmega || this.accel > shakeAccel) lastShakeAt = nowMs
        val shaking = lastShakeAt?.let { nowMs - it <= shakeHoldMs } == true
        val stillFor = stillSince?.let { nowMs - it } ?: 0L
        return AstroMotionReading(moving = moving, shaking = shaking, stillForMs = stillFor)
    }

    /** Resting long enough (and not shaking) for the countdown to begin. */
    fun ready(reading: AstroMotionReading): Boolean = !reading.moving && !reading.shaking && reading.stillForMs >= stillConfirmMs
}
