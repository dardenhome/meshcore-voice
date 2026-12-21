package com.meshcore.voice.ui

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.meshcore.voice.R
import com.meshcore.voice.bridge.Contact
import com.meshcore.voice.bridge.ContactNames
import com.meshcore.voice.gmail.GmailRestClient
import com.meshcore.voice.gmail.PlayAuthTokenSource
import com.meshcore.voice.gmail.ReplyAddress
import com.meshcore.voice.service.BridgeHost
import com.meshcore.voice.store.AppStore

/**
 * Unsaved contact edits. A ViewModel lives in memory only, so it survives the restart a theme change
 * causes without writing reply addresses into saved state.
 */
class SettingsDraft : ViewModel() {
    var contacts: MutableList<Contact>? = null
}

/**
 * Edits the channel, the text limits, the heartbeat, the contacts, and the look of the app. Nothing is
 * applied until Save, so a half-finished edit never reaches the radio or the contact table.
 */
class SettingsActivity : AppCompatActivity() {
    private val store get() = BridgeHost.runtime?.store ?: AppStore.of(this)

    private lateinit var channelNameLayout: TextInputLayout
    private lateinit var channelSecretLayout: TextInputLayout
    private lateinit var perContactLayout: TextInputLayout
    private lateinit var totalLayout: TextInputLayout
    private lateinit var heartbeatLayout: TextInputLayout
    private lateinit var channelName: TextInputEditText
    private lateinit var channelSecret: TextInputEditText
    private lateinit var perContact: TextInputEditText
    private lateinit var total: TextInputEditText
    private lateinit var heartbeat: TextInputEditText
    private lateinit var contactsBox: LinearLayout
    private lateinit var themeToggle: MaterialButtonToggleGroup
    private lateinit var saveButton: MaterialButton
    private var draftContacts = mutableListOf<Contact>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<View>(R.id.root).fitSystemBars()
        applySystemBarAppearance()
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }

        channelNameLayout = findViewById(R.id.channelNameLayout)
        channelSecretLayout = findViewById(R.id.channelSecretLayout)
        perContactLayout = findViewById(R.id.perContactLayout)
        totalLayout = findViewById(R.id.totalLayout)
        heartbeatLayout = findViewById(R.id.heartbeatLayout)
        channelName = findViewById(R.id.channelName)
        channelSecret = findViewById(R.id.channelSecret)
        perContact = findViewById(R.id.perContact)
        total = findViewById(R.id.total)
        heartbeat = findViewById(R.id.heartbeat)
        contactsBox = findViewById(R.id.contactsBox)
        themeToggle = findViewById(R.id.themeToggle)
        saveButton = findViewById(R.id.saveButton)

        val s = store.get()
        val draft = ViewModelProvider(this)[SettingsDraft::class.java]
        if (draft.contacts == null) draft.contacts = s.contacts.toMutableList()
        draftContacts = draft.contacts!!
        channelName.setText(s.channelName)
        channelSecretLayout.helperText = if (s.channelSecretHex.isEmpty()) getString(R.string.channel_secret_helper)
        else "A secret is saved. Leave this blank to keep it, or type a new 32-character one."
        perContact.setText(s.smsPerContactPerHour.toString())
        total.setText(s.smsTotalPerHour.toString())
        heartbeat.setText(s.heartbeatHours.toString())

        themeToggle.check(
            when (ThemePrefs.load(this)) {
                AppCompatDelegate.MODE_NIGHT_NO -> R.id.themeLight
                AppCompatDelegate.MODE_NIGHT_YES -> R.id.themeDark
                else -> R.id.themeSystem
            },
        )

        // Applied the moment it is chosen, so the screen answers the tap. It does not wait for Save.
        themeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = when (checkedId) {
                R.id.themeLight -> AppCompatDelegate.MODE_NIGHT_NO
                R.id.themeDark -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            if (mode != ThemePrefs.load(this)) {
                ThemePrefs.save(this, mode)
                AppCompatDelegate.setDefaultNightMode(mode) // restarts the screens in the new theme
            }
        }

        findViewById<MaterialButton>(R.id.addContact).setOnClickListener { editContact(null) }
        saveButton.setOnClickListener { save() }
        renderContacts()
    }

    private fun message(text: String) {
        Snackbar.make(findViewById(R.id.root), text, Snackbar.LENGTH_LONG).setAnchorView(saveButton).show()
    }

    private fun renderContacts() {
        contactsBox.removeAllViews()
        if (draftContacts.isEmpty()) {
            contactsBox.addView(
                TextView(this).apply {
                    text = "No contacts yet. Add the people the mesh may text."
                    textSize = 14f
                    setTextColor(com.google.android.material.color.MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
                    setPadding(dp(20), dp(20), dp(20), dp(12))
                },
            )
            return
        }
        for (c in draftContacts) {
            val row = layoutInflater.inflate(R.layout.item_contact, contactsBox, false)
            row.findViewById<TextView>(R.id.avatar).text = c.name.take(1).uppercase()
            row.findViewById<TextView>(R.id.contactName).text = c.name
            row.findViewById<TextView>(R.id.contactPhone).text = "…${c.phone.takeLast(4)}"
            row.findViewById<MaterialButton>(R.id.editContact).setOnClickListener { editContact(c) }
            row.findViewById<MaterialButton>(R.id.deleteContact).setOnClickListener { confirmDelete(c) }
            contactsBox.addView(row)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun confirmDelete(c: Contact) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete ${c.name}?")
            .setMessage("This stops texts in both directions for them once you Save.")
            .setPositiveButton("Delete") { _, _ -> draftContacts.remove(c); renderContacts() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun editContact(existing: Contact?) {
        val view = layoutInflater.inflate(R.layout.dialog_contact, null)
        val nameLayout = view.findViewById<TextInputLayout>(R.id.contactNameLayout)
        val nameInput = view.findViewById<TextInputEditText>(R.id.contactNameInput)
        val addrLayout = view.findViewById<TextInputLayout>(R.id.contactAddressLayout)
        val addrInput = view.findViewById<TextInputEditText>(R.id.contactAddressInput)
        val pick = view.findViewById<MaterialButton>(R.id.pickRecent)
        val pickedLabel = view.findViewById<TextView>(R.id.pickedLabel)
        nameInput.setText(existing?.name ?: "")
        if (existing != null) addrLayout.hint = "New reply address (blank keeps the saved one)"
        var picked: ReplyAddress? = null

        pick.setOnClickListener {
            val email = store.get().gmailAccount
            if (email.isEmpty()) return@setOnClickListener message("Sign in with Google first")
            pick.isEnabled = false
            pick.text = "Reading recent texts…"
            Thread {
                val result = runCatching {
                    GmailRestClient(PlayAuthTokenSource(applicationContext, email), email, { false }, { false }).recentVoiceSenders()
                }
                runOnUiThread {
                    pick.isEnabled = true
                    pick.text = getString(R.string.choose_recent)
                    result.onFailure { message("Could not read Gmail: ${it.message}") }
                    result.onSuccess { senders ->
                        if (senders.isEmpty()) {
                            return@onSuccess message("No texts from another phone in the last 2 weeks. Ask them to text the Voice number first")
                        }
                        val labels = senders.map { "${it.displayName.ifEmpty { "(no name)" }}  …${it.address.theirNumber.takeLast(4)}" }.toTypedArray()
                        MaterialAlertDialogBuilder(this)
                            .setTitle("Who is this?")
                            .setItems(labels) { _, i ->
                                picked = senders[i].address
                                pickedLabel.text = "Using ${labels[i]}"
                                pickedLabel.visibility = View.VISIBLE
                                addrInput.setText("")
                                addrLayout.isEnabled = false
                                addrLayout.error = null
                            }
                            .show()
                    }
                }
            }.start()
        }

        val dialog: AlertDialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "Add contact" else "Edit ${existing.name}")
            .setView(view)
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                nameLayout.error = null
                addrLayout.error = null
                val n = ContactNames.normalize(nameInput.text.toString())
                ContactNames.validate(n)?.let { nameLayout.error = it; return@setOnClickListener }
                if (draftContacts.any { it.name == n && it !== existing }) {
                    nameLayout.error = "There is already a contact named $n"
                    return@setOnClickListener
                }
                val text = addrInput.text.toString().trim()
                val parsed: ReplyAddress? = when {
                    picked != null -> picked
                    text.isEmpty() && existing != null -> existing.replyAddress
                    else -> ReplyAddress.parseFromHeader(text)
                }
                if (parsed == null) {
                    if (text.isEmpty()) message("Choose them from recent texts, or paste a reply address")
                    else addrLayout.error = "That is not a Google Voice text address"
                    return@setOnClickListener
                }
                if (parsed.voiceNumber == parsed.theirNumber) {
                    message("That address texts the Voice number itself. Use one from a different phone")
                    return@setOnClickListener
                }
                if (draftContacts.any { it.name != n && ReplyAddress.samePhone(it.phone, parsed.theirNumber) && it !== existing }) {
                    message("Another contact already has that phone number")
                    return@setOnClickListener
                }
                val row = Contact(n, parsed.theirNumber, parsed, existing?.lastVerifiedAt)
                val at = draftContacts.indexOfFirst { it === existing }
                if (at >= 0) draftContacts[at] = row else draftContacts += row
                renderContacts()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun fail(layout: TextInputLayout, text: String) {
        layout.error = text
        layout.editText?.requestFocus()
    }

    private fun save() {
        listOf(channelNameLayout, channelSecretLayout, perContactLayout, totalLayout, heartbeatLayout).forEach { it.error = null }
        val old = store.get()
        val name = channelName.text.toString().trim()
        val secretText = channelSecret.text.toString().trim().lowercase()
        val secret = secretText.ifEmpty { old.channelSecretHex }
        if (name.isNotEmpty() || secret.isNotEmpty()) {
            if (name.isEmpty()) return fail(channelNameLayout, "Enter the channel name")
            if (name.toByteArray().size > 32) return fail(channelNameLayout, "The name is over 32 bytes")
            if (!Regex("[0-9a-f]{32}").matches(secret)) return fail(channelSecretLayout, "The secret must be exactly 32 hex characters")
            if (secret == "0".repeat(32)) return fail(channelSecretLayout, "An all-zero secret is not private")
        }
        val per = perContact.text.toString().toIntOrNull()
        val tot = total.text.toString().toIntOrNull()
        if (per == null || per < 1 || per > 500) return fail(perContactLayout, "Enter 1 to 500")
        if (tot == null || tot < 1 || tot > 1000) return fail(totalLayout, "Enter 1 to 1000")
        val hours = heartbeat.text.toString().toIntOrNull()
        if (hours == null || hours < 0 || hours > 168) return fail(heartbeatLayout, "Enter 0 to 168")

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

        setResult(Activity.RESULT_OK)
        finish()
    }
}
