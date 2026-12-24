package de.falkloewert.cameraapp.core.camera.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore

private const val JPEG_QUALITY = 95

/** This bitmap turned clockwise by [degrees], itself when there is nothing to turn; the caller recycles. */
internal fun Bitmap.turnedClockwise(degrees: Int): Bitmap = if (degrees % 360 == 0) {
    this
} else {
    Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
}

/** Saves a preview snapshot (the dual camera's photo) as JPEG, see `CameraAction.BindPreview.snapshot`. */
internal object SnapshotPhoto {

    /**
     * Writes [bitmap], turned clockwise by [clockwiseDegrees], to a new MediaStore image described by [values];
     * blocking, call off the main thread.
     */
    fun save(context: Context, bitmap: Bitmap, clockwiseDegrees: Int, values: ContentValues): Uri {
        val upright = bitmap.turnedClockwise(clockwiseDegrees)
        val resolver = context.contentResolver
        return resolver.writePending(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) { uri ->
            val out = resolver.openOutputStream(uri) ?: error("cannot open $uri")
            out.use { check(upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) { "JPEG encoding failed" } }
        }
    }
}
