package de.falkloewert.cameraapp.v2

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.media.MediaNaming
import java.time.Instant
import kotlin.math.abs

internal data class TrialCameraSpec(
    val id: String,
    val sensor: Rect,
    val orientation: Int,
    val main: Size,
    val corner: Size,
    val photo: Size,
) {
    companion object {
        fun find(context: Context): TrialCameraSpec? {
            if (Build.VERSION.SDK_INT < 34) return null
            val manager = context.getSystemService(CameraManager::class.java) ?: return null
            return manager.cameraIdList.firstNotNullOfOrNull { id ->
                val c = manager.getCameraCharacteristics(id)
                val range = c[C.CONTROL_ZOOM_RATIO_RANGE] ?: return@firstNotNullOfOrNull null
                val rotation = c[C.SENSOR_ORIENTATION] ?: return@firstNotNullOfOrNull null
                val modes = c[C.CONTROL_AF_AVAILABLE_MODES] ?: intArrayOf()
                if (c[C.LENS_FACING] != C.LENS_FACING_BACK || range.lower > 5f || range.upper < 30f ||
                    rotation !in listOf(90, 270) || (c[C.CONTROL_MAX_REGIONS_AF] ?: 0) < 1 ||
                    C.CONTROL_AF_MODE_CONTINUOUS_PICTURE !in modes || C.CONTROL_AF_MODE_AUTO !in modes
                ) return@firstNotNullOfOrNull null
                val map = c[C.SCALER_STREAM_CONFIGURATION_MAP] ?: return@firstNotNullOfOrNull null
                val photo = map.getOutputSizes(ImageFormat.JPEG_R)?.filter { abs(it.width * 3 / 4 - it.height) <= 32 }
                    ?.maxByOrNull { it.width } ?: return@firstNotNullOfOrNull null
                val sizes = map.getOutputSizes(SurfaceTexture::class.java).orEmpty().filter { it.width * 3 == it.height * 4 }
                TrialCameraSpec(
                    id, c[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return@firstNotNullOfOrNull null, rotation,
                    sizes.minByOrNull { abs(it.width - 1600) } ?: return@firstNotNullOfOrNull null,
                    sizes.minBy { abs(it.width - 640) }, photo,
                )
            }
        }

    }
}

// Commit the original camera bytes unchanged, including the HDR gain map.
internal fun Context.saveTrialPhoto(bytes: ByteArray) {
    val media = cameraMedia.copy(fileNamePrefix = "FK_ZOOM")
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, MediaNaming.fileName(media, CaptureMode.PHOTO, Instant.now()))
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, MediaNaming.relativePath(Environment.DIRECTORY_PICTURES, media))
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    try {
        checkNotNull(contentResolver.openOutputStream(uri)).use { it.write(bytes) }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        check(contentResolver.update(uri, values, null, null) == 1)
    } catch (e: Exception) {
        contentResolver.delete(uri, null, null)
        throw e
    }
}
