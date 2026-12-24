package de.falkloewert.cameraapp.feature.gallery

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.gallery.Capture

private val Capture.mimeType get() = if (photo) "image/jpeg" else "video/mp4"

/*
 * Other apps get to read the file, never to change it: an editor saves its result as a new file.
 * All three return false when no app can do it.
 */

internal fun share(context: Context, capture: Capture): Boolean {
    val uri = capture.uri.toUri()
    val send = Intent(Intent.ACTION_SEND).setType(capture.mimeType).putExtra(Intent.EXTRA_STREAM, uri)
    // ClipData carries the read grant through the share sheet to the picked app.
    send.clipData = ClipData.newRawUri(null, uri)
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return start(context, Intent.createChooser(send, null))
}

internal fun edit(context: Context, capture: Capture) = start(context, on(Intent.ACTION_EDIT, capture))

internal fun openWith(context: Context, capture: Capture) = start(context, on(Intent.ACTION_VIEW, capture))

private fun on(action: String, capture: Capture) =
    Intent(action).setDataAndType(capture.uri.toUri(), capture.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

private fun start(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
}
