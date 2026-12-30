package de.falkloewert.cameraapp.scan

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.util.Log
import com.google.ar.core.CameraIntrinsics
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.Future

private const val JPEG_QUALITY = 92

internal data class CapturePackageSummary(
    val dirName: String,
    val frameCount: Int,
    val width: Int,
    val height: Int,
)

/**
 * Streams sharp full-resolution ARCore CPU frames into a local Brush/Nerfstudio
 * staging folder without retaining bitmaps in memory.
 */
internal class CaptureRecorder(private val rootDir: File) {
    private val capturesDir = File(rootDir, "captures")
    private val stagingDir = File(capturesDir, "staging")
    private val imagesDir = File(stagingDir, "images")
    private val selector = CaptureSelector()
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "room-scan-jpeg").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    val map = RoomMap()
    val depthLog = if (BuildConfig.DEBUG) DepthLog(File(stagingDir, "depth.bin.gz"), writer) else null
    private class Pending(val decision: CaptureDecision.Keep, val depth: MiniDepth?, val written: Future<Boolean>)
    private var pending: Pending? = null
    private var buffer = ByteArray(0)
    private var nextAttempt = 0L
    var writeFailed = false
        private set
    private var closed = false
    var imageWidth = 0
        private set
    var imageHeight = 0
        private set
    private var maxLumaSeen = 0f
    private var maxSharpSeen = 0f

    init {
        stagingDir.deleteRecursively()
        imagesDir.mkdirs()
    }

    val count get() = map.coverage.count
    /** Also counts photos which replaced another one. */
    var shots = 0
        private set
    val movingFast get() = selector.isMovingTooFast()

    // Called on the GL thread or, after pausing GL, on the saving thread.
    // True when another photo is safely stored.
    fun collect(): Boolean {
        val job = pending ?: return false
        if (!job.written.isDone) return false
        pending = null
        val written = runCatching { job.written.get() }.getOrDefault(false)
        writeFailed = !written
        val kept = selector.complete(job.decision, job.depth, written, map)
        val obsolete = if (kept) job.decision.evicted else job.decision.frame
        if (obsolete != null) writer.execute { File(imagesDir, obsolete.fileName).delete() }
        if (kept) shots++
        return kept
    }

    fun trackMotion(timestampNs: Long, pose: LensPose) {
        if (!closed) selector.trackMotion(timestampNs, pose)
    }

    fun wants(timestampNs: Long, pose: LensPose): Boolean {
        if (closed || pending != null || timestampNs < nextAttempt || !selector.wants(timestampNs, pose)) return false
        nextAttempt = timestampNs + if (count == MAX_CAPTURE_FRAMES) 250_000_000L else 80_000_000L
        return true
    }

    fun tryCapture(
        timestampNs: Long,
        pose: LensPose,
        image: Image,
        cameraIntrinsics: CameraIntrinsics,
        depth: () -> MiniDepth?,
    ) {
        if (closed || pending != null) return
        val w = image.width
        val h = image.height
        if (w < 4 || h < 4 || w % 2 != 0 || h % 2 != 0) return
        val planes = image.planes
        if (planes.size < 3) return
        val yPlane = planes[0]
        imageWidth = w
        imageHeight = h
        val metrics = computeLumaMetrics(w, h, yPlane.buffer, yPlane.rowStride, yPlane.pixelStride)
        if (metrics.meanLuma > maxLumaSeen) maxLumaSeen = metrics.meanLuma
        if (metrics.sharpness > maxSharpSeen) maxSharpSeen = metrics.sharpness
        val dims = cameraIntrinsics.imageDimensions
        val scaleX = if (dims[0] > 0) w.toFloat() / dims[0] else 1f
        val scaleY = if (dims[1] > 0) h.toFloat() / dims[1] else 1f
        val focal = cameraIntrinsics.focalLength
        val principal = cameraIntrinsics.principalPoint
        val intrinsics = CameraIntrinsicsData(
            width = w,
            height = h,
            fx = focal[0] * scaleX,
            fy = focal[1] * scaleY,
            cx = principal[0] * scaleX,
            cy = principal[1] * scaleY,
        )
        when (val decision = selector.evaluate(timestampNs, pose, intrinsics, metrics) { map.coverage.canEvict(it.id, map.marks) }) {
            is CaptureDecision.Reject -> return
            is CaptureDecision.Keep -> {
                imageWidth = w
                imageHeight = h
                val needed = w * h * 3 / 2
                if (buffer.size != needed) buffer = ByteArray(needed)
                val nv21 = buffer
                val uPlane = planes[1]
                val vPlane = planes[2]
                yuv420ToNv21(
                    w, h,
                    yPlane.buffer, yPlane.rowStride, yPlane.pixelStride,
                    uPlane.buffer, uPlane.rowStride, uPlane.pixelStride,
                    vPlane.buffer, vPlane.rowStride, vPlane.pixelStride,
                    nv21,
                )
                val targetFile = File(imagesDir, decision.frame.fileName)
                pending = Pending(decision, depth(), writer.submit<Boolean> {
                    try {
                        FileOutputStream(targetFile).buffered().use { out ->
                            YuvImage(nv21, ImageFormat.NV21, w, h, null)
                                .compressToJpeg(Rect(0, 0, w, h), JPEG_QUALITY, out)
                        } && targetFile.length() > 0
                    } catch (e: Exception) {
                        Log.w("RoomScan", "Failed to write capture", e)
                        false
                    }
                })
            }
        }
    }

    fun diagnostics(): String =
        "captureFrames=$count captureRes=${imageWidth}x${imageHeight} " +
            "maxLuma=${"%.1f".format(java.util.Locale.ROOT, maxLumaSeen)} " +
            "maxSharp=${"%.2f".format(java.util.Locale.ROOT, maxSharpSeen)} " +
            "captureAttempts=${selector.attempts} rejectedFast=${selector.rejectedFast} " +
            "rejectedBlurry=${selector.rejectedBlurry} rejectedRedundant=${selector.rejectedRedundant} " +
            "replacedSharper=${selector.replacedSharper} evictedRedundant=${selector.evictedRedundant}\n"

    /** Flushes pending JPEG writes and finalizes staging into captures/Room-<stamp>. */
    fun finish(points: List<Point>, durationMs: Long, stamp: String): CapturePackageSummary? {
        closed = true
        pending?.let { runCatching { it.written.get() } }
        collect()
        depthLog?.let { writer.execute(it::close) }
        writer.shutdown()
        writer.awaitTermination(8, TimeUnit.SECONDS)
        val kept = selector.frames
        if (kept.isEmpty()) {
            stagingDir.deleteRecursively()
            return null
        }
        return runCatching {
            val hasPly = points.isNotEmpty()
            if (hasPly) {
                FileOutputStream(File(stagingDir, "points3d.ply")).buffered().use {
                    NerfstudioWriter.writePointsPly(it, points)
                }
            }
            FileOutputStream(File(stagingDir, "transforms.json")).buffered().use {
                NerfstudioWriter.writeTransformsJson(it, kept, hasPly)
            }
            FileOutputStream(File(stagingDir, "meta.json")).buffered().use {
                NerfstudioWriter.writeMetaJson(it, kept, points, durationMs)
            }
            // A sidecar failure must never cost a scan.
            val levels = File(stagingDir, "coverage.bin")
            runCatching {
                levels.outputStream().buffered().use { CoverageModel.writeCoverageBin(it, map.marks) }
            }.onFailure { levels.delete() }
            val dirName = "Room-$stamp"
            val finalDir = File(capturesDir, dirName)
            finalDir.deleteRecursively()
            check(stagingDir.renameTo(finalDir)) { "Could not finalize capture dir $dirName" }
            val first = kept.first().intrinsics
            CapturePackageSummary(dirName, kept.size, first.width, first.height)
        }.onFailure {
            Log.w("RoomScan", "Could not finalize capture package", it)
            stagingDir.deleteRecursively()
        }.getOrNull()
    }

    fun discard() {
        closed = true
        writer.shutdownNow()
        runCatching { writer.awaitTermination(2, TimeUnit.SECONDS) }
        depthLog?.close()
        stagingDir.deleteRecursively()
    }
}
