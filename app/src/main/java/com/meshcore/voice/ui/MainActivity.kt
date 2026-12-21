package com.meshcore.voice.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.meshcore.voice.gmail.GmailProfile
import com.meshcore.voice.gmail.GmailScopes
import com.meshcore.voice.BuildConfig
import com.meshcore.voice.service.BridgeHost
import com.meshcore.voice.service.BridgeService
import com.meshcore.voice.store.AppStore
import java.text.DateFormat
import java.util.Date

/** Status screen. Settings editing arrives in a later step. */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var signIn: Button
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        status = TextView(this).apply { textSize = 15f; typeface = android.graphics.Typeface.MONOSPACE }
        toggle = Button(this).apply { setOnClickListener { toggleBridge() } }
        signIn = Button(this).apply { setOnClickListener { onSignInButton() } }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(this@MainActivity).apply { text = "MeshCore Voice"; textSize = 24f })
            addView(toggle)
            addView(signIn)
            addView(Button(this@MainActivity).apply { text = "Settings"; setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) } })
            addView(status)
        }
        setContentView(root)
        root.fitSystemBars()
        // Debug builds: `adb shell am start -n com.meshcore.voice/.ui.MainActivity --ez autostart true`
        if (BuildConfig.DEBUG && intent.getBooleanExtra("autostart", false)) {
            startForegroundService(Intent(this, BridgeService::class.java))
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() { super.onResume(); handler.post(refresh) }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }

    // ---- Gmail sign-in ----

    private fun store() = BridgeHost.runtime?.store ?: AppStore.of(this)

    private fun onSignInButton() {
        if (store().get().gmailAccount.isNotEmpty()) {
            Identity.getAuthorizationClient(this)
                .revokeAccess(com.google.android.gms.auth.api.identity.RevokeAccessRequest.builder()
                    .setAccount(android.accounts.Account(store().get().gmailAccount, "com.google"))
                    .setScopes(GmailScopes.request().requestedScopes)
                    .build())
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

    private fun render() {
        val rt = BridgeHost.runtime
        val s = rt?.store?.get() ?: AppStore.of(this).get()
        signIn.text = if (s.gmailAccount.isNotEmpty()) "Sign out (${s.gmailAccount})" else "Sign in with Google"
        toggle.text = if (rt?.running == true) "Turn bridge off" else "Turn bridge on"
        val link = rt?.link?.state
        fun time(ms: Long?) = ms?.let { DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(it)) } ?: "never"
        status.text = buildString {
            appendLine()
            appendLine("Bridge:   ${if (rt?.running == true) "on" else "off"}")
            appendLine("USB:      ${if (link?.usbConnected == true) "connected ${link.radioName ?: ""}" else "not connected"}")
            appendLine("Preset:   ${when (link?.phase?.name) { "PRESET_MISMATCH" -> "MISMATCH ${link.detail}"; null -> "-"; else -> if (link.ready) "match" else "-" }}")
            appendLine("Channel:  ${if (s.channelName.isNotEmpty()) "configured (${s.channelName})" else "not configured"}")
            appendLine("Gmail:    ${if (s.gmailAccount.isNotEmpty()) s.gmailAccount else "signed out"}")
            appendLine("Contacts: ${s.contacts.size}")
            if (BuildConfig.DEBUG) appendLine("Gmail mode (debug): ${rt?.gmail?.mode ?: "-"}")
            appendLine("Last inbound post:   ${time(rt?.bridge?.lastInboundPostMs)}")
            appendLine("Last outbound accept: ${time(rt?.bridge?.lastOutboundAcceptMs)}")
            appendLine()
            appendLine("Status: ${rt?.notificationText() ?: "not running"}")
            appendLine()
            appendLine("Sending and receiving both need \"Forward messages to email\" turned on in Google Voice.")
        }
    }

    companion object {
        private const val REQ_AUTH = 4242
    }
}
