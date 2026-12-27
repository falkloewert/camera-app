package de.falkloewert.cameraapp.core.camera

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import de.falkloewert.cameraapp.core.camera.capability.CameraCapability
import de.falkloewert.cameraapp.core.camera.capability.LensKind
import de.falkloewert.cameraapp.core.camera.capability.PhysicalLens
import java.nio.ByteBuffer

/** A live picture with a wider field than the viewfinder, for orientation at high zoom (#380). */
class ZoomOverview(
    val image: Bitmap,
    /** The zoom ratio whose field [image] shows, e.g. 5 for the 5x tele. */
    val zoomRatio: Float,
)

/** The overview comes at this zoom and goes below [ZOOM_OVERVIEW_UNTIL], so a finger resting on the edge does not flicker it. */
const val ZOOM_OVERVIEW_FROM = 15f
const val ZOOM_OVERVIEW_UNTIL = 14f

fun zoomOverviewShown(zoom: Float, shown: Boolean): Boolean =
    zoom >= if (shown) ZOOM_OVERVIEW_UNTIL else ZOOM_OVERVIEW_FROM

/** The lens the overview is taken with: the widest tele, its full sensor. Null where there is none: no overview. */
fun CameraCapability.overviewLens(): PhysicalLens? = physicalLenses
    .filter { it.kind == LensKind.TELE && it.relativeZoom < ZOOM_OVERVIEW_UNTIL }
    .minByOrNull { it.relativeZoom }

/**
 * The second preview of a photo session: on one physical lens, its frames read into bitmaps. An own buffer, so no
 * view has to be attached for the camera to run. Frames are only converted while [wanted].
 */
internal class ZoomOverviewFeed(private val wanted: () -> Boolean, private val publish: (ZoomOverview?) -> Unit) {

    /**
     * The id goes on this use case alone (CameraX library API): the public `Camera2Interop.setPhysicalCameraId` is
     * merged into the whole session and would move viewfinder and photo onto the lens as well.
     */
    @SuppressLint("RestrictedApi")
    fun preview(lens: PhysicalLens, aspect: AspectRatioStrategy): Preview =
        Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspect)
                    .setResolutionStrategy(ResolutionStrategy(SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build(),
            )
            .build()
            .also { preview ->
                preview.setPhysicalCameraId(lens.physicalId)
                preview.surfaceProvider = Preview.SurfaceProvider { provide(it, lens.relativeZoom) }
            }

    private fun provide(request: SurfaceRequest, zoomRatio: Float) {
        val handler = overviewHandler
        val (width, height) = request.resolution.run { width to height }
        val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, BUFFERS)
        var rotation = 90
        var lastFrame = 0L
        request.setTransformationInfoListener({ handler.post(it) }) { rotation = it.rotationDegrees }
        reader.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            image.use {
                val now = SystemClock.elapsedRealtime()
                if (!wanted()) {
                    publish(null)
                } else if (now - lastFrame >= FRAME_GAP_MS) {
                    lastFrame = now
                    publish(ZoomOverview(it.toBitmap(rotation), zoomRatio))
                }
            }
        }, handler)
        // Released on the reader's own thread, so no frame is being read while it closes.
        request.provideSurface(reader.surface, { handler.post(it) }) {
            reader.close()
            publish(null)
        }
    }

    private fun Image.toBitmap(rotation: Int): Bitmap {
        val pixels = IntArray(width * height)
        yuvToArgb(
            width, height,
            planes[0].buffer, planes[0].rowStride,
            planes[1].buffer, planes[2].buffer, planes[1].rowStride, planes[1].pixelStride,
            rotation, pixels,
        )
        val turned = rotation % 180 != 0
        return Bitmap.createBitmap(pixels, if (turned) height else width, if (turned) width else height, Bitmap.Config.ARGB_8888)
    }

    private companion object {
        /** Sensor orientation; the window is about 300 px wide. */
        val SIZE = Size(640, 480)
        const val BUFFERS = 3

        /** About 15 frames a second are enough to find your way. */
        const val FRAME_GAP_MS = 60L
    }
}

/** One per process and never quit, like the time lapse's: CameraX releases a surface after the camera let go. */
private val overviewHandler: Handler by lazy { Handler(HandlerThread("ZoomOverview").apply { start() }.looper) }

/** YUV_420_888 to ARGB, turned clockwise by [rotation] degrees. Full-range BT.601, as camera JPEGs use. */
internal fun yuvToArgb(
    width: Int,
    height: Int,
    y: ByteBuffer,
    yRowStride: Int,
    u: ByteBuffer,
    v: ByteBuffer,
    uvRowStride: Int,
    uvPixelStride: Int,
    rotation: Int,
    out: IntArray,
) {
    for (row in 0 until height) {
        for (column in 0 until width) {
            val luma = y.get(row * yRowStride + column).toInt() and 0xFF
            val chroma = (row / 2) * uvRowStride + (column / 2) * uvPixelStride
            val cb = (u.get(chroma).toInt() and 0xFF) - 128
            val cr = (v.get(chroma).toInt() and 0xFF) - 128
            val r = (luma + (91881 * cr shr 16)).coerceIn(0, 255)
            val g = (luma - (22554 * cb + 46802 * cr shr 16)).coerceIn(0, 255)
            val b = (luma + (116130 * cb shr 16)).coerceIn(0, 255)
            val index = when (rotation) {
                90 -> column * height + (height - 1 - row)
                180 -> (height - 1 - row) * width + (width - 1 - column)
                270 -> (width - 1 - column) * height + row
                else -> row * width + column
            }
            out[index] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
