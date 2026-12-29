package de.falkloewert.cameraapp.feature.filmchen.editor

import android.graphics.Color
import android.graphics.SurfaceTexture
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Off and on of "Stabilisieren" at once (#291): while a piece is selected the preview player keeps playing it as [on],
 * sound and time included, and the other picture lies over or under it with a player of its own. A tap only changes
 * which one is on top, nothing is loaded. [leftAt] is set once the piece is no longer selected: the player then loads
 * the chosen picture (its playlist number goes past [leftAt]) while the layer still covers it.
 */
internal data class Compare(val pieceId: String, val on: Boolean, val leftAt: Int? = null)

/** The stabilized picture ([on]) or the original; [visible] = the chosen one. */
internal class CompareLayer(val on: Boolean, val item: MediaItem, val visible: Boolean, val onFailed: () -> Unit)

/** How a layer catches up with the preview player: a small drift by its speed, unseen, a big one by a jump (null). */
internal fun catchUpSpeed(driftMs: Long, rate: Double): Float? = when {
    abs(driftMs) > MAX_DRIFT_MS * maxOf(1.0, rate) -> null
    abs(driftMs) <= FINE_DRIFT_MS * maxOf(1.0, rate) -> rate.toFloat()
    else -> (rate * (1 + (driftMs / (rate * 500)).coerceIn(-0.25, 0.25))).toFloat()
}

/** In a loop of [lengthMs] one of the two may have started over already: the short way round counts (#342). */
internal fun loopDrift(driftMs: Long, lengthMs: Long): Long = when {
    lengthMs <= 0 || abs(driftMs) <= lengthMs / 2 -> driftMs
    driftMs > 0 -> driftMs - lengthMs
    else -> driftMs + lengthMs
}

/**
 * The picture of [layer] in step with [main]. Hidden it lies under the player's picture and stays up to date.
 * [active]: [main] is in this layer's piece. [looping]: it repeats that piece, and so does the layer. [moved] is only the signal that the paused player was moved or loaded anew.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun CompareLayerView(layer: CompareLayer, main: ExoPlayer, active: Boolean, playing: Boolean, looping: Boolean, rateAt: (positionMs: Long) -> Double, moved: () -> Any, fit: Boolean) {
    val context = LocalContext.current
    val failed by rememberUpdatedState(layer.onFailed)
    val visible by rememberUpdatedState(layer.visible)
    val currentRate by rememberUpdatedState(rateAt)
    var ready by remember { mutableStateOf(false) } // its view really holds a picture
    var view by remember { mutableStateOf<TextureView?>(null) }
    var aspect by remember { mutableStateOf(0f) }
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            setSeekParameters(SeekParameters.EXACT)
            trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
        }
    }
    // After a trim the view keeps its last picture until the new range is there.
    LaunchedEffect(layer.item) {
        player.setMediaItem(layer.item, if (active) main.currentPosition else 0L)
        player.prepare()
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.height > 0) aspect = size.width * size.pixelWidthHeightRatio / size.height
            }

            override fun onPlayerError(error: PlaybackException) = failed()
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    // The first frame can get lost on its way into the view although player and view both report it: look at the pixels.
    LaunchedEffect(active, ready) {
        while (active && !ready) {
            delay(30)
            ready = view?.holdsPicture() == true
        }
    }
    LaunchedEffect(looping) { player.repeatMode = if (looping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF }
    LaunchedEffect(active, playing, looping) {
        if (!active) {
            player.pause()
        } else if (playing) {
            player.setScrubbingModeEnabled(false)
            player.setPlaybackSpeed(currentRate(main.currentPosition).toFloat())
            player.play()
            while (true) {
                val rate = currentRate(main.currentPosition)
                val drift = main.currentPosition - player.currentPosition
                val speed = catchUpSpeed(if (looping) loopDrift(drift, main.duration) else drift, rate)
                if (speed == null) player.seekTo(main.currentPosition) else if (speed != player.playbackParameters.speed) player.setPlaybackSpeed(speed)
                if (speed == null) {
                    delay(400) // a jump needs a moment to land
                } else {
                    // An end of the speed range is felt sooner, else the layer runs on at the old tempo.
                    var waited = 0
                    while (waited < 100 && currentRate(main.currentPosition) == rate) {
                        delay(20)
                        waited += 20
                    }
                }
            }
        } else {
            player.pause()
            player.setScrubbingModeEnabled(true)
            snapshotFlow(moved).collectLatest {
                if (!visible) delay(80) // the one in sight follows the finger, a hidden one when it rests
                player.seekTo(main.currentPosition)
                // Paused there is only this one frame: ask again if it got lost. The player ignores a seek to where it is.
                var nudge = 1L
                while (withTimeoutOrNull(400) { snapshotFlow { ready }.first { it } } == null) {
                    player.seekTo(main.currentPosition + nudge)
                    nudge = 1 - nudge
                }
            }
        }
    }
    AndroidView(
        factory = { ctx ->
            val texture = TextureView(ctx).apply {
                view = this
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var surface: Surface? = null

                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        surface = Surface(texture).also(player::setVideoSurface)
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        ready = false
                        player.clearVideoSurface(surface)
                        surface?.release()
                        return true
                    }
                }
            }
            val frame = AspectRatioFrameLayout(ctx).apply { addView(texture) }
            FrameLayout(ctx).apply { addView(frame, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER)) }
        },
        update = {
            (it.getChildAt(0) as AspectRatioFrameLayout).run {
                resizeMode = if (fit) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                setAspectRatio(aspect)
            }
        },
        // Under the player's picture, not transparent: an unseen TextureView would get no frames.
        modifier = Modifier.fillMaxSize().zIndex(if (layer.visible && active && ready) 1f else -1f),
    )
}

/** An empty view is transparent, a black video is not. */
private fun TextureView.holdsPicture(): Boolean {
    val pixel = (if (isAvailable) getBitmap(1, 1) else null) ?: return false
    return Color.alpha(pixel.getPixel(0, 0)).also { pixel.recycle() } != 0
}

private const val FINE_DRIFT_MS = 12
private const val MAX_DRIFT_MS = 400
