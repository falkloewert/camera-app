package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.ZoomOverview
import de.falkloewert.cameraapp.core.ui.theme.CameraAppShapes
import kotlinx.coroutines.flow.StateFlow

/** Width of the zoom overview; its height follows the viewfinder's aspect. */
internal val ZOOM_FINDER_WIDTH = 112.dp

/** Share of the overview's width and height the viewfinder at [zoom] covers, both centred. */
internal fun zoomFinderFrame(overviewZoom: Float, zoom: Float): Float = (overviewZoom / zoom).coerceIn(0f, 1f)

/**
 * The wider picture with a frame around what the viewfinder shows (#380). Only drawn, taps go through to the
 * viewfinder. Collects the frames here, so about 15 a second recompose this and not the screen.
 */
@Composable
internal fun ZoomFinder(overview: StateFlow<ZoomOverview?>, zoom: Float, modifier: Modifier = Modifier) {
    val frame by overview.collectAsStateWithLifecycle()
    val current = frame ?: return
    val label = stringResource(R.string.zoom_overview)
    val image = remember(current) { current.image.asImageBitmap() }
    val height = ZOOM_FINDER_WIDTH * (current.image.height.toFloat() / current.image.width)
    Box(
        modifier
            .size(ZOOM_FINDER_WIDTH, height)
            .testTag("ZOOM_OVERVIEW")
            .semantics { contentDescription = label },
    ) {
        Image(image, null, Modifier.fillMaxSize().clip(CameraAppShapes.small), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().border(1.dp, Color.White.copy(alpha = 0.6f), CameraAppShapes.small))
        Canvas(Modifier.fillMaxSize()) {
            val share = zoomFinderFrame(current.zoomRatio, zoom)
            val inner = Size(size.width * share, size.height * share)
            val corner = Offset((size.width - inner.width) / 2f, (size.height - inner.height) / 2f)
            // A dark edge under the white one, so the frame reads on a bright picture.
            drawRect(Color.Black.copy(alpha = 0.5f), corner, inner, style = Stroke(4.dp.toPx()))
            drawRect(Color.White, corner, inner, style = Stroke(2.dp.toPx()))
        }
    }
}
