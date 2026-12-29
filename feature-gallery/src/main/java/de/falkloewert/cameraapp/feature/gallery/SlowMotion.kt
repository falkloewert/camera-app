package de.falkloewert.cameraapp.feature.gallery

import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.core.content.edit
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.filmchen.SpeedRange
import de.falkloewert.cameraapp.core.media.gallery.CAPTURE_FILE_FPS
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.media.gallery.captureRateText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Positions are on the saved 30 fps timeline. The end is exclusive. */
internal data class SlowMotion(val durationMs: Long, val factor: Float, val startMs: Long = 0, val endMs: Long = durationMs) {
    val edited get() = startMs != 0L || endMs != durationMs

    /** The same range for the editor. */
    val speedRange get() = SpeedRange(startMs, endMs, realTimeRate = factor.toDouble())

    fun speedAt(us: Long): Float = if (us in startMs * 1000 until endMs * 1000) 1f else factor

    /** How long it plays from the start of the file to here. */
    fun playedMs(ms: Long): Long {
        val slow = ms.coerceIn(startMs, endMs) - startMs
        return slow + ((ms - slow) / factor).toLong()
    }

    fun nextChangeUs(us: Long): Long? = when {
        us < startMs * 1000 -> startMs * 1000
        us < endMs * 1000 && endMs < durationMs -> endMs * 1000
        else -> null
    }

    /** Keep at least one stored frame between the handles, also when dragging one past the other. */
    fun move(start: Long, end: Long): SlowMotion {
        val frame = minOf(34L, durationMs)
        return if (start != startMs) copy(startMs = start.coerceIn(0, endMs - frame))
        else copy(endMs = end.coerceIn(startMs + frame, durationMs))
    }

    fun restore(saved: String?): SlowMotion {
        val start = saved?.substringBefore(',')?.toLongOrNull() ?: return this
        val end = saved.substringAfter(',').toLongOrNull() ?: return this
        return if (start >= 0 && end <= durationMs && end - start >= 34) copy(startMs = start, endMs = end) else this
    }

    companion object {
        fun from(capture: Capture, fps: Float?): SlowMotion? {
            if (!capture.isSlowMotionCandidate || fps == null || !fps.isFinite() || fps < 60f) return null
            return SlowMotion(capture.durationMs, fps / CAPTURE_FILE_FPS)
        }
    }
}

private val Capture.isSlowMotionCandidate get() = slowMotion && durationMs > 0 && filmchen == null && expiresMs == null

private val Capture.rangeKey get() = "$uri/$name/$durationMs"
private fun Context.ranges() = getSharedPreferences("slo-mo-ranges", Context.MODE_PRIVATE)

/** The capture rate belongs to this file, independent of the current lens and speed choice. */
internal suspend fun Capture.readSlowMotion(context: Context): SlowMotion? {
    if (!isSlowMotionCandidate) return null
    val fps = readCaptureRate(context)
    return withContext(Dispatchers.IO) { SlowMotion.from(this@readSlowMotion, fps)?.restore(context.ranges().getString(rangeKey, null)) }
}

/** Frames per second the camera took, null if the file does not say. */
internal suspend fun Capture.readCaptureRate(context: Context): Float? = withContext(Dispatchers.IO) {
    runCatching {
        MediaMetadataRetriever().use {
            it.setDataSource(context, uri.toUri())
            it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
        }
    }.getOrNull()
}

/** How this one was taken, see [captureRateText][de.falkloewert.cameraapp.core.media.gallery.captureRateText]. */
internal fun Capture.captureRateText(fps: Float?): String? = captureRateText(slowMotion, timeLapse, fps)

/** The range chosen in the viewer; null without one, then the file itself plays as intended. */
internal suspend fun Capture.readChosenRange(context: Context): SlowMotion? =
    if (rangeKey in context.ranges()) readSlowMotion(context)?.takeIf { it.edited } else null

internal fun Capture.rememberRange(context: Context, range: SlowMotion) {
    context.ranges().edit {
        if (range.edited) putString(rangeKey, "${range.startMs},${range.endMs}") else remove(rangeKey)
    }
}
