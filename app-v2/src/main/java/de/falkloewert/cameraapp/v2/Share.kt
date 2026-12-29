package de.falkloewert.cameraapp.v2

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import de.falkloewert.cameraapp.core.media.SHARED_DIR
import de.falkloewert.cameraapp.core.media.fileAuthority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Android's share menu for a bug report (#138): the report as text, the Protokoll lines around it as a file. Messenger,
 * mail or a note app, whatever the user picks; the app itself sends nothing.
 */
suspend fun shareReport(context: Context, report: BugReport, log: AppLog, title: String) {
    val file = withContext(Dispatchers.IO) {
        // The report's marker line goes through logcat to the AppLog thread; give it a moment to land.
        delay(MARKER_DELAY_MS)
        sharedFile(context).apply { writeText(report.excerptFrom(log)) }
    }
    share(context, title, report.toText(), file)
}

/** The whole Protokoll (up to [AppLog.KEEP_DAYS] days) as one file. */
suspend fun shareLog(context: Context, log: AppLog, title: String) {
    val file = withContext(Dispatchers.IO) {
        sharedFile(context).apply {
            outputStream().use { out -> log.files().forEach { it.inputStream().use { input -> input.copyTo(out) } } }
        }
    }
    share(context, title, null, file)
}

/** `Log.txt` in the shared cache folder; one at a time, the last share's file is replaced. */
private fun sharedFile(context: Context) = File(context.cacheDir, "$SHARED_DIR/Log.txt").apply { parentFile?.mkdirs() }

private const val MARKER_DELAY_MS = 500L

private fun share(context: Context, title: String, text: String?, file: File) {
    val uri = FileProvider.getUriForFile(context, fileAuthority(context), file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, title)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (text != null) send.putExtra(Intent.EXTRA_TEXT, text)
    // ClipData carries the read grant through the chooser to the picked app.
    send.clipData = ClipData.newRawUri(file.name, uri)
    context.startActivity(Intent.createChooser(send, title))
}
