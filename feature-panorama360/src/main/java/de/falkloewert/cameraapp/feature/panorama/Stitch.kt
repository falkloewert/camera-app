package de.falkloewert.cameraapp.feature.panorama

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal data class Frame(val file: File, val pose: Pose)

internal class StitchRequest(val job: PanoramaJob, val output: File, availableBytes: Long) {
    // With room for all photos at once each is decoded only once. Too little room makes it many times slower.
    // After a failed run try it with less.
    val budget = (availableBytes / 4).coerceIn(192L shl 20, 640L shl 20) shr (job.attempts - 1).coerceIn(0, 1)

    init {
        val files = job.frames.map { it.file }
        require(files.size >= 2 && files.distinct().size == files.size && output !in files)
        require(job.frames.all { it.pose.yaw.isFinite() && it.pose.pitch in -90.0..90.0 && it.pose.roll.isFinite() })
    }

    // Center full equirectangular images on the initial viewing direction, not magnetic north.
    fun relativeYaw(pose: Pose) = wrap(pose.yaw - job.origin).toFloat()

    fun result(status: Int, stats: LongArray): StitchResult {
        checkStatus(status)
        val (w, h, count, xmp) = stats
        if (w <= 0 || h <= 0 || count != job.frames.size.toLong() || when (job.projection) {
                Projection.SPHERE -> w != 2 * h || xmp != 1L
                Projection.HORIZONTAL -> false // GPano only after a full turn (#345)
                Projection.VERTICAL -> xmp != 0L // cropped to the filled area, a short sweep may end up wide
            }
        ) throw IOException("Unexpected panorama dimensions or metadata")
        return StitchResult(w, h, stats[4], stats[5], stats[6] != 0L)
    }
}

internal data class StitchResult(val width: Long, val height: Long, val peakBytes: Long, val pairs: Long, val loop: Boolean)

private fun checkStatus(code: Int) {
    if (code == 7) throw CancellationException("Stitch cancelled")
    if (code != 0) throw IOException("Stitch error $code")
}

internal class NativeStitcher(private val onProgress: (Float) -> Unit) {
    companion object {
        init { System.loadLibrary("panorama") }
    }

    private external fun create(mode: Int, bytes: Long, heading: Float): Long
    private external fun add(handle: Long, path: String, yaw: Float, pitch: Float, roll: Float, hfov: Float): Int
    private external fun render(handle: Long, path: String, stats: LongArray): Int
    private external fun cancel(handle: Long)
    private external fun destroy(handle: Long)

    @Suppress("unused") // Synchronous JNI callback from the worker thread
    private fun progress(value: Float) = onProgress(value.coerceIn(0f, 1f))

    /** Blocks its thread, the native threads take over the priority of it. */
    suspend fun run(request: StitchRequest): StitchResult {
        // Cancellation must signal Rust immediately, including while render() blocks this thread.
        // Serialize only cancel vs. destroy, never take the lock around the actual processing.
        return suspendCancellableCoroutine { continuation ->
            val lock = Any()
            val handle = create(request.job.projection.abi, request.budget, request.job.heading.toFloat())
            check(handle != 0L)
            var alive = true
            try {
                continuation.invokeOnCancellation { synchronized(lock) { if (alive) cancel(handle) } }
                for ((file, pose) in request.job.frames) {
                    if (!continuation.isActive) return@suspendCancellableCoroutine
                    checkStatus(add(handle, file.absolutePath, request.relativeYaw(pose), pose.pitch.toFloat(),
                        pose.roll.toFloat(), request.job.hfov.toFloat()))
                }
                val stats = LongArray(7)
                val status = render(handle, request.output.absolutePath, stats)
                if (continuation.isActive) continuation.resume(request.result(status, stats))
            } finally {
                synchronized(lock) {
                    alive = false
                    destroy(handle)
                }
            }
        }
    }
}
