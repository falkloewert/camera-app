package de.falkloewert.cameraapp.v2

import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.Observer
import de.falkloewert.cameraapp.core.ui.components.ModeBarState
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A copy that takes longer is not worth the wait after a tap on the mode bar: the next screen starts without it. */
private const val HANDOVER_MAX_MS = 400L

/** The old session's end shows within this, or was missed. */
private const val OLD_SESSION_MAX_MS = 1_500L

/** A viewfinder picture on its way from one screen to the next, darkened by [dim] so far. */
internal class HeldPicture(val image: ImageBitmap, val dim: Float)

/**
 * Camera and guided series are two screens with a preview each (#374). Building the next one takes a single long frame
 * (up to 230 ms on the Pixel 9 Pro in a debug build), which would cut into anything that moves. So the leaving screen
 * answers the tap itself: its last picture darkens and the mode bar glides. Only when both rest does the next screen take
 * over, with that picture in its first frame, and fades into its own like any other rebind (#334).
 */
internal class ViewfinderHandover {
    private class Source(val view: PreviewView, val held: () -> HeldPicture?)

    private var source: Source? = null
    private var picture: HeldPicture? = null

    /** The leaving screen's last picture. */
    private var leaving by mutableStateOf<ImageBitmap?>(null)
    private val alpha = Animatable(1f)
    private val dim = Animatable(0f)

    /** The screen's live preview; [held] is the frozen picture that still covers it, if any. */
    @Composable
    fun Offer(view: PreviewView, held: () -> HeldPicture?) {
        DisposableEffect(view) {
            val own = Source(view, held)
            source = own
            onDispose { if (source === own) source = null }
        }
    }

    /** Over the preview of the screen that offers it. */
    @Composable
    fun Leaving() {
        leaving?.let { FrozenPicture(it, alpha = { alpha.value }, dim = { dim.value }) }
    }

    /** Returns when the screen stands still and the next one may replace it, in the same frame. */
    suspend fun leave(modeBar: ModeBarState) {
        picture = null
        val from = source
        if (from == null) {
            leaving = null
            return
        }
        if (leaving == null) {
            val last = from.held() ?: copyPicture(from.view)?.let { HeldPicture(it, dim = 0f) }
            dim.snapTo(last?.dim ?: 0f)
            leaving = last?.image
        }
        alpha.snapTo(1f)
        if (leaving != null) dim.animateTo(FROZEN_FRAME_DIM, tween(FROZEN_FRAME_DIM_MS, easing = LinearOutSlowInEasing))
        modeBar.awaitRest()
        picture = leaving?.let { HeldPicture(it, dim.value) }
        leaving = null
    }

    /** The user went back before the screen was replaced. */
    suspend fun stay() {
        if (leaving == null) return
        alpha.animateTo(0f, tween(FROZEN_FRAME_FADE_MS, easing = LinearEasing))
        leaving = null
    }

    /** Only once: a later return from another page must not show an old picture. */
    fun take(): HeldPicture? = picture.also { picture = null }
}

/**
 * The picture over a guided series' preview until that delivers its own, brought along from the camera or taken before
 * another lens or stop; the camera screen has [FrozenFrame] for it.
 */
internal class SeriesCover(first: HeldPicture?) {
    private var image by mutableStateOf(first?.image)
    private val alpha = Animatable(1f)
    private val dim = Animatable(first?.dim ?: 0f)

    /** Counts the rebinds within the series. */
    private var rebinds by mutableIntStateOf(0)

    fun held(): HeldPicture? = image?.let { HeldPicture(it, dim.value) }

    /** Before the running session closes. A picture that still covers the preview stays. */
    suspend fun freeze(preview: PreviewView) {
        if (image == null) {
            val copy = copyPicture(preview) ?: return
            dim.snapTo(0f)
            image = copy
        }
        alpha.snapTo(1f)
        rebinds++
        // On screen before the preview turns black.
        repeat(2) { withFrameNanos { } }
    }

    @Composable
    fun Content(preview: PreviewView?) {
        LaunchedEffect(rebinds) {
            dim.animateTo(FROZEN_FRAME_DIM, tween(FROZEN_FRAME_DIM_MS, easing = LinearOutSlowInEasing))
        }
        LaunchedEffect(preview, rebinds) {
            if (image == null || preview == null) return@LaunchedEffect
            // The old session still streams right after [freeze]; the next report is the new one's.
            if (rebinds > 0) withTimeoutOrNull(OLD_SESSION_MAX_MS) { preview.awaitStream(PreviewView.StreamState.IDLE) }
            withTimeoutOrNull(FROZEN_FRAME_MAX_MS) { preview.awaitStream(PreviewView.StreamState.STREAMING) }
            BlackFrameProbe(preview).awaitPicture()
            alpha.animateTo(0f, tween(FROZEN_FRAME_FADE_MS, easing = LinearEasing))
            image = null
        }
        image?.let { FrozenPicture(it, alpha = { alpha.value }, dim = { dim.value }) }
    }
}

private suspend fun copyPicture(view: PreviewView): ImageBitmap? =
    withTimeoutOrNull(HANDOVER_MAX_MS) { captureFrozenBitmap(view) }?.asImageBitmap()?.apply { prepareToDraw() }

/** The frozen picture itself, the same look for every change. */
@Composable
internal fun FrozenPicture(image: ImageBitmap, alpha: () -> Float, dim: () -> Float) {
    Image(
        image,
        contentDescription = null,
        Modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha() }
            .drawWithContent {
                drawContent()
                drawRect(Color.Black, alpha = dim())
            },
        contentScale = ContentScale.Crop,
    )
}

private suspend fun PreviewView.awaitStream(wanted: PreviewView.StreamState) = suspendCancellableCoroutine { waiting ->
    val state = previewStreamState
    val observer = object : Observer<PreviewView.StreamState> {
        override fun onChanged(value: PreviewView.StreamState) {
            if (value != wanted) return
            state.removeObserver(this)
            if (waiting.isActive) waiting.resume(Unit)
        }
    }
    // Both on the main thread, like the effect that waits.
    waiting.invokeOnCancellation { state.removeObserver(observer) }
    state.observeForever(observer)
}
