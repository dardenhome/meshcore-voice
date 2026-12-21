package com.meshcore.voice.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.meshcore.voice.store.AppStore
import com.meshcore.voice.ui.MainActivity

/** Keeps the bridge alive with a persistent notification. */
class BridgeService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Bridge status", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            BridgeHost.runtime?.stop()
            BridgeHost.runtime?.store?.update { it.copy(bridgeOn = false) }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat("starting")
        val rt = BridgeHost.runtime ?: BridgeRuntime(applicationContext, AppStore.of(applicationContext)).also { BridgeHost.runtime = it }
        rt.store.update { it.copy(bridgeOn = true) }
        rt.onStatusChange = { notify(rt.notificationText()) }
        rt.start()
        notify(rt.notificationText())
        return START_STICKY
    }

    override fun onDestroy() {
        BridgeHost.runtime?.stop()
        super.onDestroy()
    }

    private fun build(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("MeshCore Voice")
            .setContentText(text)
            .setSmallIcon(com.meshcore.voice.R.drawable.ic_stat_bridge)
            .setColor(getColor(com.meshcore.voice.R.color.primary))
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private fun startForegroundCompat(text: String) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, build(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, build(text))
        }
    }

    private fun notify(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, build(text))
    }

    companion object {
        const val CHANNEL_ID = "bridge"
        const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "com.meshcore.voice.STOP"
    }
}
