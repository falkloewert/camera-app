package de.falkloewert.cameraapp.feature.panorama

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

internal data class Frame(val file: File, val pose: Pose)

internal class StitchRequest(val sweep: Sweep, val frames: List<Frame>, val output: File, availableBytes: Long) {
    val budget = (availableBytes / 8).coerceIn(64L shl 20, 320L shl 20)
    val heading = sweep.targets.first().yaw.mod(360.0)

    init {
        require(sweep.canFinish(frames.size))
        require(frames.map { it.file }.distinct().size == frames.size && frames.none { it.file == output })
        require(frames.all { it.pose.yaw.isFinite() && it.pose.pitch in -90.0..90.0 && it.pose.roll.isFinite() })
    }

    // Center full equirectangular images on the initial viewing direction, not magnetic north.
    fun relativeYaw(pose: Pose) = wrap(pose.yaw - heading).toFloat()

    fun result(status: Int, stats: LongArray): StitchResult {
        checkStatus(status)
        val (w, h, count, xmp) = stats
        if (w <= 0 || h <= 0 || count != frames.size.toLong() || when (sweep.projection) {
                Projection.SPHERE -> w != 2 * h || xmp != 1L
                Projection.HORIZONTAL -> xmp != 1L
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

    suspend fun run(request: StitchRequest): StitchResult = withContext(Dispatchers.Default) {
        // Cancellation must signal Rust immediately, including while render() blocks this thread.
        // Serialize only cancel vs. destroy, never take the lock around the actual processing.
        suspendCancellableCoroutine { continuation ->
            val lock = Any()
            val handle = create(request.sweep.projection.abi, request.budget, request.heading.toFloat())
            check(handle != 0L)
            var alive = true
            try {
                continuation.invokeOnCancellation { synchronized(lock) { if (alive) cancel(handle) } }
                for ((file, pose) in request.frames) {
                    if (!continuation.isActive) return@suspendCancellableCoroutine
                    checkStatus(add(handle, file.absolutePath, request.relativeYaw(pose), pose.pitch.toFloat(),
                        pose.roll.toFloat(), request.sweep.hfov.toFloat()))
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
