package de.falkloewert.cameraapp.core.camera

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** Never freeze a focus search mid-sweep when the sky has no contrast. Zero diopters means infinity. */
internal fun trailFocusDistance(focused: Boolean, distance: Float?): Float =
    if (focused && distance != null && distance.isFinite() && distance > 0f) distance else 0f

val CameraUiState.stackScreenSaver: Boolean
    get() = longExposure && astroCapture?.let { !it.saving && it.elapsedMs - it.lastWakeMs >= 30_000L } == true

internal fun isStackSize(w: Int, h: Int) =
    w in 2..1920 && h in 2..1920 && w % 2 == 0 && h % 2 == 0 && w * h <= 1920 * 1440

/** Variant of the long exposure mode (#135). */
enum class TrailKind(internal val targetNs: Long, internal val minIntervalMs: Long) {
    /** Fast lights: short frames follow each other directly, so the trail visibly grows and stays bright. */
    LIGHT(125_000_000L, 33L),

    /** Tripod: longer frames with less noise, focus at infinity, never aligned to the moving sky. */
    STARS(2_000_000_000L, 100L),
}

/**
 * Manual frames repeat as closely as possible for trails. Zero total means no deadline or frame quota. The interval
 * equals the exposure, so the sensor starts the next frame right away; [TrailKind.minIntervalMs] only bounds the CPU
 * use in daylight. The session clamps the duration to the sensor limit.
 */
internal fun longExposurePlan(
    kind: TrailKind,
    meteredNs: Long,
    meteredIso: Int,
    exposureRange: LongRange,
    isoRange: IntRange,
): AstroPlan {
    require(exposureRange.first > 0 && !exposureRange.isEmpty() && isoRange.first > 0 && !isoRange.isEmpty())
    val product = meteredNs.toDouble() * meteredIso
    val ns = minOf(kind.targetNs, (product / isoRange.first).toLong()).coerceIn(exposureRange)
    val iso = (product / ns).roundToInt().coerceIn(isoRange)
    return AstroPlan(0L, ns, iso, maxOf(kind.minIntervalMs, ns / 1_000_000L), 0)
}

/**
 * Dark time between the stacked frames, from the sensor's start timestamps: a frame lost anywhere (sensor, reader or
 * worker) shows up as a longer interval. One worker writes and reads.
 */
internal class TrailGaps {
    private var last = 0L
    private var intervals = 0
    private var sumNs = 0L
    private var maxNs = 0L

    fun add(startNs: Long) {
        if (last != 0L && startNs > last) {
            intervals++
            sumNs += startNs - last
            maxNs = maxOf(maxNs, startNs - last)
        }
        last = startNs
    }

    /** Mean and longest gap in ms for frames exposed [exposureNs] each. */
    fun meanMs(exposureNs: Long): Double = if (intervals == 0) 0.0 else ms(sumNs.toDouble() / intervals - exposureNs)

    fun maxMs(exposureNs: Long): Double = if (intervals == 0) 0.0 else ms(maxNs.toDouble() - exposureNs)

    private fun ms(ns: Double) = ns.coerceAtLeast(0.0) / 1_000_000
}

internal fun AstroPlan.expired(elapsedMs: Long) = totalMs > 0 && elapsedMs >= totalMs

internal data class Shift(val x: Int = 0, val y: Int = 0)

/**
 * Register against frame one so errors don't accumulate. Vote with separated 5x5 patches: a single moving
 * headlight must not drag the landscape along. Flat, repetitive and ambiguous patches have no vote.
 * Require texture across the patch (ignore isolated stars). Without consensus leave the frame
 * stationary, particularly useful on a tripod facing an otherwise empty sky.
 */
internal class FrameRegistration(private val reference: AstroYuv) {
    private val w = reference.width
    private val h = reference.height
    private val radius = minOf(12, minOf(w, h) / 6)
    private val centers = if (radius < 2) emptyList() else findPatches()

    // Pick a well-defined feature in each tile once. Sampling just its center misses sparse stars.
    private fun findPatches(): List<Int> = buildList {
        val edge = radius + 2
        val rows = maxOf(5, h / 6)
        val columns = maxOf(5, w / 8)
        val luma = reference.y
        for (top in edge until h - edge step rows) {
            for (left in edge until w - edge step columns) {
                var center = 0
                var contrast = 15
                for (y in top until minOf(h - edge, top + rows) step 2) {
                    for (x in left until minOf(w - edge, left + columns) step 2) {
                        val i = y * w + x
                        val a = luma[i].unsigned()
                        val b = luma[i + 1].unsigned()
                        val c = luma[i + w].unsigned()
                        val d = luma[i + w + 1].unsigned()
                        val range = maxOf(maxOf(a, b), maxOf(c, d)) - minOf(minOf(a, b), minOf(c, d))
                        if (range > contrast) {
                            center = i
                            contrast = range
                        }
                    }
                }
                if (center == 0) continue
                var min = 255
                var max = 0
                var sum = 0
                for (dy in -2..2) for (dx in -2..2) {
                    val v = luma[center + dy * w + dx].unsigned()
                    min = minOf(min, v)
                    max = maxOf(max, v)
                    sum += v
                }
                if (sum - 25 * min < 5 * (max - min)) continue
                add(center)
            }
        }
    }

    fun align(frame: AstroYuv): Shift {
        require(frame.width == w && frame.height == h)
        if (centers.size < 3) return Shift()
        val stride = 2 * radius + 1
        val votes = IntArray(stride * stride)
        var valid = 0
        for (center in centers) {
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
        val winner = votes.indices.maxBy { votes[it] }
        return if (votes[winner] >= 3 && votes[winner] * 2 > valid) {
            Shift(winner % stride - radius, winner / stride - radius)
        } else Shift()
    }
}

private fun Byte.unsigned() = toInt() and 255

/**
 * One reference and fixed-size planes regardless of elapsed time. Maximum uses unsigned luma and the colour
 * of the brightest sample of each 2x2 chroma block. Without [align] frames stack as they are.
 * Only the worker touches these arrays; a frame may be reused after [add]. Cancellation drops the entire stack,
 * including any partial row.
 */
internal class LongExposureStack(
    private val width: Int,
    private val height: Int,
    private val align: Boolean = true,
) {
    init {
        require(isStackSize(width, height))
    }

    private var registration: FrameRegistration? = null
    private val y = ByteArray(width * height)
    private val u = ByteArray(width * height / 4)
    private val v = ByteArray(u.size)
    var count = 0
        private set

    fun add(frame: AstroYuv): Int {
        require(frame.width == width && frame.height == height)
        if (count == 0) {
            frame.y.copyInto(y)
            frame.u.copyInto(u)
            frame.v.copyInto(v)
            if (align) registration = FrameRegistration(AstroYuv(width, height, frame.y.copyOf(), frame.u, frame.v))
            count = 1
            return count
        }
        val shift = registration?.align(frame) ?: Shift()
        val chromaWidth = width / 2
        val cx = (shift.x + shift.x.sign) / 2
        val cy = (shift.y + shift.y.sign) / 2
        for (row in 0 until height step 2) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val dstRow = row * width
            val srcRow = (row + shift.y).coerceIn(0, height - 2) * width
            val chromaRow = row / 2 * chromaWidth
            val sampleRow = (row / 2 + cy).coerceIn(0, height / 2 - 1) * chromaWidth
            for (col in 0 until width step 2) {
                val dst = dstRow + col
                val src = srcRow + (col + shift.x).coerceIn(0, width - 2)
                val a = frame.y[src].unsigned()
                val b = frame.y[src + 1].unsigned()
                val d = frame.y[src + width].unsigned()
                val e = frame.y[src + width + 1].unsigned()
                val oldA = y[dst].unsigned()
                val oldB = y[dst + 1].unsigned()
                val oldD = y[dst + width].unsigned()
                val oldE = y[dst + width + 1].unsigned()
                if (maxOf(maxOf(a, b), maxOf(d, e)) > maxOf(maxOf(oldA, oldB), maxOf(oldD, oldE))) {
                    val c = chromaRow + col / 2
                    val sample = sampleRow + (col / 2 + cx).coerceIn(0, chromaWidth - 1)
                    u[c] = frame.u[sample]
                    v[c] = frame.v[sample]
                }
                if (a > oldA) y[dst] = a.toByte()
                if (b > oldB) y[dst + 1] = b.toByte()
                if (d > oldD) y[dst + width] = d.toByte()
                if (e > oldE) y[dst + width + 1] = e.toByte()
            }
        }

        if (count < Int.MAX_VALUE) count++
        return count
    }

    fun result(): AstroYuv {
        check(count > 0)
        return AstroYuv(width, height, y.copyOf(), u.copyOf(), v.copyOf())
    }

    /**
     * Upright ARGB pixels at half size, turned clockwise by [rotationDegrees] (a multiple of 90; width and height
     * swap at 90 and 270). One pixel per chroma block averages its luma, so thin trails do not break up.
     */
    fun previewPixels(rotationDegrees: Int): IntArray {
        val w = width / 2
        val h = height / 2
        val out = IntArray(w * h)
        val turn = Math.floorMod(rotationDegrees, 360)
        for (row in 0 until h) {
            var dst: Int
            val step: Int
            when (turn) {
                90 -> { dst = h - 1 - row; step = h }
                180 -> { dst = (h - row) * w - 1; step = -1 }
                270 -> { dst = (w - 1) * h + row; step = -h }
                else -> { dst = row * w; step = 1 }
            }
            for (col in 0 until w) {
                val i = 2 * (row * width + col)
                val luma = (y[i].unsigned() + y[i + 1].unsigned() + y[i + width].unsigned() + y[i + width + 1].unsigned()) shr 2
                val cb = u[row * w + col].unsigned() - 128
                val cr = v[row * w + col].unsigned() - 128
                // JPEG full range (BT.601) in 16.16 fixed point.
                val r = (luma + (91_881 * cr shr 16)).coerceIn(0, 255)
                val g = (luma - (22_554 * cb + 46_802 * cr shr 16)).coerceIn(0, 255)
                val b = (luma + (116_130 * cb shr 16)).coerceIn(0, 255)
                out[dst] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                dst += step
            }
        }
        return out
    }
}
