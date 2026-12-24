package de.falkloewert.cameraapp.v2

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.get
import androidx.lifecycle.Observer
import de.falkloewert.cameraapp.core.camera.PreviewSnapshot
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** A rebind without frames by then failed (notice card) or hangs: the frozen frame goes. */
internal const val FROZEN_FRAME_MAX_MS = 8_000L

/** The pre-blurred frozen frame fades into the new session's first frames (#142, like Google Camera). */
internal const val FROZEN_FRAME_FADE_MS = 150

/**
 * Bounded timeout for the tiny PixelCopy before falling back to safeBitmap. The old session streams meanwhile, so
 * patience costs no black frame; 220 ms were too few for a slow device (#260).
 */
private const val FROZEN_PIXEL_COPY_TIMEOUT_MS = 1_500L

/** One thread for PixelCopy frozen-frame copies and black-frame probes so callbacks never stall the UI thread. */
internal val previewCopyHandler: Handler by lazy {
    Handler(HandlerThread("PreviewCopy").apply { start() }.looper)
}

/** What the preview shows now, for the dual camera's photo. */
internal fun PreviewView.snapshot(): PreviewSnapshot? =
    safeBitmap()?.let { PreviewSnapshot(it, display?.rotation ?: android.view.Surface.ROTATION_0) }

/** The preview's picture; null for an empty view, where getBitmap throws (layout change, multi-window). */
internal fun PreviewView.safeBitmap(): Bitmap? =
    if (width == 0 || height == 0) null else runCatching { bitmap }.getOrNull()

/** The preview shows camera frames, for the rebind wait (see `CameraAction.BindPreview`). */
private fun PreviewView.streaming(): Boolean = previewStreamState.value == PreviewView.StreamState.STREAMING

internal inline fun <reified T : View> PreviewView.findChild(): T? {
    for (i in 0 until childCount) {
        val child = getChildAt(i)
        if (child is T) return child
    }
    return null
}

/**
 * Captures a tiny ([FROZEN_CAPTURE_MAX_EDGE] px max edge) preview copy without hitting CameraX's
 * full-resolution 100 ms [PreviewView.getBitmap] semaphore on the main thread. Prefers TextureView or
 * SurfaceView PixelCopy, and only hits [PreviewView.safeBitmap] (#238) if that fails. A copy of the window is no
 * substitute: it has a hole where the SurfaceView is, so the switch would show black (#260).
 */
private suspend fun captureFrozenBitmap(view: PreviewView): Bitmap? {
    val viewWidth = view.width
    val viewHeight = view.height
    if (viewWidth <= 0 || viewHeight <= 0) return null
    val (targetWidth, targetHeight) = scaledDimensions(viewWidth, viewHeight, FROZEN_CAPTURE_MAX_EDGE)
    view.findChild<TextureView>()?.let { textureView ->
        if (textureView.isAvailable) {
            val copy = runCatching { textureView.getBitmap(targetWidth, targetHeight) }.getOrNull()
            if (copy != null) return copy
        }
    }
    view.findChild<SurfaceView>()?.let { surfaceView ->
        val copy = copySurfaceView(surfaceView, targetWidth, targetHeight)
        if (copy != null) {
            if (!isFrameBlack(copy.width, copy.height) { x, y -> copy[x, y] }) return copy
            copy.recycle()
        }
    }
    return view.safeBitmap()
}

private suspend fun copySurfaceView(surfaceView: SurfaceView, width: Int, height: Int): Bitmap? {
    if (surfaceView.holder.surface?.isValid != true) return null
    return withTimeoutOrNull(FROZEN_PIXEL_COPY_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            val posted = previewCopyHandler.post {
                if (!cont.isActive) return@post
                val surface = surfaceView.holder.surface
                if (surface == null || !surface.isValid) {
                    if (cont.isActive) cont.resume(null)
                    return@post
                }
                val dest = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val listener = PixelCopy.OnPixelCopyFinishedListener { result ->
                    if (!cont.isActive) {
                        dest.recycle()
                        return@OnPixelCopyFinishedListener
                    }
                    if (result == PixelCopy.SUCCESS) {
                        cont.resume(dest) { _, value, _ -> value?.recycle() }
                    } else {
                        dest.recycle()
                        cont.resume(null)
                    }
                }
                try {
                    PixelCopy.request(surfaceView, dest, listener, previewCopyHandler)
                } catch (_: Throwable) {
                    dest.recycle()
                    if (cont.isActive) cont.resume(null)
                }
            }
            if (!posted && cont.isActive) cont.resume(null)
        }
    }
}

/**
 * The preview's last frame over a rebind until the new session streams, see `CameraAction.BindPreview`. One
 * transition path for every mode, lens, dual and night switch; the decisions live in [ViewfinderTransition]
 * (JVM-tested). [freeze] captures a tiny preview copy off the main thread, blurs it when already tiny, and
 * publishes the overlay before unbind; the full-res fallback (#238) still blurs asynchronously.
 */
internal class FrozenFrame(private val view: PreviewView, private val scope: CoroutineScope) {
    var image by mutableStateOf<ImageBitmap?>(null)
        private set

    /** Counts the rebinds; a change restarts the overlay effect for the new session. */
    var rebinds by mutableIntStateOf(0)
        private set

    /** The rebind whose new session streams, see [ViewfinderTransition]. */
    var streamed by mutableIntStateOf(0)
        private set

    /** A live surface must keep its size until freeze has tried to read its last picture. */
    var protectSurface by mutableStateOf(view.streaming())
        private set

    private val transition = ViewfinderTransition()

    /** The engine closes the old session while its last picture is still being copied (#302). */
    private var copying = false

    val observer = Observer<PreviewView.StreamState> {
        val wasStreaming = transition.streaming
        val live = it == PreviewView.StreamState.STREAMING
        transition.streamState(live)
        protectSurface = copying || live && transition.phase != ViewfinderTransition.Phase.WAITING
        if (!wasStreaming && transition.streaming) streamed = transition.cycle
    }

    // PERFORMANCE can report STREAMING before the dual compositor has produced a picture.
    // COMPATIBLE waits for the TextureView update. Keep the low-power SurfaceView for single cameras.
    fun preparePreview(dual: Boolean) {
        view.implementationMode = if (dual) PreviewView.ImplementationMode.COMPATIBLE else PreviewView.ImplementationMode.PERFORMANCE
        if (dual) transition.streamState(false)
    }

    fun streaming(): Boolean = view.streaming() &&
        (view.implementationMode != PreviewView.ImplementationMode.COMPATIBLE || transition.phase != ViewfinderTransition.Phase.WAITING)

    suspend fun freeze() {
        val capture = transition.begin(view.streaming())
        val cycle = transition.cycle
        if (!capture) {
            protectSurface = false
            rebinds = cycle
            // The engine runs on Main.immediate without a Compose frame clock. Give the overlay one
            // frame, yielding past the frame callback so the next bind does not take the surface before traversal.
            awaitFrame()
            yield()
            return
        }
        val picture: Bitmap?
        val blurred: ImageBitmap?
        copying = true
        try {
            picture = captureFrozenBitmap(view)
            blurred = if (picture != null && isFrozenCaptureSized(picture.width, picture.height)) {
                withContext(Dispatchers.Default) {
                    runCatching { prepareFrozenFrame(picture) }.getOrNull()
                }
            } else {
                null
            }
        } catch (e: CancellationException) {
            if (transition.cycle == cycle) {
                protectSurface = view.streaming() && transition.phase != ViewfinderTransition.Phase.WAITING
                rebinds = cycle
            }
            throw e
        } finally {
            copying = false
        }
        if (transition.cycle != cycle) {
            picture?.recycle()
            return
        }
        if (picture == null || !transition.frameArrived(cycle)) {
            picture?.recycle()
            protectSurface = view.streaming() && transition.phase != ViewfinderTransition.Phase.WAITING
            rebinds = cycle
            return
        }
        if (blurred != null) {
            picture.recycle()
            image = blurred
        } else {
            image = picture.asImageBitmap()
            scope.launch(Dispatchers.Default) {
                val frame = runCatching { prepareFrozenFrame(picture) }.getOrNull() ?: return@launch
                withContext(Dispatchers.Main.immediate) {
                    if (transition.cycle == cycle && transition.hasFrame) image = frame
                }
            }
        }
        protectSurface = false
        rebinds = cycle
        // The engine runs on Main.immediate without a Compose frame clock. Give the overlay one
        // frame, yielding past the frame callback so the next bind does not take the surface before traversal.
        awaitFrame()
        yield()
    }

    fun clear(cycle: Int) {
        if (transition.cycle != cycle) return
        transition.clear()
        protectSurface = view.streaming()
        image = null
    }
}

/**
 * Mode and photo aspect changes enter BINDING before the engine asks for the old frame.
 * A bound session can also report a corrected aspect without another freeze.
 */
internal fun CameraScreenState.displayAspect(previous: Float, protectSurface: Boolean, hasFrame: Boolean): Float =
    if (protectSurface && !hasFrame && notice == null && !shutterEnabled) previous else viewfinderAspect
