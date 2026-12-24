package de.falkloewert.cameraapp.core.camera

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Longest total exposure of one astro shot (#224): 4 minutes. Like Google's astro cap a product limit, not physics:
 * stacking gain grows only with sqrt(time), while heat, battery use and drift grow, so four minutes (~200 frames)
 * is the pragmatic sweet spot.
 */
const val ASTRO_MAX_DURATION_MS = 240_000L

/** Shortest total exposure: a bright scene does not need to hold the user longer. */
const val ASTRO_MIN_DURATION_MS = 10_000L

/** On a manual stop the last 1.5 s are left out: the hand picking the phone up must not spoil the picture. */
const val ASTRO_STOP_BUFFER_MS = 1_500L

/** Mean luminance (0..255) the plan aims for when the rest light is unknown or extremely dark. */
private const val ASTRO_TARGET_LUMA = 32f

/** Smallest luma the duration formula divides by, so a black frame gives the maximum duration, not infinity. */
private const val ASTRO_MIN_LUMA = 0.5f

/** A luma of 32 at 10 s; darker scenes wait with the square of the darkness, up to [ASTRO_MAX_DURATION_MS]. */
private const val ASTRO_BASE_DURATION_MS = 10_000L

/** One stacked frame aims at this exposure time; the ISO follows the auto exposure so every frame is exposed alike. */
private const val ASTRO_FRAME_EXPOSURE_NS = 1_000_000_000L

/** Shortest manual exposure the pipeline requests (the camera's own minimum is usually far below). */
internal const val ASTRO_MIN_FRAME_EXPOSURE_NS = 1_000_000L

/** Render of the running stack: last completed frame, downscaled. */
data class AstroCapture(
    val elapsedMs: Long = 0L,
    val totalMs: Long = 0L,
    val framesDone: Int = 0,
    val saving: Boolean = false,
    val shaking: Boolean = false,
    val preview: Bitmap? = null,
    val lastWakeMs: Long = 0L,
) {
    /** Share of the planned exposure done, 0..1; 0 while the plan is not known yet (no endless spinner). */
    val progress: Float get() = if (totalMs > 0) (elapsedMs.toFloat() / totalMs).coerceIn(0f, 1f) else 0f
}

/** Exposure plan of one astro run, derived from the first auto-exposed frame. */
data class AstroPlan(
    val totalMs: Long,
    val frameExposureNs: Long,
    val iso: Int,
    val frameIntervalMs: Long,
    val frameCount: Int,
)

/**
 * Total exposure in ms for a frame with [meanLuma] (0..255): darker rest light, longer exposure, at most 4 min.
 * The curve is calibrated on the Pixel 9 Pro (#224, log `Astro plan: luma=… total=…ms`): a lit room (luma ~45-78)
 * stays at [ASTRO_MIN_DURATION_MS], a dark desk (luma ~4.4) reaches [ASTRO_MAX_DURATION_MS]. It rises with the
 * square of the darkness because noise falls only with the square root of the stacked frames; a purely linear
 * curve left a covered lens at ~1 min instead of using the budget.
 */
fun astroDurationMs(meanLuma: Float): Long {
    val luma = meanLuma.takeIf { it.isFinite() }?.coerceAtLeast(ASTRO_MIN_LUMA) ?: ASTRO_MIN_LUMA
    val ratio = ASTRO_TARGET_LUMA / luma
    val raw = ASTRO_BASE_DURATION_MS * ratio * ratio
    return raw.toLong().coerceIn(ASTRO_MIN_DURATION_MS, ASTRO_MAX_DURATION_MS)
}

/**
 * Builds the plan from the first auto-exposed frame: [meanLuma] picks the total duration, the auto exposure's
 * exposure time and ISO are carried over into a mostly fixed ~1 s manual frame (ISO scaled, clamped to the sensor's
 * range; in bright scenes the exposure is shortened instead, so the frame never overexposes).
 */
fun planAstro(
    meanLuma: Float,
    aeExposureNs: Long,
    aeIso: Int,
    maxExposureNs: Long,
    sensitivityRange: IntRange,
): AstroPlan {
    val minIso = sensitivityRange.first.coerceAtLeast(1)
    val maxIso = sensitivityRange.last.coerceAtLeast(minIso)
    val product = aeExposureNs.coerceAtLeast(ASTRO_MIN_FRAME_EXPOSURE_NS).toDouble() * aeIso.coerceAtLeast(1).toDouble()
    val maxFrameNs = maxExposureNs.coerceAtLeast(ASTRO_MIN_FRAME_EXPOSURE_NS)
    val wantedExposureNs = ASTRO_FRAME_EXPOSURE_NS.coerceAtMost(maxFrameNs)
    var exposureNs = wantedExposureNs
    var iso = (product / exposureNs).roundToInt().coerceIn(minIso, maxIso)
    // Bright daylight: even the lowest ISO would overexpose a whole second, so shorten the frame instead.
    if (product / exposureNs < minIso) {
        iso = minIso
        exposureNs = (product / minIso).toLong().coerceIn(ASTRO_MIN_FRAME_EXPOSURE_NS, maxFrameNs)
    }
    val totalMs = astroDurationMs(meanLuma)
    val intervalMs = maxOf(1_000L, ceil(exposureNs / 1_000_000.0).toLong() + ASTRO_FRAME_OVERHEAD_MS)
    val frameCount = ceil(totalMs.toDouble() / intervalMs).toInt().coerceAtLeast(1)
    return AstroPlan(totalMs, exposureNs, iso, intervalMs, frameCount)
}

/** Time between frames beyond the exposure: sensor readout and our stacking on the CPU. */
private const val ASTRO_FRAME_OVERHEAD_MS = 200L

/** Mean of a Y plane (0..255). */
fun meanLuma(y: ByteArray, width: Int, height: Int): Float {
    val n = width * height
    if (n <= 0 || y.size < n) return 0f
    var sum = 0L
    for (i in 0 until n) sum += y[i].toInt() and 0xFF
    return sum.toFloat() / n
}

/** Packed I420 frame of one astro capture. */
class AstroYuv(val width: Int, val height: Int, val y: ByteArray, val u: ByteArray, val v: ByteArray) {
    init {
        require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0) { "astro frame size must be even and positive" }
        require(y.size == width * height && u.size == width * height / 4 && v.size == width * height / 4) { "plane size mismatch" }
    }
}

/**
 * Running mean of the astro frames (#224). The sum of all frames is kept incrementally; the newest frames also
 * stay in a small ring, so a manual stop can take the last [ASTRO_STOP_BUFFER_MS] back out (the hand lifting the
 * phone). At least one frame always remains, so an early stop still has a result.
 */
class AstroStacker(val width: Int, val height: Int, private val maxBufferedFrames: Int = 4) {
    private val ySum = IntArray(width * height)
    private val uSum = IntArray(width * height / 4)
    private val vSum = IntArray(width * height / 4)
    private val buffered = ArrayDeque<Pair<AstroYuv, Long>>()

    var count: Int = 0
        private set

    /** Adds a frame that finished at [endedAtMs]; returns the frames now in the stack. */
    fun add(frame: AstroYuv, endedAtMs: Long): Int {
        require(frame.width == width && frame.height == height) { "frame size mismatch" }
        addPlanes(frame, +1)
        count++
        buffered.addLast(frame to endedAtMs)
        while (buffered.size > maxBufferedFrames) buffered.removeFirst()
        return count
    }

    /**
     * Takes the frames that finished within [bufferMs] before [nowMs] back out of the stack, newest first; the last
     * remaining frame stays. Returns how many were discarded.
     */
    fun discardRecent(nowMs: Long, bufferMs: Long = ASTRO_STOP_BUFFER_MS): Int {
        var discarded = 0
        while (buffered.isNotEmpty() && count > 1 && nowMs - buffered.last().second <= bufferMs) {
            val (frame, _) = buffered.removeLast()
            addPlanes(frame, -1)
            count--
            discarded++
        }
        return discarded
    }

    /** Mean of the stacked frames; zero planes if nothing was added. */
    fun average(): AstroYuv {
        val n = count.coerceAtLeast(1)
        val y = ByteArray(ySum.size) { ((ySum[it] + n / 2) / n).coerceIn(0, 255).toByte() }
        val u = ByteArray(uSum.size) { ((uSum[it] + n / 2) / n).coerceIn(0, 255).toByte() }
        val v = ByteArray(vSum.size) { ((vSum[it] + n / 2) / n).coerceIn(0, 255).toByte() }
        return AstroYuv(width, height, y, u, v)
    }

    private fun addPlanes(frame: AstroYuv, sign: Int) {
        for (i in ySum.indices) ySum[i] += sign * (frame.y[i].toInt() and 0xFF)
        for (i in uSum.indices) uSum[i] += sign * (frame.u[i].toInt() and 0xFF)
        for (i in vSum.indices) vSum[i] += sign * (frame.v[i].toInt() and 0xFF)
    }
}

/**
 * Whether a shake seen at [lastShakeAtMs] (elapsed since the capture start) deserves the one-time hint after
 * saving. On a manual stop, shakes in the last [ASTRO_STOP_BUFFER_MS] do not count: that is the phone being picked
 * up, and those frames were discarded anyway.
 */
fun astroShakeWarning(lastShakeAtMs: Long?, stopElapsedMs: Long, manualStop: Boolean): Boolean =
    lastShakeAtMs != null && (!manualStop || lastShakeAtMs < stopElapsedMs - ASTRO_STOP_BUFFER_MS)

/** Mean luma the progressive preview and the saved stack aim for after lifting a dark exposure. */
private const val ASTRO_OUTPUT_TARGET_LUMA = 72f

/** Largest digital lift of the stacked mean: noise is already reduced by the stack, but stays visible beyond this. */
private const val ASTRO_OUTPUT_MAX_GAIN = 12f

/**
 * Lifts a dark stacked mean towards a readable brightness (#224): the mean exposure of many frames keeps their
 * brightness, so a dark night frame would stay nearly black. Scales luma and chroma around neutral by the same
 * gain (at most [maxGain], never darkens); a bright stack is returned unchanged.
 */
fun liftAstroExposure(
    frame: AstroYuv,
    targetLuma: Float = ASTRO_OUTPUT_TARGET_LUMA,
    maxGain: Float = ASTRO_OUTPUT_MAX_GAIN,
): AstroYuv {
    val luma = meanLuma(frame.y, frame.width, frame.height)
    if (luma <= 0.01f) return frame
    val gain = (targetLuma / luma).coerceIn(1f, maxGain.coerceAtLeast(1f))
    if (gain <= 1.001f) return frame
    val y = ByteArray(frame.y.size) { (((frame.y[it].toInt() and 0xFF) * gain).roundToInt()).coerceIn(0, 255).toByte() }
    val u = ByteArray(frame.u.size) { (128f + ((frame.u[it].toInt() and 0xFF) - 128f) * gain).roundToInt().coerceIn(0, 255).toByte() }
    val v = ByteArray(frame.v.size) { (128f + ((frame.v[it].toInt() and 0xFF) - 128f) * gain).roundToInt().coerceIn(0, 255).toByte() }
    return AstroYuv(frame.width, frame.height, y, u, v)
}

/** Packs the planes as NV21 (`Y` then interleaved `VU`), the format `YuvImage` compresses. */
fun AstroYuv.toNv21(): ByteArray {
    val luma = width * height
    val chromaWidth = width / 2
    val chromaHeight = height / 2
    val out = ByteArray(luma + chromaWidth * chromaHeight * 2)
    y.copyInto(out, 0, 0, luma)
    var index = luma
    for (row in 0 until chromaHeight) {
        for (col in 0 until chromaWidth) {
            val i = row * chromaWidth + col
            out[index++] = v[i]
            out[index++] = u[i]
        }
    }
    return out
}
