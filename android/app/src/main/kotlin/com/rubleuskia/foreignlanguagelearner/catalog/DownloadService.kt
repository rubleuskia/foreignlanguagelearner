package com.rubleuskia.foreignlanguagelearner.catalog

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.rubleuskia.foreignlanguagelearner.R
import java.util.concurrent.TimeUnit

/**
 * The foreground `dataSync` service of [ForegroundDownloads]: the "Downloading book" notification and a wake lock. The
 * download itself runs in the scope of its profile; the service only keeps the process, its network and the processor.
 */
class DownloadService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (refused: IllegalStateException) {
            // The app left the foreground before the service started, or has used up the six hours a day of its type.
            Log.w(TAG, "The download is not kept in the background", refused)
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:download")
                .apply { acquire(TimeUnit.HOURS.toMillis(LONGEST_DOWNLOAD_HOURS)) }
        }
        // A download does not outlive its process, so there is nothing to start again.
        return START_NOT_STICKY
    }

    /** Android 15 gives this type of service six hours a day; one that stays longer is an error. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        val title = getString(R.string.downloading_book)
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW).setName(title).build(),
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 2_001
        private const val CHANNEL = "downloads"
        private const val LONGEST_DOWNLOAD_HOURS = 1L
        private const val TAG = "Downloads"
    }
}
