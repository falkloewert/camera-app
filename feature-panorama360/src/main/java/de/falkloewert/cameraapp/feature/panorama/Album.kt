package de.falkloewert.cameraapp.feature.panorama

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import de.falkloewert.cameraapp.core.camera.media.MediaNaming
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Copy bytes verbatim, including APP1. Only a successfully closed stream may become visible. [created] hears of the
 * entry before that. [tag] replaces the photo tag in the file name (IMG stays for ordinary photos).
 */
suspend fun publishImage(
    context: Context,
    media: MediaConfig,
    taken: Instant,
    tag: String,
    source: File,
    created: (Uri) -> Unit = {},
): Uri {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(Media.DISPLAY_NAME, MediaNaming.fileName(media, CaptureMode.PHOTO, taken).replace("IMG_", "${tag}_"))
        put(Media.RELATIVE_PATH, MediaNaming.relativePath(Environment.DIRECTORY_PICTURES, media))
        put(Media.DATE_TAKEN, taken.toEpochMilli())
        put(Media.MIME_TYPE, "image/jpeg")
        put(Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Cannot create image")
    var committed = false
    try {
        created(uri)
        val stream = resolver.openOutputStream(uri) ?: throw IOException("Cannot open image")
        stream.use { out ->
            source.inputStream().use { input ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val length = input.read(buffer)
                    if (length < 0) break
                    out.write(buffer, 0, length)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        check(resolver.update(uri, ContentValues().apply { put(Media.IS_PENDING, 0) }, null, null) == 1)
        committed = true
        return uri
    } finally {
        if (!committed) runCatching { resolver.delete(uri, null, null) }
    }
}


/** Replaces the bytes of an existing album entry (already visible) in place, e.g. upgrading a preview to full resolution. */
suspend fun replaceImage(context: Context, uri: Uri, source: File) {
    val resolver = context.contentResolver
    val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot open image")
    stream.use { out ->
        source.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val length = input.read(buffer)
                if (length < 0) break
                out.write(buffer, 0, length)
            }
        }
    }
    runCatching {
        resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.SIZE, source.length())
            put(MediaStore.MediaColumns.DATE_MODIFIED, System.currentTimeMillis() / 1000)
        }, null, null)
    }
}

/** Copy bytes verbatim, including APP1. Only a successfully closed stream may become visible. [created] hears of the
 * entry before that. */
internal suspend fun publish(context: Context, job: PanoramaJob, source: File, created: (Uri) -> Unit): Uri =
    publishImage(context, job.media, job.taken, if (job.projection == Projection.SPHERE) "SPHERE" else "PANO", source, created)

/** Whether an earlier run got as far as showing [uri] to everyone. */
internal fun published(context: Context, uri: Uri): Boolean = runCatching {
    context.contentResolver.query(uri, arrayOf(Media.IS_PENDING), null, null, null)?.use { it.moveToFirst() && it.getInt(0) == 0 }
}.getOrNull() == true
