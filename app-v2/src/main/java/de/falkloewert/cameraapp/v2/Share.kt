package de.falkloewert.cameraapp.v2

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * Android's share menu for a bug report (#138): the report as text, the Protokoll lines around it as a file. Messenger,
 * mail or a note app, whatever the user picks; the app itself sends nothing.
 */
fun shareReport(context: Context, report: BugReport, log: AppLog, title: String) {
    val file = sharedFile(context, "Protokoll-${report.at.toEpochMilli()}.txt", report.excerptFrom(log))
    share(context, title, report.toText(), file)
}

/** The whole Protokoll (up to [AppLog.KEEP_DAYS] days) as one file. */
fun shareLog(context: Context, log: AppLog, title: String) {
    val file = File(context.cacheDir, "$SHARED_DIR/Protokoll.txt").apply { parentFile?.mkdirs() }
    file.outputStream().use { out -> log.files().forEach { it.inputStream().use { input -> input.copyTo(out) } } }
    share(context, title, null, file)
}

private fun sharedFile(context: Context, name: String, text: String) =
    File(context.cacheDir, "$SHARED_DIR/$name").apply { parentFile?.mkdirs(); writeText(text) }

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
