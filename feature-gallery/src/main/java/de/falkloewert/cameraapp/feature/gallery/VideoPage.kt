package de.falkloewert.cameraapp.feature.gallery

import android.content.Context
import android.view.LayoutInflater
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import de.falkloewert.cameraapp.core.media.gallery.Capture
import kotlinx.coroutines.delay

/** The one player of the viewer; it holds the video of the page in view, see [show]. */
@Stable
@androidx.annotation.OptIn(UnstableApi::class) // scrubbing mode and video effects
internal class VideoState(private val context: Context) : Player.Listener {
    private val appContext = context.applicationContext
    private var filtered = false
    private var player by mutableStateOf(newPlayer())

    private fun newPlayer(): ExoPlayer = ExoPlayer.Builder(context)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build()
        .also { it.addListener(this) }

    /** The video in the player; its page shows the picture once [ready]. */
    var uri by mutableStateOf<String?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set

    /** True while play is wanted (including while scrubbing mode suppresses playback), so the play icon stays calm. */
    var playWanted by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0)
        private set
    var durationMs by mutableLongStateOf(0)
        private set
    var scrubbing by mutableStateOf(false)
        private set

    /** True after playback or pausing playback (floor to shown frame); false after seek/scrub/step (ceil). */
    var afterPlayback by mutableStateOf(false)
        private set
    var frames by mutableStateOf<VideoFrameIndex?>(null)
        private set
    var slowMotion by mutableStateOf<SlowMotion?>(null)
        private set

    private var scrubbingUri: String? = null
    private var playerFps: Float = VideoFrameIndex.DEFAULT_FPS

    fun setRange(range: SlowMotion?) {
        slowMotion = range
        updateSpeed(positionMs)
    }

    private fun updateSpeed(ms: Long) {
        val speed = slowMotion?.speedAt(ms * 1000) ?: 1f
        if (player.playbackParameters.speed != speed) player.setPlaybackSpeed(speed)
    }

    /** Loads the video, paused at its start; null empties the player. */
    fun show(uri: String?, range: SlowMotion?) {
        if (uri == this.uri && range == slowMotion) return
        if (scrubbing) {
            scrubbing = false
            scrubbingUri = null
            player.setScrubbingModeEnabled(false)
        }
        val uriChanged = uri != this.uri
        this.uri = uri
        ready = false
        failed = false
        player.pause()
        positionMs = 0
        durationMs = 0
        playWanted = false
        afterPlayback = false
        if (uriChanged) {
            frames = null
            playerFps = VideoFrameIndex.DEFAULT_FPS
        }
        if (uri == null) {
            setRange(null)
            return player.clearMediaItems()
        }
        // Effects have to be installed before prepare. Keep ordinary videos on the direct decoder path.
        if (filtered != (range != null)) {
            replacePlayer()
            filtered = range != null
        }
        if (filtered) player.setVideoEffects(listOf(SlowMotionDenoise))
        setRange(range)
        player.setMediaItem(MediaItem.fromUri(uri.toUri()))
        player.prepare()
    }

    private fun replacePlayer() {
        player.removeListener(this)
        player.release()
        player = newPlayer()
    }

    /** Loads real frame timestamps for [forUri] off the main thread when not yet indexed. */
    suspend fun loadFrames(forUri: String, fallbackDurationMs: Long) {
        if (uri != forUri || frames != null) return
        val loaded = loadVideoFrames(appContext, forUri.toUri(), effectiveDurationMs(fallbackDurationMs))
        if (uri == forUri && loaded != null) frames = loaded
    }

    fun effectiveDurationMs(fallbackDurationMs: Long): Long = if (durationMs > 0L) durationMs else fallbackDurationMs

    fun frameIndex(fallbackDurationMs: Long): VideoFrameIndex =
        frames ?: VideoFrameIndex.uniform(effectiveDurationMs(fallbackDurationMs), playerFps)

    fun toggle() {
        if (player.playbackState == Player.STATE_ENDED) seek(0)
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause() else player.play()
    }

    fun pause() {
        if (scrubbing) {
            scrubbing = false
            scrubbingUri = null
            player.setScrubbingModeEnabled(false)
        }
        player.pause()
    }

    fun seek(ms: Long) {
        positionMs = ms
        afterPlayback = false
        updateSpeed(ms)
        player.seekTo(ms)
    }

    /** Enters scrubbing mode for [forUri]; scrubbing mode itself suspends playback and respects [pause] on ON_PAUSE. */
    fun scrubStart(forUri: String) {
        if (uri != forUri || failed) return
        if (scrubbing && scrubbingUri == forUri) return
        scrubbing = true
        scrubbingUri = forUri
        player.setScrubbingModeEnabled(true)
    }

    fun scrubTo(forUri: String, ms: Long) {
        if (uri != forUri || failed) return
        val clamped = ms.coerceIn(0L, durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE)
        positionMs = clamped
        afterPlayback = false
        updateSpeed(clamped)
        player.seekTo(clamped)
    }

    /** Idempotent and bound to [forUri]: exits scrubbing mode and pauses only when released at the video's end. */
    fun scrubEnd(forUri: String, fallbackDurationMs: Long) {
        if (!scrubbing || scrubbingUri != forUri) return
        val end = effectiveDurationMs(fallbackDurationMs)
        if (uri == forUri && (player.playbackState == Player.STATE_ENDED || (end > 0L && positionMs >= end))) {
            player.pause()
        }
        scrubbing = false
        scrubbingUri = null
        player.setScrubbingModeEnabled(false)
    }

    fun seekDirect(forUri: String, ms: Long) {
        if (uri != forUri || failed) return
        val clamped = ms.coerceIn(0L, durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE)
        positionMs = clamped
        afterPlayback = false
        updateSpeed(clamped)
        player.seekTo(clamped)
    }

    /** Pauses and moves [delta] frames for [forUri]; returns true if a frame step occurred. */
    fun stepFrame(forUri: String, delta: Int, fallbackDurationMs: Long): Boolean {
        if (uri != forUri || failed) return false
        val index = frameIndex(fallbackDurationMs)
        if (!index.canStep(positionMs, delta, afterPlayback)) return false
        val next = index.step(positionMs, delta, afterPlayback)
        if (player.playWhenReady) player.pause()
        positionMs = next
        afterPlayback = false
        updateSpeed(next)
        player.seekTo(next)
        return true
    }

    suspend fun followPosition() {
        while (true) {
            if (!scrubbing) {
                positionMs = player.currentPosition
                afterPlayback = true
                updateSpeed(positionMs)
            }
            // Wake at the next boundary even when crossing the lead-in at 8x.
            val nowUs = positionMs * 1000
            val change = slowMotion?.nextChangeUs(nowUs)
            val waitMs = change?.let { ((it - nowUs) / (1000 * player.playbackParameters.speed)).toLong() }
            delay(waitMs?.coerceIn(1, POSITION_MS) ?: POSITION_MS)
        }
    }

    fun attach(view: PlayerView) {
        view.player = player
    }

    fun release() = player.release()

    override fun onEvents(player: Player, events: Player.Events) {
        playWanted = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        val rate = this.player.videoFormat?.frameRate ?: Format.NO_VALUE.toFloat()
        if (rate.isFinite() && rate >= 1f) playerFps = rate
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        playing = isPlaying
        if (isPlaying) afterPlayback = true
        // Also the end, which the loop above no longer sees; never clobber position while scrubbing.
        if (!isPlaying && !scrubbing) positionMs = player.currentPosition
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY && !scrubbing) {
            val d = player.duration
            if (d != C.TIME_UNSET && d > 0L) durationMs = d
        }
        // Else it stays "playing" at the end and a seek back would start it; while scrubbing keep playWhenReady intact.
        if (playbackState == Player.STATE_ENDED && !scrubbing) {
            afterPlayback = true
            player.pause()
        }
    }

    override fun onRenderedFirstFrame() {
        ready = true
    }

    override fun onPlayerError(error: PlaybackException) {
        val source = uri
        if (filtered && source != null) {
            // A GPU that rejects the effect must still be able to play the original.
            filtered = false
            val resume = player.playWhenReady
            replacePlayer()
            updateSpeed(positionMs)
            player.setMediaItem(MediaItem.fromUri(source.toUri()), positionMs)
            player.prepare()
            if (resume) player.play()
        } else failed = true
    }

    private companion object {
        const val POSITION_MS = 50L
    }
}

/** One video: the player's picture once this page is in view, a still before that. */
@Composable
internal fun VideoPage(capture: Capture, tiles: Tiles, video: VideoState, onTap: () -> Unit) {
    val tap by rememberUpdatedState(onTap)
    val mine = video.uri == capture.uri
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { tap() } }) {
        if (mine && video.failed) {
            Unreadable()
            return@Box
        }
        if (mine) {
            LaunchedEffect(video.playing) { if (video.playing) video.followPosition() }
            AndroidView(
                factory = { LayoutInflater.from(it).inflate(R.layout.gallery_player_view, null) as PlayerView },
                update = {
                    video.attach(it)
                    it.keepScreenOn = video.playing
                },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (!mine || !video.ready) {
            val still by produceState(tiles.cached(capture.uri), capture.uri) { if (value == null) value = tiles.load(capture.uri.toUri()) }
            still?.let {
                Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }
    }
}
