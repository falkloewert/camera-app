package de.falkloewert.cameraapp.core.camera.media

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore

/** Publish the new capture only after [write] completes. On failure discard the unfinished entry. */
internal fun ContentResolver.writePending(collection: Uri, values: ContentValues, write: (Uri) -> Unit): Uri {
    val pending = ContentValues(values).apply { put(MediaStore.MediaColumns.IS_PENDING, 1) }
    val uri = insert(collection, pending) ?: error("MediaStore insert failed")
    try {
        write(uri)
        update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    } catch (t: Throwable) {
        runCatching { delete(uri, null, null) }
        throw t
    }
}
