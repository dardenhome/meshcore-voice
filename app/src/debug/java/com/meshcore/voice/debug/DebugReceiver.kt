package com.meshcore.voice.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.meshcore.voice.bridge.Contact
import com.meshcore.voice.gmail.GmailFacade
import com.meshcore.voice.gmail.ReplyAddress
import com.meshcore.voice.service.BridgeHost
import com.meshcore.voice.service.BridgeRuntime
import com.meshcore.voice.service.BridgeService
import com.meshcore.voice.service.mcvLog
import com.meshcore.voice.store.AppStore
import org.json.JSONObject
import java.io.File

/**
 * Debug-build hooks for driving the app from adb:
 *   adb shell am broadcast -n com.meshcore.voice/.debug.DebugReceiver -a com.meshcore.voice.debug.<ACTION> [--es key value]
 * Actions: PROVISION, BRIDGE (state on|off), GMAIL_MODE (mode), INJECT_MAIL (from, body), HEAR (demo only), DUMP_STATE, DUMP_LAST_VOICE.
 * This class does not exist in a release build.
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action?.removePrefix("com.meshcore.voice.debug.") ?: return
        try {
            when (action) {
                "PROVISION" -> provision(context)
                "BRIDGE" -> bridge(context, intent.getStringExtra("state") ?: "on")
                "GMAIL_MODE" -> gmailMode(intent.getStringExtra("mode") ?: "")
                "INJECT_MAIL" -> inject(intent)
                "DUMP_LAST_VOICE" -> {
                    val pending = goAsync()
                    val rt = BridgeHost.runtime
                    Thread {
                        try {
                            mcvLog("voice sample: ${rt?.gmail?.describeLatestVoiceMasked() ?: "bridge not running"}")
                        } catch (e: Exception) {
                            mcvLog("voice sample failed: ${e.javaClass.simpleName}: ${e.message}")
                        } finally {
                            pending.finish()
                        }
                    }.start()
                }
                "HEAR" -> {
                    // Demo build only: a message arrives on the simulated radio's channel.
                    val radio = DemoRadio.current ?: error("no demo radio")
                    radio.hear(intent.getIntExtra("slot", 1), intent.getStringExtra("text") ?: error("missing text"), System.currentTimeMillis() / 1000)
                }
                "DUMP_STATE" -> mcvLog(BridgeHost.runtime?.dumpState() ?: "state running=false")
                else -> mcvLog("debug: unknown action $action")
            }
        } catch (e: Exception) {
            mcvLog("debug $action failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun provision(context: Context) {
        val file = File(context.getExternalFilesDir(null), "provision.json")
        if (!file.exists()) {
            mcvLog("debug provision: no provision.json")
            return
        }
        val j = JSONObject(file.readText())
        file.delete() // holds secrets: one read only
        val store = BridgeHost.runtime?.store ?: AppStore.of(context)
        val contacts = j.optJSONArray("contacts")?.let { a ->
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Contact(
                    o.getString("name").lowercase(), o.getString("phone"),
                    ReplyAddress.parse(o.getString("address")) ?: error("bad reply address for ${o.getString("name")}"),
                )
            }
        } ?: emptyList()
        store.update {
            it.copy(
                channelName = j.optString("channelName", it.channelName),
                channelSecretHex = j.optString("channelSecretHex", it.channelSecretHex),
                contacts = contacts,
                gmailAccount = j.optString("gmailAccount", it.gmailAccount),
                heartbeatHours = j.optInt("heartbeatHours", it.heartbeatHours),
                smsPerContactPerHour = j.optInt("smsPerContactPerHour", it.smsPerContactPerHour),
                smsTotalPerHour = j.optInt("smsTotalPerHour", it.smsTotalPerHour),
            )
        }
        BridgeHost.runtime?.let { rt ->
            rt.contacts.names().forEach(rt.contacts::remove)
            contacts.forEach(rt.contacts::put)
            rt.applyConfig()
        }
        mcvLog("debug provision: ok contacts=${contacts.size}")
    }

    private fun bridge(context: Context, state: String) {
        if (state == "on") {
            context.startForegroundService(Intent(context, BridgeService::class.java))
        } else {
            context.startService(Intent(context, BridgeService::class.java).setAction(BridgeService.ACTION_STOP))
        }
    }

    private fun gmailMode(mode: String) {
        val rt: BridgeRuntime = BridgeHost.runtime ?: error("bridge not running")
        rt.gmail.mode = GmailFacade.Mode.valueOf(mode.uppercase())
        mcvLog("debug gmail mode=${rt.gmail.mode}")
    }

    private fun inject(intent: Intent) {
        val rt = BridgeHost.runtime ?: error("bridge not running")
        val from = intent.getStringExtra("from") ?: error("missing from")
        val body = intent.getStringExtra("body") ?: error("missing body")
        val id = rt.gmail.inject(if ('<' in from) from else "\"Test\" <$from>", body, System.currentTimeMillis())
        mcvLog("debug injected mail $id")
    }
}
