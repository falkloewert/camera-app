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
import java.util.concurrent.atomic.AtomicInteger

private const val MAX_PENDING_WRITES = 2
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
    private val pendingWrites = AtomicInteger(0)
    private val writtenFiles = HashSet<String>()
    private val frameDepths = HashMap<Int, MiniDepth?>()
    private val pool = ArrayDeque<ByteArray>()
    private var closed = false
    var imageWidth = 0
        private set
    var imageHeight = 0
        private set
    private var maxLumaSeen = 0f
    private var maxSharpSeen = 0f
    var lastBlurryNs = 0L
        private set

    init {
        stagingDir.deleteRecursively()
        imagesDir.mkdirs()
    }

    val count: Int get() = selector.frames.size
    val isMovingTooFast: Boolean get() = selector.isMovingTooFast()
    val budgetLocked: Boolean get() = selector.budgetLocked

    fun trackMotion(timestampNs: Long, pose: LensPose) {
        if (!closed) selector.trackMotion(timestampNs, pose)
    }

    fun wants(timestampNs: Long, pose: LensPose, canEvict: (CapturedFrame) -> Boolean = { true }): Boolean {
        if (closed || pendingWrites.get() >= MAX_PENDING_WRITES) return false
        return selector.wants(timestampNs, pose, canEvict)
    }

    fun tryCapture(
        timestampNs: Long,
        pose: LensPose,
        image: Image,
        cameraIntrinsics: CameraIntrinsics,
        miniDepth: MiniDepth? = null,
        canEvict: (CapturedFrame) -> Boolean = { true },
    ): CaptureDecision.Keep? {
        if (closed || pendingWrites.get() >= MAX_PENDING_WRITES) return null
        val w = image.width
        val h = image.height
        if (w < 4 || h < 4 || w % 2 != 0 || h % 2 != 0) return null
        val planes = image.planes
        if (planes.size < 3) return null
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
        when (val decision = selector.evaluate(timestampNs, pose, intrinsics, metrics, canEvict)) {
            is CaptureDecision.Reject -> {
                if (decision.reason == "blurry_or_dark") lastBlurryNs = timestampNs
                return null
            }
            is CaptureDecision.Keep -> {
                frameDepths[decision.frame.id] = miniDepth
                decision.evicted?.let { frameDepths.remove(it.id) }
                imageWidth = w
                imageHeight = h
                val needed = w * h * 3 / 2
                val nv21 = borrowBuffer(needed)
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
                val evictedFile = decision.evicted?.let { File(imagesDir, it.fileName) }
                pendingWrites.incrementAndGet()
                writer.execute {
                    try {
                        FileOutputStream(targetFile).buffered().use { out ->
                            YuvImage(nv21, ImageFormat.NV21, w, h, null)
                                .compressToJpeg(Rect(0, 0, w, h), JPEG_QUALITY, out)
                        }
                        synchronized(writtenFiles) {
                            writtenFiles.add(decision.frame.fileName)
                        }
                        if (evictedFile != null && evictedFile.exists()) {
                            evictedFile.delete()
                            synchronized(writtenFiles) { writtenFiles.remove(evictedFile.name) }
                        }
                    } catch (e: Exception) {
                        Log.w("RoomScan", "Failed to encode capture frame ${decision.frame.fileName}", e)
                    } finally {
                        returnBuffer(nv21)
                        pendingWrites.decrementAndGet()
                    }
                }
                return decision
            }
        }
    }

    fun diagnostics(): String =
        "captureFrames=${selector.frames.size} captureRes=${imageWidth}x${imageHeight} " +
            "maxLuma=${"%.1f".format(java.util.Locale.ROOT, maxLumaSeen)} " +
            "maxSharp=${"%.2f".format(java.util.Locale.ROOT, maxSharpSeen)} " +
            "captureAttempts=${selector.attempts} rejectedFast=${selector.rejectedFast} " +
            "rejectedBlurry=${selector.rejectedBlurry} rejectedRedundant=${selector.rejectedRedundant} " +
            "replacedSharper=${selector.replacedSharper} evictedRedundant=${selector.evictedRedundant}\n"

    /** Flushes pending JPEG writes and finalizes staging into captures/Room-<stamp>. */
    fun finish(points: List<Point>, durationMs: Long, stamp: String): CapturePackageSummary? {
        closed = true
        writer.shutdown()
        runCatching { writer.awaitTermination(8, TimeUnit.SECONDS) }
        val kept = selector.frames.filter { frame ->
            synchronized(writtenFiles) { frame.fileName in writtenFiles } &&
                File(imagesDir, frame.fileName).length() > 0L
        }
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
                val keptCoverage = kept.map { f -> CoveragePhoto(f.id, f.pose, f.intrinsics, frameDepths[f.id]) }
                FileOutputStream(File(stagingDir, "coverage.bin")).buffered().use {
                    CoverageModel.writeCoverageBin(it, points, keptCoverage)
                }
            }
            FileOutputStream(File(stagingDir, "transforms.json")).buffered().use {
                NerfstudioWriter.writeTransformsJson(it, kept, hasPly)
            }
            FileOutputStream(File(stagingDir, "meta.json")).buffered().use {
                NerfstudioWriter.writeMetaJson(it, kept, points, durationMs)
            }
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
        stagingDir.deleteRecursively()
    }

    @Synchronized
    private fun borrowBuffer(size: Int): ByteArray {
        val reused = pool.removeFirstOrNull()
        return if (reused != null && reused.size == size) reused else ByteArray(size)
    }

    @Synchronized
    private fun returnBuffer(buf: ByteArray) {
        if (pool.size < MAX_PENDING_WRITES + 1) pool.addLast(buf)
    }
}
