package com.meshcore.voice.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.divider.MaterialDivider
import com.meshcore.voice.BuildConfig
import com.meshcore.voice.R
import com.meshcore.voice.gmail.GmailProfile
import com.meshcore.voice.gmail.GmailScopes
import com.meshcore.voice.mesh.LinkPhase
import com.meshcore.voice.service.BridgeHost
import com.meshcore.voice.service.BridgeService
import com.meshcore.voice.store.AppStore

/** The status screen: one clear headline, the main action, and what each part is doing. */
class MainActivity : AppCompatActivity() {
    private enum class Tone { OK, WARN, ERROR, IDLE }

    private class Row(val root: View) {
        val dot: View = root.findViewById(R.id.rowDot)
        val label: TextView = root.findViewById(R.id.rowLabel)
        val value: TextView = root.findViewById(R.id.rowValue)
        val action: MaterialButton = root.findViewById(R.id.rowAction)
    }

    private lateinit var heroCard: MaterialCardView
    private lateinit var heroDot: View
    private lateinit var heroTitle: TextView
    private lateinit var heroSubtitle: TextView
    private lateinit var turnOn: MaterialButton
    private lateinit var turnOff: MaterialButton
    private lateinit var radioRow: Row
    private lateinit var presetRow: Row
    private lateinit var channelRow: Row
    private lateinit var gmailRow: Row
    private lateinit var contactsRow: Row
    private lateinit var inboundRow: Row
    private lateinit var outboundRow: Row
    private lateinit var queueRow: Row
    private lateinit var debugCaption: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).fitSystemBars()
        applySystemBarAppearance()

        heroCard = findViewById(R.id.heroCard)
        heroDot = findViewById(R.id.heroDot)
        heroTitle = findViewById(R.id.heroTitle)
        heroSubtitle = findViewById(R.id.heroSubtitle)
        turnOn = findViewById(R.id.turnOn)
        turnOff = findViewById(R.id.turnOff)
        debugCaption = findViewById(R.id.debugCaption)

        val connections = findViewById<LinearLayout>(R.id.connections)
        radioRow = addRow(connections, "Radio", divider = false)
        presetRow = addRow(connections, "Radio settings")
        channelRow = addRow(connections, "Channel")
        gmailRow = addRow(connections, "Gmail")
        contactsRow = addRow(connections, "Contacts")
        val activity = findViewById<LinearLayout>(R.id.activity)
        inboundRow = addRow(activity, "Last text received", divider = false)
        outboundRow = addRow(activity, "Last text sent")
        queueRow = addRow(activity, "Waiting to send")
        listOf(inboundRow, outboundRow, queueRow).forEach { it.dot.visibility = View.INVISIBLE } // keeps the text aligned with the rows above

        turnOn.setOnClickListener { toggleBridge() }
        turnOff.setOnClickListener { toggleBridge() }
        gmailRow.action.setOnClickListener { onSignInButton() }
        findViewById<MaterialButton>(R.id.openSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Debug builds: `adb shell am start -n com.meshcore.voice/.ui.MainActivity --ez autostart true`
        if (BuildConfig.DEBUG && intent.getBooleanExtra("autostart", false)) {
            startForegroundService(Intent(this, BridgeService::class.java))
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun color(@ColorRes id: Int) = ContextCompat.getColor(this, id)

    private fun addRow(parent: LinearLayout, label: String, divider: Boolean = true): Row {
        if (divider) {
            parent.addView(MaterialDivider(this).apply {
                dividerInsetStart = dp(46)
                dividerInsetEnd = dp(16)
                dividerColor = color(R.color.divider)
            })
        }
        val view = layoutInflater.inflate(R.layout.row_status, parent, false)
        parent.addView(view)
        return Row(view).also { it.label.text = label }
    }

    // ---- Gmail sign-in ----

    private fun store() = BridgeHost.runtime?.store ?: AppStore.of(this)

    private fun onSignInButton() {
        if (store().get().gmailAccount.isNotEmpty()) {
            Identity.getAuthorizationClient(this)
                .revokeAccess(
                    com.google.android.gms.auth.api.identity.RevokeAccessRequest.builder()
                        .setAccount(android.accounts.Account(store().get().gmailAccount, "com.google"))
                        .setScopes(GmailScopes.request().requestedScopes)
                        .build(),
                )
            BridgeHost.runtime?.onSignedOut() ?: store().update { it.copy(gmailAccount = "", bridgeOn = false) }
            startService(Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_STOP))
            return
        }
        Identity.getAuthorizationClient(this).authorize(GmailScopes.request())
            .addOnSuccessListener { r ->
                if (r.hasResolution()) {
                    startIntentSenderForResult(r.pendingIntent!!.intentSender, REQ_AUTH, null, 0, 0, 0)
                } else {
                    finishSignIn(r)
                }
            }
            .addOnFailureListener { Toast.makeText(this, "Sign-in failed: ${it.message}", Toast.LENGTH_LONG).show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_AUTH) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Sign-in cancelled", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            finishSignIn(Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data))
        } catch (e: Exception) {
            Toast.makeText(this, "Sign-in failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun finishSignIn(r: AuthorizationResult) {
        val token = r.accessToken
        if (token.isNullOrEmpty()) {
            Toast.makeText(this, "Signed in, but Google gave no access token", Toast.LENGTH_LONG).show()
            return
        }
        // The authorization result carries no email unless the app asks for the "email" scope.
        // Gmail's own profile call tells us, and needs only the scopes we already hold.
        Thread {
            try {
                val email = GmailProfile.emailFor(token)
                runOnUiThread {
                    val rt = BridgeHost.runtime
                    if (rt != null) rt.onSignedIn(email) else store().update { it.copy(gmailAccount = email) }
                    Toast.makeText(this, "Signed in as $email", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Could not read the Gmail profile: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun toggleBridge() {
        val rt = BridgeHost.runtime
        if (rt != null && rt.running) {
            startService(Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_STOP))
        } else {
            askBatteryExemption()
            startForegroundService(Intent(this, BridgeService::class.java))
        }
    }

    private fun askBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    // ---- Drawing ----

    private fun mainColor(t: Tone) = when (t) {
        Tone.OK -> color(R.color.status_ok)
        Tone.WARN -> color(R.color.status_warn)
        Tone.ERROR -> color(R.color.error)
        Tone.IDLE -> color(R.color.status_idle)
    }

    private fun setDot(view: View, tone: Tone) {
        view.background.mutate().setTint(mainColor(tone))
    }

    private fun time(ms: Long?): String = when {
        ms == null -> "Never"
        DateUtils.isToday(ms) -> DateUtils.formatDateTime(this, ms, DateUtils.FORMAT_SHOW_TIME)
        else -> DateUtils.formatDateTime(this, ms, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL)
    }

    private fun render() {
        val rt = BridgeHost.runtime
        val s = rt?.store?.get() ?: AppStore.of(this).get()
        val running = rt?.running == true
        val link = rt?.link?.state
        val phase = link?.phase
        val gmailAccount = s.gmailAccount
        val gmailSignedOut = gmailAccount.isEmpty() || rt?.bridge?.gmailSignedOut == true

        // ---- hero
        val tone: Tone
        val title: String
        val subtitle: String
        when {
            !running -> {
                tone = Tone.IDLE
                title = "Bridge is off"
                subtitle = if (gmailAccount.isEmpty()) "Sign in with Google below, then turn the bridge on."
                else "Turn it on to start relaying messages between the radio and SMS."
            }
            phase == LinkPhase.PRESET_MISMATCH -> {
                tone = Tone.ERROR; title = "Radio settings are wrong"; subtitle = link?.detail ?: "The radio is not on the expected preset."
            }
            gmailSignedOut -> {
                tone = Tone.ERROR; title = "Gmail sign-in needed"; subtitle = "Sign in again so texts can be sent and received."
            }
            phase == LinkPhase.READY -> {
                tone = Tone.OK; title = "Bridge running"; subtitle = "Radio connected and listening. Gmail is signed in."
            }
            phase == LinkPhase.NO_RADIO -> {
                tone = Tone.WARN; title = "USB unplugged"; subtitle = "Plug the radio into the phone. The bridge reconnects by itself."
            }
            phase == LinkPhase.CHANNEL_NOT_CONFIGURED -> {
                tone = Tone.WARN; title = "Channel not set up"; subtitle = "Open Settings and enter the channel name and secret."
            }
            phase == LinkPhase.NO_CHANNEL_SLOT -> {
                tone = Tone.WARN; title = "No free channel slot"; subtitle = "Every channel slot on the radio is in use."
            }
            phase == LinkPhase.ERROR -> {
                tone = Tone.ERROR; title = "Radio error"; subtitle = link?.detail ?: "The radio did not answer. Retrying."
            }
            else -> {
                tone = Tone.WARN; title = "Connecting to the radio"; subtitle = "One moment."
            }
        }
        val bg: Int
        val fg: Int
        when (tone) {
            Tone.OK -> { bg = color(R.color.status_ok_container); fg = color(R.color.on_status_ok_container) }
            Tone.WARN -> { bg = color(R.color.status_warn_container); fg = color(R.color.on_status_warn_container) }
            Tone.ERROR -> { bg = color(R.color.error_container); fg = color(R.color.on_error_container) }
            Tone.IDLE -> { bg = color(R.color.surface_container_high); fg = color(R.color.on_surface) }
        }
        heroCard.setCardBackgroundColor(bg)
        heroTitle.setTextColor(fg)
        heroSubtitle.setTextColor(fg)
        heroTitle.text = title
        heroSubtitle.text = subtitle
        setDot(heroDot, tone)
        turnOn.visibility = if (running) View.GONE else View.VISIBLE
        turnOff.visibility = if (running) View.VISIBLE else View.GONE

        // ---- connections
        val connected = link?.usbConnected == true
        radioRow.value.text = if (connected) listOfNotNull(link?.radioName, link?.firmware).joinToString(" · ").ifEmpty { "Connected" } else "Not connected"
        setDot(radioRow.dot, if (phase == LinkPhase.READY) Tone.OK else if (running) Tone.WARN else Tone.IDLE)

        when {
            phase == LinkPhase.PRESET_MISMATCH -> { presetRow.value.text = "Wrong: ${link?.detail}"; setDot(presetRow.dot, Tone.ERROR) }
            phase == LinkPhase.READY -> { presetRow.value.text = "Matches the mesh preset"; setDot(presetRow.dot, Tone.OK) }
            else -> { presetRow.value.text = "Not checked yet"; setDot(presetRow.dot, Tone.IDLE) }
        }

        if (s.channelName.isNotEmpty()) {
            channelRow.value.text = s.channelName
            setDot(channelRow.dot, if (phase == LinkPhase.READY) Tone.OK else Tone.IDLE)
        } else {
            channelRow.value.text = "Not set up"
            setDot(channelRow.dot, Tone.WARN)
        }

        if (gmailAccount.isEmpty()) {
            gmailRow.value.text = "Signed out"
            setDot(gmailRow.dot, Tone.WARN)
            gmailRow.action.text = "Sign in"
        } else {
            gmailRow.value.text = gmailAccount
            setDot(gmailRow.dot, if (gmailSignedOut) Tone.ERROR else Tone.OK)
            gmailRow.action.text = "Sign out"
        }
        gmailRow.action.visibility = View.VISIBLE

        contactsRow.value.text = when (s.contacts.size) { 0 -> "None yet"; 1 -> "1 contact"; else -> "${s.contacts.size} contacts" }
        setDot(contactsRow.dot, if (s.contacts.isEmpty()) Tone.WARN else Tone.OK)

        // ---- activity
        inboundRow.value.text = time(rt?.bridge?.lastInboundPostMs ?: s.lastInboundPostMs)
        outboundRow.value.text = time(rt?.bridge?.lastOutboundAcceptMs ?: s.lastOutboundAcceptMs)
        val queued = rt?.bridge?.queueDepth ?: 0
        queueRow.value.text = if (queued == 0) "Nothing queued" else "$queued text${if (queued == 1) "" else "s"}, retrying"

        if (BuildConfig.DEBUG) {
            debugCaption.visibility = View.VISIBLE
            debugCaption.text = "Debug build · Gmail mode ${rt?.gmail?.mode ?: "-"}"
        }
    }

    companion object {
        private const val REQ_AUTH = 4242
    }
}
