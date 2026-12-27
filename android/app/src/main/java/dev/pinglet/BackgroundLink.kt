package dev.pinglet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder

/** Keeps the user-enabled device connection alive while Pinglet is in the background. */
class BackgroundLink : Service() {
    companion object {
        private const val CHANNEL = "device_connection"
        private const val RECONNECT = "dev.pinglet.RECONNECT"
        fun start(context: Context, reconnect: Boolean = false): Boolean = try {
            val intent = Intent(context, BackgroundLink::class.java)
            if (reconnect) intent.action = RECONNECT
            context.startForegroundService(intent)
            true
        } catch (_: IllegalStateException) { false }
          catch (_: SecurityException) { false }
        fun stop(context: Context) { context.stopService(Intent(context, BackgroundLink::class.java)) }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val store = PairStore(this)
        if (!store.linkEnabled() || store.load() == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, "Device connection", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Keeps the Windows connection active in the background" })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Pinglet background connection")
            .setContentText("Open Pinglet to view or pause forwarding")
            .setContentIntent(open)
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        startForeground(47831, notification)
        val transport = LocalTransport.get(this)
        if (intent?.action == RECONNECT) transport.reconnect() else transport.start()
        return START_STICKY
    }
    override fun onDestroy() {
        LocalTransport.get(this).stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
