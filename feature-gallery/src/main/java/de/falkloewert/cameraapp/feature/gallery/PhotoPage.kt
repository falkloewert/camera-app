package de.falkloewert.cameraapp.feature.gallery

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.gallery.Capture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * One photo: two fingers or a double tap zoom, a finger moves the zoomed photo. While zoomed the part on screen comes in
 * full resolution on top. [settled]: this is the page in view, only it reports [onZoomed] and [onHdr] (an Ultra HDR photo).
 */
@Composable
internal fun PhotoPage(
    capture: Capture,
    tiles: Tiles,
    settled: Boolean,
    onTap: () -> Unit,
    onZoomed: (Boolean) -> Unit,
    onHdr: (Boolean) -> Unit,
    smoothLevel: Int = 0,
    blendLevel: Int = 0,
    sweepDir: String? = null,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val enhancingProgress = LocalEnhancing.current[capture.uri]
    val enhancing = enhancingProgress != null
    val zoom = remember(capture.uri) { ZoomState() }
    val scope = rememberCoroutineScope()
    val tap by rememberUpdatedState(onTap)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val view = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        // The long side serves both orientations, turning the phone decodes nothing again.
        val longSide = max(constraints.maxWidth, constraints.maxHeight)
        val loading by produceState<Result<LoadedPhoto>?>(null, capture.uri, longSide, enhancing) {
            value = try {
                Result.success(loadPhoto(resolver, capture.uri.toUri(), longSide))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        val photo = loading?.getOrNull()
        if (loading?.isFailure == true) {
            Unreadable()
            return@BoxWithConstraints
        }
        if (photo == null) {
            // The overview's tile until the photo is there.
            tiles.cached(capture.uri)?.let {
                Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
            return@BoxWithConstraints
        }

        LaunchedEffect(view, photo) { zoom.show(ZoomArea(view, photo.size)) }
        LaunchedEffect(settled) {
            if (!settled) return@LaunchedEffect zoom.reset()
            snapshotFlow { zoom.zoomed }.collect { onZoomed(it) }
        }
        LaunchedEffect(settled, photo) {
            if (settled) onHdr(Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && photo.bitmap.hasGainmap())
        }

        val reader = remember(capture.uri) { DetailReader(resolver, capture.uri.toUri()) }
        DisposableEffect(reader) { onDispose(reader::close) }
        var detail by remember(photo) { mutableStateOf<Detail?>(null) }
        val meta = remember(capture.uri, capture.name) { sweepMeta(context, capture.name) }
        val blendProgress = remember(capture.uri) { MutableStateFlow<Float?>(null) }
        val blendPercent by blendProgress.collectAsState()
        val variant by produceState<Bitmap?>(null, photo, smoothLevel, blendLevel, capture.uri) {
            blendProgress.value = null
            value = when {
                blendLevel > 0 && sweepDir != null ->
                    withContext(Dispatchers.Default) {
                        sweepBlend(context, capture.name, sweepDir, blendLevel, photo.bitmap.width, photo.bitmap.height) { blendProgress.value = it }
                    }
                smoothLevel > 0 -> withContext(Dispatchers.Default) { smoothSweep(photo.bitmap, smoothLevel, meta.angle) }
                else -> null
            }
            blendProgress.value = null
        }
        LaunchedEffect(reader, photo, smoothLevel, blendLevel) {
            snapshotFlow { zoom.area to zoom.zoom }.collectLatest { (area, now) ->
                if (smoothLevel > 0 || blendLevel > 0) {
                    detail = null
                    return@collectLatest
                }
                val shown = area?.place(now)
                if (shown == null || !zoom.zoomed || shown.width <= photo.bitmap.width || photo.size.width <= photo.bitmap.width) {
                    detail = null
                    return@collectLatest
                }
                // Until the fingers rest; the last part stays on screen and moves along.
                delay(DETAIL_PAUSE_MS)
                val region = area.visible(now) ?: return@collectLatest
                detail = reader.read(region, photo.size, region.width * shown.width / photo.size.width) ?: detail
            }
        }

        val computing = (smoothLevel > 0 || blendLevel > 0) && variant == null
        val shownBitmap = variant?.takeIf { smoothLevel > 0 || blendLevel > 0 } ?: photo.bitmap
        val whole = remember(shownBitmap) { shownBitmap.asImageBitmap() }
        val part = detail
        val sharp = remember(part) { part?.bitmap?.asImageBitmap() }
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(zoom) { detectTapGestures(onDoubleTap = { scope.launch { zoom.toggle(it) } }, onTap = { tap() }) }
                .pointerInput(zoom) { zoomAndMove(zoom) },
        ) {
            val place = zoom.area?.place(zoom.zoom) ?: return@Canvas
            draw(whole, place)
            if (part != null && sharp != null) {
                val pixel = place.width / photo.size.width
                val at = Offset(place.left + part.region.left * pixel, place.top + part.region.top * pixel)
                draw(sharp, Rect(at, Size(part.region.width * pixel, part.region.height * pixel)))
            }
        }
        if (enhancing || computing) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CircularProgressIndicator()
                    val percent = (enhancingProgress ?: blendPercent)?.let { (it * 100).roundToInt() }
                    if (percent != null) {
                        Text(
                            "$percent%",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

/** Takes only what it needs: a single finger on an unzoomed photo stays with the pager and the swipe down. */
private suspend fun PointerInputScope.zoomAndMove(zoom: ZoomState) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false)
    // A trembling finger is still a tap.
    var beforeSlop: Offset? = Offset.Zero
    do {
        val event = awaitPointerEvent()
        val pinch = event.changes.count { it.pressed } > 1
        if (!pinch && !zoom.zoomed) continue
        var pan = event.calculatePan()
        val moved = beforeSlop
        if (moved != null) {
            val sum = moved + pan
            if (!pinch && sum.getDistance() < viewConfiguration.touchSlop) {
                beforeSlop = sum
                continue
            }
            beforeSlop = null
            pan = if (pinch) pan else sum
        }
        zoom.transform(event.calculateCentroid(), event.calculateZoom(), pan)
        event.changes.forEach { if (it.positionChanged()) it.consume() }
    } while (event.changes.any { it.pressed })
}

private fun DrawScope.draw(image: ImageBitmap, at: Rect) = withTransform({
    translate(at.left, at.top)
    scale(at.width / image.width, at.height / image.height, Offset.Zero)
}) {
    drawImage(image, dstSize = IntSize(image.width, image.height), filterQuality = FilterQuality.Medium)
}

private const val DETAIL_PAUSE_MS = 80L
