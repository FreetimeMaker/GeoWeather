package com.freetime.geoweather

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WearSyncService : Service() {
    private val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var server: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (server?.isActive == true) return START_NOT_STICKY
        running = true
        try {
            startForeground(NOTIFICATION_ID, notification())
        } catch (_: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        }
        server = scope.launch {
            try {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    WeatherTileSync.serveWhileOpen(applicationContext)
                }
            } finally {
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.weather_tile_background),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val stop =
            PendingIntent.getService(
                this,
                0,
                Intent(this, WearSyncService::class.java).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE or
                    PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.weather_tile_background))
            .setContentText(getString(R.string.weather_tile_background_active))
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                        null,
                        getString(R.string.weather_tile_background_stop),
                        stop,
                    )
                    .build(),
            )
            .build()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "wear_weather_sync"
        private const val STOP = "com.freetime.geoweather.STOP_WEAR_SYNC"
        private const val NOTIFICATION_ID = 6421
        var running = false
            private set
    }
}
