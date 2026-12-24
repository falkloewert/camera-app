package de.falkloewert.cameraapp.v2

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.zIndex
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.get
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.BubbleBorderColor
import de.falkloewert.cameraapp.core.camera.BubbleStyle
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.NightTimes
import de.falkloewert.cameraapp.core.camera.PhotoAspect
import de.falkloewert.cameraapp.core.camera.PreviewSnapshot
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.camera.capability.VideoQuality
import de.falkloewert.cameraapp.core.ui.R as CoreUiR
import de.falkloewert.cameraapp.core.ui.components.HideStatusBarInDialog
import de.falkloewert.cameraapp.core.ui.components.CameraModeItem
import de.falkloewert.cameraapp.core.ui.components.ModeBar
import de.falkloewert.cameraapp.core.ui.components.ShutterButton
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonDefaults
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonState
import de.falkloewert.cameraapp.core.ui.components.ZoomControl
import de.falkloewert.cameraapp.core.ui.format.ZoomFormatter
import de.falkloewert.cameraapp.core.ui.rotation.rememberAnimatedGlyphRotation
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import de.falkloewert.cameraapp.feature.filmchen.FilmchenRecordingMark
import de.falkloewert.cameraapp.feature.filmchen.FilmchenSheet
import de.falkloewert.cameraapp.feature.filmchen.recordingName
import de.falkloewert.cameraapp.feature.panorama.PanoramaQueue
import java.io.FileNotFoundException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

private const val TIMER_TICK_MS = 250L

/** A rebind without frames by then failed (notice card) or hangs: the frozen frame goes. */
internal const val FROZEN_FRAME_MAX_MS = 8_000L

/** The pre-blurred frozen frame fades into the new session's first frames (#142, like Google Camera). */
private const val FROZEN_FRAME_FADE_MS = 150

/** After a new session streams, the frozen frame waits at most this long for a non-black preview picture. */
private const val BLACK_FRAME_MAX_MS = 600L

/** A delivered picture that stays black this long is a dark scene, not a late one (#302). */
private const val DARK_SCENE_MS = 200L
private const val BLACK_FRAME_POLL_MS = 40L
private const val BLACK_FRAME_FALLBACK_POLL_MS = 60L

/** Edge length of the 1 KB bitmap used for fast black-frame probes (TextureView / PixelCopy). */
private const val BLACK_PROBE_EDGE = 16

/** Spots of the preview (fractions) away from the corners, where the dual bubble sits. */
private val BLACK_PROBES = listOf(0.5f to 0.5f, 0.4f to 0.4f, 0.65f to 0.6f, 0.4f to 0.65f, 0.6f to 0.35f)

/** Channel value up to which a pixel counts as black. */
private const val BLACK_LEVEL = 4

/** Longest edge of the pre-blurred frozen preview frame: tiny so downscale + box blur finish in ~1 ms off-thread. */
private const val FROZEN_CAPTURE_MAX_EDGE = 128
private const val FROZEN_BLUR_RADIUS = 2
private const val FROZEN_BLUR_PASSES = 2

/**
 * Bounded timeout for the tiny PixelCopy before falling back to safeBitmap. The old session streams meanwhile, so
 * patience costs no black frame; 220 ms were too few for a slow device (#260).
 */
private const val FROZEN_PIXEL_COPY_TIMEOUT_MS = 1_500L

/** One thread for PixelCopy frozen-frame copies and black-frame probes so callbacks never stall the UI thread. */
private val previewCopyHandler: Handler by lazy {
    Handler(HandlerThread("PreviewCopy").apply { start() }.looper)
}

/** The controls fade to this while the dual bubble moves, so its landing spot behind them shows. */
private const val MOVING_BUBBLE_CONTROLS_ALPHA = 0.3f

/** A tap that started focusing, at [offset] in viewfinder pixels. Identity, not value, tells taps apart. */
private class FocusTap(val offset: Offset, val showSliders: Boolean)

/** What the preview shows now, for the dual camera's photo. */
private fun PreviewView.snapshot(): PreviewSnapshot? =
    safeBitmap()?.let { PreviewSnapshot(it, display?.rotation ?: android.view.Surface.ROTATION_0) }

/** The preview's picture; null for an empty view, where getBitmap throws (layout change, multi-window). */
private fun PreviewView.safeBitmap(): Bitmap? =
    if (width == 0 || height == 0) null else runCatching { bitmap }.getOrNull()

/** The preview shows camera frames, for the rebind wait (see `CameraAction.BindPreview`). */
private fun PreviewView.streaming(): Boolean = previewStreamState.value == PreviewView.StreamState.STREAMING

private inline fun <reified T : View> PreviewView.findChild(): T? {
    for (i in 0 until childCount) {
        val child = getChildAt(i)
        if (child is T) return child
    }
    return null
}

/** Target dimensions preserving aspect ratio with the longest edge capped at [maxEdge]. */
internal fun scaledDimensions(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || maxEdge <= 0) return maxOf(1, width) to maxOf(1, height)
    val edge = maxOf(width, height)
    if (edge <= maxEdge) return width to height
    val scale = maxEdge.toFloat() / edge
    return maxOf(1, (width * scale).roundToInt()) to maxOf(1, (height * scale).roundToInt())
}

/**
 * In-place separable box blur on an ARGB [pixels] buffer with clamped edges. Running [passes] iterations of a
 * small [radius] on a ~128 px thumbnail produces a soft pre-blurred image in < 1 ms on `Dispatchers.Default` and
 * avoids a live GPU RenderEffect blur on every animation frame.
 */
internal fun boxBlurArgb(pixels: IntArray, width: Int, height: Int, radius: Int, passes: Int = 1) {
    if (width <= 0 || height <= 0 || radius <= 0 || passes <= 0 || pixels.size < width * height) return
    val window = 2 * radius + 1
    val half = window / 2
    val temp = IntArray(width * height)
    repeat(passes) {
        for (y in 0 until height) {
            val row = y * width
            var aSum = 0
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (dx in -radius..radius) {
                val p = pixels[row + dx.coerceIn(0, width - 1)]
                aSum += (p ushr 24) and 0xFF
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (x in 0 until width) {
                temp[row + x] = (((aSum + half) / window) shl 24) or
                    (((rSum + half) / window) shl 16) or
                    (((gSum + half) / window) shl 8) or
                    ((bSum + half) / window)
                val outP = pixels[row + (x - radius).coerceIn(0, width - 1)]
                val inP = pixels[row + (x + radius + 1).coerceIn(0, width - 1)]
                aSum += ((inP ushr 24) and 0xFF) - ((outP ushr 24) and 0xFF)
                rSum += ((inP ushr 16) and 0xFF) - ((outP ushr 16) and 0xFF)
                gSum += ((inP ushr 8) and 0xFF) - ((outP ushr 8) and 0xFF)
                bSum += (inP and 0xFF) - (outP and 0xFF)
            }
        }
        for (x in 0 until width) {
            var aSum = 0
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (dy in -radius..radius) {
                val p = temp[dy.coerceIn(0, height - 1) * width + x]
                aSum += (p ushr 24) and 0xFF
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (y in 0 until height) {
                pixels[y * width + x] = (((aSum + half) / window) shl 24) or
                    (((rSum + half) / window) shl 16) or
                    (((gSum + half) / window) shl 8) or
                    ((bSum + half) / window)
                val outP = temp[(y - radius).coerceIn(0, height - 1) * width + x]
                val inP = temp[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                aSum += ((inP ushr 24) and 0xFF) - ((outP ushr 24) and 0xFF)
                rSum += ((inP ushr 16) and 0xFF) - ((outP ushr 16) and 0xFF)
                gSum += ((inP ushr 8) and 0xFF) - ((outP ushr 8) and 0xFF)
                bSum += (inP and 0xFF) - (outP and 0xFF)
            }
        }
    }
}

/** True when a captured preview frame is already at or below the pre-blurred target size. */
internal fun isFrozenCaptureSized(width: Int, height: Int): Boolean =
    width > 0 && height > 0 && maxOf(width, height) <= FROZEN_CAPTURE_MAX_EDGE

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

/** Compose may still be drawing [picture], even if createScaledBitmap returns the original. */
private fun prepareFrozenFrame(picture: Bitmap): ImageBitmap {
    val (width, height) = scaledDimensions(picture.width, picture.height, FROZEN_CAPTURE_MAX_EDGE)
    val scaled = if (width == picture.width && height == picture.height) {
        picture
    } else {
        Bitmap.createScaledBitmap(picture, width, height, true)
    }
    val pixels = IntArray(width * height)
    scaled.getPixels(pixels, 0, width, 0, 0, width, height)
    if (scaled !== picture) scaled.recycle()
    boxBlurArgb(pixels, width, height, radius = FROZEN_BLUR_RADIUS, passes = FROZEN_BLUR_PASSES)
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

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
private class BlackFrameProbe(private val view: PreviewView) {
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

    private fun checkTextureView(textureView: TextureView): BlackCheck {
        if (!textureView.isAvailable) return BlackCheck.UNAVAILABLE
        val probe = textureBitmap ?: Bitmap.createBitmap(
            BLACK_PROBE_EDGE,
            BLACK_PROBE_EDGE,
            Bitmap.Config.ARGB_8888,
        ).also { textureBitmap = it }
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
                    surfaceBitmap ?: Bitmap.createBitmap(
                        BLACK_PROBE_EDGE,
                        BLACK_PROBE_EDGE,
                        Bitmap.Config.ARGB_8888,
                    ).also { surfaceBitmap = it }
                } else {
                    Bitmap.createBitmap(BLACK_PROBE_EDGE, BLACK_PROBE_EDGE, Bitmap.Config.ARGB_8888)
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
private fun PreviewView.showsBlackFallback(): Boolean {
    val picture = safeBitmap() ?: return width > 0 && height > 0
    val black = isFrameBlack(picture.width, picture.height) { x, y -> picture[x, y] }
    picture.recycle()
    return black
}

/**
 * The preview's last frame over a rebind until the new session streams, see `CameraAction.BindPreview`. One
 * transition path for every mode, lens, dual and night switch; the decisions live in [ViewfinderTransition]
 * (JVM-tested). [freeze] captures a tiny preview copy off the main thread, blurs it when already tiny, and
 * publishes the overlay before unbind; the full-res fallback (#238) still blurs asynchronously.
 */
private class FrozenFrame(private val view: PreviewView, private val scope: CoroutineScope) {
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

/** Width of the viewfinder of [aspect] (width to height) that fits [maxWidth] by [maxHeight]. */
private fun viewfinderWidth(maxWidth: Dp, maxHeight: Dp, aspect: Float): Dp = minOf(maxWidth, maxHeight * aspect)

/** Container color of controls floating over the live viewfinder. */
internal fun overlayContainer(): Color = CameraChromeColors.overlayContainer

/**
 * The camera screen: viewfinder in the shape of the saved frame, top-aligned like Google Camera (3:4 photo,
 * 9:16 video) with pinch to zoom, tap to focus and double tap to switch the lens, the controls on a scrim
 * at the bottom, recording timer and snackbar on top, and a notice card when the camera is dead.
 */
@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    state: CameraScreenState,
    onMicHintClick: () -> Unit,
    updateAvailable: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // The viewfinder box has the aspect of the capture (4:3 photo, 16:9 video, both portrait) and the engine
    // binds the preview with the same ratio, so FIT shows the saved frame without cropping. Slow motion
    // takes no resolution selector and may deliver another ratio, FIT then letterboxes instead of cropping.
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            keepScreenOn = true
        }
    }
    val scope = rememberCoroutineScope()
    // A rebind (mode, lens, dual) turns the preview black until the new session streams; its last frame stays
    // meanwhile (Falk 2026-12-01: "irritierend").
    val frozen = remember(previewView, scope) { FrozenFrame(previewView, scope) }
    var lastShownAspect by remember { mutableFloatStateOf(state.viewfinderAspect) }
    val shownViewfinderAspect = state.displayAspect(lastShownAspect, frozen.protectSurface, frozen.image != null)
    // Commit only an applied layout. The overlay and the resize must appear in the same frame.
    if (shownViewfinderAspect != lastShownAspect) SideEffect { lastShownAspect = shownViewfinderAspect }
    val blackProbe = remember(previewView) { BlackFrameProbe(previewView) }
    val frozenAlpha = remember { Animatable(1f) }
    val bind = {
        viewModel.bind(previewView.surfaceProvider, lifecycleOwner, previewView::snapshot, frozen::streaming, frozen::preparePreview) {
            frozen.freeze()
        }
    }
    DisposableEffect(previewView, lifecycleOwner) {
        bind()
        onDispose { viewModel.unbind() }
    }
    DisposableEffect(frozen) {
        previewView.previewStreamState.observeForever(frozen.observer)
        onDispose { previewView.previewStreamState.removeObserver(frozen.observer) }
    }
    val notice by rememberUpdatedState(state.notice)
    val binding by rememberUpdatedState(state.isBinding)
    LaunchedEffect(frozen.rebinds) {
        val cycle = frozen.rebinds
        if (cycle == 0) return@LaunchedEffect
        // A rebind during a rebind or fade shows the held frame whole again; alpha must never stay at 0 from a
        // past fade while the new frame is still being copied (Falk 2026-12-19, #238).
        frozenAlpha.snapTo(1f)
        val frozenAt = SystemClock.elapsedRealtime()
        val streamed = withTimeoutOrNull(FROZEN_FRAME_MAX_MS) {
            snapshotFlow { frozen.streamed == cycle || notice != null }.first { it }
            frozen.streamed == cycle
        } ?: false
        if (!streamed || frozen.image == null) {
            frozen.clear(cycle)
            return@LaunchedEffect
        }
        val streamMs = SystemClock.elapsedRealtime() - frozenAt
        // Every session (also dual, night, slow motion and time lapse) may report STREAMING while its surface is
        // still black for a moment (dual bubble up to 300 ms on the Pixel 9 Pro after a swap): wait bounded for a
        // picture before fading, so the frozen frame never hands over to a black frame.
        var useFastProbe = true
        var blackSince = 0L
        withTimeoutOrNull(BLACK_FRAME_MAX_MS) {
            while (true) {
                val black = if (useFastProbe) {
                    when (blackProbe.checkFast()) {
                        BlackCheck.BLACK -> {
                            val now = SystemClock.elapsedRealtime()
                            if (blackSince == 0L) blackSince = now
                            now - blackSince < DARK_SCENE_MS
                        }
                        BlackCheck.NO_PICTURE -> true
                        BlackCheck.NOT_BLACK -> false
                        BlackCheck.UNAVAILABLE -> {
                            useFastProbe = false
                            previewView.showsBlackFallback()
                        }
                    }
                } else {
                    previewView.showsBlackFallback()
                }
                if (!black) break
                delay(if (useFastProbe) BLACK_FRAME_POLL_MS else BLACK_FRAME_FALLBACK_POLL_MS)
            }
        }
        // Dual streams a moment before it counts as bound. Until then the lens cue stands, and it goes before the picture comes.
        withTimeoutOrNull(BLACK_FRAME_MAX_MS) { snapshotFlow { binding && notice == null }.first { !it } }
        // Allow one extra frame for the less precise fallback before starting the fade.
        repeat(if (useFastProbe) 1 else 2) { withFrameNanos { } }
        // What the user waits for (#302): the engine's "State BINDING" line is the tap, this one the new picture.
        Log.d("CameraScreen", "Switch picture ${SystemClock.elapsedRealtime() - frozenAt} ms after the frozen frame (stream=$streamMs)")
        frozenAlpha.animateTo(0f, tween(FROZEN_FRAME_FADE_MS))
        frozen.clear(cycle)
        // Reset while image is null so a subsequent switch never renders 1 frame at alpha = 0f.
        frozenAlpha.snapTo(1f)
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val messageText = state.message?.let { stringResource(it.kind.textRes()) }
    LaunchedEffect(state.message?.id) {
        val message = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(checkNotNull(messageText))
        viewModel.onMessageShown(message.id)
    }

    ImmersiveStatusBar()
    val glyphAngle = rememberAnimatedGlyphRotation(state.glyphRotation)
    val switchTurn = rememberSwitchTurn(state.lens)
    val chrome = CameraChromeColors
    // Height of the black band over the viewfinder, the status bar's space (see cameraTopInsets).
    val density = LocalDensity.current
    val band = with(density) { cameraTopInsets.getTop(density).toDp() }
    val flashAlpha = rememberShutterFeedback(state.cue, viewModel::onCueHandled)
    val currentState by rememberUpdatedState(state)
    // Until the new session streams, just before its picture fades in. A single camera is BOUND before its first picture.
    val lensCue = rememberLensCue(state.lens) {
        currentState.notice == null && (currentState.isBinding || frozen.streamed != frozen.rebinds)
    }
    // The dark tone belongs to the frozen frame and fades with it. Not while recording.
    var frozenDim by remember { mutableStateOf(false) }
    if (lensCue != null) frozenDim = !state.isRecording else if (frozen.image == null) frozenDim = false
    val tipPicker = remember { AstroTipPicker() }
    LaunchedEffect(state.astroCapture == null) { if (state.astroCapture == null) tipPicker.reset() }
    // Last tap that focused; a plain class, so every tap is a new key even at the same spot.
    var focusTap by remember { mutableStateOf<FocusTap?>(null) }
    // A rebind (mode or lens change) cancels the focus, so the ring goes too; brightness and warmth stay (#112).
    LaunchedEffect(state.mode, state.lens) { focusTap = null }
    LaunchedEffect(state.canFocus) { if (!state.canFocus) focusTap = null }
    // A gallery can delete the last capture while the camera screen stays composed.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ThumbnailCache.clear() }
    // The camera stays bound in the background, so the self-timer would shoot on return.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.cancelCountdown()
        viewModel.cancelAstroFlow()
    }
    AstroMotionSource(
        active = state.screenMode == ScreenMode.ASTRO || state.astroRunning,
        onMotion = viewModel::onAstroMotion,
    )
    AstroCountdownTone(state.astroCountdown)
    var settingsOpen by remember { mutableStateOf(false) }
    var filmchenSheetOpen by remember { mutableStateOf(false) }
    val filmchen = viewModel.filmchen?.state?.collectAsStateWithLifecycle()?.value
    // Where a saved capture flies to (CaptureFlight), in root coordinates; null while not on screen.
    var thumbnailBounds by remember { mutableStateOf<Rect?>(null) }
    var filmchenBounds by remember { mutableStateOf<Rect?>(null) }
    // The rail's timer capsule (#136): a tap in the viewfinder closes it instead of focusing.
    var timerPicking by rememberSaveable { mutableStateOf(false) }
    val footer = with(density) {
        CameraFooter(WindowInsets.navigationBars.getBottom(density).toDp(), MaterialTheme.typography.labelSmall.lineHeight.toDp())
    }
    // The tile the sheet opens on (#218): the sliders tile from the Regler button, the night tile from the night pill.
    var panelInitial by remember { mutableStateOf(Control.PRO_BRIGHTNESS) }
    val sheet = rememberProSheetMotion(footer.panelHeight)
    val session = remember(sheet, sheet.visible) {
        if (sheet.visible) ProPanelState(panelInitial) else null
    }
    // Stays open through a rebind (bright/dark switch keeps it, #218); closes on busy states or modes without it.
    val panel = session?.takeIf { state.proSheetAllowed && (sheet.dragging || sheet.position.targetValue) }
    val proOpen by rememberUpdatedState(panel != null)
    LaunchedEffect(sheet, state.proSheetAllowed) {
        if (!state.proSheetAllowed && sheet.visible) sheet.moveTo(false)
    }
    LaunchedEffect(sheet.visible) {
        // Next opening without an explicit tile starts from the dock's Regler button (also the drag gesture).
        if (!sheet.visible) panelInitial = Control.PRO_BRIGHTNESS
    }
    val openPanel: (Control) -> Unit = { tile ->
        panelInitial = tile
        sheet.moveTo(true)
    }
    LaunchedEffect(panel) {
        if (panel != null) {
            timerPicking = false
            focusTap = null
        }
    }
    var hasInfo by remember { mutableStateOf(false) }
    val infoProgress = animateFloatAsState(
        targetValue = if (panel != null && hasInfo) 1f else 0f,
        animationSpec = tween(FADE_MS, easing = SLIDE_EASING),
        label = "proInfo",
    )
    val infoBarHeight = with(density) { MaterialTheme.typography.labelSmall.lineHeight.toDp() } + CameraSpacing.Sm * 2
    BackHandler(enabled = sheet.visible) {
        if (timerPicking) timerPicking = false else sheet.moveTo(false)
    }
    // The bubble's bottom corners lie behind the controls, which fade while it moves to show where it lands.
    // A pinch on the viewfinder is running: the zoom pill shows its wheel (#269).
    var pinching by remember { mutableStateOf(false) }
    var bubbleMoving by remember { mutableStateOf(false) }
    // A tapped bubble shows its handle and arrows; a tap on the viewfinder then only lets go of it (Falk 2026-12-07:
    // no focus jump that a recording would keep).
    val bubbleSelection = rememberBubbleSelection()
    LaunchedEffect(state.bubbleCorner == null) { if (state.bubbleCorner == null) bubbleSelection.select(false) }
    val controlsAlpha = animateFloatAsState(if (bubbleMoving) MOVING_BUBBLE_CONTROLS_ALPHA else 1f, label = "controlsAlpha")

    if (state.ringLight) FullBrightness()
    // Test tags (the ControlMap names) become resource ids for the acceptance UI walk (scripts/acceptance/). With the
    // ring light on, the bars around the viewfinder shine white; the picture itself stays whole (Falk 2026-12-11).
    val background = if (state.ringLight) Color.White else chrome.cameraChromeBackground
    Box(
        Modifier.fillMaxSize().background(background)
            .semantics { testTagsAsResourceId = true }
            .observeProReset(panel),
    ) {
        // Behind the preview and controls: only taps on unused chrome reach this layer.
        panel?.let {
            Box(Modifier.fillMaxSize().pointerInput(sheet) { detectTapGestures { sheet.moveTo(false) } })
        }
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(cameraTopInsets)) {
            val aspect = viewfinderAspectForWindow(shownViewfinderAspect, maxWidth > maxHeight)
            val width = viewfinderWidth(maxWidth, (maxHeight - footer.dockHeight).coerceAtLeast(0.dp), aspect)
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .size(width, width / aspect),
            ) {
                AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                frozen.image?.let {
                    Image(
                        it,
                        contentDescription = null,
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = frozenAlpha.value },
                        contentScale = ContentScale.Crop,
                        colorFilter = if (frozenDim) ColorFilter.tint(LENS_CUE_DIM, BlendMode.SrcAtop) else null,
                    )
                }
                if (state.showGrid) ThirdsGrid()
                // Below the gestures and the bubble. Not behind an open sheet, where it would still buzz.
                ViewfinderLevel(
                    active = state.showLevel && state.notice == null && !bubbleMoving && !settingsOpen && !filmchenSheetOpen,
                    front = state.lens == LensFacing.FRONT,
                    // As long as the ring and its sliders, a move of a slider keeps both.
                    focusing = focusTap != null,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        // Tap first, pinch second: the later modifier sees the events first and consumes
                        // the moves of a pinch, which cancels the tap detector in front of it. In the
                        // other order the lifted finger of a pinch would count as a tap.
                        .pointerInput(Unit) {
                            // The tap comes after the double tap's window: what counts is whether the bubble was
                            // selected when the finger came down, so a timeout in between does not let it focus.
                            var dismisses = false
                            var closesTimer = false
                            detectTapGestures(
                                onPress = {
                                    dismisses = bubbleSelection.selected
                                    closesTimer = timerPicking
                                },
                                onTap = { offset ->
                                    if (closesTimer) {
                                        timerPicking = false
                                    } else if (dismisses) {
                                        bubbleSelection.select(false)
                                    } else if (currentState.canFocus) {
                                        focusTap = FocusTap(offset, showSliders = !proOpen)
                                        viewModel.focusAt(
                                            previewView.meteringPointFactory.createPoint(offset.x, offset.y),
                                            offset.x / size.width,
                                            offset.y / size.height,
                                        )
                                    }
                                },
                                onDoubleTap = {
                                    bubbleSelection.select(false)
                                    viewModel.onViewfinderDoubleTap()
                                },
                            )
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, _, zoom, _ ->
                                if (zoom != 1f) {
                                    pinching = true
                                    viewModel.pinchZoom(zoom)
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            // The detector above does not tell when it ends: a pinch lasts as long as two fingers are down.
                            val endPinch = {
                                pinching = false
                                viewModel.endPinch()
                            }
                            try {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.changes.count { it.pressed } < 2) endPinch()
                                    }
                                }
                            } finally {
                                endPinch()
                            }
                        },
                )
                // Above the viewfinder gestures: a tap on the bubble does not focus the camera in the frame.
                state.bubbleCorner?.let { corner ->
                    DualBubble(
                        corner = corner,
                        size = state.bubbleSize,
                        style = state.bubbleStyle,
                        looks = state.bubbleLooks,
                        borderColor = state.bubbleBorderColor,
                        selection = bubbleSelection,
                        recording = state.isRecording,
                        viewfinderWidth = width,
                        viewfinderAspect = aspect,
                        onDrag = viewModel::dragBubble,
                        onMove = viewModel::moveBubble,
                        onResize = viewModel::resizeBubble,
                        onStyle = viewModel::styleBubble,
                        onDoubleTap = viewModel::onViewfinderDoubleTap,
                        onMoving = { bubbleMoving = it },
                    )
                }
                // Top left, below a bubble that sits there (it would cover the badge).
                val badgeTop = badgeTopOffsetDp(state.bubbleCorner, state.bubbleSize, aspect, (width / aspect).value)
                FadeAway(
                    state.adjustmentBadge.takeIf { panel == null },
                    Modifier.align(Alignment.TopStart).padding(start = CameraSpacing.Sm, top = badgeTop.dp).graphicsLayer { alpha = controlsAlpha.value },
                ) { badge ->
                    Tagged(Control.ADJUSTMENTS) { AdjustmentBadgeChip(badge, onReset = viewModel::resetAdjustments) }
                }
                focusTap?.let { tap ->
                    key(tap) {
                        FocusControls(
                            band = sliderBand(state.bubbleCorner, state.warmth != null),
                            center = tap.offset,
                            exposure = state.exposure.takeIf { tap.showSliders },
                            warmth = state.warmth.takeIf { tap.showSliders },
                            onExposure = viewModel::setExposure,
                            onWarmth = viewModel::setWarmth,
                            onReset = viewModel::resetAdjustments,
                            onGone = { if (focusTap === tap) focusTap = null },
                        )
                    }
                }
                TopSlideBar(
                    progress = infoProgress,
                    modifier = Modifier.align(Alignment.TopCenter)
                        .padding(top = (railTop(band) - band - CameraSpacing.Sm).coerceAtLeast(0.dp))
                        .fillMaxWidth(),
                ) {
                    ProInfo(
                        viewModel = viewModel,
                        open = panel != null,
                        nightSession = state.nightShutter || state.screenMode == ScreenMode.ASTRO,
                        progress = infoProgress,
                        barHeight = infoBarHeight,
                        onLine = { hasInfo = it },
                    )
                }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = flashAlpha.value }.background(Color.Black))
                FadeAway(state.countdown, Modifier.align(Alignment.Center)) { Countdown(it, glyphAngle) }
                // Top middle, below whatever stands there. One lens only: the engine picks it at the start, nobody switched.
                val cueTop = when {
                    panel != null && hasInfo -> (railTop(band) - band).coerceAtLeast(CameraSpacing.Sm) + infoBarHeight
                    topSlot(state) != TopSlot.NONE -> CameraSpacing.Sm * 2 + CameraSpacing.MinTouchTarget
                    else -> CameraSpacing.Sm
                }
                LensCue(
                    lensCue.takeIf { state.canSwitchLens && state.notice == null },
                    glyphAngle = glyphAngle,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = cueTop),
                )
                // Night shot: target circle, gyro dot and the seconds until saved; a buzz when it is.
                FadeAway(state.holdStill.takeIf { it }, Modifier.align(Alignment.Center)) { HoldStillTarget(state.nightTimes, glyphAngle) }
                HoldStillDoneHaptic(state.holdStill, state.triggerSeq)
                // Astro (#224): progressive preview of the latest stacked frame, waiting hint, countdown and big timer.
                state.astroCapture?.preview?.let { frame ->
                    val image = remember(frame) { frame.asImageBitmap() }
                    Image(
                        bitmap = image,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
                FadeAway(state.astroWaiting.takeIf { it }, Modifier.align(Alignment.Center)) { AstroWaitingHint() }
                FadeAway(state.astroCountdown, Modifier.align(Alignment.Center)) { AstroCountdownOverlay(it, glyphAngle) }
                state.astroCapture?.let { capture ->
                    AstroTimerOverlay(capture.elapsedMs, capture.totalMs, Modifier.align(Alignment.Center))
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(cameraTopInsets)
                .padding(top = CameraSpacing.Sm),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // One slot, its contents cross-fade; the leaving one keeps the state it had (Presence.kt).
            AnimatedContent(
                targetState = state,
                contentKey = ::topSlot,
                transitionSpec = { fadeIn(tween(FADE_MS)) togetherWith fadeOut(tween(FADE_MS)) },
                contentAlignment = Alignment.Center,
                modifier = Modifier.heightIn(min = CameraSpacing.MinTouchTarget),
                label = "topSlot",
            ) { shown ->
                Locked(transition.targetState == EnterExitState.PostExit) {
                    Box(Modifier.heightIn(min = CameraSpacing.MinTouchTarget), contentAlignment = Alignment.Center) {
                        when (topSlot(shown)) {
                            TopSlot.RECORDING ->
                                RecordingTimer(
                                    shown.recordingStartedAt,
                                    shown.recordingStoppedAt,
                                    shown.isPaused,
                                    shown.mode,
                                    shown.timeLapseFactor,
                                    filmchenName = filmchen?.let { recordingName(it) },
                                )
                            TopSlot.MIC_HINT -> Tagged(Control.MIC_HINT) { MicHint(onMicHintClick) }
                            TopSlot.SLOW_MOTION -> Tagged(Control.SLOW_MOTION_RATE) {
                                SpeedRow {
                                    shown.slowMotionRates.forEach { chip ->
                                        SpeedChip("1/${chip.factor}", chip.active, stringResource(R.string.slow_motion_rate, chip.factor)) {
                                            viewModel.setSlowMotionRate(chip.fps)
                                        }
                                    }
                                }
                            }
                            TopSlot.TIME_LAPSE -> Tagged(Control.TIME_LAPSE_FACTOR) {
                                SpeedRow {
                                    shown.timeLapseFactors.forEach { chip ->
                                        SpeedChip(chip.factor.toString(), chip.active, stringResource(R.string.time_lapse_factor, chip.factor)) {
                                            viewModel.setTimeLapseFactor(chip.factor)
                                        }
                                    }
                                }
                            }
                            TopSlot.HOLD_STILL -> HoldStillHint()
                            TopSlot.NONE -> Unit
                        }
                    }
                }
            }
            SnackbarHost(snackbarHostState)
        }

        Rail(
            rail = state.rail,
            filmchen = filmchen?.takeIf { it.loaded && state.showFilmchen },
            glyphAngle = glyphAngle,
            onLight = viewModel::toggleLight,
            onNight = viewModel::toggleNight,
            onDual = viewModel::toggleDual,
            onOpenFilmchen = { filmchenSheetOpen = true },
            onFilmchenBounds = { filmchenBounds = it },
            onTimer = viewModel::setTimer,
            timerPicking = timerPicking,
            onTimerPicking = { timerPicking = it },
            onGrid = viewModel::setGrid,
            onPauseTimer = viewModel::setPauseTimer,
            onSwitchLens = viewModel::switchLens,
            switchTurn = switchTurn,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(
                    top = railTop(band),
                    end = CameraSpacing.Sm,
                    bottom = footer.zoomTop + CameraSpacing.Sm,
                )
                .layout { measurable, constraints ->
                    val shiftPx = (infoBarHeight * infoProgress.value).roundToPx().coerceIn(0, constraints.maxHeight)
                    // Keep the bottom fixed above the zoom pill/ruler, including when the rail scrolls.
                    val rail = measurable.measure(constraints.offset(vertical = -shiftPx))
                    layout(rail.width, rail.height + shiftPx) { rail.place(0, shiftPx) }
                }
                .graphicsLayer { alpha = controlsAlpha.value },
        )

        // The „?“ in the black band over the viewfinder, like Google Camera (#138), in the column of the rail's buttons.
        FadeAway(
            state.showHelp.takeIf { it },
            Modifier
                .align(Alignment.TopEnd)
                .offset(y = helpButtonTop(band))
                .padding(end = HELP_BUTTON_END),
        ) {
            IconButton(
                onClick = viewModel::openHelp,
                modifier = Modifier
                    .testTag(Control.HELP.name)
                    .graphicsLayer { alpha = controlsAlpha.value },
            ) {
                // A newer release (#138): the dot of M3's small badge, like an app icon's.
                BadgedBox(badge = { if (updateAvailable) Badge() }) {
                    Icon(
                        painterResource(R.drawable.ic_help),
                        contentDescription = stringResource(R.string.help),
                        tint = if (state.ringLight) Color.Black else Color.White,
                        modifier = Modifier.size(HELP_GLYPH).graphicsLayer { rotationZ = glyphAngle.value },
                    )
                }
            }
        }

        state.notice?.let { notice ->
            NoticeCard(
                notice = notice,
                onRetry = { bind() },
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Controls(
            viewModel = viewModel,
            state = state,
            glyphAngle = glyphAngle,
            switchTurn = switchTurn,
            onOpenSettings = { settingsOpen = true },
            panel = panel,
            sheet = sheet,
            session = session,
            onOpenPanel = openPanel,
            onPanelHint = { message ->
                scope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(message)
                }
            },
            footer = footer,
            pinching = pinching,
            onThumbnailBounds = { thumbnailBounds = it },
            filmchenOn = state.showFilmchen && filmchen?.loaded == true && filmchen.target.enabled,
            tipPicker = tipPicker,
            modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer { alpha = controlsAlpha.value },
        )
        CaptureFlight(
            media = state.lastSaved,
            // While recording the pause button holds the thumbnail's place: a photo taken then (#195) does not fly.
            galleryTarget = thumbnailBounds.takeIf { !state.isRecording },
            filmchenTarget = { filmchenBounds.takeIf { state.showFilmchen && filmchen?.loaded == true } },
            glyphAngle = glyphAngle,
        )

        // Over the controls: a bubble in a bottom corner shows its handle where the zoom chips are.
        state.bubbleCorner?.takeIf { bubbleSelection.selected && !bubbleMoving }?.let { corner ->
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(cameraTopInsets)) {
                val aspect = viewfinderAspectForWindow(shownViewfinderAspect, maxWidth > maxHeight)
                val width = viewfinderWidth(maxWidth, (maxHeight - footer.dockHeight).coerceAtLeast(0.dp), aspect)
                Box(Modifier.align(Alignment.TopCenter).size(width, width / aspect)) {
                    BubbleControls(
                        corner = corner,
                        size = state.bubbleSize,
                        style = state.bubbleStyle,
                        looks = state.bubbleLooks,
                        selection = bubbleSelection,
                        recording = state.isRecording,
                        viewfinderWidth = width,
                        viewfinderAspect = aspect,
                        onResize = viewModel::resizeBubble,
                        onStyle = viewModel::styleBubble,
                    )
                }
            }
        }

        val settings = state.settings
        // Nothing left to set (e.g. a lens without choices): the sheet closes and stays closed.
        LaunchedEffect(settings == null) { if (settings == null) settingsOpen = false }
        if (settingsOpen && settings != null) {
            SettingsSheet(settings, viewModel, onDismiss = { settingsOpen = false })
        }
        // A recording or a mode without Filmchen closes the sheet.
        LaunchedEffect(state.showFilmchen) { if (!state.showFilmchen) filmchenSheetOpen = false }
        val controller = viewModel.filmchen
        if (filmchenSheetOpen && filmchen?.loaded == true && controller != null) {
            FilmchenSheet(
                state = filmchen,
                onChoose = controller::choose,
                onNew = controller::chooseNew,
                onOff = controller::turnOff,
                onShowAll = { viewModel.openFilmchenList() },
                onRename = controller::rename,
                // Back from the editor leads to the list.
                onOpenEditor = viewModel::openFilmchenEditor,
                onDismiss = { filmchenSheetOpen = false },
            )
        }
    }
}

@Composable
internal fun cameraModeItems(modes: List<ScreenMode>): List<CameraModeItem> {
    val photo = stringResource(R.string.mode_photo)
    val video = stringResource(R.string.mode_video)
    val slowMotion = stringResource(R.string.mode_slow_motion)
    val timeLapse = stringResource(R.string.mode_time_lapse)
    val night = stringResource(R.string.night_mode)
    val astro = stringResource(R.string.mode_astro)
    return remember(modes, photo, night, astro, video, slowMotion, timeLapse) {
        modeBarItems(modes) {
            when (it) {
                ScreenMode.PHOTO, ScreenMode.DUAL_PHOTO -> photo
                ScreenMode.NIGHT -> night
                ScreenMode.ASTRO -> astro
                ScreenMode.PANORAMA, ScreenMode.SPHERE -> ControlMap.entry(it).label
                ScreenMode.VIDEO, ScreenMode.DUAL_VIDEO -> video
                ScreenMode.SLOW_MOTION -> slowMotion
                ScreenMode.TIME_LAPSE -> timeLapse
            }
        }
    }
}

/** Zoom buttons, mode selector and the shutter row on a bottom scrim. */
@Composable
private fun Controls(
    viewModel: CameraViewModel,
    state: CameraScreenState,
    glyphAngle: State<Float>,
    switchTurn: State<Float>,
    onOpenSettings: () -> Unit,
    panel: ProPanelState?,
    sheet: ProSheetMotion,
    session: ProPanelState?,
    onOpenPanel: (Control) -> Unit,
    onPanelHint: (String) -> Unit,
    footer: CameraFooter,
    pinching: Boolean,
    onThumbnailBounds: (Rect) -> Unit,
    filmchenOn: Boolean,
    tipPicker: AstroTipPicker,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scrim = CameraChromeColors.shutterRowScrim
    val modeItems = cameraModeItems(state.worldModes)

    val nightTab = panel != null && session?.selected == Control.PRO_NIGHT &&
        ControlMap.allows(state.screenMode, Control.NIGHT_SETTING)
    val ruler = session?.let {
        if (it.selected == Control.PRO_NIGHT) null else state.ruler(it.selected) ?: proTiles.firstNotNullOfOrNull(state::ruler)
    }
    val activeTile = if (session?.selected == Control.PRO_NIGHT) Control.PRO_NIGHT else ruler?.control
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(footer.zoomTop + CameraSpacing.MinTouchTarget + CameraSpacing.Sm + CameraSpacing.Xl)
            .background(Brush.verticalGradient(listOf(Color.Transparent, scrim))),
        contentAlignment = Alignment.BottomCenter,
    ) {
        // Both pills end at the same baseline. The value grows above it. Keep the incoming touch target on top.
        Box(Modifier.padding(bottom = footer.zoomBottom), contentAlignment = Alignment.BottomCenter) {
            FadeAway(
                state.zoomChips.takeIf { panel == null && it.isNotEmpty() },
                Modifier.zIndex(if (panel == null) 1f else 0f),
            ) { chips ->
                Tagged(Control.ZOOM) {
                    ZoomControl(
                        chips = chips,
                        range = state.zoomRange.min..state.zoomRange.max,
                        onZoom = viewModel::setZoom,
                        pinching = pinching,
                        // The microphone would pick up the ticks.
                        haptics = !state.isRecording,
                        glyphAngle = glyphAngle,
                    )
                }
            }
            FadeAway(ruler.takeIf { panel != null }) { value ->
                ProRuler(value, state.adjustmentBadge) { step ->
                    if (value.control == Control.PRO_BRIGHTNESS) viewModel.setExposure(step)
                    else viewModel.setWarmth(step.toFloat() / WARMTH_STEPS)
                }
            }
            FadeAway(true.takeIf { nightTab }) {
                Tagged(Control.NIGHT_SETTING) {
                    NightSettingPill(
                        setting = state.nightChoice ?: NightSetting.OFF,
                        onSelect = viewModel::selectNightSetting,
                    )
                }
            }
            FadeAway(
                state.astroNotice,
                durationMs = if (state.astroNotice == AstroNotice.SHAKE) FADE_MS else ASTRO_TIP_FADE_MS,
            ) { notice -> AstroNoticePill(notice, state.astroCapture?.totalMs ?: 0L, tipPicker) }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = footer.shutterBottom).padding(horizontal = CameraSpacing.Md),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Like the lens switch: what a recording cannot use leaves, the space stays.
            // Pause and thumbnail share the place and cross-fade; the one on its way out is locked.
            Box(contentAlignment = Alignment.Center) {
                Presence(state.fixed(!state.isRecording && !state.dimmed && !state.astroRunning)) {
                    LastCaptureThumbnail(
                        media = state.lastSaved,
                        glyphAngle = glyphAngle,
                        onClick = { media ->
                            if (media.sphere) viewModel.showSphere(media.uri)
                            else if (!viewModel.openFilmchenOf(media.uri) && !openInGallery(context, media)) viewModel.onViewerMissing()
                        },
                        onMissing = viewModel::onThumbnailMissing,
                        modifier = Modifier.onGloballyPositioned { onThumbnailBounds(it.boundsInRoot()) },
                    )
                }
                Presence(if (state.showPause) Presence.SHOWN else Presence.GONE) {
                    PauseButton(
                        paused = state.isPaused,
                        counting = state.countdown != null,
                        enabled = !state.isStopping,
                        glyphAngle = glyphAngle,
                        onClick = viewModel::onPauseResume,
                    )
                }
            }
            Box(contentAlignment = Alignment.Center) {
                val astroCapture = state.astroCapture
                val astroAbortX = state.astroWaiting || state.astroCountdown != null ||
                    (astroCapture != null && astroCapture.framesDone == 0 && !astroCapture.saving)
                val astroStop = astroCapture != null && astroCapture.framesDone > 0 && !astroCapture.saving
                val astroIdle = state.screenMode == ScreenMode.ASTRO && astroCapture == null && !astroAbortX
                val modeGlyph = state.shutterModeGlyph()
                val astroDescription = when {
                    astroAbortX -> R.string.astro_cancel
                    astroStop -> R.string.astro_stop_save
                    astroIdle -> R.string.astro_start
                    else -> null
                }
                ShutterButton(
                    state = state.shutter,
                    onClick = viewModel::onShutter,
                    enabled = state.shutterEnabled,
                    glyphRotationDegrees = state.glyphRotation,
                    contentDescription = when {
                        astroDescription != null -> stringResource(astroDescription)
                        state.countdown != null -> stringResource(R.string.shutter_cancel_countdown)
                        state.holdStill -> stringResource(R.string.night_cancel)
                        else -> null
                    },
                    // The cross: a tap cancels the running self-timer (#159) or the astro wait (#224). The moon: this
                    // photo runs night and takes seconds (like Google Camera, #142). The stars: astro mode is ready;
                    // slow motion and time lapse show their own symbol until they record (#270); otherwise the film
                    // mark while the capture goes into a Filmchen (#152); moon, stars and mode symbol win.
                    centerOverlay = when {
                        state.countdown != null || astroAbortX || state.holdStill -> {
                            // White on the red video shutter (#180) and on the red stop of a paused recording (#197).
                            val tint = if (state.shutter == ShutterButtonState.PhotoIdle) Color.Black else Color.White
                            { Icon(painterResource(R.drawable.ic_close), contentDescription = null, tint = tint, modifier = Modifier.size(SHUTTER_GLYPH)) }
                        }
                        astroIdle -> {
                            { Icon(painterResource(R.drawable.ic_astro), contentDescription = null, tint = Color.Black, modifier = Modifier.size(SHUTTER_GLYPH)) }
                        }
                        state.nightShutter -> {
                            { Icon(painterResource(R.drawable.ic_night), contentDescription = null, tint = Color.Black, modifier = Modifier.size(SHUTTER_GLYPH)) }
                        }
                        modeGlyph != null -> {
                            {
                                Icon(
                                    painterResource(modeGlyph), contentDescription = null, tint = Color.White,
                                    modifier = Modifier.size(ShutterButtonDefaults.ModeGlyphSize),
                                )
                            }
                        }
                        filmchenOn && state.shutter != ShutterButtonState.VideoRecording && state.shutter != ShutterButtonState.PhotoStop -> {
                            val tint = if (state.shutter == ShutterButtonState.VideoIdle) Color.White else Color.Black
                            { Icon(painterResource(R.drawable.ic_filmchen), contentDescription = null, tint = tint, modifier = Modifier.size(SHUTTER_GLYPH)) }
                        }
                        else -> null
                    },
                )
                // Night shot: the ring runs round the shutter until the photo is saved; same while a clip is finished.
                // Each night shot gets a fresh ring; it stays until it has filled up after the photo is saved.
                var nightRing by remember { mutableIntStateOf(0) }
                var nightRingFilling by remember { mutableStateOf(false) }
                var nightRingStartTrigger by remember { mutableLongStateOf(0L) }
                LaunchedEffect(state.holdStill) {
                    if (state.holdStill) {
                        nightRing++
                        nightRingFilling = true
                        nightRingStartTrigger = state.triggerSeq
                    } else if (nightRingFilling && state.triggerSeq == nightRingStartTrigger) {
                        // Canceled or failed: the ring disappears instead of filling up as if the photo were saved.
                        nightRingFilling = false
                    }
                }
                if (nightRingFilling) {
                    key(nightRing) {
                        NightCaptureRing(state.captureProgress, state.nightTimes, saved = !state.holdStill) { nightRingFilling = false }
                    }
                }
                state.astroCapture?.let { capture ->
                    AstroCaptureRing(if (capture.saving) 1f else capture.progress)
                }
                if (state.isStopping) StoppingRing()
                // The first value of a countdown is its length; kept until the countdown ends.
                val countdownLength = remember(state.countdown == null) { state.countdown }
                if (state.countdown != null && countdownLength != null) CountdownRing(countdownLength)
            }
            // While recording the lens switch moves up into the rail and the photo button takes its place (#195); slow
            // motion and time lapse have neither, the place stays empty. Like pause and thumbnail they cross-fade.
            Box(contentAlignment = Alignment.Center) {
                Presence(state.fixed(!state.dimmed && !state.isRecording && !state.astroRunning)) {
                    FilledTonalIconButton(
                        onClick = viewModel::switchLens,
                        enabled = state.canSwitchLens,
                        modifier = Modifier.size(SIDE_CONTROL_SIZE).testTag(Control.LENS_SWITCH.name),
                        // See-through like the zoom pill (Falk 2026-12-23).
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = overlayContainer(),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            disabledContainerColor = overlayContainer(),
                        ),
                    ) {
                        SwitchArrows(36.dp, glyphAngle, switchTurn)
                    }
                }
                Presence(if (state.videoPhoto != null) Presence.SHOWN else Presence.GONE) {
                    VideoPhotoButton(enabled = state.videoPhoto == true, glyphAngle = glyphAngle, onClick = viewModel::onVideoPhoto)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(footer.panelHeight).clipToBounds()) {
            // The opener stays attached throughout an upward drag. The revealed dock cannot receive stray taps.
            Locked(sheet.visible) {
                Column(Modifier.fillMaxSize().graphicsLayer {
                    alpha = (sheet.position.requireOffset() / sheet.heightPx).coerceIn(0f, 1f)
                }) {
                    Presence(state.fixed(state.modeBarVisible, exists = modeItems.isNotEmpty()), Modifier.height(CameraUiMetrics.ModeBarHeight)) {
                        ModeBar(
                            modes = modeItems,
                            selectedModeId = state.screenMode.modeBarId(),
                            onModeSelected = { item ->
                                state.worldModes.firstOrNull { it.modeBarId() == item.id }?.let(viewModel::selectBarMode)
                            },
                            enabled = state.modeBarVisible && panel == null,
                        )
                    }
                    Dock(state, glyphAngle, onOpenSettings, sheet, viewModel, onOpenPanel)
                }
            }
            if (session != null) {
                Box(
                    Modifier.fillMaxSize()
                        .offset { IntOffset(0, sheet.position.requireOffset().roundToInt()) }
                        .proSheetDrag(sheet, state.proSheetAllowed),
                ) {
                    Locked(panel == null) {
                        ProPanel(session, state, activeTile, glyphAngle, { sheet.moveTo(false) }, viewModel::resetAdjustments, onPanelHint)
                    }
                }
            }
        }
    }
}

/** The symbol on the idle red shutter (#270); a recording shows the bare stop square, plain video the bare core. */
@DrawableRes
internal fun CameraScreenState.shutterModeGlyph(): Int? = when {
    shutter != ShutterButtonState.VideoIdle -> null
    screenMode == ScreenMode.SLOW_MOTION -> CoreUiR.drawable.ic_shutter_slow_motion
    screenMode == ScreenMode.TIME_LAPSE -> CoreUiR.drawable.ic_shutter_time_lapse
    else -> null
}

/** Fixed bottom controls keep their space even when temporarily unavailable. */
private fun CameraScreenState.fixed(shown: Boolean, exists: Boolean = true) = when {
    shown -> Presence.SHOWN
    dimmed && exists -> Presence.DIMMED
    else -> Presence.GONE
}

@Composable
private fun Dock(
    state: CameraScreenState,
    glyphAngle: State<Float>,
    onOpenSettings: () -> Unit,
    sheet: ProSheetMotion,
    viewModel: CameraViewModel,
    onOpenPanel: (Control) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = CameraSpacing.Md).padding(top = CameraSpacing.Md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            Presence(state.fixed(state.canOpenSettings, exists = state.settings != null)) {
                DockButton(Control.SETTINGS, R.drawable.ic_gear, R.string.settings, glyphAngle, onOpenSettings)
            }
        }
        Presence(state.fixed(state.worldSwitchVisible)) {
            WorldSwitch(world = state.world, onSelect = viewModel::selectWorld, glyphAngle = glyphAngle)
        }
        Box(Modifier.weight(1f).heightIn(min = CameraSpacing.MinTouchTarget), contentAlignment = Alignment.CenterEnd) {
            // Binding may take longer than the fade. Keep the last symbol until its replacement is ready.
            var lastPro by remember(state.screenMode) { mutableStateOf(false) }
            var lastMoon by remember(state.screenMode) { mutableStateOf<NightPillState?>(null) }
            if (!state.photoDockBinding) {
                lastPro = state.canOpenPro && state.nightPill == null
                lastMoon = state.nightPill
            }
            // Taps count while the camera binds too: the sheet opens at once, its values follow.
            Box {
                FadeAway(true.takeIf { lastPro }) {
                    Box(Modifier.proSheetDrag(sheet, state.proSheetAllowed)) {
                        DockButton(Control.PRO, R.drawable.ic_settings, R.string.pro_open, glyphAngle) {
                            onOpenPanel(Control.PRO_BRIGHTNESS)
                        }
                    }
                }
                FadeAway(lastMoon) { pill ->
                    Tagged(Control.NIGHT_PILL) {
                        NightPill(pill, onTap = { onOpenPanel(Control.PRO_NIGHT) })
                    }
                }
            }
        }
    }
}

/**
 * One glyph width left of the rail's column (8 dp edge + [HELP_GLYPH]): the status bar's privacy dot sits top right,
 * the „?“ must not touch it (Falk on the Pixel 9 Pro).
 */
private val HELP_GLYPH = 28.dp
private val HELP_BUTTON_END = 8.dp + HELP_GLYPH

/**
 * Top of the „?“ (48 dp) over a black band [band] high: centered on it, so where the band is lower than the button it
 * reaches above the screen edge (that part takes no taps) and a little into the viewfinder; at most a quarter above.
 */
internal fun helpButtonTop(band: Dp): Dp = maxOf((band - CameraSpacing.MinTouchTarget) / 2, -CameraSpacing.MinTouchTarget / 4)

/** Top of the rail: 8 dp under the band, lower only where the „?“ would reach it (a band under 40 dp, not the Pixel 9 Pro). */
internal fun railTop(band: Dp): Dp =
    maxOf(band + CameraSpacing.Sm, helpButtonTop(band) + CameraSpacing.MinTouchTarget + CameraSpacing.Xs)

@Composable
private fun DockButton(control: Control, icon: Int, label: Int, glyphAngle: State<Float>, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    IconButton(
        onClick = onClick,
        colors = IconButtonDefaults.iconButtonColors(contentColor = scheme.primary),
        modifier = Modifier.size(CameraSpacing.MinTouchTarget)
            .background(scheme.surfaceContainerHighest, CircleShape)
            .testTag(control.name),
    ) {
        Icon(painterResource(icon), stringResource(label), Modifier.graphicsLayer { rotationZ = glyphAngle.value })
    }
}

/**
 * Settings sheet (docs/DESIGN-SYSTEM.md §6.6) with M3 standard parts only, the look comes later with the
 * design language. No scrim: the viewfinder stays bright behind it. Rows carry the [ControlMap] names as test tags.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(settings: SettingsSheetState, viewModel: CameraViewModel, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = Color.Transparent,
    ) {
        HideStatusBarInDialog()
        // The sheet is a window of its own, the resource ids of the screen do not reach it.
        Column(
            Modifier
                .semantics { testTagsAsResourceId = true }
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CameraSpacing.Lg)
                .padding(bottom = CameraSpacing.Lg),
            verticalArrangement = Arrangement.spacedBy(CameraSpacing.Md),
        ) {
            Text(stringResource(R.string.settings), style = MaterialTheme.typography.titleLarge)
            settings.photoAspect?.let { row ->
                SettingRowView(Control.PHOTO_ASPECT, stringResource(R.string.setting_photo_aspect), row, { "${it.long}:${it.short}" }, viewModel::setPhotoAspect)
            }
            settings.videoQuality?.let { row ->
                SettingRowView(Control.VIDEO_QUALITY, stringResource(R.string.setting_video_quality), row, { it.label() }, viewModel::setVideoQuality)
            }
            settings.bubbleLooks?.let { row -> BubbleLooksRow(row, viewModel::setBubbleLooks) }
            settings.bubbleBorder?.let { row ->
                val labels = mapOf(
                    BubbleBorderColor.WHITE to stringResource(R.string.border_white),
                    BubbleBorderColor.BLUE to stringResource(R.string.border_blue),
                    BubbleBorderColor.GREEN to stringResource(R.string.border_green),
                    BubbleBorderColor.VIOLET to stringResource(R.string.border_violet),
                )
                SettingRowView(Control.BUBBLE_BORDER, stringResource(R.string.setting_bubble_border), row, { labels.getValue(it) }, viewModel::setBubbleBorderColor)
            }
        }
    }
}

/**
 * The looks the arrows of the bubble step through, one chip each: ticked ones are in, the last tick stays (the chip
 * is disabled then), so the arrows always have a look to show.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BubbleLooksRow(row: MultiSettingRow<BubbleStyle>, onChange: (Set<BubbleStyle>) -> Unit) {
    val labels = mapOf(
        BubbleStyle.CAPSULE to stringResource(R.string.look_capsule),
        BubbleStyle.CAPSULE_PLAIN to stringResource(R.string.look_capsule_plain),
        BubbleStyle.ROUNDED to stringResource(R.string.look_rounded),
        BubbleStyle.ROUNDED_PLAIN to stringResource(R.string.look_rounded_plain),
        BubbleStyle.SQUARE_PLAIN to stringResource(R.string.look_square),
    )
    Column(Modifier.fillMaxWidth().testTag(Control.BUBBLE_LOOKS.name), verticalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
        Text(stringResource(R.string.setting_bubble_looks), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
            row.options.forEach { look ->
                val ticked = look in row.selected
                FilterChip(
                    selected = ticked,
                    onClick = { onChange(if (ticked) row.selected - look else row.selected + look) },
                    label = { Text(labels.getValue(look), maxLines = 1) },
                    enabled = !(ticked && row.selected.size == 1),
                    leadingIcon = if (ticked) {
                        { Icon(painter = painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/** Label and one segmented button per option. */
@Composable
private fun <T> SettingRowView(
    control: Control,
    label: String,
    row: SettingRow<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag(control.name), verticalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
        Text(label, style = MaterialTheme.typography.titleSmall)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            row.options.forEachIndexed { index, option ->
                val selected = option == row.selected
                SegmentedButton(
                    selected = selected,
                    onClick = { onSelect(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, row.options.size),
                    enabled = row.enabled,
                ) { Text(optionLabel(option), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

private fun VideoQuality.label(): String = when (this) {
    VideoQuality.SD -> "SD"
    VideoQuality.HD -> "HD"
    VideoQuality.FHD -> "FHD"
    VideoQuality.UHD -> "4K"
}

/** Seconds left of the self-timer in the middle of the viewfinder; a live region, so TalkBack counts too. */
@Composable
private fun Countdown(seconds: Int, glyphAngle: State<Float>, modifier: Modifier = Modifier) {
    val description = pluralStringResource(R.plurals.countdown_description, seconds, seconds)
    Surface(
        shape = CircleShape,
        color = overlayContainer(),
        modifier = modifier
            .graphicsLayer { rotationZ = glyphAngle.value }
            .semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = description
            },
    ) {
        Text(
            text = "$seconds",
            style = MaterialTheme.typography.displayLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = CameraSpacing.Xl, vertical = CameraSpacing.Md),
        )
    }
}

internal val SIDE_CONTROL_SIZE = 56.dp

/** The white disc of the photo button while recording (#195) and its camera glyph. */
private val VIDEO_PHOTO_DISC = 40.dp
private val VIDEO_PHOTO_GLYPH = 22.dp

/** [content] under the test tag of [control], see the resource ids in [CameraScreen]. */
@Composable
private fun Tagged(control: Control, modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Box(modifier.testTag(control.name)) { content() }

// Foto/Video switch per docs/DESIGN-SYSTEM.md §6.5: 96 x 40 dp pill (two 48 dp touch targets), 48 dp knob.
private val WORLD_SWITCH_WIDTH = 96.dp
private val WORLD_SWITCH_HEIGHT = 40.dp
private val WORLD_SWITCH_KNOB = 48.dp
private val WORLD_SWITCH_GLYPH = 20.dp

/**
 * Foto/Video switch below the shutter row: the knob sits on the active half. Tapping either half selects
 * its world. Placed in a [Presence] like the mode bar.
 */
@Composable
internal fun WorldSwitch(
    world: CaptureWorld,
    onSelect: (CaptureWorld) -> Unit,
    glyphAngle: State<Float>,
) {
    val scheme = MaterialTheme.colorScheme
    val knobX by animateDpAsState(
        targetValue = if (world == CaptureWorld.PHOTO) 0.dp else WORLD_SWITCH_WIDTH - WORLD_SWITCH_KNOB,
        label = "worldKnob",
    )
    Box(
        Modifier
            .size(WORLD_SWITCH_WIDTH, WORLD_SWITCH_KNOB)
            .selectableGroup(),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(WORLD_SWITCH_WIDTH, WORLD_SWITCH_HEIGHT)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHighest),
        )
        Box(
            Modifier
                .offset { IntOffset(knobX.roundToPx(), 0) }
                .size(WORLD_SWITCH_KNOB)
                .clip(CircleShape)
                .background(scheme.inverseSurface),
        )
        Row(Modifier.matchParentSize()) {
            for ((option, icon, label) in listOf(
                Triple(CaptureWorld.PHOTO, R.drawable.ic_mode_photo, R.string.world_photo),
                Triple(CaptureWorld.VIDEO, R.drawable.ic_mode_video, R.string.world_video),
            )) {
                val selected = option == world
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .testTag("world_${option.name}")
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { if (!selected) onSelect(option) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(icon),
                        contentDescription = stringResource(label),
                        tint = if (selected) scheme.inverseOnSurface else scheme.onSurface,
                        modifier = Modifier.size(WORLD_SWITCH_GLYPH).graphicsLayer { rotationZ = glyphAngle.value },
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeedRow(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm), verticalAlignment = Alignment.CenterVertically) {
        content()
    }
}

@Composable
private fun SpeedChip(speed: String, active: Boolean, description: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val colors = FilterChipDefaults.filterChipColors(
        containerColor = overlayContainer(),
        labelColor = scheme.onSurface,
        selectedContainerColor = scheme.primary,
        selectedLabelColor = scheme.onPrimary,
    )
    FilterChip(
        selected = active,
        onClick = onClick,
        label = { Text("$speed${ZoomFormatter.MULTIPLICATION_SIGN}", style = MaterialTheme.typography.labelLarge) },
        colors = colors,
        modifier = Modifier.semantics { contentDescription = description },
    )
}

/**
 * Ring on the shutter's outer edge during a night shot: one part per step (exposing, processing, saving), see
 * [NightRingClock]. Once [saved] it fills up quickly, then [onFull].
 */
@Composable
private fun NightCaptureRing(progress: Float?, times: NightTimes?, saved: Boolean, onFull: () -> Unit) {
    val latestProgress by rememberUpdatedState(progress)
    val latestTimes by rememberUpdatedState(times)
    val latestSaved by rememberUpdatedState(saved)
    val latestOnFull by rememberUpdatedState(onFull)
    val shown by produceState(0f) {
        val clock = NightRingClock(startMs = withFrameMillis { it })
        while (value < 1f) value = withFrameMillis { clock.step(latestTimes, latestProgress, latestSaved, it) }
        latestOnFull()
    }
    CircularProgressIndicator(
        progress = { shown },
        modifier = Modifier.size(ShutterButtonDefaults.OuterRingDiameter),
        color = MaterialTheme.colorScheme.primary,
        strokeWidth = NIGHT_RING_STROKE,
    )
}

/** What the slot over the viewfinder shows; one at a time, the first that applies. */
private enum class TopSlot { RECORDING, MIC_HINT, SLOW_MOTION, TIME_LAPSE, HOLD_STILL, NONE }

private fun topSlot(state: CameraScreenState) = when {
    state.isRecording -> TopSlot.RECORDING
    state.showMicHint -> TopSlot.MIC_HINT
    state.slowMotionRates.isNotEmpty() -> TopSlot.SLOW_MOTION
    state.timeLapseFactors.isNotEmpty() -> TopSlot.TIME_LAPSE
    state.holdStill -> TopSlot.HOLD_STILL
    else -> TopSlot.NONE
}

/** Fills round the shutter while the self-timer runs (#159): full when the photo is taken after [seconds]. */
@Composable
private fun CountdownRing(seconds: Int) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(seconds * 1000, easing = LinearEasing)) }
    CircularProgressIndicator(
        progress = { progress.value },
        modifier = Modifier.size(ShutterButtonDefaults.OuterRingDiameter),
        color = MaterialTheme.colorScheme.primary,
        strokeWidth = NIGHT_RING_STROKE,
    )
}

/** Spins round the shutter while a clip is finished. */
@Composable
private fun StoppingRing() {
    CircularProgressIndicator(
        modifier = Modifier.size(ShutterButtonDefaults.OuterRingDiameter),
        color = MaterialTheme.colorScheme.primary,
        strokeWidth = NIGHT_RING_STROKE,
    )
}

private val NIGHT_RING_STROKE = 4.dp
private val SHUTTER_GLYPH = 28.dp

/** While a night photo is taken; a live region, so TalkBack says it too. */
@Composable
private fun HoldStillHint() {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = scheme.primary,
        contentColor = scheme.onPrimary,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Sm),
            horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_night),
                contentDescription = null,
                modifier = Modifier.size(FilterChipDefaults.IconSize),
            )
            Text(stringResource(R.string.night_hold_still), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * A photo while recording (#195), in the lens switch's place right of the shutter: a white disc with the camera, so
 * it reads as a small shutter from afar.
 */
@Composable
private fun VideoPhotoButton(enabled: Boolean, glyphAngle: State<Float>, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(SIDE_CONTROL_SIZE).testTag(Control.VIDEO_PHOTO.name),
    ) {
        // White like a rail button that is on; grey like a disabled button while the photo waits (lens switch, stop).
        val disc = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = LOCKED_ALPHA) }
        Box(Modifier.size(VIDEO_PHOTO_DISC).background(disc, CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(R.drawable.ic_mode_photo),
                contentDescription = stringResource(R.string.video_photo),
                tint = MaterialTheme.colorScheme.surface,
                modifier = Modifier.size(VIDEO_PHOTO_GLYPH).graphicsLayer { rotationZ = glyphAngle.value },
            )
        }
    }
}

/** Pause or resume of a running video recording, in the thumbnail's place left of the shutter. */
@Composable
private fun PauseButton(paused: Boolean, counting: Boolean, enabled: Boolean, glyphAngle: State<Float>, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(SIDE_CONTROL_SIZE).testTag(Control.PAUSE.name),
    ) {
        Icon(
            painter = painterResource(if (paused) R.drawable.ic_resume else R.drawable.ic_pause),
            // In the countdown to resume (#197) a tap cancels it, like the cross.
            contentDescription = stringResource(
                when {
                    counting -> R.string.shutter_cancel_countdown
                    paused -> R.string.resume_recording
                    else -> R.string.pause_recording
                },
            ),
            modifier = Modifier.graphicsLayer { rotationZ = glyphAngle.value },
        )
    }
}

/** Thumbnail of the last capture; tap opens it in the gallery. Counter-rotates with the glyphs. */
@Composable
internal fun LastCaptureThumbnail(
    media: SavedMedia?,
    glyphAngle: State<Float>,
    onClick: (SavedMedia) -> Unit,
    onMissing: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    val bitmap by produceState<ImageBitmap?>(initialValue = null, media?.uri, ThumbnailCache.generation) {
        value = media?.let { m ->
            val loaded = ThumbnailCache.loadThumbnail(context, m.uri)
            // Medium deleted meanwhile; other failures only leave the placeholder.
            if (loaded.exceptionOrNull() is FileNotFoundException) onMissing(m.uri)
            loaded.getOrNull()
        }
    }
    val description = stringResource(if (media != null) R.string.open_last_capture else R.string.no_capture_yet)
    val panorama by PanoramaQueue.work.collectAsStateWithLifecycle()
    Box(
        modifier = modifier
            .size(SIDE_CONTROL_SIZE)
            .graphicsLayer { rotationZ = glyphAngle.value }
            .clip(shape)
            .background(overlayContainer())
            .border(1.dp, scheme.outline, shape)
            .semantics { contentDescription = description }
            .clickable(enabled = media != null, role = Role.Button) { media?.let(onClick) },
        contentAlignment = Alignment.Center,
    ) {
        val thumbnail = bitmap
        if (media != null && thumbnail != null) {
            Image(
                bitmap = thumbnail,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(
                painter = painterResource(R.drawable.ic_photo_placeholder),
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
            )
        }
        // A panorama is being stitched, it will appear here.
        panorama.progress?.let { progress ->
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxSize().padding(8.dp).testTag("PANO_PROGRESS"),
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.25f),
                )
            }
        }
    }
}

/**
 * Red dot and running time, ticking from the recording start the ViewModel noted and standing still from
 * [stoppedAt]; while [paused] the dot turns grey. Slow motion says so, a time lapse ([timeLapseFactor]) adds the
 * clip length so far, a clip into a Filmchen shows its [filmchenName].
 */
@Composable
private fun RecordingTimer(
    startedAt: Long?,
    stoppedAt: Long?,
    paused: Boolean,
    mode: CaptureMode,
    timeLapseFactor: Int?,
    filmchenName: String? = null,
) {
    val elapsed by produceState(initialValue = 0L, startedAt, stoppedAt) {
        if (startedAt != null && stoppedAt != null) value = stoppedAt - startedAt
        while (startedAt != null && stoppedAt == null) {
            value = monotonicMillis() - startedAt
            delay(TIMER_TICK_MS)
        }
    }
    Surface(shape = CircleShape, color = overlayContainer()) {
        Row(
            modifier = Modifier.padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Sm),
            horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val dot = if (paused) MaterialTheme.colorScheme.onSurfaceVariant else CameraChromeColors.videoAccent
            Box(Modifier.size(10.dp).background(dot, CircleShape))
            Text(
                text = timeLapseFactor?.let { formatTimeLapse(elapsed, it) } ?: formatElapsed(elapsed),
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
            )
            filmchenName?.let { FilmchenRecordingMark(it) }
            if (mode == CaptureMode.SLOW_MOTION) {
                Text(
                    text = stringResource(R.string.mode_slow_motion),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** Video without microphone permission records silent clips; the chip says so and asks again on tap. */
@Composable
private fun MicHint(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val description = stringResource(R.string.mic_hint_description)
    AssistChip(
        onClick = onClick,
        label = { Text(stringResource(R.string.mic_hint), style = MaterialTheme.typography.labelLarge) },
        leadingIcon = {
            Icon(
                painter = painterResource(R.drawable.ic_mic_off),
                contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = overlayContainer(),
            labelColor = scheme.onSurface,
            leadingIconContentColor = scheme.onSurface,
        ),
        modifier = Modifier.semantics { contentDescription = description },
    )
}

/**
 * Brightness or warm/cold is off neutral (#112): the chip shows by how much, so nobody shoots underexposed without
 * knowing, and a tap sets both back to neutral.
 */
@Composable
private fun AdjustmentBadgeChip(badge: AdjustmentBadge, onReset: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val exposure = badge.exposureEv?.let { String.format(Locale.getDefault(), "%+.1f", it) }
    val warmth = badge.warmth?.let { String.format(Locale.getDefault(), "%+.1f", it) }
    val description = listOfNotNull(
        exposure?.let { stringResource(R.string.adjustment_brightness, it) },
        warmth?.let { stringResource(R.string.adjustment_warmth, it) },
    ).joinToString(", ") + ". " + stringResource(R.string.adjustment_reset)
    AssistChip(
        onClick = onReset,
        label = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
                exposure?.let { AdjustmentValue(R.drawable.ic_brightness, it) }
                warmth?.let { AdjustmentValue(R.drawable.ic_warmth, it) }
            }
        },
        trailingIcon = {
            Icon(
                painter = painterResource(R.drawable.ic_reset),
                contentDescription = null,
                tint = scheme.onSurface,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        colors = AssistChipDefaults.assistChipColors(containerColor = overlayContainer(), labelColor = scheme.onSurface),
        modifier = Modifier.semantics { contentDescription = description },
    )
}

@Composable
private fun AdjustmentValue(@DrawableRes icon: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize))
        Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = CameraSpacing.Xs))
    }
}

/** M3 dialog-style card in the middle of the dead viewfinder; only a failed start offers a retry. */
@Composable
private fun NoticeCard(notice: ViewfinderNotice, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (title, body) = notice.textRes()
    Surface(
        modifier = modifier.padding(CameraSpacing.Lg).widthIn(max = 360.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = scheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(CameraSpacing.Lg), verticalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
            Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, color = scheme.onSurface)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            if (notice == ViewfinderNotice.BIND_FAILED) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.notice_retry)) }
                }
            }
        }
    }
}

@StringRes
private fun MessageKind.textRes(): Int = when (this) {
    MessageKind.PHOTO_FAILED -> R.string.message_photo_failed
    MessageKind.RECORDING_FAILED -> R.string.message_recording_failed
    MessageKind.RECORDING_INTERRUPTED -> R.string.message_recording_interrupted
    MessageKind.DUAL_TIMEOUT -> R.string.message_dual_timeout
    MessageKind.NOT_READY -> R.string.message_not_ready
    MessageKind.UNSUPPORTED -> R.string.message_unsupported
    MessageKind.NO_VIEWER -> R.string.message_no_viewer
    MessageKind.GENERIC -> R.string.message_generic
    MessageKind.ASTRO_SHAKE -> R.string.astro_saved_shake
}

/** Title and body string resources of a notice. */
private fun ViewfinderNotice.textRes(): Pair<Int, Int> = when (this) {
    ViewfinderNotice.CAMERA_IN_USE -> R.string.notice_in_use_title to R.string.notice_in_use_body
    ViewfinderNotice.CAMERA_DISABLED -> R.string.notice_disabled_title to R.string.notice_disabled_body
    ViewfinderNotice.DO_NOT_DISTURB -> R.string.notice_dnd_title to R.string.notice_dnd_body
    ViewfinderNotice.CAMERA_FATAL -> R.string.notice_fatal_title to R.string.notice_fatal_body
    ViewfinderNotice.CAMERA_ERROR -> R.string.notice_error_title to R.string.notice_error_body
    ViewfinderNotice.BIND_FAILED -> R.string.notice_bind_failed_title to R.string.notice_bind_failed_body
}
