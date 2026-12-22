package de.falkloewert.cameraapp.feature.panorama

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps the process in the foreground while [PanoramaQueue] works, with its progress as the notification. */
class PanoramaService : Service() {
    private val scope = MainScope()
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private var watching = false
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    /** Every start goes foreground at once, the system demands it. Without work it stops right away. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        if (intent?.action == STOP) PanoramaQueue.stop()
        createChannel(this)
        val type = if (Build.VERSION.SDK_INT >= 35) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        try {
            startForeground(RUNNING_ID, running(percent(PanoramaQueue.work.value)), type)
        } catch (e: RuntimeException) {
            Log.w("Panorama", "Foreground start refused: ${e.javaClass.simpleName}")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!watching) {
            watching = true
            scope.launch {
                var shown = -1
                PanoramaQueue.work.collect { work ->
                    if (work.progress == null) {
                        shown = -1
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        // Only if no newer panorama has started meanwhile.
                        stopSelf(lastStart)
                    } else {
                        // Whole percents only, the system drops too frequent updates.
                        val percent = percent(work)
                        if (percent != shown) manager.notify(RUNNING_ID, running(percent))
                        shown = percent
                    }
                }
            }
        } else if (PanoramaQueue.work.value.progress == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** Android limits the hours per day: pause and go on when the app is opened again. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        PanoramaQueue.stop(byUser = false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun percent(work: PanoramaWork) = ((work.progress ?: 0f) * 100).toInt()

    private fun running(percent: Int): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, PanoramaService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return builder(this)
            .setContentTitle(getString(R.string.pano_running))
            .setContentIntent(openApp(this, null))
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.pano_stop), stop).build())
            .build()
    }

    companion object {
        /** Launcher intent extra with the media store entry of a sphere to look at. */
        const val EXTRA_SPHERE = "panorama_sphere"
        private const val STOP = "stop"
        private const val CHANNEL = "panorama"
        private const val RUNNING_ID = 9101
        private const val ENDED_ID = 9102

        private fun createChannel(context: Context) = context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.pano_channel), NotificationManager.IMPORTANCE_LOW))

        private fun builder(context: Context) = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_panorama)

        private fun openApp(context: Context, sphere: String?): PendingIntent? {
            val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
            // The running screen gets it, not a second one on top.
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (sphere != null) intent.putExtra(EXTRA_SPHERE, sphere)
            return PendingIntent.getActivity(context, if (sphere == null) 0 else 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        /** The end of a panorama, null if it failed. Says nothing while the app is on screen, that shows it itself. */
        internal fun announce(context: Context, panorama: FinishedPanorama?) {
            val state = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
            if (state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return
            createChannel(context)
            val open = if (panorama == null || panorama.sphere) {
                openApp(context, panorama?.uri)
            } else {
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(panorama.uri), "image/jpeg")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                PendingIntent.getActivity(context, 2, view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val note = builder(context)
                .setContentTitle(context.getString(if (panorama == null) R.string.pano_stuck_title else R.string.saved))
                .setContentText(context.getString(if (panorama == null) R.string.pano_stuck_text else R.string.pano_view))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java).notify(ENDED_ID, note)
        }
    }
}
