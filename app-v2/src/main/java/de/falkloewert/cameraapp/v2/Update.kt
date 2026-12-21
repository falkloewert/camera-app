package de.falkloewert.cameraapp.v2

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** A GitHub release of the app (#138): its version without the „v“ and the APK to install. */
data class Release(val version: String, val apkUrl: String)

/** Reading GitHub's „latest release“ and comparing versions; pure, for the JVM tests. */
object Releases {
    const val LATEST_URL = "https://api.github.com/repos/falkloewert/camera-app/releases/latest"

    /** The release in the API's JSON, null without an APK asset. */
    fun parse(json: String): Release? {
        val root = JSONObject(json)
        val assets = root.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
        return Release(root.getString("tag_name").removePrefix("v"), apk.getString("browser_download_url"))
    }

    /** Whether [candidate] is a newer `major.minor.patch` than [current]; anything after a „-“ is ignored. */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = parts(candidate) ?: return false
        val b = parts(current) ?: return false
        for (i in 0 until 3) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    private fun parts(version: String): List<Int>? =
        version.substringBefore('-').split('.').map { it.toIntOrNull() ?: return null }.let { (it + listOf(0, 0, 0)).take(3) }
}

/**
 * Update prüfen and installieren (#138, Falk 2026-12-15: automatically, offer it, install from the app). Asks GitHub
 * without a token; the APK goes to the cache and Android's package installer, which also checks that it is signed
 * like the installed app.
 */
class Updater(context: Context) {
    private val app = context.applicationContext
    private val prefs by lazy { app.getSharedPreferences("update", Context.MODE_PRIVATE) }

    /** Release builds look by themselves, at most once a day; debug builds (PC, CI) only when asked. */
    val checksByItself: Boolean get() = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0

    fun dueToday(now: Long = System.currentTimeMillis()): Boolean = now - prefs.getLong(KEY_LAST_CHECK, 0) >= DAY_MS

    /** The newer release, null if this is the newest. Throws without a connection. */
    suspend fun newer(currentVersion: String): Release? = withContext(Dispatchers.IO) {
        val json = get(Releases.LATEST_URL)?.bufferedReader()?.use { it.readText() }
        prefs.edit { putLong(KEY_LAST_CHECK, System.currentTimeMillis()) }
        json?.let(Releases::parse)?.takeIf { Releases.isNewer(it.version, currentVersion) }
    }

    /** Downloads [release] to the cache; [onProgress] gets 0..1 when the size is known. */
    suspend fun download(release: Release, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(app.cacheDir, SHARED_DIR).apply { mkdirs() }
        val file = File(dir, "update.apk")
        val connection = open(release.apkUrl)
        if (connection.responseCode != HttpURLConnection.HTTP_OK) error("Download ${connection.responseCode}")
        val total = connection.contentLengthLong
        connection.inputStream.use { input ->
            file.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    done += n
                    if (total > 0) withContext(Dispatchers.Main.immediate) { onProgress(done.toFloat() / total) }
                }
            }
        }
        file
    }

    /** Hands the APK to the package installer; Android asks once to allow installs from this app. */
    fun install(apk: File) {
        val uri = FileProvider.getUriForFile(app, fileAuthority(app), apk)
        app.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** null when GitHub has no release yet (404). */
    private fun get(url: String) = open(url).run {
        setRequestProperty("Accept", "application/vnd.github+json")
        when (responseCode) {
            HttpURLConnection.HTTP_OK -> inputStream
            HttpURLConnection.HTTP_NOT_FOUND -> null
            else -> error("GitHub $responseCode")
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = TIMEOUT_MS
        readTimeout = TIMEOUT_MS
    }

    private companion object {
        const val KEY_LAST_CHECK = "last_check"
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val TIMEOUT_MS = 15_000
    }
}

/** Cache folder the FileProvider serves (res/xml/file_paths.xml): the update APK and shared Protokoll files. */
const val SHARED_DIR = "shared"

fun fileAuthority(context: Context) = "${context.packageName}.files"

/** Where „Update“ on Info & Hilfe stands; [Available] also puts a dot on the „?“. */
sealed interface UpdateStatus {
    data object Unknown : UpdateStatus
    data object Checking : UpdateStatus
    data object Current : UpdateStatus
    data class Available(val release: Release) : UpdateStatus
    data class Downloading(val release: Release, val progress: Float) : UpdateStatus
    data class Failed(val release: Release?) : UpdateStatus
}

/** One per activity: checks, downloads and installs, so the „?“ and Info & Hilfe show the same state. */
class UpdateModel(private val updater: Updater, private val scope: CoroutineScope, private val currentVersion: String) {
    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Unknown)
    val status: StateFlow<UpdateStatus> = _status

    // The quiet check leaves the status alone, so the status alone cannot say that a request runs.
    private var running: Job? = null

    /** At start: release builds once a day, quietly (no connection stays Unknown). */
    fun checkIfDue() {
        if (!updater.checksByItself) return
        scope.launch {
            if (withContext(Dispatchers.IO) { updater.dueToday() }) check(quiet = true)
        }
    }

    fun check(quiet: Boolean = false) {
        if (running?.isActive == true) {
            if (!quiet && _status.value !is UpdateStatus.Downloading) _status.value = UpdateStatus.Checking
            return
        }
        val before = _status.value
        if (!quiet) _status.value = UpdateStatus.Checking
        running = scope.launch {
            _status.value = try {
                updater.newer(currentVersion)?.let { UpdateStatus.Available(it) } ?: UpdateStatus.Current
            } catch (e: Exception) {
                Log.w(TAG, "Update check failed", e)
                if (_status.value == UpdateStatus.Checking) UpdateStatus.Failed(null) else before
            }
        }
    }

    fun install(release: Release) {
        if (running?.isActive == true) return
        _status.value = UpdateStatus.Downloading(release, 0f)
        running = scope.launch {
            try {
                val apk = updater.download(release) { p -> _status.value = UpdateStatus.Downloading(release, p) }
                _status.value = UpdateStatus.Available(release)
                updater.install(apk)
            } catch (e: Exception) {
                Log.w(TAG, "Update download failed", e)
                _status.value = UpdateStatus.Failed(release)
            }
        }
    }

    private companion object {
        const val TAG = "Update"
    }
}
