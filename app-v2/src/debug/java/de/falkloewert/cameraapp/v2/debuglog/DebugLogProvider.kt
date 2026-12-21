package de.falkloewert.cameraapp.v2.debuglog

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Process
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Debug builds only (#140): copies everything this process writes to logcat (own tags, ExoPlayer EventLogger,
 * crashes) into `files/logs/app.log`, two parts of 5 MB. Fetch with
 * `adb shell run-as de.falkloewert.cameraapp.v2.debug cat files/logs/app.log`.
 */
class DebugLogProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        val appContext = context!!.applicationContext
        val log = lazy { RotatingLogFile(File(appContext.filesDir, "logs"), maxBytes = 5L * 1024 * 1024) }
        val startedAt = Date()
        val pid = Process.myPid()

        // The process dies right after a crash, maybe before logcat delivers the stack trace: write it directly.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
                val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }
                log.value.append("${stamp.format(Date())} CRASH in thread ${t.name}\n$trace")
                log.value.flush()
            }
            previous?.uncaughtException(t, e)
        }

        thread(name = "debug-log", isDaemon = true) {
            runCatching {
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
                val target = log.value
                target.append("===== ${stamp.format(startedAt)} app start, pid $pid =====")
                target.flush()
                val logcat = ProcessBuilder("logcat", "-v", "threadtime", "--pid=$pid")
                    .redirectErrorStream(true)
                    .start()
                try {
                    logcat.inputStream.bufferedReader().forEachLine(target::append)
                } finally {
                    target.flush()
                }
            }.onFailure { Log.w(TAG, "Debug log stopped: ${it.javaClass.simpleName}") }
        }
        return true
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0

    private companion object {
        const val TAG = "DebugLog"
    }
}
