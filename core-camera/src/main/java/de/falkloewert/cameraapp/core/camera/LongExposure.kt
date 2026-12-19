package de.falkloewert.cameraapp.core.camera

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** A choice within Night. Ordinary Max and the timed Astro mode have no LongExposure. */
enum class LongExposure(val infinity: Boolean) {
    STARS(true), LIGHT_TRAILS(false), STAR_TRAILS(true),
}

val CameraUiState.stackScreenSaver: Boolean
    get() = longExposure != null && astroCapture?.let { !it.saving && it.elapsedMs - it.lastWakeMs >= 30_000L } == true

internal fun isStackSize(w: Int, h: Int) =
    w in 2..1920 && h in 2..1920 && w % 2 == 0 && h % 2 == 0 && w * h <= 1920 * 1440

/** Manual frames repeat as closely as possible for trails. Zero total means no deadline or frame quota. */
internal fun longExposurePlan(
    subject: LongExposure,
    meteredNs: Long,
    meteredIso: Int,
    exposureRange: LongRange,
    isoRange: IntRange,
): AstroPlan {
    require(exposureRange.first > 0 && !exposureRange.isEmpty() && isoRange.first > 0 && !isoRange.isEmpty())
    val product = meteredNs.toDouble() * meteredIso
    val targetNs = if (subject == LongExposure.LIGHT_TRAILS) 250_000_000L else 1_000_000_000L
    val ns = minOf(targetNs, (product / isoRange.first).toLong()).coerceIn(exposureRange)
    val iso = (product / ns).roundToInt().coerceIn(isoRange)
    // Keep CPU use bounded even in daylight. The session clamps the duration to the sensor limit.
    return AstroPlan(0L, ns, iso, maxOf(200L, ns / 1_000_000L), 0)
}

internal fun AstroPlan.expired(elapsedMs: Long) = totalMs > 0 && elapsedMs >= totalMs

internal data class Shift(val x: Int = 0, val y: Int = 0)

/**
 * Register against frame one so errors don't accumulate. Vote with separated 5x5 patches: a single moving
 * headlight must not drag the landscape along. Flat, repetitive and ambiguous patches have no vote.
 * For trails require texture across the patch (ignore isolated stars). Without consensus leave the frame
 * stationary, particularly useful on a tripod facing an otherwise empty sky.
 */
internal fun align(reference: AstroYuv, frame: AstroYuv, trails: Boolean): Shift {
    val w = reference.width
    val h = reference.height
    val radius = minOf(12, minOf(w, h) / 6)
    if (radius < 2) return Shift()
    val edge = radius + 2
    val stride = 2 * radius + 1
    val votes = IntArray(stride * stride)
    var valid = 0
    for (y in edge until h - edge step maxOf(5, h / 6)) {
        for (x in edge until w - edge step maxOf(5, w / 8)) {
            val center = y * w + x
            var min = 255
            var max = 0
            var sum = 0
            for (dy in -2..2) for (dx in -2..2) {
                val v = reference.y[center + dy * w + dx].unsigned()
                min = minOf(min, v)
                max = maxOf(max, v)
                sum += v
            }
            if (max - min < 16 || (trails && sum - 25 * min < 5 * (max - min))) continue
            var best = Int.MAX_VALUE
            var second = Int.MAX_VALUE
            var index = 0
            for (dy in -radius..radius) for (dx in -radius..radius) {
                val offset = dy * w + dx
                var error = 0
                for (row in -2..2) {
                    val start = center + row * w
                    for (i in start - 2..start + 2) {
                        error += abs(reference.y[i].unsigned() - frame.y[i + offset].unsigned())
                    }
                    if (error >= second) break
                }
                if (error < best) {
                    second = best
                    best = error
                    index = (dy + radius) * stride + dx + radius
                } else second = minOf(second, error)
            }
            if (best * 5 < second * 4 && best < 25 * 24) {
                votes[index]++
                valid++
            }
        }
    }
    val winner = votes.indices.maxBy { votes[it] }
    return if (votes[winner] >= 3 && votes[winner] * 2 > valid) {
        Shift(winner % stride - radius, winner / stride - radius)
    } else Shift()
}

private fun Byte.unsigned() = toInt() and 255

/**
 * One reference and fixed-size planes regardless of elapsed time. Maximum uses unsigned luma and the colour
 * of the brightest sample of each 2x2 chroma block. Mean halves its weights before an Int sum can overflow.
 * Only the worker touches these arrays. Cancellation drops the entire stack, including any partial row.
 */
internal class LongExposureStack(
    private val width: Int,
    private val height: Int,
    private val subject: LongExposure,
    private val weightLimit: Int = 4_000_000,
) {
    init {
        require(isStackSize(width, height))
        require(weightLimit in 2..4_000_000 && weightLimit % 2 == 0)
    }

    private val mean = subject == LongExposure.STARS
    private var reference: AstroYuv? = null
    private val y = IntArray(width * height)
    private val u = IntArray(width * height / 4)
    private val v = IntArray(u.size)
    private var weight = 0
    var count = 0
        private set

    fun add(frame: AstroYuv): Int {
        require(frame.width == width && frame.height == height)
        val shift = reference?.let { align(it, frame, !mean) } ?: Shift()
        if (reference == null) reference = frame
        if (mean && weight == weightLimit) {
            for (plane in arrayOf(y, u, v)) for (i in plane.indices) plane[i] = (plane[i] + 1) / 2
            weight /= 2
        }
        val chromaWidth = width / 2
        val cx = (shift.x + shift.x.sign) / 2
        val cy = (shift.y + shift.y.sign) / 2
        for (row in 0 until height step 2) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            for (col in 0 until width step 2) {
                val dst = row * width + col
                val src = (row + shift.y).coerceIn(0, height - 2) * width + (col + shift.x).coerceIn(0, width - 2)
                val c = row / 2 * chromaWidth + col / 2
                val sample = (row / 2 + cy).coerceIn(0, height / 2 - 1) * chromaWidth +
                    (col / 2 + cx).coerceIn(0, chromaWidth - 1)
                val a = frame.y[src].unsigned()
                val b = frame.y[src + 1].unsigned()
                val d = frame.y[src + width].unsigned()
                val e = frame.y[src + width + 1].unsigned()
                if (mean) {
                    y[dst] += a
                    y[dst + 1] += b
                    y[dst + width] += d
                    y[dst + width + 1] += e
                    u[c] += frame.u[sample].unsigned()
                    v[c] += frame.v[sample].unsigned()
                } else {
                    val peak = maxOf(maxOf(a, b), maxOf(d, e))
                    val old = maxOf(maxOf(y[dst], y[dst + 1]), maxOf(y[dst + width], y[dst + width + 1]))
                    if (count == 0 || peak > old) {
                        u[c] = frame.u[sample].unsigned()
                        v[c] = frame.v[sample].unsigned()
                    }
                    y[dst] = maxOf(y[dst], a)
                    y[dst + 1] = maxOf(y[dst + 1], b)
                    y[dst + width] = maxOf(y[dst + width], d)
                    y[dst + width + 1] = maxOf(y[dst + width + 1], e)
                }
            }
        }
        if (mean) weight++
        if (count < Int.MAX_VALUE) count++
        return count
    }

    fun result(): AstroYuv {
        check(count > 0)
        val n = if (mean) weight else 1
        fun plane(values: IntArray) = ByteArray(values.size) { ((values[it] + n / 2) / n).toByte() }
        return AstroYuv(width, height, plane(y), plane(u), plane(v))
    }
}
