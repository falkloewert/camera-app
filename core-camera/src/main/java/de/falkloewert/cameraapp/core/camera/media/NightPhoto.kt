package de.falkloewert.cameraapp.core.camera.media

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import java.io.File

/**
 * Moves a finished night capture from the engine's cache file into MediaStore. CameraX may still write or drop a
 * canceled night shot without a callback, so it never writes into the gallery directly; the cache file is discarded
 * and only a still-active [save] publishes the photo. Blocking, call off the main thread.
 */
internal object NightPhoto {
    /**
     * Copies [file] into MediaStore under [values] and returns the content URI as string. [active] is checked before,
     * during and after the copy; once false the unfinished MediaStore entry is deleted and null returned.
     */
    fun save(context: Context, file: File, values: ContentValues, active: () -> Boolean): String? {
        if (!active()) return null
        val resolver = context.contentResolver
        val pending = ContentValues(values).apply { put(MediaStore.MediaColumns.IS_PENDING, 1) }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, pending) ?: error("MediaStore insert failed")
        try {
            if (!active()) {
                runCatching { resolver.delete(uri, null, null) }
                return null
            }
            val out = resolver.openOutputStream(uri) ?: error("cannot open $uri")
            out.use { target -> file.inputStream().use { input -> input.copyTo(target) } }
            if (!active()) {
                runCatching { resolver.delete(uri, null, null) }
                return null
            }
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, publish, null, null) == 1) { "MediaStore publish failed" }
            return uri.toString()
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }
}
