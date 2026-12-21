package com.meshcore.voice.store

import android.content.Context
import com.meshcore.voice.bridge.Contact
import com.meshcore.voice.bridge.InboxEntry
import com.meshcore.voice.gmail.ReplyAddress
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Everything the bridge remembers, in one encrypted file on the phone: the channel secret, the
 * contacts with their reply tokens, the inbox, and the Gmail message ids already
 * handled. Nothing here is written to logs, backups, or this repo.
 */
class AppStore private constructor(context: Context) {
    data class State(
        val channelName: String = "",
        val channelSecretHex: String = "",
        val contacts: List<Contact> = emptyList(),
        val inbox: List<InboxEntry> = emptyList(),
        val processedIds: List<String> = emptyList(),
        val bounceIds: List<String> = emptyList(),
        val heartbeatHours: Int = 6,
        val smsPerContactPerHour: Int = com.meshcore.voice.bridge.Limits.SMS_LIMIT_PER_CONTACT_PER_HOUR,
        val smsTotalPerHour: Int = com.meshcore.voice.bridge.Limits.SMS_LIMIT_TOTAL_PER_HOUR,
        val bridgeOn: Boolean = false,
        val gmailAccount: String = "",
        val lastInboundPostMs: Long? = null,
        val lastOutboundAcceptMs: Long? = null,
    )

    private val file = File(context.filesDir, "store.bin")
    private val lock = Any()
    private var state: State = read()

    fun get(): State = synchronized(lock) { state }

    fun update(change: (State) -> State) {
        synchronized(lock) {
            state = change(state)
            write(state)
        }
    }

    private fun read(): State {
        if (!file.exists()) return State()
        return try {
            fromJson(JSONObject(String(SecretBox.decrypt(file.readBytes()), Charsets.UTF_8)))
        } catch (e: Exception) {
            State() // unreadable (key lost): start clean rather than crash
        }
    }

    private fun write(s: State) {
        val tmp = File(file.parentFile, "store.bin.tmp")
        tmp.writeBytes(SecretBox.encrypt(toJson(s).toString().toByteArray(Charsets.UTF_8)))
        if (!tmp.renameTo(file)) {
            file.delete()
            check(tmp.renameTo(file)) { "could not save the store" }
        }
    }

    private fun toJson(s: State) = JSONObject().apply {
        put("channelName", s.channelName)
        put("channelSecretHex", s.channelSecretHex)
        put("contacts", JSONArray().also { a ->
            s.contacts.forEach {
                a.put(JSONObject().put("name", it.name).put("phone", it.phone)
                    .put("address", it.replyAddress.full).put("verified", it.lastVerifiedAt ?: JSONObject.NULL))
            }
        })
        put("inbox", JSONArray().also { a ->
            s.inbox.forEach { a.put(JSONObject().put("c", it.contact).put("b", it.body).put("t", it.atMs)) }
        })
        put("processedIds", JSONArray(s.processedIds))
        put("bounceIds", JSONArray(s.bounceIds))
        put("heartbeatHours", s.heartbeatHours)
        put("smsPerContactPerHour", s.smsPerContactPerHour)
        put("smsTotalPerHour", s.smsTotalPerHour)
        put("bridgeOn", s.bridgeOn)
        put("gmailAccount", s.gmailAccount)
        put("lastInboundPostMs", s.lastInboundPostMs ?: JSONObject.NULL)
        put("lastOutboundAcceptMs", s.lastOutboundAcceptMs ?: JSONObject.NULL)
    }

    private fun fromJson(j: JSONObject): State {
        fun strings(name: String) = j.optJSONArray(name)?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
        val contacts = j.optJSONArray("contacts")?.let { a ->
            (0 until a.length()).mapNotNull {
                val o = a.getJSONObject(it)
                val addr = ReplyAddress.parse(o.getString("address")) ?: return@mapNotNull null
                Contact(o.getString("name"), o.getString("phone"), addr, if (o.isNull("verified")) null else o.getLong("verified"))
            }
        } ?: emptyList()
        val inbox = j.optJSONArray("inbox")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it).let { o -> InboxEntry(o.getString("c"), o.getString("b"), o.getLong("t")) } }
        } ?: emptyList()
        return State(
            channelName = j.optString("channelName"),
            channelSecretHex = j.optString("channelSecretHex"),
            contacts = contacts,
            inbox = inbox,
            processedIds = strings("processedIds"),
            bounceIds = strings("bounceIds"),
            heartbeatHours = j.optInt("heartbeatHours", 6),
            smsPerContactPerHour = j.optInt("smsPerContactPerHour", com.meshcore.voice.bridge.Limits.SMS_LIMIT_PER_CONTACT_PER_HOUR),
            smsTotalPerHour = j.optInt("smsTotalPerHour", com.meshcore.voice.bridge.Limits.SMS_LIMIT_TOTAL_PER_HOUR),
            bridgeOn = j.optBoolean("bridgeOn", false),
            gmailAccount = j.optString("gmailAccount"),
            lastInboundPostMs = if (j.isNull("lastInboundPostMs")) null else j.optLong("lastInboundPostMs"),
            lastOutboundAcceptMs = if (j.isNull("lastOutboundAcceptMs")) null else j.optLong("lastOutboundAcceptMs"),
        )
    }

    companion object {
        @Volatile private var instance: AppStore? = null

        /** One store per process: two copies would overwrite each other's saves. */
        fun of(context: Context): AppStore =
            instance ?: synchronized(this) { instance ?: AppStore(context.applicationContext).also { instance = it } }

        fun hexToBytes(hex: String): ByteArray {
            require(hex.length % 2 == 0) { "odd hex length" }
            return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }
}
