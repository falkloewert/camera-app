package de.falkloewert.cameraapp.scan

import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.*

internal const val MAX_CAPTURE_FRAMES = 150
private const val MIN_CAPTURE_INTERVAL_NS = 220_000_000L
private const val MAX_LINEAR_SPEED_MPS = 0.55f
private const val MAX_ANGULAR_SPEED_RAD_S = 0.56f // ~32 deg/s
private const val MIN_SPACING_METERS = 0.11f
private const val MIN_SPACING_ANGLE_RAD = 0.148f // ~8.5 deg
// Below the spacing, so a frame far enough away is never taken for a duplicate.
private const val REPLACE_DIST_METERS = 0.09f
private const val REPLACE_ANGLE_RAD = 0.131f // ~7.5 deg
private const val REPLACE_SHARPNESS_GAIN = 1.25f
private const val MIN_LUMA = 8f
private const val MAX_LUMA = 250f
private const val MIN_SHARPNESS = 1.0f

/** Rotation columns in the room anchor frame, camera looks along -Z. */
internal class LensPose(val eye: Point, val right: Point, val up: Point, val back: Point)

internal data class CameraIntrinsicsData(
    val width: Int,
    val height: Int,
    val fx: Float,
    val fy: Float,
    val cx: Float,
    val cy: Float,
)

internal data class CapturedFrame(
    val id: Int,
    val fileName: String,
    val pose: LensPose,
    val intrinsics: CameraIntrinsicsData,
    val sharpness: Float,
    val timestampNs: Long,
)

internal data class LumaMetrics(val meanLuma: Float, val sharpness: Float) {
    fun usable(): Boolean = meanLuma in MIN_LUMA..MAX_LUMA && sharpness >= MIN_SHARPNESS
}

internal sealed interface CaptureDecision {
    data class Keep(val frame: CapturedFrame, val evicted: CapturedFrame? = null) : CaptureDecision
    data class Reject(val reason: String) : CaptureDecision
}

/**
 * Selects sharp, spatially distributed camera viewpoints across an entire room.
 * Unlike a fixed first-N cap, once [maxFrames] is reached it replaces the most
 * redundant viewpoint whenever a significantly newer area of the room is seen.
 */
internal class CaptureSelector(private val maxFrames: Int = MAX_CAPTURE_FRAMES) {
    private val accepted = mutableListOf<CapturedFrame>()
    val frames: List<CapturedFrame> get() = accepted.toList()

    var attempts = 0
        private set
    var rejectedFast = 0
        private set
    var rejectedBlurry = 0
        private set
    var rejectedRedundant = 0
        private set
    var replacedSharper = 0
        private set
    var evictedRedundant = 0
        private set
    var budgetLocked = false
        private set
    var lastRejectReason: String? = null
        private set

    private var nextId = 0
    private var lastCaptureNs = Long.MIN_VALUE / 4
    private var prevPoseNs = Long.MIN_VALUE / 4
    private var prevPose: LensPose? = null
    private var lastLinearSpeed = 0f
    private var lastAngularSpeed = 0f

    fun trackMotion(timestampNs: Long, pose: LensPose) {
        val prev = prevPose
        if (prev != null && timestampNs > prevPoseNs) {
            val dt = (timestampNs - prevPoseNs) * 1e-9f
            if (dt > 1e-3f && dt < 1.0f) {
                lastLinearSpeed = sqrt(pose.eye.distance2(prev.eye)) / dt
                lastAngularSpeed = viewAngle(pose.back, prev.back) / dt
            } else {
                lastLinearSpeed = 0f
                lastAngularSpeed = 0f
            }
        }
        prevPose = pose
        prevPoseNs = timestampNs
    }

    fun isMovingTooFast(): Boolean =
        lastLinearSpeed > MAX_LINEAR_SPEED_MPS || lastAngularSpeed > MAX_ANGULAR_SPEED_RAD_S

    fun wants(timestampNs: Long, pose: LensPose, canEvict: (CapturedFrame) -> Boolean = { true }): Boolean {
        if (timestampNs - lastCaptureNs < MIN_CAPTURE_INTERVAL_NS) return false
        if (isMovingTooFast()) {
            rejectedFast++
            return false
        }
        if (accepted.isEmpty()) return true
        val nearest = nearestFrame(pose)
        val dist = sqrt(pose.eye.distance2(nearest.pose.eye))
        val angle = viewAngle(pose.back, nearest.pose.back)
        if (accepted.size < maxFrames) {
            budgetLocked = false
            // Novel viewpoint, or close enough to potentially replace a blurry frame.
            return dist >= MIN_SPACING_METERS || angle >= MIN_SPACING_ANGLE_RAD ||
                (dist < REPLACE_DIST_METERS && angle < REPLACE_ANGLE_RAD)
        }
        if (dist < REPLACE_DIST_METERS && angle < REPLACE_ANGLE_RAD) return true
        val novelty = combinedDistance(pose, nearest.pose)
        val victim = mostRedundantFrame(canEvict)
        if (victim == null) {
            budgetLocked = true
            return false
        }
        budgetLocked = false
        return novelty > victim.second * 1.35f
    }

    fun evaluate(
        timestampNs: Long,
        pose: LensPose,
        intrinsics: CameraIntrinsicsData,
        metrics: LumaMetrics,
        canEvict: (CapturedFrame) -> Boolean = { true },
    ): CaptureDecision {
        attempts++
        if (!metrics.usable()) {
            rejectedBlurry++
            lastRejectReason = "blurry_or_dark"
            return CaptureDecision.Reject("blurry_or_dark")
        }
        if (accepted.isNotEmpty()) {
            val nearest = nearestFrame(pose)
            val dist = sqrt(pose.eye.distance2(nearest.pose.eye))
            val angle = viewAngle(pose.back, nearest.pose.back)
            if (dist < REPLACE_DIST_METERS && angle < REPLACE_ANGLE_RAD) {
                if (metrics.sharpness > nearest.sharpness * REPLACE_SHARPNESS_GAIN) {
                    val fresh = makeFrame(pose, intrinsics, metrics.sharpness, timestampNs)
                    val idx = accepted.indexOf(nearest)
                    accepted[idx] = fresh
                    lastCaptureNs = timestampNs
                    replacedSharper++
                    lastRejectReason = null
                    return CaptureDecision.Keep(fresh, evicted = nearest)
                }
                rejectedRedundant++
                lastRejectReason = "duplicate"
                return CaptureDecision.Reject("duplicate")
            }
            if (accepted.size < maxFrames && dist < MIN_SPACING_METERS && angle < MIN_SPACING_ANGLE_RAD) {
                rejectedRedundant++
                lastRejectReason = "too_close"
                return CaptureDecision.Reject("too_close")
            }
        }
        if (accepted.size < maxFrames) {
            val fresh = makeFrame(pose, intrinsics, metrics.sharpness, timestampNs)
            accepted.add(fresh)
            lastCaptureNs = timestampNs
            budgetLocked = false
            lastRejectReason = null
            return CaptureDecision.Keep(fresh)
        }
        val nearest = nearestFrame(pose)
        val novelty = combinedDistance(pose, nearest.pose)
        val victimChoice = mostRedundantFrame(canEvict)
        if (victimChoice == null) {
            budgetLocked = true
            rejectedRedundant++
            lastRejectReason = "budget_locked"
            return CaptureDecision.Reject("budget_locked")
        }
        val (victimIndex, pairDist) = victimChoice
        if (novelty <= pairDist * 1.35f) {
            rejectedRedundant++
            lastRejectReason = "full_not_novel"
            return CaptureDecision.Reject("full_not_novel")
        }
        val victim = accepted[victimIndex]
        val fresh = makeFrame(pose, intrinsics, metrics.sharpness, timestampNs)
        accepted[victimIndex] = fresh
        lastCaptureNs = timestampNs
        evictedRedundant++
        budgetLocked = false
        lastRejectReason = null
        return CaptureDecision.Keep(fresh, evicted = victim)
    }

    private fun makeFrame(
        pose: LensPose,
        intrinsics: CameraIntrinsicsData,
        sharpness: Float,
        timestampNs: Long,
    ): CapturedFrame {
        val id = nextId++
        val name = String.format(Locale.ROOT, "frame_%04d.jpg", id)
        return CapturedFrame(id, name, pose, intrinsics, sharpness, timestampNs)
    }

    private fun nearestFrame(pose: LensPose): CapturedFrame {
        var best = accepted[0]
        var bestScore = combinedDistance(pose, best.pose)
        for (i in 1 until accepted.size) {
            val candidate = accepted[i]
            val d = combinedDistance(pose, candidate.pose)
            if (d < bestScore) {
                bestScore = d
                best = candidate
            }
        }
        return best
    }

    private fun mostRedundantFrame(canEvict: (CapturedFrame) -> Boolean): Pair<Int, Float>? {
        var bestVictim = -1
        var bestDist = Float.MAX_VALUE
        for (i in 0 until accepted.size) {
            val pi = accepted[i].pose
            for (j in i + 1 until accepted.size) {
                val d = combinedDistance(pi, accepted[j].pose)
                if (d >= bestDist) continue
                val first = if (accepted[i].sharpness <= accepted[j].sharpness) i else j
                val second = if (first == i) j else i
                val chosen = when {
                    canEvict(accepted[first]) -> first
                    canEvict(accepted[second]) -> second
                    else -> -1
                }
                if (chosen >= 0) {
                    bestDist = d
                    bestVictim = chosen
                }
            }
        }
        return if (bestVictim >= 0) bestVictim to bestDist else null
    }

    companion object {
        internal fun viewAngle(a: Point, b: Point): Float {
            val dot = (a.x * b.x + a.y * b.y + a.z * b.z).coerceIn(-1f, 1f)
            return acos(dot)
        }

        internal fun combinedDistance(a: LensPose, b: LensPose): Float {
            val pos = sqrt(a.eye.distance2(b.eye)) / 0.25f
            val ang = viewAngle(a.back, b.back) / 0.26f
            return hypot(pos, ang)
        }
    }
}

/**
 * Fast strided luma sharpness (resolution-normalized 4-neighbor Laplacian) and brightness check.
 * Scales the neighbor offset with image width (~1/320 of width) so 1080p denoised camera frames
 * and 640p frames measure edge contrast at the same spatial scale.
 */
internal fun computeLumaMetrics(
    width: Int,
    height: Int,
    yBuffer: ByteBuffer,
    rowStride: Int,
    pixelStride: Int,
): LumaMetrics {
    if (width < 4 || height < 4) return LumaMetrics(0f, 0f)
    val base = yBuffer.position()
    val delta = max(1, width / 320)
    val stepX = max(delta, width / 64)
    val stepY = max(delta, height / 48)
    fun yAt(x: Int, y: Int): Int = yBuffer[base + y * rowStride + x * pixelStride].toInt() and 255
    var lumaSum = 0L
    var energySum = 0L
    var n = 0
    var y = stepY
    while (y < height - stepY) {
        var x = stepX
        while (x < width - stepX) {
            val c = yAt(x, y)
            lumaSum += c
            val lap = abs(4 * c - yAt(x - delta, y) - yAt(x + delta, y) - yAt(x, y - delta) - yAt(x, y + delta))
            energySum += lap
            n++
            x += stepX
        }
        y += stepY
    }
    if (n == 0) return LumaMetrics(0f, 0f)
    return LumaMetrics(lumaSum.toFloat() / n, energySum.toFloat() / n)
}

/** Converts arbitrary-stride Android YUV_420_888 planes into packed NV21 (Y then interleaved VU). */
internal fun yuv420ToNv21(
    width: Int,
    height: Int,
    yBuffer: ByteBuffer,
    yRowStride: Int,
    yPixelStride: Int,
    uBuffer: ByteBuffer,
    uRowStride: Int,
    uPixelStride: Int,
    vBuffer: ByteBuffer,
    vRowStride: Int,
    vPixelStride: Int,
    out: ByteArray,
) {
    require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0)
    require(out.size >= width * height * 3 / 2)
    val yBase = yBuffer.position()
    var dst = 0
    if (yPixelStride == 1 && yRowStride == width) {
        val dup = yBuffer.duplicate()
        dup.get(out, 0, width * height)
        dst = width * height
    } else if (yPixelStride == 1) {
        val dup = yBuffer.duplicate()
        for (row in 0 until height) {
            dup.position(yBase + row * yRowStride)
            dup.get(out, dst, width)
            dst += width
        }
    } else {
        for (row in 0 until height) {
            val rowOff = yBase + row * yRowStride
            for (col in 0 until width) {
                out[dst++] = yBuffer[rowOff + col * yPixelStride]
            }
        }
    }
    val uBase = uBuffer.position()
    val vBase = vBuffer.position()
    val halfH = height / 2
    val halfW = width / 2
    for (row in 0 until halfH) {
        val uRow = uBase + row * uRowStride
        val vRow = vBase + row * vRowStride
        for (col in 0 until halfW) {
            out[dst++] = vBuffer[vRow + col * vPixelStride]
            out[dst++] = uBuffer[uRow + col * uPixelStride]
        }
    }
}

/** Writes Nerfstudio-compatible transforms.json, standard colored points3d.ply, and meta.json. */
internal object NerfstudioWriter {
    private fun f(v: Float): String = String.format(Locale.ROOT, "%.6f", v)

    fun writeTransformsJson(output: OutputStream, frames: List<CapturedFrame>, hasPointsPly: Boolean) {
        require(frames.isNotEmpty())
        val first = frames.first().intrinsics
        OutputStreamWriter(output, StandardCharsets.UTF_8).use { w ->
            w.write("{\n")
            w.write("  \"camera_model\": \"PERSPECTIVE\",\n")
            w.write("  \"w\": ${first.width},\n")
            w.write("  \"h\": ${first.height},\n")
            w.write("  \"fl_x\": ${f(first.fx)},\n")
            w.write("  \"fl_y\": ${f(first.fy)},\n")
            w.write("  \"cx\": ${f(first.cx)},\n")
            w.write("  \"cy\": ${f(first.cy)},\n")
            if (hasPointsPly) {
                w.write("  \"ply_file_path\": \"points3d.ply\",\n")
            }
            w.write("  \"frames\": [\n")
            frames.forEachIndexed { idx, frame ->
                val p = frame.pose
                val k = frame.intrinsics
                w.write("    {\n")
                w.write("      \"file_path\": \"images/${frame.fileName}\",\n")
                w.write("      \"w\": ${k.width}, \"h\": ${k.height},\n")
                w.write("      \"fl_x\": ${f(k.fx)}, \"fl_y\": ${f(k.fy)}, \"cx\": ${f(k.cx)}, \"cy\": ${f(k.cy)},\n")
                w.write("      \"sharpness\": ${f(frame.sharpness)},\n")
                // OpenGL camera-to-world 4x4 matrix: columns are [right, up, back, eye].
                w.write("      \"transform_matrix\": [\n")
                w.write("        [${f(p.right.x)}, ${f(p.up.x)}, ${f(p.back.x)}, ${f(p.eye.x)}],\n")
                w.write("        [${f(p.right.y)}, ${f(p.up.y)}, ${f(p.back.y)}, ${f(p.eye.y)}],\n")
                w.write("        [${f(p.right.z)}, ${f(p.up.z)}, ${f(p.back.z)}, ${f(p.eye.z)}],\n")
                w.write("        [0.0, 0.0, 0.0, 1.0]\n")
                w.write("      ]\n")
                w.write(if (idx == frames.lastIndex) "    }\n" else "    },\n")
            }
            w.write("  ]\n")
            w.write("}\n")
        }
    }

    fun writePointsPly(output: OutputStream, points: List<Point>) {
        require(points.isNotEmpty())
        val header = buildString {
            append("ply\n")
            append("format binary_little_endian 1.0\n")
            append("element vertex ").append(points.size).append('\n')
            append("property float x\n")
            append("property float y\n")
            append("property float z\n")
            append("property uchar red\n")
            append("property uchar green\n")
            append("property uchar blue\n")
            append("end_header\n")
        }
        val buf = ByteBuffer.allocate(points.size * 15).order(ByteOrder.LITTLE_ENDIAN)
        for (p in points) {
            buf.putFloat(p.x).putFloat(p.y).putFloat(p.z)
            buf.put((p.rgb shr 16).toByte())
            buf.put((p.rgb shr 8).toByte())
            buf.put(p.rgb.toByte())
        }
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        output.write(buf.array())
    }

    fun writeMetaJson(
        output: OutputStream,
        frames: List<CapturedFrame>,
        points: List<Point>,
        durationMs: Long,
    ) {
        val sharpnesses = frames.map { it.sharpness }.sorted()
        val medianSharpness = if (sharpnesses.isEmpty()) 0f else sharpnesses[sharpnesses.size / 2]
        val minSharpness = sharpnesses.firstOrNull() ?: 0f
        val maxSharpness = sharpnesses.lastOrNull() ?: 0f
        val res = frames.firstOrNull()?.intrinsics
        OutputStreamWriter(output, StandardCharsets.UTF_8).use { w ->
            w.write("{\n")
            w.write("  \"format\": \"brush-nerfstudio-v1\",\n")
            w.write("  \"frameCount\": ${frames.size},\n")
            w.write("  \"pointCount\": ${points.size},\n")
            w.write("  \"durationMs\": $durationMs,\n")
            w.write("  \"width\": ${res?.width ?: 0},\n")
            w.write("  \"height\": ${res?.height ?: 0},\n")
            w.write("  \"sharpnessMin\": ${f(minSharpness)},\n")
            w.write("  \"sharpnessMedian\": ${f(medianSharpness)},\n")
            w.write("  \"sharpnessMax\": ${f(maxSharpness)}\n")
            w.write("}\n")
        }
    }
}
