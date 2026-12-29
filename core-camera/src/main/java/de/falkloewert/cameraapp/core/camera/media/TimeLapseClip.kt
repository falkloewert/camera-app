package de.falkloewert.cameraapp.core.camera.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import de.falkloewert.cameraapp.core.camera.TimeLapse
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * Turns a time-lapse recording (the kept frames with their real-time stamps) into the saved clip: the
 * same encoded frames, retimed to [TimeLapse.PLAYBACK_FPS], so any player shows the speed-up. Nothing is
 * re-encoded, so this takes about as long as copying the file.
 */
internal object TimeLapseClip {

    private const val UNSAVED_PREFIX = "unsaved-"

    /** No constant in the SDK: the muxer writes it as com.android.capture.fps, like Android's own time lapses. */
    private const val KEY_CAPTURE_FPS = "time-lapse-fps"

    /**
     * Moves the recording out of the cache, where the next start deletes leftovers: until it is saved, it exists only
     * here. Returns where it is now.
     */
    fun keep(recorded: File, dir: File): File {
        val kept = File(dir, UNSAVED_PREFIX + recorded.name)
        return if (recorded.renameTo(kept)) kept else recorded
    }

    /** Recordings an earlier run could not save, e.g. on a full disk. */
    fun unsaved(dir: File): List<File> = dir.listFiles { f -> f.name.startsWith(UNSAVED_PREFIX) }.orEmpty().toList()

    /**
     * Writes the clip of [source] to a new MediaStore video described by [values]; blocking, call off the main thread.
     * [factor], the speed-up, goes into the file as its capture rate; null if it is no longer known.
     */
    fun save(context: Context, source: File, values: ContentValues, factor: Double?): Uri {
        val resolver = context.contentResolver
        return resolver.writePending(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) { uri ->
            val target = resolver.openFileDescriptor(uri, "rw") ?: error("cannot open $uri")
            target.use { retime(source, it.fileDescriptor, factor) }
        }
    }

    private fun retime(source: File, target: FileDescriptor, factor: Double?) {
        val times = withVideoTrack(source) { extractor, _ ->
            buildList {
                while (extractor.sampleTime >= 0) {
                    add(extractor.sampleTime)
                    extractor.advance()
                }
            }
        }
        require(times.isNotEmpty()) { "no frames recorded" }
        val clipTimes = TimeLapse.clipTimesUs(times)
        val rotation = MediaMetadataRetriever().use {
            it.setDataSource(source.path)
            it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        }
        withVideoTrack(source) { extractor, format ->
            val muxer = MediaMuxer(target, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                muxer.setOrientationHint(rotation)
                if (factor != null) format.setFloat(KEY_CAPTURE_FPS, TimeLapse.captureFps(factor))
                val track = muxer.addTrack(format)
                muxer.start()
                var buffer = ByteBuffer.allocate(0)
                val info = MediaCodec.BufferInfo()
                for (time in clipTimes) {
                    val size = extractor.sampleSize.toInt()
                    if (size > buffer.capacity()) buffer = ByteBuffer.allocate(size)
                    val read = extractor.readSampleData(buffer, 0)
                    val sync = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    info.set(0, read, time, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(track, buffer, info)
                    extractor.advance()
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
        }
    }

    /** Runs [block] with an extractor on the first video track of [file]; the recording has no other track. */
    private fun <T> withVideoTrack(file: File, block: (MediaExtractor, MediaFormat) -> T): T {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: error("no video track")
            extractor.selectTrack(index)
            return block(extractor, extractor.getTrackFormat(index))
        } finally {
            extractor.release()
        }
    }
}
