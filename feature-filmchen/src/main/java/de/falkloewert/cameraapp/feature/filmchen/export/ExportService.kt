package de.falkloewert.cameraapp.feature.filmchen.export

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import de.falkloewert.cameraapp.feature.filmchen.R
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the process in the foreground while [FilmchenExporter] runs, with its progress as the notification. When
 * the export ends while the app is in the background, a plain notification says so and opens the app, where the
 * sheet shows the result.
 */
class ExportService : Service() {
    private val scope = MainScope()

    override fun onBind(intent: Intent?): IBinder? = null

    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private var watching = false
    private var lastStart = 0

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.filmchen_export_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    /** Every start goes foreground at once (the system demands it), also a new export while the last one stops. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val type = if (Build.VERSION.SDK_INT >= 35) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        ServiceCompat.startForeground(this, RUNNING_ID, running(FilmchenExporter.current?.job?.value as? ExportJob.Running), type)
        val exporter = FilmchenExporter.current
        if (exporter == null) {
            stopSelf(startId)
        } else if (!watching) {
            watching = true
            scope.launch {
                exporter.job.collect { job ->
                    if (job is ExportJob.Running) {
                        manager.notify(RUNNING_ID, running(job))
                    } else {
                        ServiceCompat.stopForeground(this@ExportService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        if (!inForeground()) ended(job)?.let { manager.notify(ENDED_ID, it) }
                        // Only if no newer export has started meanwhile.
                        stopSelf(lastStart)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun running(job: ExportJob.Running?): Notification {
        val percent = ((job?.fraction ?: 0f) * 100).toInt()
        return builder()
            .setContentTitle(getString(if (job?.plan?.cuts == true) R.string.filmchen_export_running_cuts else R.string.filmchen_export_running_film))
            .setProgress(100, percent, job == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun ended(job: ExportJob?): Notification? = when (job) {
        is ExportJob.Done -> builder()
            .setContentTitle(getString(if (job.plan.cuts) R.string.filmchen_export_done_cuts else R.string.filmchen_export_done_film))
            .setContentText(getString(R.string.filmchen_export_notification_open))
            .setAutoCancel(true)
            .build()
        is ExportJob.Failed -> builder()
            .setContentTitle(getString(R.string.filmchen_export_failed))
            .setAutoCancel(true)
            .build()
        else -> null // cancelled in the app
    }

    private fun builder() = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_filmchen)
        .setContentIntent(openApp())

    private fun openApp(): PendingIntent? {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun inForeground(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private companion object {
        const val CHANNEL = "filmchen_export"
        const val RUNNING_ID = 9001
        const val ENDED_ID = 9002
    }
}
