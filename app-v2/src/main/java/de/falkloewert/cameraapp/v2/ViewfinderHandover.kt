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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.Observer
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A copy that takes longer is not worth the wait after a tap on the mode bar: the next screen starts without it. */
private const val HANDOVER_MAX_MS = 400L

/** A viewfinder picture on its way from one screen to the next, darkened by [dim] so far. */
internal class HeldPicture(val image: ImageBitmap, val dim: Float)

/**
 * Camera and guided series are two screens with a preview each (#374). Before one replaces the other, its last picture is
 * copied while it still stands; the next screen has it in its first frame and the change looks like any other rebind
 * (#334): sharp, darkening, then fading into the new picture.
 */
internal class ViewfinderHandover {
    private class Source(val view: PreviewView, val held: () -> HeldPicture?)

    private var source: Source? = null
    private var picture: HeldPicture? = null

    /** The screen's live preview; [held] is the frozen picture that still covers it, if any. */
    @Composable
    fun Offer(view: PreviewView, held: () -> HeldPicture?) {
        DisposableEffect(view) {
            val own = Source(view, held)
            source = own
            onDispose { if (source === own) source = null }
        }
    }

    suspend fun capture() {
        val from = source
        picture = from?.held?.invoke() ?: from?.let {
            withTimeoutOrNull(HANDOVER_MAX_MS) { captureFrozenBitmap(it.view) }
        }?.let { HeldPicture(it.asImageBitmap().apply { prepareToDraw() }, dim = 0f) }
    }

    /** Only once: a later return from another page must not show an old picture. */
    fun take(): HeldPicture? = picture.also { picture = null }
}

/** The picture over a guided series' preview until that delivers its own; the camera screen has [FrozenFrame] for it. */
internal class SeriesCover(first: HeldPicture?) {
    private var image by mutableStateOf(first?.image)
    private val alpha = Animatable(1f)
    private val dim = Animatable(first?.dim ?: 0f)

    fun held(): HeldPicture? = image?.let { HeldPicture(it, dim.value) }

    @Composable
    fun Content(preview: PreviewView?) {
        LaunchedEffect(Unit) {
            dim.animateTo(FROZEN_FRAME_DIM, tween(FROZEN_FRAME_DIM_MS, easing = LinearOutSlowInEasing))
        }
        LaunchedEffect(preview) {
            if (image == null || preview == null) return@LaunchedEffect
            withTimeoutOrNull(FROZEN_FRAME_MAX_MS) { preview.awaitStreaming() }
            BlackFrameProbe(preview).awaitPicture()
            alpha.animateTo(0f, tween(FROZEN_FRAME_FADE_MS, easing = LinearEasing))
            image = null
        }
        image?.let { FrozenPicture(it, alpha = { alpha.value }, dim = { dim.value }) }
    }
}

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

private suspend fun PreviewView.awaitStreaming() = suspendCancellableCoroutine { waiting ->
    val state = previewStreamState
    val observer = object : Observer<PreviewView.StreamState> {
        override fun onChanged(value: PreviewView.StreamState) {
            if (value != PreviewView.StreamState.STREAMING) return
            state.removeObserver(this)
            if (waiting.isActive) waiting.resume(Unit)
        }
    }
    // Both on the main thread, like the effect that waits.
    waiting.invokeOnCancellation { state.removeObserver(observer) }
    state.observeForever(observer)
}
