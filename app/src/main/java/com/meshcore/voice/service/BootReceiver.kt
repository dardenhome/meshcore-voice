package com.meshcore.voice.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.meshcore.voice.store.AppStore

/**
 * Restarts the bridge after a reboot if it was left on. The phone must be unlocked once first,
 * because the encrypted store is not readable before that.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (AppStore.of(context).get().bridgeOn) {
            mcvLog("boot: restarting bridge")
            try {
                context.startForegroundService(Intent(context, BridgeService::class.java))
            } catch (e: Exception) {
                // Android refuses to start a foreground service from the background at some moments
                // (some phones also re-send this event when an app leaves the stopped state).
                // A refusal must never crash the app. Opening the app starts the bridge.
                mcvLog("boot: could not start the bridge from the background (${e.javaClass.simpleName})")
            }
        }
    }
}
