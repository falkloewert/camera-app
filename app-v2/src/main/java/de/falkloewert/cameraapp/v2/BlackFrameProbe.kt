package de.falkloewert.cameraapp.v2

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import androidx.camera.view.PreviewView
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** After a new session streams, the frozen frame waits at most this long for a non-black preview picture. */
internal const val BLACK_FRAME_MAX_MS = 600L

/** A delivered picture that stays black this long is a dark scene, not a late one (#302). */
internal const val DARK_SCENE_MS = 200L
internal const val BLACK_FRAME_POLL_MS = 40L
internal const val BLACK_FRAME_FALLBACK_POLL_MS = 60L

/** Edge length of the 1 KB bitmap used for fast black-frame probes (TextureView / PixelCopy). */
private const val BLACK_PROBE_EDGE = 16

/** Spots of the preview (fractions) away from the corners, where the dual bubble sits. */
private val BLACK_PROBES = listOf(0.5f to 0.5f, 0.4f to 0.4f, 0.65f to 0.6f, 0.4f to 0.65f, 0.6f to 0.35f)

/** Channel value up to which a pixel counts as black. */
private const val BLACK_LEVEL = 4

/** True when every probe spot in [BLACK_PROBES] has all RGB channels at or below [BLACK_LEVEL]. */
internal fun isFrameBlack(width: Int, height: Int, pixelAt: (x: Int, y: Int) -> Int): Boolean {
    if (width <= 0 || height <= 0) return false
    return BLACK_PROBES.all { (fx, fy) ->
        val x = (fx * (width - 1)).toInt().coerceIn(0, width - 1)
        val y = (fy * (height - 1)).toInt().coerceIn(0, height - 1)
        val pixel = pixelAt(x, y)
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        maxOf(r, g, b) <= BLACK_LEVEL
    }
}

/** [NO_PICTURE]: nothing delivered yet, or black where a dark scene and a missing picture look the same (TextureView). */
internal enum class BlackCheck { BLACK, NO_PICTURE, NOT_BLACK, UNAVAILABLE }

/**
 * Classifies a SurfaceView [PixelCopy] black-frame probe result. Newly bound surfaces often report
 * [PixelCopy.ERROR_SOURCE_NO_DATA] or [PixelCopy.ERROR_SOURCE_INVALID] right after `STREAMING` before the
 * first frame is queued; treating those as [BlackCheck.NO_PICTURE] keeps polling off-thread instead of falling
 * back permanently to full-res main-thread [PreviewView.getBitmap].
 */
internal fun classifySurfaceBlackCheck(result: Int, black: Boolean): BlackCheck = when (result) {
    PixelCopy.SUCCESS -> if (black) BlackCheck.BLACK else BlackCheck.NOT_BLACK
    PixelCopy.ERROR_SOURCE_NO_DATA, PixelCopy.ERROR_SOURCE_INVALID -> BlackCheck.NO_PICTURE
    else -> BlackCheck.UNAVAILABLE
}

/**
 * Fast 16x16 (1 KB) black-frame probe for [PreviewView]: uses [TextureView.getBitmap] when backed by a
 * TextureView, or async [PixelCopy.request] on [previewCopyHandler] when backed by a SurfaceView. Transient
 * not-yet-queued SurfaceView errors map to [BlackCheck.NO_PICTURE] via [classifySurfaceBlackCheck]; other
 * failures return [BlackCheck.UNAVAILABLE] so callers fall back cleanly to [showsBlackFallback].
 */
internal class BlackFrameProbe(private val view: PreviewView) {
    // Reused on the UI thread for TextureView probes.
    private var textureBitmap: Bitmap? = null

    // Reused on previewCopyHandler for SurfaceView PixelCopy probes.
    private var surfaceBitmap: Bitmap? = null
    private var copyInFlight = false

    suspend fun checkFast(): BlackCheck {
        if (view.width == 0 || view.height == 0) return BlackCheck.UNAVAILABLE
        view.findChild<TextureView>()?.let { return checkTextureView(it) }
        view.findChild<SurfaceView>()?.let { return checkSurfaceView(it) }
        return BlackCheck.UNAVAILABLE
    }

    /**
     * Every session (also dual, night, slow motion and time lapse) may report STREAMING while its surface is still black
     * for a moment (dual bubble up to 300 ms on the Pixel 9 Pro after a swap): waits bounded for a picture, so the frozen
     * frame never hands over to a black one. False: only the less precise fallback could tell.
     */
    suspend fun awaitPicture(): Boolean {
        var fast = true
        var blackSince = 0L
        withTimeoutOrNull(BLACK_FRAME_MAX_MS) {
            while (true) {
                val black = if (fast) {
                    when (checkFast()) {
                        BlackCheck.BLACK -> {
                            val now = SystemClock.elapsedRealtime()
                            if (blackSince == 0L) blackSince = now
                            now - blackSince < DARK_SCENE_MS
                        }
                        BlackCheck.NO_PICTURE -> true
                        BlackCheck.NOT_BLACK -> false
                        BlackCheck.UNAVAILABLE -> {
                            fast = false
                            view.showsBlackFallback()
                        }
                    }
                } else {
                    view.showsBlackFallback()
                }
                if (!black) break
                delay(if (fast) BLACK_FRAME_POLL_MS else BLACK_FRAME_FALLBACK_POLL_MS)
            }
        }
        return fast
    }

    private fun checkTextureView(textureView: TextureView): BlackCheck {
        if (!textureView.isAvailable) return BlackCheck.UNAVAILABLE
        val probe = textureBitmap ?: createBitmap(BLACK_PROBE_EDGE, BLACK_PROBE_EDGE).also { textureBitmap = it }
        // getBitmap may return the destination unchanged if the texture disappears mid-copy.
        probe.eraseColor(android.graphics.Color.BLACK)
        val copied = runCatching { textureView.getBitmap(probe) }.getOrNull() ?: return BlackCheck.UNAVAILABLE
        return if (isFrameBlack(copied.width, copied.height) { x, y -> copied[x, y] }) {
            BlackCheck.NO_PICTURE
        } else {
            BlackCheck.NOT_BLACK
        }
    }

    private suspend fun checkSurfaceView(surfaceView: SurfaceView): BlackCheck =
        suspendCancellableCoroutine { cont ->
            val posted = previewCopyHandler.post {
                if (!cont.isActive) return@post
                val surface = surfaceView.holder.surface
                if (surface == null || !surface.isValid) {
                    if (cont.isActive) cont.resume(BlackCheck.UNAVAILABLE)
                    return@post
                }
                val reused = !copyInFlight
                val bitmap = if (reused) {
                    surfaceBitmap ?: createBitmap(BLACK_PROBE_EDGE, BLACK_PROBE_EDGE).also { surfaceBitmap = it }
                } else {
                    createBitmap(BLACK_PROBE_EDGE, BLACK_PROBE_EDGE)
                }
                if (reused) copyInFlight = true
                val listener = PixelCopy.OnPixelCopyFinishedListener { result ->
                    if (reused) copyInFlight = false
                    if (!cont.isActive) {
                        if (!reused) bitmap.recycle()
                        return@OnPixelCopyFinishedListener
                    }
                    val outcome = classifySurfaceBlackCheck(
                        result = result,
                        black = result == PixelCopy.SUCCESS &&
                            isFrameBlack(bitmap.width, bitmap.height) { x, y -> bitmap[x, y] },
                    )
                    if (!reused) bitmap.recycle()
                    cont.resume(outcome)
                }
                try {
                    PixelCopy.request(surfaceView, bitmap, listener, previewCopyHandler)
                } catch (_: Throwable) {
                    if (reused) copyInFlight = false else bitmap.recycle()
                    if (cont.isActive) cont.resume(BlackCheck.UNAVAILABLE)
                }
            }
            if (!posted && cont.isActive) cont.resume(BlackCheck.UNAVAILABLE)
        }
}

/** Fallback black-frame check via [PreviewView.getBitmap]; a laid-out view may still be waiting for pixels. */
internal fun PreviewView.showsBlackFallback(): Boolean {
    val picture = safeBitmap() ?: return width > 0 && height > 0
    val black = isFrameBlack(picture.width, picture.height) { x, y -> picture[x, y] }
    picture.recycle()
    return black
}
