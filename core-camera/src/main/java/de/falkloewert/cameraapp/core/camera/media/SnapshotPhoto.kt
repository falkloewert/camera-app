package de.falkloewert.cameraapp.core.camera.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore

private const val JPEG_QUALITY = 95

/** Saves a preview snapshot (the dual camera's photo) as JPEG, see `CameraAction.BindPreview.snapshot`. */
internal object SnapshotPhoto {

    /**
     * Writes [bitmap], turned clockwise by [clockwiseDegrees], to a new MediaStore image described by [values];
     * blocking, call off the main thread.
     */
    fun save(context: Context, bitmap: Bitmap, clockwiseDegrees: Int, values: ContentValues): Uri {
        val upright = if (clockwiseDegrees % 360 == 0) {
            bitmap
        } else {
            val turn = Matrix().apply { postRotate(clockwiseDegrees.toFloat()) }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, turn, true)
        }
        val resolver = context.contentResolver
        val pending = ContentValues(values).apply { put(MediaStore.MediaColumns.IS_PENDING, 1) }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, pending)
            ?: error("MediaStore insert failed")
        try {
            val out = resolver.openOutputStream(uri) ?: error("cannot open $uri")
            out.use { check(upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) { "JPEG encoding failed" } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }
}
