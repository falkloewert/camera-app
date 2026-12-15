package de.falkloewert.cameraapp.feature.filmchen.editor

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultRenderersFactory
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

/** ExoPlayer's renderers with photos decoded only as large as the preview needs. */
@OptIn(UnstableApi::class)
internal class PreviewRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun getImageDecoderFactory(context: Context): ImageDecoder.Factory {
        // The physical display, not the window: the player outlives split screen and unfolding.
        val display = Util.getCurrentDisplayModeSize(context)
        return BitmapFactoryImageDecoder.Factory(context).setMaxOutputSize(photoDecodeLimitPx(display.x, display.y))
    }
}
