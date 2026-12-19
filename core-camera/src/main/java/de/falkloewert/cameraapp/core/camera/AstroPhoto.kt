package de.falkloewert.cameraapp.core.camera.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.YuvImage
import android.net.Uri
import android.provider.MediaStore
import de.falkloewert.cameraapp.core.camera.AstroYuv
import de.falkloewert.cameraapp.core.camera.toNv21
import java.io.ByteArrayOutputStream

/** Saves an astro stack (packed YUV planes) upright as JPEG into MediaStore. */
internal object AstroPhoto {
    private const val JPEG_QUALITY = 92

    /**
     * Encodes [frame], turns it clockwise by [clockwiseDegrees] and writes it under [values]; blocking, call off
     * the main thread. Returns the MediaStore content URI as string.
     */
    fun save(context: Context, frame: AstroYuv, clockwiseDegrees: Int, values: ContentValues): String {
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
        val resolver = context.contentResolver
        val uri: Uri = resolver.writePending(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) { uri ->
            val out = resolver.openOutputStream(uri) ?: error("cannot open $uri")
            out.use {
                check(upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) { "astro JPEG compress failed" }
            }
        }
        upright.recycle()
        return uri.toString()
    }
}
