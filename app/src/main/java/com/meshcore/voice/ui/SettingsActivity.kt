package com.meshcore.voice.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.meshcore.voice.bridge.Contact
import com.meshcore.voice.bridge.ContactNames
import com.meshcore.voice.gmail.GmailRestClient
import com.meshcore.voice.gmail.PlayAuthTokenSource
import com.meshcore.voice.gmail.ReplyAddress
import com.meshcore.voice.service.BridgeHost
import com.meshcore.voice.store.AppStore

/**
 * Edits the channel, the heartbeat, the text limits and the contacts. Nothing is applied until Save, so
 * a half-finished edit never reaches the radio or the contact table.
 */
class SettingsActivity : Activity() {
    private val store get() = BridgeHost.runtime?.store ?: AppStore.of(this)

    private lateinit var channelName: EditText
    private lateinit var channelSecret: EditText
    private lateinit var perContact: EditText
    private lateinit var total: EditText
    private lateinit var heartbeat: EditText
    private lateinit var contactsBox: LinearLayout
    private var draftContacts = mutableListOf<Contact>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = store.get()
        draftContacts = s.contacts.toMutableList()
        val pad = dp(16)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        fun label(t: String) = TextView(this).apply { text = t; textSize = 16f; setPadding(0, dp(14), 0, dp(2)) }
        fun hint(t: String) = TextView(this).apply { text = t; textSize = 12f }

        col.addView(TextView(this).apply { text = "Settings"; textSize = 24f })

        col.addView(label("Private channel name"))
        channelName = EditText(this).apply { setText(s.channelName); setSingleLine() }
        col.addView(channelName)

        col.addView(label("Channel secret (32 hex characters)"))
        channelSecret = EditText(this).apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            this.hint = if (s.channelSecretHex.isEmpty()) "not set" else "saved. Leave blank to keep it"
        }
        col.addView(channelSecret)
        col.addView(hint("Same secret as the field companions. Stored encrypted on this phone only."))

        col.addView(label("Heartbeat every N hours (0 = off)"))
        heartbeat = EditText(this).apply { setText(s.heartbeatHours.toString()); inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine() }
        col.addView(heartbeat)

        col.addView(label("Text limits (per rolling hour)"))
        perContact = EditText(this).apply { setText(s.smsPerContactPerHour.toString()); inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(); this.hint = "per contact" }
        total = EditText(this).apply { setText(s.smsTotalPerHour.toString()); inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(); this.hint = "all contacts together" }
        col.addView(TextView(this).apply { text = "Per contact"; textSize = 12f })
        col.addView(perContact)
        col.addView(TextView(this).apply { text = "All contacts together"; textSize = 12f })
        col.addView(total)
        col.addView(hint("Over the limit the bridge answers \"limit\" and sends nothing. Google publishes no cap for Voice texts, but it blocks bursts and may suspend a number that looks like spam. Gmail itself allows about 2,000 messages a day on Workspace."))

        col.addView(label("Contacts"))
        contactsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(contactsBox)
        col.addView(Button(this).apply { text = "Add contact"; setOnClickListener { editContact(null) } })
        col.addView(hint("A contact's reply address comes from a text Gmail already received from them (see README)."))

        // The Save button sits below the scrolling area, so it stays visible however many contacts there are.
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(this@SettingsActivity).apply { addView(col) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(Button(this@SettingsActivity).apply {
                text = "Save"
                setOnClickListener { save() }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(pad, dp(4), pad, dp(8)) })
        }
        setContentView(root)
        root.fitSystemBars()
        renderContacts()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun renderContacts() {
        contactsBox.removeAllViews()
        if (draftContacts.isEmpty()) contactsBox.addView(TextView(this).apply { text = "(none)" })
        for (c in draftContacts) {
            contactsBox.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(TextView(this@SettingsActivity).apply {
                    text = "${c.name}  …${c.phone.takeLast(4)}"
                    textSize = 16f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(Button(this@SettingsActivity).apply { text = "Edit"; setOnClickListener { editContact(c) } })
                addView(Button(this@SettingsActivity).apply { text = "Delete"; setOnClickListener { confirmDelete(c) } })
            })
        }
    }

    private fun confirmDelete(c: Contact) {
        AlertDialog.Builder(this)
            .setMessage("Delete ${c.name}? This stops texts in both directions for them once you Save.")
            .setPositiveButton("Delete") { _, _ -> draftContacts.remove(c); renderContacts() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun editContact(existing: Contact?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val name = EditText(this).apply { hint = "name (letters, digits, hyphens)"; setText(existing?.name ?: ""); setSingleLine() }
        val addr = EditText(this).apply {
            hint = if (existing == null) "reply address, pasted" else "new reply address (blank keeps the saved one)"
            setSingleLine()
        }
        var picked: ReplyAddress? = null
        val pickedLabel = TextView(this).apply { textSize = 13f }
        val pick = Button(this).apply { text = "Choose from recent texts" }
        pick.setOnClickListener {
            val email = store.get().gmailAccount
            if (email.isEmpty()) return@setOnClickListener toast("sign in with Google first")
            pick.isEnabled = false
            pick.text = "Reading recent texts…"
            Thread {
                val result = runCatching {
                    GmailRestClient(PlayAuthTokenSource(applicationContext, email), email, { false }, { false }).recentVoiceSenders()
                }
                runOnUiThread {
                    pick.isEnabled = true
                    pick.text = "Choose from recent texts"
                    result.onFailure { toast("could not read Gmail: ${it.message}") }
                    result.onSuccess { senders ->
                        if (senders.isEmpty()) return@onSuccess toast("no texts from another phone in the last 2 weeks. Text the Voice number from their phone first")
                        val labels = senders.map { "${it.displayName.ifEmpty { "(no name)" }}  …${it.address.theirNumber.takeLast(4)}" }.toTypedArray()
                        AlertDialog.Builder(this)
                            .setTitle("Who is this?")
                            .setItems(labels) { _, i ->
                                picked = senders[i].address
                                pickedLabel.text = "Using ${labels[i]}"
                                addr.setText("")
                                addr.isEnabled = false
                            }
                            .show()
                    }
                }
            }.start()
        }
        box.addView(name)
        box.addView(pick)
        box.addView(pickedLabel)
        box.addView(addr)
        box.addView(TextView(this).apply {
            text = "The address looks like number.number.token@txt.voice.google.com. It is a secret. It is never shown again."
            textSize = 12f
        })
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add contact" else "Edit ${existing.name}")
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val n = ContactNames.normalize(name.text.toString())
                ContactNames.validate(n)?.let { return@setPositiveButton toast(it) }
                if (draftContacts.any { it.name == n && it !== existing }) return@setPositiveButton toast("there is already a contact named $n")
                val text = addr.text.toString().trim()
                val parsed: ReplyAddress? = when {
                    picked != null -> picked
                    text.isEmpty() && existing != null -> existing.replyAddress
                    else -> ReplyAddress.parseFromHeader(text)
                }
                if (parsed == null) return@setPositiveButton toast("that is not a Google Voice text address")
                if (parsed.voiceNumber == parsed.theirNumber) {
                    return@setPositiveButton toast("this address texts the Voice number itself. Use one from a different phone")
                }
                if (draftContacts.any { it.name != n && ReplyAddress.samePhone(it.phone, parsed.theirNumber) && it !== existing }) {
                    return@setPositiveButton toast("another contact already has that phone number")
                }
                val row = Contact(n, parsed.theirNumber, parsed, existing?.lastVerifiedAt)
                val at = draftContacts.indexOfFirst { it === existing }
                if (at >= 0) draftContacts[at] = row else draftContacts += row
                renderContacts()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private fun save() {
        val old = store.get()
        val name = channelName.text.toString().trim()
        val secretText = channelSecret.text.toString().trim().lowercase()
        val secret = secretText.ifEmpty { old.channelSecretHex }
        if (name.isNotEmpty() || secret.isNotEmpty()) {
            if (name.isEmpty()) return toast("enter the channel name")
            if (name.toByteArray().size > 32) return toast("channel name is over 32 bytes")
            if (!Regex("[0-9a-f]{32}").matches(secret)) return toast("the secret must be exactly 32 hex characters")
            if (secret == "0".repeat(32)) return toast("an all-zero secret is not private")
        }
        val per = perContact.text.toString().toIntOrNull()
        val tot = total.text.toString().toIntOrNull()
        if (per == null || per < 1 || per > 500) return toast("per-contact limit must be 1 to 500")
        if (tot == null || tot < 1 || tot > 1000) return toast("total limit must be 1 to 1000")
        val hours = heartbeat.text.toString().toIntOrNull()
        if (hours == null || hours < 0 || hours > 168) return toast("heartbeat must be 0 to 168 hours")

        val channelChanged = name != old.channelName || secret != old.channelSecretHex
        store.update {
            it.copy(
                channelName = name, channelSecretHex = secret, heartbeatHours = hours, contacts = draftContacts.toList(),
                smsPerContactPerHour = per, smsTotalPerHour = tot,
            )
        }
        BridgeHost.runtime?.let { rt ->
            rt.applyContacts(draftContacts)
            rt.applyConfig()
            if (channelChanged) rt.restartLink()
        }
        toast("Saved")
        finish()
    }

}
