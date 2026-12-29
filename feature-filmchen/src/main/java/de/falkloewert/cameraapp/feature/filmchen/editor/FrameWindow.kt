package de.falkloewert.cameraapp.feature.filmchen.editor

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.PieceSpeeds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/** Frames of the video [uri] in a row by their time in it (us): every one from [fromUs] until [toUs]. */
internal class FrameRun<T>(val uri: String, val fromUs: Long, val toUs: Long, val frames: List<Pair<Long, T>> = emptyList()) {
    /**
     * What an exact seek to [us] shows in a piece ending at [endUs]: the first frame from there on, at the very end the
     * last one. Null = not in this run.
     */
    fun at(us: Long, endUs: Long): T? = index(us, endUs)?.let { frames[it].second }

    /** The time of the frame [step] after the one shown at [us]; null = not in this run. */
    fun timeOf(us: Long, endUs: Long, step: Int): Long? = index(us, endUs)?.let { frames.getOrNull(it + step)?.first }

    private fun index(us: Long, endUs: Long): Int? {
        if (us !in fromUs until toUs) return null
        val next = frames.indexOfFirst { it.first >= us }
        if (next >= 0 && frames[next].first < endUs) return next
        // Behind the last frame of the piece: only sure once the run goes on to its end.
        return if (next >= 0 || toUs >= endUs) frames.indexOfLast { it.first < endUs }.takeIf { it >= 0 } else null
    }

    fun then(us: Long, frame: T) = FrameRun(uri, fromUs, us + 1, frames + (us to frame))

    fun until(us: Long) = FrameRun(uri, fromUs, maxOf(toUs, us), frames)

    fun after(fromUs: Long, earlier: List<Pair<Long, T>>) = FrameRun(uri, fromUs, toUs, earlier + frames)

    fun within(from: Long, to: Long) = FrameRun(uri, maxOf(fromUs, from), if (toUs == Long.MAX_VALUE && frames.none { it.first >= to }) toUs else minOf(toUs, to), frames.filter { it.first in from until to })
}

/** Which picture of which file the preview shows: at [us] of [uri], the piece there goes from [startUs] until [endUs]. */
internal data class FramePlace(val uri: String, val us: Long, val startUs: Long, val endUs: Long) {
    companion object {
        /** [offsetMs] of film into [p], from its stabilized [copy] or the original (null), as [seekFilm] and [videoItem] have it. */
        fun of(p: FilmchenClip, offsetMs: Long, copy: StabilizedPreviews.Copy?): FramePlace {
            val start = p.startMs - (copy?.startMs ?: 0)
            val end = if (copy == null) p.endMs else p.outMs - copy.startMs
            return FramePlace(copy?.file?.toUri()?.toString() ?: p.uri, (start + (p.speeds.clipAt(offsetMs.toDouble()) - p.startMs).roundToLong()) * 1000, start * 1000, end?.times(1000) ?: Long.MAX_VALUE)
        }
    }
}

/**
 * The film time, from the piece's start on, of the frame [step] after the one at [place]: by the real times of the frames,
 * a phone's are not even. Behind the piece's last frame it is [filmMs], before the first -1; null = not known.
 */
internal fun FrameRun<*>.stepFrom(place: FramePlace, speeds: PieceSpeeds, filmMs: Long, step: Int): Long? {
    if (uri != place.uri) return null
    val next = timeOf(place.us, place.endUs, step)
    if (next == null) return filmMs.takeIf { step > 0 && toUs >= place.endUs && at(place.us, place.endUs) != null }
    if (next < place.startUs) return -1
    if (next >= place.endUs) return filmMs
    // Down to whole ms: the seek goes to the first frame from there on.
    return speeds.filmAt((speeds.startMs + (next - place.startUs) / 1000).toDouble()).toLong()
}

/**
 * The times to decode next so that [reachUs] on either side of [us] is there; null = enough. Goes on before half of it is
 * used up. A range that does not touch [run] starts a new one.
 */
internal fun missingFrames(run: FrameRun<*>?, uri: String, us: Long, reachUs: Long): LongRange? {
    val from = (us - reachUs).coerceAtLeast(0)
    val to = us + reachUs
    if (run == null || run.uri != uri || us !in run.fromUs..run.toUs) return from until to
    // Forward first: the frame at the line itself may be the one missing.
    if (run.toUs < us + reachUs / 2) return run.toUs until to
    if (run.fromUs > (us - reachUs / 2).coerceAtLeast(0)) return from until run.fromUs
    return null
}

/**
 * The frames around the line, decoded ahead while the preview stands (#389): the player needs up to a second for a step,
 * it decodes a 4K video from the last key frame again every time. [run] works in the background, [at] only looks.
 */
internal class FrameWindow(private val context: Context) {
    private data class Place(val uri: String, val us: Long, val reachUs: Long)

    private val moved = Channel<Unit>(Channel.CONFLATED)
    @Volatile
    private var place: Place? = null
    var frames by mutableStateOf<FrameRun<Bitmap>?>(null)
        private set

    /** The line stands at [us] of the video [uri], one frame there is [frameMs] long. */
    fun follow(uri: String, us: Long, frameMs: Double) {
        place = Place(uri, us, (FRAMES_EACH_WAY * frameMs * 1000).roundToLong())
        moved.trySend(Unit)
    }

    /** Nothing to decode for now (it plays, an export runs); the frames stay. */
    fun rest() {
        place = null
    }

    suspend fun run() = withContext(Dispatchers.IO) {
        val active = currentCoroutineContext()
        for (signal in moved) {
            while (true) {
                active.ensureActive()
                val p = place ?: break
                val gap = missingFrames(frames, p.uri, p.us, p.reachUs) ?: break
                val here = frames?.takeIf { it.uri == p.uri && p.us in it.fromUs..it.toUs }?.within(p.us - p.reachUs, p.us + p.reachUs)
                val earlier = if (here != null && gap.last < here.fromUs) mutableListOf<Pair<Long, Bitmap>>() else null
                if (earlier == null) frames = here ?: FrameRun(p.uri, gap.first, gap.first) else frames = here
                val end = gap.last + 1
                try {
                    val ended = decodeFrames(context, p.uri, gap.first, end, checkWanted = {
                        active.ensureActive()
                        val now = place
                        if (now == null || now.uri != p.uri || now.us !in p.us - p.reachUs..p.us + p.reachUs) throw Moved()
                    }) { us, frame ->
                        if (earlier != null) earlier += us to frame else frames = frames?.then(us, frame)
                    }
                    frames = if (earlier != null) frames?.after(gap.first, earlier) else frames?.until(if (ended) Long.MAX_VALUE else end)
                } catch (_: Moved) {
                    continue
                } catch (e: Exception) {
                    active.ensureActive()
                    Log.w("FrameWindow", "no frames ahead", e)
                    break // the player still seeks; the next place tries again
                }
            }
        }
    }

    private class Moved : RuntimeException()

    private companion object {
        const val FRAMES_EACH_WAY = 13 // about 100 MB in all
    }
}
