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
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val CHANNEL = "develop"
private const val RUNNING_ID = 1
private const val RESULT_ID = 2
private const val CANCEL = "cancel"
private const val TAG = "RoomDevelop"

/**
 * Develops one scan, also with the app left or the screen off. Runs in a process of its own that ends with the run:
 * that is how cancelling works at any point, how all GPU memory comes back, and why a driver crash cannot take the app down.
 */
class DevelopService : Service() {
    private var run: DevelopRun? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            // Nothing of a cancelled run is kept, the photos were only read.
            finish(DevelopRun.State.CANCELLED)
            return START_NOT_STICKY
        }
        if (run != null) return START_NOT_STICKY
        val next = DevelopRun(
            checkNotNull(intent?.getStringExtra("stamp")), Preset.valueOf(checkNotNull(intent?.getStringExtra("preset"))),
        )
        run = next
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.develop_channel), NotificationManager.IMPORTANCE_LOW),
        )
        try {
            startForeground(RUNNING_ID, notification(next), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "No foreground service: ${e.javaClass.simpleName}")
            finish(DevelopRun.State.FAILED)
            return START_NOT_STICKY
        }
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "roomscan:develop")
            .acquire(TimeUnit.HOURS.toMillis(3))
        thread(name = "develop") { work(next) }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = finish(DevelopRun.State.FAILED)

    private fun work(first: DevelopRun) {
        // The library's own threads inherit this, so the phone stays usable next to them. The GPU cannot be shared as nicely.
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + 5 * Process.THREAD_PRIORITY_LESS_FAVORABLE)
        val started = SystemClock.elapsedRealtime()
        val result = try {
            // Brush keeps its GPU tuning here, which saves most of a minute on later runs.
            val home = File(filesDir, "develop/home").apply { mkdirs() }
            Os.setenv("HOME", home.path, true)
            Os.setenv("XDG_CACHE_HOME", home.path, true)
            val work = workFolder(this).apply { deleteRecursively(); mkdirs() }
            RoomDevelop.load()
            follow()
            val store = ScanStore(contentResolver, filesDir)
            val output = File(work, "room.ply")
            RoomDevelop.develop(store.photos(first.stamp).path, work.path, output.path, first.preset.options).also {
                if (it.startsWith("ok")) store.saveSplats(first.stamp, output, preview = first.preset == Preset.PREVIEW)
            }
        } catch (e: Throwable) {
            // Including a missing or unloadable library.
            "error $e"
        }
        val seconds = (SystemClock.elapsedRealtime() - started) / 1000
        Log.i(TAG, "${first.preset} ${seconds}s $result")
        runCatching { ScanReport.save(filesDir, "develop=${first.preset} seconds=$seconds splats=${run?.splats} $result\n") }
        finish(if (result.startsWith("ok")) DevelopRun.State.DONE else DevelopRun.State.FAILED)
    }

    private fun follow() = thread(name = "develop-progress", isDaemon = true) {
        var shown = -1
        while (true) {
            Thread.sleep(1000)
            val (stage, step, splats) = RoomDevelop.progress() ?: continue
            synchronized(this) {
                val now = run?.takeIf { it.running } ?: return@thread
                val next = now.copy(stage = stage.toInt(), step = step.toInt(), splats = splats.toInt())
                run = next
                next.write(this)
                if (next.percent != shown) {
                    shown = next.percent
                    getSystemService(NotificationManager::class.java).notify(RUNNING_ID, notification(next))
                }
            }
        }
    }

    @Synchronized private fun finish(state: DevelopRun.State) {
        val last = (run ?: DevelopRun.read(this))?.takeIf { it.running }
        if (last != null) {
            val done = last.copy(state = state)
            run = done
            done.write(this)
            if (state != DevelopRun.State.CANCELLED) {
                val text = if (state == DevelopRun.State.DONE) R.string.develop_done else R.string.develop_failed
                getSystemService(NotificationManager::class.java).notify(
                    RESULT_ID, builder(getString(text)).setAutoCancel(true).build(),
                )
            }
        }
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

        internal fun start(context: Context, stamp: String, preset: Preset): DevelopRun {
            val run = DevelopRun(stamp, preset)
            run.write(context)
            context.startForegroundService(
                Intent(context, DevelopService::class.java).putExtra("stamp", stamp).putExtra("preset", preset.name),
            )
            return run
        }

        internal fun cancel(context: Context) {
            context.startService(cancelIntent(context))
        }
    }
}
