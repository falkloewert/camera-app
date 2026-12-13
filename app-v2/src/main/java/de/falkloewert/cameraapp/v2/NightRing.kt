package de.falkloewert.cameraapp.v2

import de.falkloewert.cameraapp.core.camera.NightTimes
import kotlin.math.exp
import kotlin.math.max

/**
 * How full the ring around the shutter is during a night shot (#142). It has one part per step of the pipeline,
 * sized by how long each is expected to take: exposing runs on the clock, processing on the clock pushed on by the
 * camera's percent, saving on the clock again. Only the camera starting the next step moves the ring into the next
 * part; a step that takes longer than expected slows down short of its end instead of stopping or running on.
 * What the ring shows glides towards that, so a jump in percent does not snap, and fills up quickly once the photo
 * is saved, also when that comes early.
 */
internal class NightRingClock(private val startMs: Long) {
    private var processingAt: Long? = null
    private var processedAt: Long? = null
    private var lastMs = startMs
    private var shown = 0f

    /** Where the ring belongs at [nowMs]; [progress] is the camera's processing progress 0..1, null before it reports. */
    fun target(times: NightTimes?, progress: Float?, nowMs: Long): Float {
        val t = times ?: NIGHT_TIMES_UNKNOWN
        if (progress != null && processingAt == null) processingAt = nowMs
        if (progress != null && progress >= 1f && processedAt == null) processedAt = nowMs
        val capture = share(t.captureMs, t)
        val processing = share(t.processingMs, t)
        val save = share(NIGHT_SAVE_MS, t)
        val exposed = RING_BEFORE_SAVED * capture / (capture + processing + save)
        val processed = RING_BEFORE_SAVED * (capture + processing) / (capture + processing + save)
        processedAt?.let { return processed + (RING_BEFORE_SAVED - processed) * slowing(nowMs - it, NIGHT_SAVE_MS) }
        processingAt?.let {
            val done = max(progress ?: 0f, slowing(nowMs - it, t.processingMs))
            return exposed + (processed - exposed) * done
        }
        return exposed * slowing(nowMs - startMs, t.captureMs)
    }

    /**
     * What the ring shows at [nowMs]: eases towards [target] frame by frame and never runs backwards. Once [saved],
     * it runs to 1 quickly and returns exactly 1 when there.
     */
    fun step(times: NightTimes?, progress: Float?, saved: Boolean, nowMs: Long): Float {
        val goal = if (saved) 1f else target(times, progress, nowMs)
        val glideMs = if (saved) RING_FINISH_GLIDE_MS else RING_GLIDE_MS
        val glide = 1f - exp(-(nowMs - lastMs).coerceAtLeast(0) / glideMs)
        lastMs = nowMs
        shown = max(shown, shown + (goal - shown) * glide)
        if (saved && shown > 0.995f) shown = 1f
        return shown
    }
}

/** A step's part of the ring; a very short step still gets a visible part. */
private fun share(stepMs: Long, t: NightTimes): Float =
    max(stepMs.toFloat() / max(t.captureMs + t.processingMs + NIGHT_SAVE_MS, 1L), RING_MIN_PART)

/**
 * How far a step is after [elapsedMs] of an expected [expectedMs]: on time up to [RING_KNEE], then ever slower
 * towards [RING_STEP_CAP], so a step that runs over never reaches the next part on its own (a curve towards 1
 * would round to 1 in a float after a few times the estimate).
 */
private fun slowing(elapsedMs: Long, expectedMs: Long): Float {
    val x = elapsedMs.coerceAtLeast(0).toFloat() / max(expectedMs, 1L)
    val rest = RING_STEP_CAP - RING_KNEE
    return if (x <= RING_KNEE) x else RING_KNEE + rest * (1f - exp(-(x - RING_KNEE) / rest))
}

/** How full the ring gets before the photo is saved; the rest it fills quickly once it is. */
internal const val RING_BEFORE_SAVED = 0.97f
private const val RING_MIN_PART = 0.1f
private const val RING_KNEE = 0.8f
private const val RING_STEP_CAP = 0.98f
private const val RING_GLIDE_MS = 150f
private const val RING_FINISH_GLIDE_MS = 50f

/**
 * Saving the photo after the processing, which the camera's estimate leaves out: 2.2 to 2.5 s on the Pixel 9 Pro
 * (#142), longer while the phone is busy; the ring then fills the rest quickly once the photo is saved.
 */
internal const val NIGHT_SAVE_MS = 2_000L

/** How long a night shot takes from the press until saved, as the ring expects it. */
internal fun nightTotalMs(times: NightTimes?): Long = (times ?: NIGHT_TIMES_UNKNOWN).let { it.captureMs + it.processingMs + NIGHT_SAVE_MS }

/** Where the camera gives no estimate: what the Pixel 9 Pro takes in daylight (#142). */
private val NIGHT_TIMES_UNKNOWN = NightTimes(captureMs = 800, processingMs = 1_600)
