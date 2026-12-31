package de.falkloewert.cameraapp.feature.gallery

import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One sample at the center of each fixed cell, independent of the playback position. */
internal fun previewTimesUs(durationMs: Long, count: Int): List<Long> =
    if (durationMs <= 0L || count <= 0) emptyList()
    else List(count) { (durationMs * 1000L * (2 * it + 1)) / (2 * count) }

@Composable
internal fun FilmstripPreview(capture: Capture, loaded: Boolean, positionMs: Long?, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val height = 40.dp
    val side = with(LocalDensity.current) { height.roundToPx().coerceAtLeast(1) }
    var width by remember { mutableIntStateOf(0) }
    val count = if (width > 0) (width / side).coerceIn(1, 16) else 0
    val duration = capture.durationMs
    val frames = remember(capture.uri, duration, count) { mutableStateListOf<ImageBitmap?>() }
    LaunchedEffect(capture.uri, duration, count, loaded) {
        if (!loaded || count == 0 || frames.size == count) return@LaunchedEffect
        // Skip pages passed through on a swipe. Decode once per clip, never in response to pointer moves.
        delay(150)
        withContext(Dispatchers.IO) {
            try {
                MediaMetadataRetriever().use { reader ->
                    reader.setDataSource(context, capture.uri.toUri())
                    for (time in previewTimesUs(duration, count).drop(frames.size)) {
                        ensureActive()
                        val frame = reader.getScaledFrameAtTime(
                            time, MediaMetadataRetriever.OPTION_CLOSEST, side * 2, side * 2,
                        )?.asImageBitmap()
                        withContext(Dispatchers.Main) { frames.add(frame) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A missing thumbnail must never interrupt playback or disable seeking.
            }
        }
    }

    // No height in the column: appearing and disappearing cannot move the slider.
    Box(
        modifier.fillMaxWidth().onSizeChanged { width = it.width }.layout { measurable, constraints ->
            val strip = measurable.measure(constraints.copy(minHeight = 0))
            layout(constraints.maxWidth, 0) { strip.place(0, -strip.height - 4.dp.roundToPx()) }
        },
    ) {
        FadeAway(positionMs?.takeIf { duration > 0 && frames.any { it != null } }) { shown ->
            Box(Modifier.fillMaxWidth().height(height)) {
                Row(Modifier.fillMaxSize().clip(MaterialTheme.shapes.small).background(CameraChromeColors.overlayContainer)) {
                    repeat(count) { index ->
                        Box(Modifier.weight(1f)) {
                            frames.getOrNull(index)?.let { image ->
                                Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                        }
                    }
                }
                Canvas(Modifier.fillMaxSize()) {
                    val x = size.width * (shown.toFloat() / duration)
                    val from = Offset(x, 0f)
                    val to = Offset(x, size.height)
                    drawLine(Color.Black.copy(alpha = 0.6f), from, to, 5.dp.toPx())
                    drawLine(CameraChromeColors.primaryGlyph, from, to, 3.dp.toPx())
                }
            }
        }
    }
}
