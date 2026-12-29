package de.falkloewert.cameraapp.feature.filmchen.export

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import androidx.core.net.toUri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer

/** Sequential decode, off the UI thread. Only two small luma grids and the trajectory survive between frames. */
internal suspend fun analyzeVideo(
    context: Context,
    piece: ExportPiece,
    endMs: Long?,
    progress: (Long) -> Unit,
): CorrectionTrack {
    val active = currentCoroutineContext()
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, piece.uri.toUri(), null)
        val index = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        }
        extractor.selectTrack(index)
        val startUs = piece.startMs * 1000
        if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val format = extractor.getTrackFormat(index)
        val rotation = format.getInteger(MediaFormat.KEY_ROTATION, 0)
        format.setInteger(MediaFormat.KEY_ROTATION, 0)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val name = checkNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format))
        val decoder = MediaCodec.createByCodecName(name)
        var path: MotionPath? = null
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            var previous: MotionTracker.Frame? = null
            var lastUs = -MIN_INTERVAL_US
            val sampler = LumaSampler()
            decode(extractor, decoder, startUs, endMs?.times(1000) ?: Long.MAX_VALUE, { active.ensureActive() }) { slot, us ->
                if (us - lastUs >= MIN_INTERVAL_US) {
                    val frame = checkNotNull(decoder.getOutputImage(slot)).use(sampler::read)
                    (path ?: MotionPath(frame.aspect).also { path = it })
                        .add(us, previous?.let { MotionTracker.track(it, frame) })
                    previous = frame
                    lastUs = us
                    progress(us - startUs)
                }
            }
        } finally {
            decoder.release()
        }
        return checkNotNull(path) { "no frames" }.smooth(rotation) { active.ensureActive() }
    } finally {
        extractor.release()
    }
}

// Include 60 fps with timestamp jitter. Bound memory and smoothing work on high-speed and malformed streams.
private const val MIN_INTERVAL_US = 12_000L
private const val POLL_US = 5_000L

/**
 * Hands out the decoded frames from [startUs] until [endUs]; true = the video ended before. [toSurface]: each is on the
 * codec's surface by then, otherwise it is still in its slot.
 */
internal fun decode(
    source: MediaExtractor,
    codec: MediaCodec,
    startUs: Long,
    endUs: Long,
    checkActive: () -> Unit,
    toSurface: Boolean = false,
    frame: (slot: Int, us: Long) -> Unit,
): Boolean {
    val info = MediaCodec.BufferInfo()
    var inputDone = false
    var lastActivity = SystemClock.elapsedRealtime()
    while (true) {
        checkActive()
        check(SystemClock.elapsedRealtime() - lastActivity < 15_000) { "Video decoder stalled" }
        var fed = false
        if (!inputDone) {
            val slot = codec.dequeueInputBuffer(0)
            if (slot >= 0) {
                val pts = source.sampleTime
                val size = if (pts < 0) -1 else source.readSampleData(checkNotNull(codec.getInputBuffer(slot)), 0)
                if (size < 0) {
                    codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    codec.queueInputBuffer(slot, 0, size, pts, 0)
                    source.advance()
                }
                lastActivity = SystemClock.elapsedRealtime()
                fed = true
            }
        }
        val slot = codec.dequeueOutputBuffer(info, if (fed) 0 else POLL_US)
        if (slot < 0) continue
        val us = info.presentationTimeUs
        val last = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        val picture = info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
        // Stop on decoded PTS, not input PTS: a B frame before the cut may follow a reference beyond it.
        val past = picture && us >= endUs
        val wanted = picture && !past && us >= startUs
        if (toSurface) codec.releaseOutputBuffer(slot, wanted)
        try {
            if (wanted) frame(slot, us)
        } finally {
            if (!toSurface) codec.releaseOutputBuffer(slot, false)
        }
        if (past) return false
        if (last) return true
        lastActivity = SystemClock.elapsedRealtime()
    }
}

/** Average a 3x3 grid in each cell. Bulk row reads avoid crossing the direct-buffer boundary per pixel. */
internal class LumaSampler {
    private var row = ByteArray(0)

    fun read(image: Image): MotionTracker.Frame {
        check(image.format == ImageFormat.YUV_420_888)
        val plane = image.planes.first()
        val crop = image.cropRect
        return sample(plane.buffer, plane.rowStride, plane.pixelStride, crop.left, crop.top, crop.width(), crop.height())
    }

    fun sample(
        buffer: ByteBuffer, stride: Int, step: Int, left: Int, top: Int, width: Int, height: Int,
    ): MotionTracker.Frame {
        val w = MotionTracker.WIDTH
        val h = MotionTracker.HEIGHT
        val pixels = IntArray(w * h)
        val offsets = IntArray(w * 3) { (2 * it + 1) * width / (6 * w) * step }
        val size = (width - 1) * step + 1
        if (row.size < size) row = ByteArray(size)
        val base = buffer.position() + top * stride + left * step
        for (y in 0 until h * 3) {
            val sourceY = (2 * y + 1) * height / (6 * h)
            buffer.position(base + sourceY * stride)
            buffer.get(row, 0, size)
            val out = (y / 3) * w
            for (x in 0 until w) {
                val i = x * 3
                pixels[out + x] += (row[offsets[i]].toInt() and 255) +
                    (row[offsets[i + 1]].toInt() and 255) + (row[offsets[i + 2]].toInt() and 255)
            }
        }
        for (i in pixels.indices) pixels[i] = (pixels[i] + 4) / 9
        return MotionTracker.Frame(pixels, width.toDouble() / height)
    }
}
