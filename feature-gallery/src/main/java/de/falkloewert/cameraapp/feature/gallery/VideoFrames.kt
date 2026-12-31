package de.falkloewert.cameraapp.feature.gallery

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Seekable frame timestamps of one video: either exact presentation times extracted from the video track (handles
 * variable frame rates and differing audio/video lengths) or a uniform grid fallback while loading or on huge files.
 *
 * Each entry is the seek target in milliseconds (`ptsUs / 1000L`, rounded down) so ExoPlayer's `SeekParameters.EXACT`
 * (which shows the first frame at or after the requested timestamp) lands on that exact frame.
 */
internal sealed class VideoFrameIndex {
    abstract val count: Int
    val lastIndex: Int get() = count - 1

    abstract fun frameAt(index: Int): Long

    /**
     * Index of the frame currently visible at [positionMs].
     * - [afterPlayback] = true (paused during or at the end of playback): the latest frame at or before [positionMs].
     * - [afterPlayback] = false (after seek/scrub/step): the earliest frame at or after [positionMs].
     */
    abstract fun currentIndex(positionMs: Long, afterPlayback: Boolean): Int

    fun canStep(positionMs: Long, delta: Int, afterPlayback: Boolean): Boolean {
        if (count <= 1 || delta == 0) return false
        val index = currentIndex(positionMs, afterPlayback)
        return if (delta < 0) index > 0 else index < lastIndex
    }

    /** Seek position in milliseconds [delta] frames from [positionMs], clamped to the first and last real frame. */
    fun step(positionMs: Long, delta: Int, afterPlayback: Boolean): Long {
        if (count <= 0) return positionMs.coerceAtLeast(0L)
        val target = (currentIndex(positionMs, afterPlayback) + delta).coerceIn(0, lastIndex)
        return frameAt(target)
    }

    /** Exact strictly increasing frame seek targets in milliseconds. */
    private class Exact(private val framesMs: LongArray) : VideoFrameIndex() {
        override val count: Int get() = framesMs.size

        override fun frameAt(index: Int): Long = framesMs[index.coerceIn(0, lastIndex)]

        override fun currentIndex(positionMs: Long, afterPlayback: Boolean): Int {
            val found = framesMs.binarySearch(positionMs)
            if (found >= 0) return found
            val insertion = -found - 1
            return if (afterPlayback) {
                (insertion - 1).coerceIn(0, lastIndex)
            } else {
                insertion.coerceIn(0, lastIndex)
            }
        }
    }

    /** Uniform grid fallback when exact timestamps are still loading or unavailable. */
    private class Uniform(private val frameMs: Double, override val count: Int) : VideoFrameIndex() {
        override fun frameAt(index: Int): Long = (index.coerceIn(0, lastIndex) * frameMs).toLong()

        override fun currentIndex(positionMs: Long, afterPlayback: Boolean): Int {
            if (positionMs <= 0L) return 0
            var i = floor(positionMs / frameMs).toLong().coerceIn(0L, lastIndex.toLong()).toInt()
            while (i < lastIndex && frameAt(i + 1) <= positionMs) i++
            while (i > 0 && frameAt(i) > positionMs) i--
            return if (afterPlayback || frameAt(i) == positionMs) i else (i + 1).coerceAtMost(lastIndex)
        }
    }

    companion object {
        const val DEFAULT_FPS = 30f
        const val MAX_INDEXED_FRAMES = 60_000
        private const val MAX_START_OFFSET_MS = 1_000L

        /**
         * Builds an exact frame index from raw presentation timestamps in microseconds (may be unsorted due to B-frames).
         * Returns null if fewer than two frames exist or if the sample timeline does not plausibly match [durationMs]
         * (e.g. heavy edit-list trimming).
         */
        fun fromSampleTimesUs(sampleTimesUs: LongArray, durationMs: Long): VideoFrameIndex? {
            if (sampleTimesUs.size < 2) return null
            val sorted = sampleTimesUs.copyOf().apply { sort() }
            val rawMaxMs = sorted.last() / 1000L
            if (durationMs > 0L) {
                val allowedOver = max(1_000L, durationMs / 5)
                if (rawMaxMs > durationMs + allowedOver) return null
            }
            val dedup = LongArray(sorted.size)
            var n = 0
            for (us in sorted) {
                if (us < 0L) continue
                val ms = us / 1000L
                if (durationMs > 0L && ms > durationMs) break
                if (n == 0 || ms > dedup[n - 1]) dedup[n++] = ms
            }
            if (n < 2) return null
            if (dedup[0] > MAX_START_OFFSET_MS) return null
            return Exact(if (n == dedup.size) dedup else dedup.copyOf(n))
        }

        /** Uniform grid fallback covering `[0, durationMs]` at [fps] (defaults to 30 fps if invalid). */
        fun uniform(durationMs: Long, fps: Float = DEFAULT_FPS): VideoFrameIndex {
            val rate = if (fps.isFinite() && fps >= 1f && fps <= 1000f) fps.toDouble() else DEFAULT_FPS.toDouble()
            val frameMs = 1000.0 / rate
            val frames = if (durationMs <= 0L) 1 else ceil(durationMs / frameMs - 1e-9).toLong().coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            return Uniform(frameMs, frames)
        }
    }
}

/**
 * Reads all video sample presentation times of [uri] off the main thread. Returns null if the file is gone, unreadable,
 * exceeds [VideoFrameIndex.MAX_INDEXED_FRAMES], or does not match [durationMs].
 */
internal suspend fun loadVideoFrames(context: Context, uri: Uri, durationMs: Long): VideoFrameIndex? = withContext(Dispatchers.IO) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context.applicationContext, uri, null)
        val videoTrack = (0 until extractor.trackCount).firstOrNull { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: return@withContext null
        extractor.selectTrack(videoTrack)
        var buffer = LongArray(1024)
        var size = 0
        while (true) {
            ensureActive()
            val timeUs = extractor.sampleTime
            if (timeUs < 0L) break
            if (size >= VideoFrameIndex.MAX_INDEXED_FRAMES) return@withContext null
            if (size == buffer.size) buffer = buffer.copyOf(buffer.size * 2)
            buffer[size++] = timeUs
            if (!extractor.advance()) break
        }
        VideoFrameIndex.fromSampleTimesUs(buffer.copyOf(size), durationMs)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } finally {
        runCatching { extractor.release() }
    }
}
