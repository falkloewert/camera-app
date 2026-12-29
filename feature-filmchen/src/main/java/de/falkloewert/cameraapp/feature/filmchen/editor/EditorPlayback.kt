package de.falkloewert.cameraapp.feature.filmchen.editor

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.RawResourceDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.image.ImageOutput
import androidx.media3.exoplayer.util.EventLogger
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.feature.filmchen.R
import java.io.File
import kotlinx.coroutines.delay

/** What the preview player shows right now; the player writes it, the editor screen draws it. */
internal class PreviewState {
    var playing by mutableStateOf(false)
    // Play was tapped, also while the player still loads: what the button shows and toggles.
    var playWanted by mutableStateOf(false)
    var compare by mutableStateOf<Compare?>(null)
    var playlistNo by mutableIntStateOf(0)
    var currentId by mutableStateOf<String?>(null)
    // The photo on screen, shown by the editor itself so only the photo zooms, from the moment it appears.
    var still by mutableStateOf<Still?>(null)
    // Its piece: stays the photo until a video frame replaces it, while the player already counts the next piece.
    var stillId by mutableStateOf<String?>(null)
    var frameNanos by mutableLongStateOf(0L)
    // Photos near the playhead, decoded ahead: the player decodes a photo only once its piece has started, the last
    // video frame stood about a second and the photo lost that time.
    val stills = mutableStateMapOf<String, Bitmap>()
    // The player's own picture, for a photo not decoded ahead yet; it may come a little before its piece starts.
    var delivered by mutableStateOf<Pair<Bitmap, Long>?>(null)
    // The film time ‹ › went to: its frame comes from [FrameWindow] at once, the player follows once the steps rest
    // ([stepSought]) and shows it itself a moment later ([stepArrived]).
    var steppedTo by mutableStateOf<Long?>(null)
    var stepSought by mutableStateOf(false)
    var stepArrived by mutableStateOf(false)
}

/** The preview player: every timed piece (playable or missing placeholder) as a 1:1 playlist. */
@androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class) // seek parameters, dynamic scheduling
internal fun previewPlayer(context: Context): ExoPlayer =
    ExoPlayer.Builder(context, PreviewRenderersFactory(context))
        // Dynamic scheduling (default in media3 1.11) sleeps 1 s during a photo or placeholder before a video
        // because ImageRenderer finishes early while the next video's renderers wait in STATE_ENABLED,
        // freezing player.currentPosition in 1 s jumps (androidx/media #3286).
        .experimentalSetDynamicSchedulingEnabled(false)
        // Sound goes on into the next piece without waiting for the picture. Else a piece shorter than the sound's
        // buffer never starts: the sound waits for more, that for the picture to be done, that for the sound's clock.
        .enablePerStreamMediaProgression(true)
        .build()
        .apply {
            setSeekParameters(SeekParameters.EXACT)
            // Debug builds log play, seek and dropped frames for the app log file (#140, #139).
            if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) addAnalyticsListener(EventLogger())
        }

/** Shows the film time [t] of [committed] in the paused player. */
internal fun ExoPlayer.seekFilm(committed: TimelineLayout, t: Long) {
    val (span, offset) = committed.timedAt(t) ?: return
    val index = committed.timed.indexOf(span)
    // Right after an edit the playlist may not be set yet; it starts at the time then anyway.
    if (index < mediaItemCount) seekTo(index, span.positionAt(offset))
}

/**
 * Keeps [player] in step with the edited film: playlist, sound, speed, the photo on screen and the playhead while
 * playing. Releases the player when the editor leaves. Returns the output the player puts photos out through.
 */
@androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class) // image output, RawResourceDataSource
@Composable
internal fun PreviewState.syncPlayer(
    player: ExoPlayer,
    timeline: EditorTimelineState,
    f: Filmchen,
    committed: TimelineLayout,
    selectedId: () -> String?,
    missing: Set<String>,
    media: EditorMedia,
    failed: MutableList<String>,
    stabilized: StabilizedPreviews,
): ImageOutput {
    val missingPlaceholderUri = remember { RawResourceDataSource.buildRawResourceUri(R.raw.missing_placeholder) }
    val mutedIds = f.clips.filter { it.muted }.map { it.id }.toSet()
    val currentMuted by rememberUpdatedState(mutedIds)
    // Tempo: the player runs as fast as the piece does where it is; missing placeholders already carry filmMs as their item duration (rate = 1).
    val speeds = committed.timed.associate { it.piece.id to it.speeds }
    val currentCommitted by rememberUpdatedState(committed)
    fun rateHere(): Double = currentCommitted.timed(currentId)?.rateAt(player.currentPosition) ?: 1.0
    // The fastest the preview has sound at, less if the device refuses that.
    var soundUpTo by remember { mutableStateOf(MAX_PLAYBACK_WITH_AUDIO) }
    val stillOutput = remember {
        val main = Handler(Looper.getMainLooper())
        object : ImageOutput {
            override fun onImageAvailable(presentationTimeUs: Long, bitmap: Bitmap) {
                main.post {
                    // Never leak the 1x1 black placeholder bitmap into an adjacent real photo's still/delivered cache.
                    if (currentCommitted.timed.firstOrNull { it.piece.id == currentId }?.missing == true) return@post
                    delivered = bitmap to System.nanoTime()
                    val s = still
                    if (s == null) still = Still(bitmap, presentationTimeUs / 1000, System.nanoTime())
                    else if (s.bitmap == null) still = s.copy(bitmap = bitmap)
                }
            }

            override fun onDisabled() {}
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (isPlaying) steppedTo = null
                // The zoom runs on its own clock while playing: start it where the player is now.
                if (isPlaying) still = still?.copy(offsetMs = player.currentPosition, shownAtNanos = System.nanoTime())
            }

            override fun onEvents(player: Player, events: Player.Events) {
                playWanted = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            }

            override fun onRenderedFirstFrame() {
                still = null // a video frame is on screen
                compare?.leftAt?.let { if (playlistNo > it) compare = null } // the player shows the chosen level itself
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val rateBefore = currentCommitted.timed(currentId)?.speeds?.let { it.rateAt((it.endMs - 1).toDouble()) } ?: 1.0
                currentId = mediaItem?.mediaId
                val span = currentCommitted.timed(currentId)
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && ranOver(player.currentPosition, rateBefore, span?.rateAt(0) ?: 1.0)) player.seekTo(0)
                if (span?.missing == true) {
                    still = null
                    stillId = null
                    player.volume = 0f
                    player.setPlaybackRate(1.0)
                    return
                }
                val photo = span?.piece?.takeIf { it.photo }
                if (photo != null) {
                    stillId = photo.id
                    val recent = delivered?.takeIf { System.nanoTime() - it.second < DELIVERED_FRESH_NANOS }?.first
                    still = Still(stills[photo.uri] ?: recent, player.currentPosition, System.nanoTime())
                }
                // ponytail: the volume switches on the app thread, a muted piece may let the first ~0.1 s through
                // in the preview; the export (#90) mutes exactly. Per-piece audio processing if it bothers.
                player.volume = if (mediaItem?.mediaId in currentMuted) 0f else 1f
                player.setPlaybackRate(rateHere())
            }

            override fun onPlaybackParametersChanged(parameters: PlaybackParameters) {
                // Android refused this speed for the sound, and the picture follows the sound's clock: go on without it.
                val rate = rateHere()
                if (rate > 1.0 && parameters.speed < rate * 0.99) soundUpTo = minOf(soundUpTo, rate * 0.99)
            }

            // The sound was just switched off for a fast piece (or on again): its clock may have left the speed at 1x.
            override fun onTracksChanged(tracks: Tracks) {
                if (currentCommitted.timed.firstOrNull { it.piece.id == currentId }?.missing != true) player.setPlaybackRate(rateHere())
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) media.playerStarted()
                if (state == Player.STATE_ENDED) {
                    timeline.timeMs = currentCommitted.totalMs
                    player.pause() // else the next move of the line would start the film again
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                media.playerStarted()
                // A clip vanished or lost its grant while the editor was open: it becomes "Clip fehlt".
                val span = currentCommitted.timed.getOrNull(player.currentMediaItemIndex)
                val copy = player.currentMediaItem?.localConfiguration?.uri?.takeIf { it.scheme == "file" }?.path
                if (copy != null) {
                    stabilized.lost(File(copy)) // the clip itself is there, the playlist takes it again
                    return
                }
                if (span != null && !span.missing && span.piece.uri !in failed) failed += span.piece.uri
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    /** The copy the player itself plays; while off and on are compared it stays as it was. */
    fun playerCopy(p: FilmchenClip): StabilizedPreviews.Copy? {
        val on = compare?.takeIf { it.pieceId == p.id && it.leftAt == null }?.on ?: p.stabilize
        return if (on && !p.photo) stabilized.of(p) else null
    }
    val playlist = committed.timed.map { PlaylistEntry(it.piece.id, it.piece.uri, it.piece.startMs, it.piece.endMs, it.missing, it.piece.filmMs, playerCopy(it.piece)) }
    LaunchedEffect(playlist, stabilized.loaded) {
        // Else the copies made earlier would replace the playlist right after it was set.
        if (!stabilized.loaded) return@LaunchedEffect
        // ponytail: the whole playlist is set again after every edit (a short re-buffer); diff by id if it flickers.
        // A short wait first, so holding ‹ › at a photo sets it once at the end instead of 20 times a second.
        // The first one goes in at once: play works as soon as the editor is there (#336).
        if (playlistNo > 0) delay(PLAYLIST_SETTLE_MS)
        // Only the kind of each photo, a content URI has no file extension and without it playback fails. The full
        // probe of all clips took seconds.
        val photoTypes = media.photoTypes(committed.timed.filter { !it.missing && it.piece.photo }.map { it.piece.uri }.distinct())
        val items = committed.timed.map { span ->
            val p = span.piece
            // A photo without a type is gone; the probe marks it missing in a moment.
            if (span.missing || p.photo && p.uri !in photoTypes) {
                MediaItem.Builder()
                    .setUri(missingPlaceholderUri)
                    .setMediaId(p.id)
                    .setImageDurationMs(p.filmMs)
                    .setMimeType("image/png")
                    .build()
            } else {
                if (p.photo) {
                    MediaItem.Builder().setUri(p.uri).setMediaId(p.id).setImageDurationMs(p.lengthMs).setMimeType(photoTypes[p.uri]).build()
                } else {
                    videoItem(p, playerCopy(p))
                }
            }
        }
        if (items.isEmpty()) still = null // no video frame will come to clear the last photo
        val at = committed.timedAt(timeline.timeMs)
        player.setMediaItems(items, at?.let { committed.timed.indexOf(it.first) } ?: 0, at?.let { it.first.positionAt(it.second) } ?: 0)
        player.prepare()
        playlistNo++
    }
    // A selected piece plays in a loop (#342). A photo or placeholder repeats the same way.
    val looping = committed.timed(selectedId()) != null
    LaunchedEffect(looping) { player.repeatMode = if (looping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF }
    LaunchedEffect(mutedIds, currentId, missing) {
        val isMissing = committed.timed.firstOrNull { it.piece.id == currentId }?.missing == true
        player.volume = if (isMissing || currentId in mutedIds) 0f else 1f
    }
    LaunchedEffect(speeds, currentId) { player.setPlaybackRate(rateHere()) }
    // ExoPlayer's sound goes up to 8x (DefaultAudioSink.MAX_PLAYBACK_SPEED), on some devices less. Faster pieces run
    // video-only in the preview, else the audio clock held picture and line back; the saved file has their sound.
    var audioDisabled by remember { mutableStateOf(false) }
    LaunchedEffect(speeds, currentId, soundUpTo) {
        // For the whole piece: on and off again at the ends of its range would stop the picture each time.
        val off = (speeds[currentId]?.fastest ?: 1.0) > soundUpTo
        if (off != audioDisabled) {
            audioDisabled = off
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, off)
                .build()
        }
    }
    LaunchedEffect(playing) {
        var ran: Pair<String?, Double>? = null
        while (playing) {
            withFrameNanos { frameNanos = it }
            // By id: right after an edit the player still has the old playlist, its index may be another piece's.
            val id = player.currentMediaItem?.mediaId
            val chosen = currentCommitted.timed(selectedId())
            if (chosen != null && chosen.piece.id != id) {
                // It ran on into the next piece just as this one was selected.
                (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == chosen.piece.id }?.let { player.seekTo(it, 0) }
                continue
            }
            val span = currentCommitted.timed(id) ?: continue
            val position = player.currentPosition
            // Into or out of the piece's range. Not compared with what the player reports: a device may refuse a tempo.
            val rate = span.rateAt(position)
            if (id to rate != ran) player.setPlaybackRate(rate)
            ran = id to rate
            val t = span.startMs + span.offsetAt(position)
            timeline.timeMs = if (chosen != null) chosen.inside(t) else t
        }
    }
    return stillOutput
}

/** Decodes the photos near the playhead ahead and returns the zoom of the photo on screen. */
@Composable
internal fun PreviewState.stillScale(
    committed: TimelineLayout,
    timeMs: Long,
    shownSpan: Pair<TimelineLayout.Span, Long>?,
    stillSpan: TimelineLayout.Span?,
    media: EditorMedia,
): Float {
    val density = LocalDensity.current
    val stillPx = with(density) { 480.dp.roundToPx() }
    val nearPhotos = committed.timed.drop(shownSpan?.let { committed.timed.indexOf(it.first) } ?: 0)
        .take(PRELOAD_PIECES).filter { !it.missing && it.piece.photo }.map { it.piece.uri }
    LaunchedEffect(nearPhotos) {
        stills.keys.retainAll(nearPhotos.toSet())
        for (uri in nearPhotos) if (uri !in stills) media.still(uri, stillPx)?.let { stills[uri] = it }
    }
    // "Leichter Zoom" of the photo on screen, as far as its time has run (the export zooms the same way). While playing
    // it counts from when the photo appeared, not from the player position: that one lags at a change of piece (the
    // next picture got the old zoom for a frame) and steps back a little now and then (the zoom jittered).
    return still?.let { s ->
        val span = stillSpan ?: return@let 1f
        val offset = when {
            playing -> s.offsetMs + ((frameNanos - s.shownAtNanos) / 1_000_000).coerceAtLeast(0)
            shownSpan != null && shownSpan.first == span -> shownSpan.second
            // The line already in the next or previous piece, its first frame not yet drawn.
            timeMs >= span.startMs -> span.piece.lengthMs
            else -> 0L
        }
        if (span.piece.zoom && span.piece.lengthMs > 0) FilmchenEdit.zoomAt(offset.toFloat() / span.piece.lengthMs) else 1f
    } ?: 1f
}

/**
 * Whether a piece already ran on to [positionMs] at the tempo [before] of the last one, a faster one: at 10x a change
 * that takes half a second eats five, a photo was gone at once. A little is less visible than starting it again.
 */
internal fun ranOver(positionMs: Long, before: Double, rate: Double): Boolean = before > rate && positionMs / rate > MAX_RUN_OVER_MS

/**
 * Tempo in the preview: the piece's playback rate, pitch kept, as the export does it, so picture and sound of an
 * unmuted piece are the same in both.
 * ponytail: the rate switches on the app thread when the player reaches the next piece or an end of the speed range, a
 * frame late at most.
 */
private fun ExoPlayer.setPlaybackRate(rate: Double) {
    playbackParameters = PlaybackParameters(rate.toFloat())
}

/** Key for rebuilding the preview playlist whenever a piece, its range, missing state, film length or stabilized copy changes. */
private data class PlaylistEntry(
    val id: String,
    val uri: String,
    val startMs: Long,
    val endMs: Long?,
    val missing: Boolean,
    val filmMs: Long,
    val copy: StabilizedPreviews.Copy?,
)

/** A photo the player put on screen: [offsetMs] into its piece at [shownAtNanos] (System.nanoTime). */
internal data class Still(val bitmap: Bitmap?, val offsetMs: Long, val shownAtNanos: Long)

/** The range of [p], from its stabilized [copy] or the original (null). */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun videoItem(p: FilmchenClip, copy: StabilizedPreviews.Copy?): MediaItem =
    MediaItem.Builder().setUri(copy?.file?.toUri() ?: p.uri.toUri()).setMediaId(p.id)
        .setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(p.startMs - (copy?.startMs ?: 0L))
                .setEndPositionMs(
                    when {
                        copy == null -> p.endMs ?: C.TIME_END_OF_SOURCE
                        copy.endMs > p.outMs -> p.outMs - copy.startMs
                        else -> C.TIME_END_OF_SOURCE
                    },
                )
                .build(),
        )
        .build()

internal const val PLAYLIST_SETTLE_MS = 250L
private const val PRELOAD_PIECES = 4 // the piece at the line and the next three
private const val DELIVERED_FRESH_NANOS = 200_000_000L
private const val MAX_RUN_OVER_MS = 400
private const val MAX_PLAYBACK_WITH_AUDIO = 8.0
