package de.falkloewert.cameraapp.core.camera.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.YuvImage
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import de.falkloewert.cameraapp.core.camera.AstroYuv
import de.falkloewert.cameraapp.core.camera.toNv21
import de.falkloewert.cameraapp.core.camera.StackMetadata
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Saves an astro stack (packed YUV planes) upright as JPEG into MediaStore. */
internal object AstroPhoto {
    private const val JPEG_QUALITY = 92

    /**
     * Encodes [frame], turns it clockwise by [clockwiseDegrees] and writes it under [values]; blocking, call off
     * the main thread. Returns the MediaStore content URI as string.
     */
    fun save(context: Context, frame: AstroYuv, clockwiseDegrees: Int, values: ContentValues, metadata: StackMetadata? = null): String {
        val nv21 = frame.toNv21()
        val jpeg = ByteArrayOutputStream()
        check(YuvImage(nv21, ImageFormat.NV21, frame.width, frame.height, null).compressToJpeg(android.graphics.Rect(0, 0, frame.width, frame.height), JPEG_QUALITY, jpeg)) {
            "astro JPEG encoding failed"
        }
        val decoded = BitmapFactory.decodeByteArray(jpeg.toByteArray(), 0, jpeg.size()) ?: error("astro JPEG decode failed")
        val upright = if (clockwiseDegrees % 360 == 0) {
            decoded
        } else {
            val turn = Matrix().apply { postRotate(clockwiseDegrees.toFloat()) }
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, turn, true).also {
                if (it !== decoded) decoded.recycle()
            }
        }
        if (metadata != null) {
            values.put(MediaStore.MediaColumns.WIDTH, upright.width)
            values.put(MediaStore.MediaColumns.HEIGHT, upright.height)
        }
        val resolver = context.contentResolver
        val uri: Uri = resolver.writePending(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) { uri ->
            val out = resolver.openOutputStream(uri) ?: error("cannot open $uri")
            out.use {
                check(upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) { "astro JPEG compress failed" }
            }
            if (metadata != null) {
                checkNotNull(resolver.openFileDescriptor(uri, "rw")).use { file ->
                    val exif = ExifInterface(file.fileDescriptor)
                    val time = metadata.started.atZone(ZoneId.systemDefault())
                    exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, time.format(DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)))
                    exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, time.format(DateTimeFormatter.ofPattern("xxx", Locale.ROOT)))
                    exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, time.format(DateTimeFormatter.ofPattern("SSS", Locale.ROOT)))
                    exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                    metadata.exposureNs?.let { exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (it / 1e9).toString()) }
                    metadata.iso?.let { exif.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, it.toString()) }
                    exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION,
                        "${metadata.subject} | ${metadata.frames} frames | ${metadata.elapsedMs} ms elapsed")
                    exif.saveAttributes()
                }
            }
        }
        upright.recycle()
        return uri.toString()
    }
}
