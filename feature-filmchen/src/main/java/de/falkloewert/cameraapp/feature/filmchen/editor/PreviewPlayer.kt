package de.falkloewert.cameraapp.feature.filmchen.editor

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink.AudioTrackBufferSizeProvider
import androidx.media3.exoplayer.image.BitmapFactoryImageDecoder
import androidx.media3.exoplayer.image.ImageDecoder

/**
 * The longest side a photo is decoded to for the preview (#139). media3 halves a photo until its long side fits, so the
 * long side ends at >= the display's short side, the short side at >= half of it (16:9). Enough: the preview mostly
 * shows the 480 dp stills from [EditorMedia] anyway.
 * media3's own limit (2 x the long side - 1) decoded a 12 MP photo whole: after every play, seek and photo start the
 * player waited 0.2 to 0.9 s in BUFFERING for it.
 */
internal fun photoDecodeLimitPx(displayWidthPx: Int, displayHeightPx: Int): Int = minOf(displayWidthPx, displayHeightPx) * 2 - 1

/** ExoPlayer's renderers with photos decoded only as large as the preview needs, and no gap between two pieces (#389). */
@OptIn(UnstableApi::class, ExperimentalApi::class)
internal class PreviewRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    init {
        // A second decoder has the next piece's first frame ready. With one, a cut that is no key frame stopped picture
        // and sound for 0.2 to 0.5 s while it decoded up to there.
        experimentalSetEnableMediaCodecVideoRendererPrewarming(true)
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            // The speed counts from now on, not only once the sound buffered at the old speed (half a second) is played.
            .setEnableAudioOutputPlaybackParameters(true)
            .setAudioTrackBufferSizeProvider { min, encoding, mode, frameSize, sampleRate, bitrate, maxSpeed ->
                // Android plays only once the buffer is full, and media3 makes it 8 times as long for a speed of 8.
                AudioTrackBufferSizeProvider.DEFAULT.getBufferSizeInBytes(min, encoding, mode, frameSize, sampleRate, bitrate, minOf(maxSpeed, 4.0))
            }
            .build()

    override fun getImageDecoderFactory(context: Context): ImageDecoder.Factory {
        // The physical display, not the window: the player outlives split screen and unfolding.
        val display = Util.getCurrentDisplayModeSize(context)
        return BitmapFactoryImageDecoder.Factory(context).setMaxOutputSize(photoDecodeLimitPx(display.x, display.y))
    }
}
