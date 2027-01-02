package com.studiocat.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Runs while a long job (export, import, tracking) is going, so that the system does not close the app or
 * put the processor to sleep when the user switches away or locks the phone. The work itself stays where
 * it is; this only keeps it alive.
 */
class WorkService : Service() {
    private var lock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every start must show the notification, also the one that only asks to stop.
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(ID, notification())
            }
        }
        if (intent?.action == STOP) {
            stopSelf()
        } else if (lock == null) {
            lock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "studiocat:work")
                .apply { acquire(MOST_MS) }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "العمل الطويل", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder.setContentTitle("ستوديو كات يشتغل…").setContentText("لا تسد التطبيق لحد ما يخلص")
            .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).build()
    }

    override fun onDestroy() {
        lock?.takeIf { it.isHeld }?.release()
        lock = null
        super.onDestroy()
    }

    companion object {
        private const val ID = 7
        private const val CHANNEL = "work"
        private const val STOP = "stop"
        private const val MOST_MS = 6 * 60 * 60 * 1000L

        fun start(context: Context) = send(context, Intent(context, WorkService::class.java))

        /** Sent as a start too, so that it arrives after the start it ends. */
        fun stop(context: Context) = send(context, Intent(context, WorkService::class.java).setAction(STOP))

        private fun send(context: Context, intent: Intent) {
            // The work goes on without it if the system refuses.
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            }
        }
    }
}
