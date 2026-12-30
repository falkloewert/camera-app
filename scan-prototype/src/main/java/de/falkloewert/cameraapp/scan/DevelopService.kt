package de.falkloewert.cameraapp.scan

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private const val CHANNEL = "develop"
private const val RUNNING_ID = 1
private const val RESULT_ID = 2
private const val CANCEL = "cancel"
private const val TAG = "RoomDevelop"
private const val REMOTE_RECONNECT_WINDOW_MS = 60_000L

/**
 * Develops one scan, locally on the phone GPU or remotely on a paired computer, also when the app
 * is left or the screen is off. Runs in its own process that ends with the run.
 */
class DevelopService : Service() {
    private var run: DevelopRun? = null
    private var stored = false
    private var remoteHost: String? = null
    private val cancelling = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            if (!cancelling.compareAndSet(false, true)) return START_NOT_STICKY
            // Never do network I/O on the main thread: mark cancelled immediately, then notify PC in background.
            val current = synchronized(this) { run ?: DevelopRun.read(this) }
            val host = remoteHost
            if (current != null && current.running) {
                val cancelled = current.copy(state = DevelopRun.State.CANCELLED)
                synchronized(this) { run = cancelled }
                cancelled.write(this)
            }
            if (current != null && current.remote && !stored) {
                thread(name = "develop-cancel") {
                    runCatching {
                        val pc = CompanionStore(filesDir).load()
                        val targetHost = host ?: pc?.hosts?.firstOrNull()
                        if (pc != null && targetHost != null) {
                            CompanionClient.cancelJob(pc, targetHost, current.stamp)
                        }
                    }
                    teardownAndExit()
                }
            } else {
                teardownAndExit()
            }
            return START_NOT_STICKY
        }
        if (run != null) return START_NOT_STICKY
        val stamp = checkNotNull(intent?.getStringExtra("stamp"))
        val preset = Preset.valueOf(checkNotNull(intent?.getStringExtra("preset")))
        val host = intent?.getStringExtra("remoteHost")?.takeIf { it.isNotBlank() }
        val remoteName = intent?.getStringExtra("remoteName")?.takeIf { it.isNotBlank() }
        remoteHost = host
        stored = intent.getBooleanExtra("stored", false)

        val next = DevelopRun(
            stamp = stamp,
            preset = preset,
            stage = if (host != null) RoomDevelop.UPLOADING else RoomDevelop.ALIGNING,
            remote = host != null,
            remoteName = remoteName,
        )
        run = next
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.develop_channel), NotificationManager.IMPORTANCE_LOW),
        )
        try {
            startForeground(RUNNING_ID, notification(next), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "No foreground service: ${e.javaClass.simpleName}")
            finish(DevelopRun.State.FAILED, null)
            return START_NOT_STICKY
        }
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "roomscan:develop")
            .acquire(TimeUnit.HOURS.toMillis(3))
        thread(name = "develop") {
            if (host != null) workRemote(next, host, intent.getBooleanExtra("queue", false), intent.getBooleanExtra("download", false)) else workLocal(next)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = finish(DevelopRun.State.FAILED, null)

    private fun workLocal(first: DevelopRun) {
        // The library's own threads inherit this, so the phone stays usable next to them.
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + 5 * Process.THREAD_PRIORITY_LESS_FAVORABLE)
        val started = SystemClock.elapsedRealtime()
        val result = try {
            val home = File(filesDir, "develop/home").apply { mkdirs() }
            Os.setenv("HOME", home.path, true)
            Os.setenv("XDG_CACHE_HOME", home.path, true)
            val work = workFolder(this).apply { deleteRecursively(); mkdirs() }
            RoomDevelop.load()
            followLocal()
            val store = ScanStore(contentResolver, filesDir)
            val output = File(work, "room.ply")
            RoomDevelop.develop(store.photos(first.stamp).path, work.path, output.path, first.preset.options).also {
                if (it.startsWith("ok")) store.saveSplats(first.stamp, output, preview = first.preset == Preset.PREVIEW)
            }
        } catch (e: Throwable) {
            "error $e"
        }
        val seconds = (SystemClock.elapsedRealtime() - started) / 1000
        Log.i(TAG, "${first.preset} ${seconds}s $result")
        runCatching { ScanReport.save(filesDir, "develop=${first.preset} seconds=$seconds splats=${run?.splats} $result\n") }
        finish(if (result.startsWith("ok")) DevelopRun.State.DONE else DevelopRun.State.FAILED, null)
    }

    private fun workRemote(first: DevelopRun, host: String, queue: Boolean, download: Boolean) {
        val started = SystemClock.elapsedRealtime()
        var failureMessage: String? = null
        val result = try {
            if (filesDir.usableSpace < first.preset.freeMegabytes shl 20) {
                failureMessage = getString(R.string.develop_no_space)
                error("low local storage")
            }
            val pc = CompanionStore(filesDir).load() ?: run {
                failureMessage = getString(R.string.develop_pc_not_paired)
                error("not paired")
            }
            val work = workFolder(this).apply { deleteRecursively(); mkdirs() }
            val store = ScanStore(contentResolver, filesDir)
            val captureDir = store.photos(first.stamp)

            if (stored) {
                updateProgress(RoomDevelop.DOWNLOADING, 0, 0)
                val output = File(work, "room.ply")
                CompanionClient.downloadResult(pc, host, first.stamp, output, first.preset, CompanionClient.captureProof(captureDir))
                FileInputStream(output).use(SplatCloud::read)
                store.saveSplats(first.stamp, output, preview = false, quality = first.preset)
                finish(DevelopRun.State.DONE, null)
                return
            }
            val initial = if (download) {
                CompanionClient.pollJob(pc, host, first.stamp)
            } else {
                updateProgress(RoomDevelop.UPLOADING, 0, 0)
                val zipFile = File(work, "capture.zip")
                CompanionClient.packCaptureZip(captureDir, zipFile)
                try {
                    CompanionClient.startOrAttach(pc, host, first.stamp, first.preset, zipFile)
                } finally {
                    zipFile.delete()
                }
            }
            if (queue && !download) {
                // The computer owns this run now. No wake lock while waiting.
                finish(DevelopRun.State.SENT, null)
                return
            }
            // A run that was already going keeps its quality.
            synchronized(this) { run = run?.copy(preset = initial.preset) }
            updateProgress(initial.stage, initial.step, initial.splats, initial.totalSteps)

            var status = initial
            var lastOkMs = SystemClock.elapsedRealtime()
            while (status.state == "running") {
                if (cancelling.get()) return
                Thread.sleep(1000)
                if (cancelling.get()) return
                try {
                    status = CompanionClient.pollJob(pc, host, first.stamp)
                    lastOkMs = SystemClock.elapsedRealtime()
                    updateProgress(status.stage, status.step, status.splats, status.totalSteps)
                } catch (e: CompanionHttpException) {
                    if (e.code == 404 || e.code == 401) throw e
                    if (SystemClock.elapsedRealtime() - lastOkMs > REMOTE_RECONNECT_WINDOW_MS) throw e
                } catch (e: Exception) {
                    if (SystemClock.elapsedRealtime() - lastOkMs > REMOTE_RECONNECT_WINDOW_MS) {
                        failureMessage = getString(R.string.develop_pc_lost, pc.name)
                        throw e
                    }
                }
            }
            if (cancelling.get()) return
            if (status.state != "done") {
                failureMessage = status.error ?: getString(R.string.develop_failed)
                error("remote state=${status.state} err=${status.error}")
            }

            updateProgress(RoomDevelop.DOWNLOADING, status.step, status.splats, status.totalSteps)
            val output = File(work, "room.ply")
            CompanionClient.downloadResult(pc, host, first.stamp, output)

            // Verify PLY before replacing any existing room in Downloads.
            FileInputStream(output).use(SplatCloud::read)
            store.saveSplats(first.stamp, output, preview = false, quality = status.preset)

            // Only delete remote result after local save succeeded.
            runCatching { CompanionClient.deleteJob(pc, host, first.stamp) }
            "ok remote ${status.summary.orEmpty()}".trim()
        } catch (e: CompanionHttpException) {
            if (failureMessage == null) {
                failureMessage = when (e.code) {
                    409 -> getString(R.string.develop_pc_busy)
                    507 -> getString(R.string.develop_pc_full)
                    else -> e.message
                }
            }
            "error remote http ${e.code}: ${e.message}"
        } catch (e: Throwable) {
            if (failureMessage == null) failureMessage = getString(R.string.develop_pc_failed)
            "error remote $e"
        }
        if (cancelling.get()) return
        val seconds = (SystemClock.elapsedRealtime() - started) / 1000
        Log.i(TAG, "REMOTE ${run?.preset} ${seconds}s $result")
        runCatching { ScanReport.save(filesDir, "develop=REMOTE preset=${run?.preset} seconds=$seconds splats=${run?.splats} $result\n") }
        finish(
            if (result.startsWith("ok")) DevelopRun.State.DONE else DevelopRun.State.FAILED,
            if (result.startsWith("ok")) null else failureMessage,
        )
    }

    private var shownPercent = -1

    @Synchronized
    private fun updateProgress(stage: Int, step: Int, splats: Int, totalSteps: Int? = null) {
        val now = run?.takeIf { it.running } ?: return
        val next = now.copy(stage = stage, step = step, splats = splats, totalSteps = totalSteps ?: now.totalSteps)
        run = next
        next.write(this)
        if (next.percent != shownPercent) {
            shownPercent = next.percent
            getSystemService(NotificationManager::class.java).notify(RUNNING_ID, notification(next))
        }
    }

    private fun followLocal() = thread(name = "develop-progress", isDaemon = true) {
        while (true) {
            Thread.sleep(1000)
            val (stage, step, splats) = RoomDevelop.progress() ?: continue
            if (synchronized(this) { run?.running != true }) return@thread
            updateProgress(stage.toInt(), step.toInt(), splats.toInt())
        }
    }

    @Synchronized private fun finish(state: DevelopRun.State, error: String?) {
        val last = (run ?: DevelopRun.read(this))?.takeIf { it.running }
        if (last != null) {
            val done = last.copy(state = state, error = error)
            run = done
            done.write(this)
            if (state == DevelopRun.State.DONE || state == DevelopRun.State.FAILED) {
                val text = if (state == DevelopRun.State.DONE) R.string.develop_done else R.string.develop_failed
                getSystemService(NotificationManager::class.java).notify(
                    RESULT_ID, builder(getString(text)).setAutoCancel(true).build(),
                )
            }
        }
        teardownAndExit()
    }

    private fun teardownAndExit() {
        workFolder(this).deleteRecursively()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        Process.killProcess(Process.myPid())
    }

    private fun builder(title: String) = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_room)
        .setContentTitle(title)
        .setContentIntent(PendingIntent.getActivity(
            this, 0, Intent(this, ScanActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        ))

    private fun notification(run: DevelopRun) = builder(getString(R.string.developing, run.percent))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setProgress(100, run.percent, run.stage < RoomDevelop.TRAINING)
        .addAction(Notification.Action.Builder(null, getString(R.string.cancel), PendingIntent.getService(
            this, 0, cancelIntent(this), PendingIntent.FLAG_IMMUTABLE,
        )).build())
        .build()

    companion object {
        private fun workFolder(context: Context) = File(context.filesDir, "develop/work")
        private fun cancelIntent(context: Context) = Intent(context, DevelopService::class.java).setAction(CANCEL)

        internal fun start(
            context: Context,
            stamp: String,
            preset: Preset,
            remoteHost: String? = null,
            remoteName: String? = null,
            queue: Boolean = false,
            download: Boolean = false,
            stored: Boolean = false,
        ): DevelopRun {
            val run = DevelopRun(
                stamp = stamp,
                preset = preset,
                stage = if (download) RoomDevelop.DOWNLOADING else if (remoteHost != null) RoomDevelop.UPLOADING else RoomDevelop.ALIGNING,
                remote = remoteHost != null,
                remoteName = remoteName,
            )
            run.write(context)
            val intent = Intent(context, DevelopService::class.java)
                .putExtra("stamp", stamp)
                .putExtra("preset", preset.name)
                .putExtra("queue", queue)
                .putExtra("download", download)
                .putExtra("stored", stored)
            if (remoteHost != null) intent.putExtra("remoteHost", remoteHost)
            if (remoteName != null) intent.putExtra("remoteName", remoteName)
            context.startForegroundService(intent)
            return run
        }

        internal fun cancel(context: Context) {
            context.startService(cancelIntent(context))
        }
    }
}
