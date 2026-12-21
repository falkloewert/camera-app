package de.falkloewert.cameraapp.spike.scan

import kotlin.math.abs
import kotlin.math.roundToInt

/** One CPU image and the unrotated calibration and camera-to-world pose from the same AR frame. */
internal data class Sample(
    val timestamp: Long,
    val width: Int,
    val height: Int,
    val dimensions: IntArray,
    val focal: FloatArray,
    val center: FloatArray,
    val position: FloatArray,
    val rotation: FloatArray,
) {
    fun valid(): Boolean =
        width > 0 && height > 0 && dimensions.contentEquals(intArrayOf(width, height)) &&
            focal.size == 2 && focal.all { it.isFinite() && it > 0 } &&
            center.size == 2 && center[0] in 0f..width.toFloat() && center[1] in 0f..height.toFloat() &&
            position.size == 3 && position.all { it.isFinite() } &&
            rotation.size == 4 && abs(rotation.sumOf { (it * it).toDouble() } - 1) < 0.01
}

// Frame.acquireCameraImage supplies this frame's image. Its timestamp may match the sensor
// exactly or differ slightly from AR time (observed ~0.3–0.9 ms). Never search adjacent frames.
private const val MAX_AR_SKEW_NS = 5_000_000L

internal fun sameFrame(image: Long, ar: Long, sensor: Long): Boolean =
    image > 0 && ar > 0 && (image == sensor || abs(image - ar) <= MAX_AR_SKEW_NS)

/** Confined to the renderer. Only the most recent valid sample is retained. */
internal class ScanStats {
    private var lastTimestamp = 0L
    private var tracking = false
    private var last: Sample? = null
    var losses = 0
        private set
    var untracked = 0
        private set
    var repeats = 0
        private set
    var missing = 0
        private set
    var mismatch = 0
        private set
    var invalid = 0
        private set
    var matched = 0
        private set

    // AR frame time identifies duplicates even when image acquisition fails.
    fun record(timestamp: Long, isTracking: Boolean, cameraTimestamp: Long = timestamp, acquire: () -> Sample?) {
        if (timestamp <= 0) return
        if (timestamp <= lastTimestamp) {
            repeats++
            return
        }
        lastTimestamp = timestamp
        if (tracking && !isTracking) losses++
        tracking = isTracking
        if (!tracking) {
            untracked++
            return
        }
        val sample = acquire()
        when {
            sample == null -> missing++
            sample.timestamp <= (last?.timestamp ?: 0L) ||
                !sameFrame(sample.timestamp, timestamp, cameraTimestamp) -> mismatch++
            !sample.valid() -> invalid++
            else -> {
                matched++
                last = sample
            }
        }
    }

    fun counts() = buildString {
        appendLine("Bild + Pose  $matched / ${matched + missing + mismatch + invalid + untracked}")
        appendLine("Ohne Tracking  $untracked · Abbrüche  $losses")
        appendLine("Wiederholt  $repeats · Bild fehlt  $missing")
        append("Zeit versetzt  $mismatch · Ungültig  $invalid")
    }

    fun report() = buildString {
        append(counts())
        last?.let {
            append("\nLetztes Paar  ${it.width} × ${it.height} · f ${it.focal[0].roundToInt()} px")
            append("\nPosition in cm  " + it.position.joinToString(" / ") { m -> (100 * m).roundToInt().toString() })
        }
    }
}
