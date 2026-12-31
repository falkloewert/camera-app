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
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import de.falkloewert.cameraapp.core.media.SlowMotionDenoise
import de.falkloewert.cameraapp.core.media.gallery.Capture
import kotlinx.coroutines.delay

/** The one player of the viewer; it holds the video of the page in view, see [show]. */
@Stable
internal class VideoState(private val context: Context) : Player.Listener {
    private var filtered = false

    /** The picture shows another moment than [positionMs]; see [preview]. */
    var previewing by mutableStateOf(false)
        private set

    /** A finger holds the position, see [scrub]; [resume]: it played before and goes on after. */
    var scrubbing by mutableStateOf(false)
        private set
    private var resume = false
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
    var failed by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0)
        private set

    var afterPlayback by mutableStateOf(false)
        private set
    var preciseTime by mutableStateOf(false)
        private set
    var frameRate by mutableStateOf(VideoFrameIndex.DEFAULT_FPS)
        private set

    var slowMotion by mutableStateOf<SlowMotion?>(null)
        private set

    fun setRange(range: SlowMotion?) {
        slowMotion = range
        updateSpeed(positionMs)
    }

    private fun updateSpeed(ms: Long) {
        val speed = slowMotion?.speedAt(ms * 1000) ?: 1f
        if (player.playbackParameters.speed != speed) player.setPlaybackSpeed(speed)
    }

    /** Loads the video, paused at its start; null empties the player. */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun show(uri: String?, range: SlowMotion?) {
        if (uri == this.uri && range == slowMotion) return
        this.uri = uri
        ready = false
        failed = false
        pause()
        leavePreview()
        leaveScrub()
        positionMs = 0
        afterPlayback = false
        preciseTime = false
        frameRate = VideoFrameIndex.DEFAULT_FPS
        if (uri == null) {
            setRange(null)
            return player.clearMediaItems()
        }
        // Effects have to be installed before prepare. Keep ordinary videos on the direct decoder path.
        if (filtered != (range != null)) {
            replacePlayer()
            filtered = range != null
        }
        if (filtered) player.setVideoEffects(listOf(SlowMotionDenoise()))
        setRange(range)
        player.setMediaItem(MediaItem.fromUri(uri.toUri()))
        player.prepare()
    }

    private fun replacePlayer() {
        player.removeListener(this)
        player.release()
        player = newPlayer()
    }

    fun toggle() {
        endPreview()
        leaveScrub()
        if (player.playbackState == Player.STATE_ENDED) seek(0)
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause() else player.play()
    }

    fun pause() {
        resume = false
        player.pause()
    }

    /** Pauses and shows the picture at [ms] while the playhead stays, until [endPreview]. */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun preview(ms: Long) {
        if (!previewing) {
            leaveScrub()
            player.pause()
            previewing = true
            // Else each seek of the drag cancels the one before and no picture appears until the finger rests.
            player.setScrubbingModeEnabled(true)
        }
        player.seekTo(ms)
    }

    fun endPreview() {
        if (previewing) seek(positionMs)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun leavePreview() {
        if (!previewing) return
        previewing = false
        player.setScrubbingModeEnabled(false)
    }

    /** Pause on the actual player position, even between two ticks of followPosition. */
    fun step(frames: VideoFrameIndex, delta: Int) {
        if (scrubbing || previewing || failed) return
        val from = if (playing) player.currentPosition else positionMs
        if (!frames.canStep(from, delta, afterPlayback)) return
        val next = frames.step(from, delta, afterPlayback)
        pause()
        preciseTime = true
        seek(next)
    }

    /** Goes to [ms] and holds the video there until [endScrub], else it would run on under a resting finger. */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun scrub(ms: Long) {
        leavePreview()
        if (!scrubbing) {
            scrubbing = true
            resume = player.playWhenReady
            player.pause()
            player.setScrubbingModeEnabled(true)
        }
        preciseTime = true
        seek(ms)
    }

    fun endScrub() {
        if (!scrubbing) return
        val goOn = resume
        leaveScrub()
        if (goOn && player.playbackState != Player.STATE_ENDED) player.play()
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun leaveScrub() {
        if (!scrubbing) return
        scrubbing = false
        resume = false
        player.setScrubbingModeEnabled(false)
    }

    private fun seek(ms: Long) {
        leavePreview()
        afterPlayback = false
        positionMs = ms
        updateSpeed(ms)
        player.seekTo(ms)
    }

    suspend fun followPosition() {
        while (playing && !previewing && !scrubbing) {
            positionMs = player.currentPosition
            updateSpeed(positionMs)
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

    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onEvents(player: Player, events: Player.Events) {
        val fps = this.player.videoFormat?.frameRate ?: return
        if (fps.isFinite() && fps >= 1f) frameRate = fps
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        playing = isPlaying
        if (isPlaying) {
            afterPlayback = true
            preciseTime = false
        } else if (!previewing && !scrubbing && afterPlayback) {
            positionMs = player.currentPosition
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        // Else it stays "playing" at the end and a seek back would start it.
        if (playbackState == Player.STATE_ENDED) player.pause()
    }

    override fun onRenderedFirstFrame() {
        ready = true
    }

    override fun onPlayerError(error: PlaybackException) {
        val source = uri
        if (filtered && source != null) {
            // A GPU that rejects the effect must still be able to play the original.
            filtered = false
            val goOn = player.playWhenReady
            replacePlayer()
            updateSpeed(positionMs)
            player.setMediaItem(MediaItem.fromUri(source.toUri()), positionMs)
            player.prepare()
            if (goOn) player.play()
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
