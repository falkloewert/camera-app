package de.falkloewert.cameraapp.v2

import android.util.Size
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * After a capture is saved its thumbnail flies from the middle of the screen to where it landed: [filmchenTarget]
 * (the Filmchen button) for a capture into a Filmchen, else [galleryTarget] (the last-capture thumbnail). Bounds in
 * root coordinates; without a target there is no flight. The capture shown when this appears does not fly (a
 * return to the app, a rotation). A newer capture takes over a running flight. [filmchenTarget] is asked only at
 * take-off: the button glides when the rail changes, and its bounds must not recompose the screen every frame.
 */
@Composable
fun CaptureFlight(media: SavedMedia?, galleryTarget: Rect?, filmchenTarget: () -> Rect?, glyphAngle: State<Float>) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val shape = MaterialTheme.shapes.medium
    val gallery by rememberUpdatedState(galleryTarget)
    val filmchen by rememberUpdatedState(filmchenTarget)
    val shownAtStart = remember { media }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var target by remember { mutableStateOf<Rect?>(null) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(media) {
        val m = media?.takeIf { it != shownAtStart } ?: return@LaunchedEffect
        val to = (if (m.subfolder != null) filmchen() else gallery) ?: gallery ?: return@LaunchedEffect
        val thumb = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(m.uri.toUri(), Size(FLIGHT_THUMB_PX, FLIGHT_THUMB_PX), null) }.getOrNull()
        } ?: return@LaunchedEffect
        bitmap = thumb.asImageBitmap()
        target = to
        try {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(FLIGHT_MS, easing = FastOutSlowInEasing))
        } finally {
            bitmap = null
        }
    }
    Box(
        Modifier.fillMaxSize().onGloballyPositioned {
            origin = it.positionInRoot()
            area = it.size
        },
    ) {
        val b = bitmap
        val to = target
        if (b != null && to != null && area != IntSize.Zero) {
            // Starts as a square of a third of the width in the middle, ends on the target's size and place.
            val startSide = area.width * START_FRACTION
            val startCenter = Offset(area.width / 2f, area.height / 2f)
            val endCenter = to.center - origin
            Image(
                bitmap = b,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .offset { IntOffset((startCenter.x - startSide / 2).roundToInt(), (startCenter.y - startSide / 2).roundToInt()) }
                    .size(with(density) { startSide.toDp() })
                    .graphicsLayer {
                        val t = progress.value
                        val scale = 1f + (to.width / startSide - 1f) * t
                        translationX = (endCenter.x - startCenter.x) * t
                        translationY = (endCenter.y - startCenter.y) * t
                        scaleX = scale
                        scaleY = scale
                        rotationZ = glyphAngle.value
                    }
                    .clip(shape),
            )
        }
    }
}

private const val FLIGHT_MS = 400
private const val FLIGHT_THUMB_PX = 256
private const val START_FRACTION = 1f / 3
