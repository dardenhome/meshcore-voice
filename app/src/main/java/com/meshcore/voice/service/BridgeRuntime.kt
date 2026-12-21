package com.meshcore.voice.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.meshcore.voice.bridge.Bridge
import com.meshcore.voice.bridge.ContactTable
import com.meshcore.voice.bridge.Inbox
import com.meshcore.voice.bridge.Limits
import com.meshcore.voice.bridge.MeshPosterHolder
import com.meshcore.voice.bridge.ProcessedIds
import com.meshcore.voice.bridge.SystemClock
import com.meshcore.voice.gmail.GmailFacade
import com.meshcore.voice.gmail.GmailPoller
import com.meshcore.voice.gmail.GmailRestClient
import com.meshcore.voice.gmail.PlayAuthTokenSource
import com.meshcore.voice.mesh.ChannelConfig
import com.meshcore.voice.mesh.LinkPhase
import com.meshcore.voice.mesh.RadioLink
import com.meshcore.voice.mesh.Transport
import com.meshcore.voice.store.AppStore
import com.meshcore.voice.usb.AndroidUsbTransport
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Log tag for everything the AI or the operator reads from logcat. Never log secrets. */
const val TAG = "MCV"

fun mcvLog(msg: String) {
    Log.i(TAG, msg)
}

/** The running bridge: rules, radio link, Gmail poller, and the clock that drives them. */
class BridgeRuntime(private val context: Context, val store: AppStore) {
    val gmail = GmailFacade()

    val contacts = ContactTable(store.get().contacts) { rows -> store.update { it.copy(contacts = rows) } }
    val inbox = Inbox(store.get().inbox) { rows -> store.update { it.copy(inbox = rows) } }
    private val processed = ProcessedIds(store.get().processedIds) { ids -> store.update { it.copy(processedIds = ids) } }
    private val bounceIds = ProcessedIds(store.get().bounceIds) { ids -> store.update { it.copy(bounceIds = ids) } }
    private val holder = MeshPosterHolder()

    private val rate = com.meshcore.voice.bridge.RateLimiter(store.get().smsPerContactPerHour, store.get().smsTotalPerHour)
    val bridge = Bridge(SystemClock, gmail, holder, contacts, inbox, processed, rate = rate, log = ::mcvLog)
    val poller = GmailPoller(gmail, bridge, SystemClock, bounceIds, ::mcvLog, verbose = com.meshcore.voice.BuildConfig.DEBUG)

    private val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
    @Volatile private var lastPermissionRequestMs = 0L

    val link = RadioLink(
        openTransport = ::openRadio,
        bridge = bridge,
        channel = {
            val s = store.get()
            if (s.channelName.isEmpty() || s.channelSecretHex.length != 32) null
            else ChannelConfig(s.channelName, AppStore.hexToBytes(s.channelSecretHex))
        },
        clock = SystemClock,
        log = ::mcvLog,
    )

    @Volatile var onStatusChange: () -> Unit = {}
    private var scheduler: ScheduledExecutorService? = null
    private var lastPollAt = 0L

    /** Builds the real Gmail client for the signed-in account, or none when signed out. */
    fun configureGmail() {
        val email = store.get().gmailAccount
        gmail.real = if (email.isEmpty()) null else GmailRestClient(
            tokens = PlayAuthTokenSource(context.applicationContext, email),
            fromEmail = email,
            isHandledVoice = { processed.contains(it) },
            isHandledBounce = { bounceIds.contains(it) },
            log = ::mcvLog,
        )
    }

    fun onSignedIn(email: String) {
        store.update { it.copy(gmailAccount = email) }
        configureGmail()
        bridge.onGmailSignedIn()
        mcvLog("gmail signed in")
    }

    /** Signing out stops the bridge. */
    fun onSignedOut() {
        store.update { it.copy(gmailAccount = "", bridgeOn = false) }
        gmail.real = null
        stop()
        mcvLog("gmail signed out by operator")
    }

    init {
        configureGmail()
        holder.target = link
        bridge.statusSource = { link.statusInfo(gmailSignedIn = !bridge.gmailSignedOut, lastPollMs = poller.lastSuccessMs) }
        link.onStateChange = { s ->
            mcvLog("link ${s.phase} ${s.detail ?: ""}")
            onStatusChange()
        }
        applyConfig()
    }

    /** Replaces the live contact table, as the operator saved it. */
    fun applyContacts(rows: List<com.meshcore.voice.bridge.Contact>) {
        contacts.names().forEach(contacts::remove)
        rows.forEach(contacts::put)
    }

    /** Reconnects to the radio so a changed channel is written. */
    fun restartLink() {
        if (running) {
            link.stop()
            link.start()
        }
    }

    /** Re-reads the heartbeat and rate limits from the store. Call after the operator saves settings. */
    fun applyConfig() {
        val s = store.get()
        rate.perContact = s.smsPerContactPerHour
        rate.total = s.smsTotalPerHour
        bridge.heartbeatMs = s.heartbeatHours * 3_600_000L
    }

    @Synchronized
    fun start() {
        if (scheduler != null) return
        link.start()
        scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mcv-tick").apply { isDaemon = true } }.also { ex ->
            ex.scheduleWithFixedDelay({
                try {
                    bridge.tick()
                    val now = System.currentTimeMillis()
                    if (now - lastPollAt >= Limits.POLL_INTERVAL_MS) {
                        lastPollAt = now
                        poller.pollOnce()
                        onStatusChange()
                    }
                } catch (e: Exception) {
                    mcvLog("tick error: ${e.javaClass.simpleName}: ${e.message}")
                }
            }, 1, 1, TimeUnit.SECONDS)
        }
        mcvLog("bridge started")
    }

    @Synchronized
    fun stop() {
        scheduler?.shutdownNow()
        scheduler = null
        link.stop()
        mcvLog("bridge stopped")
    }

    val running: Boolean get() = scheduler != null

    /** One line the notification shows. */
    fun notificationText(): String = when {
        bridge.gmailSignedOut -> "Gmail sign-in needed"
        else -> when (link.state.phase) {
            LinkPhase.READY -> "bridge running"
            LinkPhase.NO_RADIO -> "USB unplugged"
            LinkPhase.PRESET_MISMATCH -> "radio preset wrong"
            LinkPhase.CHANNEL_NOT_CONFIGURED -> "channel not set"
            LinkPhase.NO_CHANNEL_SLOT -> "no free channel slot"
            LinkPhase.CONNECTING -> "connecting to radio"
            LinkPhase.ERROR -> "radio error"
            LinkPhase.STOPPED -> "stopped"
        }
    }

    /** A single log line with the state the AI checks. Counts only; no names, numbers, or secrets. */
    fun dumpState(): String {
        val st = link.state
        return "state running=$running link=${st.phase} usb=${st.usbConnected} node=${st.radioName ?: "-"} " +
            "fw=${st.firmware ?: "-"} slot=${st.slot ?: "-"} gmail=${if (bridge.gmailSignedOut) "signedOut" else "ok"} " +
            "mode=${gmail.mode} limits=${rate.perContact}/${rate.total} contacts=${contacts.size} inbox=${inbox.size} queue=${bridge.queueDepth} " +
            "lastPollOk=${poller.lastSuccessMs != null} backoffMs=${poller.backoffRemainingMs()}"
    }

    // ---- USB ----

    private fun findRadio(): UsbDevice? =
        usb.deviceList.values.firstOrNull { UsbSerialProber.getDefaultProber().probeDevice(it) != null }

    private fun openRadio(): Transport? {
        RadioOverride.factory?.let { return it() }
        val device = findRadio() ?: return null
        if (!usb.hasPermission(device)) {
            val now = System.currentTimeMillis()
            if (now - lastPermissionRequestMs > 15_000) {
                lastPermissionRequestMs = now
                mcvLog("requesting USB permission")
                val flags = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags)
                usb.requestPermission(device, pi)
            }
            return null
        }
        return AndroidUsbTransport(context, device)
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.meshcore.voice.USB_PERMISSION"
    }
}

/** The single running [BridgeRuntime], for the service, the activity, and debug hooks. */
object BridgeHost {
    @Volatile var runtime: BridgeRuntime? = null
}
