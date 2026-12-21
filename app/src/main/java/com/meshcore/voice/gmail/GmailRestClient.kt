package com.meshcore.voice.gmail

import com.meshcore.voice.bridge.SendResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Gmail over its REST API. Only three calls: list, get, and send. Tokens come from [tokens].
 * [isHandled] says whether a message id was already processed, so only new mail is downloaded.
 */
class GmailRestClient(
    private val tokens: AuthTokenSource,
    private val fromEmail: String,
    private val isHandledVoice: (String) -> Boolean,
    private val isHandledBounce: (String) -> Boolean,
    private val log: (String) -> Unit = {},
) : RealGmail {

    override fun send(to: ReplyAddress, body: String): SendResult = try {
        val payload = JSONObject().put("raw", OutgoingMessage.gmailRaw(to, fromEmail, body)).toString()
        val r = call("POST", "$BASE/messages/send", payload)
        if (r.code in 200..299) SendResult.Accepted else SendResult.Failed("http ${r.code}")
    } catch (e: GmailAuthException) {
        SendResult.AuthExpired
    } catch (e: GmailRateLimitException) {
        SendResult.Failed("rate limited")
    } catch (e: Exception) {
        SendResult.Failed(e.javaClass.simpleName)
    }

    override fun fetchVoiceTexts(): List<RawVoiceMail> =
        list("from:${ReplyAddress.DOMAIN} newer_than:2d").filterNot { isHandledVoice(it) }.mapNotNull { id ->
            val m = get(id) ?: return@mapNotNull null
            val from = m.header("From") ?: return@mapNotNull null
            RawVoiceMail(id, from, m.plainText(), m.internalDate)
        }

    override fun fetchBounces(): List<RawBounce> =
        list("from:mailer-daemon \"${ReplyAddress.DOMAIN}\" newer_than:2d").filterNot { isHandledBounce(it) }.mapNotNull { id ->
            val m = get(id) ?: return@mapNotNull null
            RawBounce(id, m.plainText().ifEmpty { m.snippet }, m.internalDate)
        }

    /**
     * Debug aid: a masked description of the newest Voice text in the mailbox, to learn the format.
     * Digit runs of 5 or more are replaced and address local parts are hidden. Never used in normal operation.
     */
    fun describeLatestVoiceMasked(): String {
        val id = list("from:${ReplyAddress.DOMAIN}").firstOrNull() ?: return "no Voice mail found"
        val m = get(id) ?: return "message vanished"
        fun mask(x: String) = x.replace(Regex("[A-Za-z0-9._-]+@${Regex.escape(ReplyAddress.DOMAIN)}"), "<NUM.NUM.TOKEN>@${ReplyAddress.DOMAIN}")
            .replace(Regex("\\(?[0-9]{3}\\)?[ .-]?[0-9]{3}[ .-][0-9]{4}"), "#") // formatted phone numbers
            .replace(Regex("\\+?[0-9][0-9 .()-]{6,}[0-9]"), "#")                     // any other long digit run
            .replace(Regex("[0-9]{5,}"), "#")
        val addr = m.header("From")?.let { ReplyAddress.parseFromHeader(it) }
        val numbers = addr?.let { "voice=…${it.voiceNumber.takeLast(4)} their=…${it.theirNumber.takeLast(4)} same=${it.voiceNumber == it.theirNumber}" } ?: "address=unparsed"
        val kinds = m.parts.joinToString(",") { "${it.first}(${it.second.length})" }
        val body = mask(m.plainText()).replace("\r", "").replace("\n", "⏎")
        return "from=${mask(m.header("From") ?: "?")} | subject=${mask(m.header("Subject") ?: "?")} | " +
            "$numbers | headers=${m.headers.keys.sorted().joinToString(",")} | parts=$kinds | body=«$body»"
    }

    /** Someone who texted the Voice number recently, for the operator to pick as a contact. */
    class Sender(val displayName: String, val address: ReplyAddress)

    /**
     * Distinct people who texted the Voice number in the last two weeks, newest first. Only the From
     * header is downloaded. Texts from the Voice number to itself are left out: an address that
     * points back at the Voice number could never reach a different phone.
     */
    fun recentVoiceSenders(): List<Sender> {
        val out = LinkedHashMap<String, Sender>()
        for (id in list("from:${ReplyAddress.DOMAIN} newer_than:14d")) {
            val r = call("GET", "$BASE/messages/$id?format=metadata&metadataHeaders=From", null)
            if (r.code != 200) continue
            val from = parseMessage(r.body).header("From") ?: continue
            val addr = ReplyAddress.parseFromHeader(from) ?: continue
            if (addr.voiceNumber == addr.theirNumber) continue
            out.putIfAbsent(addr.theirNumber, Sender(ReplyAddress.displayName(from), addr))
        }
        return out.values.toList()
    }

    // ---- REST ----

    private fun list(query: String): List<String> {
        val r = call("GET", "$BASE/messages?maxResults=25&q=${URLEncoder.encode(query, "UTF-8")}", null)
        if (r.code != 200) throw IOException("list failed: http ${r.code}")
        val arr = JSONObject(r.body).optJSONArray("messages") ?: return emptyList()
        return List(arr.length()) { arr.getJSONObject(it).getString("id") }
    }

    private fun get(id: String): ParsedMessage? {
        val r = call("GET", "$BASE/messages/$id?format=full", null)
        if (r.code == 404) return null
        if (r.code != 200) throw IOException("get failed: http ${r.code}")
        return parseMessage(r.body)
    }

    private class Response(val code: Int, val body: String)

    private fun call(method: String, url: String, json: String?): Response {
        var token = tokens.accessToken()
        for (attempt in 0..1) {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.setRequestProperty("Authorization", "Bearer $token")
                c.setRequestProperty("Accept", "application/json")
                if (json != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    c.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                }
                val code = c.responseCode
                val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
                when {
                    code == 401 && attempt == 0 -> {
                        token = tokens.accessToken() // one retry with a fresh token
                        continue
                    }
                    code == 401 -> throw GmailAuthException("unauthorized")
                    code == 429 -> throw GmailRateLimitException("http 429", retryAfterMs(c))
                    code == 403 && isRateLimit(text) -> throw GmailRateLimitException("http 403 rate limit", retryAfterMs(c))
                    code == 403 -> throw IOException("forbidden: ${reason(text)}")
                    code >= 500 -> throw IOException("gmail server error $code")
                }
                return Response(code, text)
            } finally {
                c.disconnect()
            }
        }
        throw GmailAuthException("unauthorized")
    }

    private fun retryAfterMs(c: HttpURLConnection): Long? =
        c.getHeaderField("Retry-After")?.toLongOrNull()?.times(1000)

    private fun reason(body: String): String = runCatching {
        JSONObject(body).getJSONObject("error").getJSONArray("errors").getJSONObject(0).getString("reason")
    }.getOrDefault("unknown")

    private fun isRateLimit(body: String) = reason(body).let { it == "rateLimitExceeded" || it == "userRateLimitExceeded" }

    companion object {
        private const val BASE = "https://gmail.googleapis.com/gmail/v1/users/me"

        class ParsedMessage(val headers: Map<String, String>, val parts: List<Pair<String, String>>, val internalDate: Long, val snippet: String) {
            fun header(name: String): String? = headers[name.lowercase()]

            /** The text/plain part. Falls back to the HTML part with tags stripped. */
            fun plainText(): String {
                parts.firstOrNull { it.first == "text/plain" }?.let { return it.second }
                return parts.firstOrNull { it.first == "text/html" }?.second
                    ?.replace(Regex("(?is)<(script|style).*?</\\1>"), "")
                    ?.replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")
                    ?.replace(Regex("<[^>]+>"), "")
                    ?.replace("&nbsp;", " ")?.replace("&amp;", "&")?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&#39;", "'")?.replace("&quot;", "\"")
                    ?: ""
            }
        }

        /** Parses a `format=full` message. Public for tests. */
        fun parseMessage(json: String): ParsedMessage {
            val root = JSONObject(json)
            val payload = root.getJSONObject("payload")
            val headers = HashMap<String, String>()
            payload.optJSONArray("headers")?.let { h ->
                for (i in 0 until h.length()) {
                    val o = h.getJSONObject(i)
                    headers.putIfAbsent(o.getString("name").lowercase(), o.getString("value"))
                }
            }
            val parts = mutableListOf<Pair<String, String>>()
            collect(payload, parts)
            return ParsedMessage(headers, parts, root.optString("internalDate", "0").toLongOrNull() ?: 0L, root.optString("snippet"))
        }

        private fun collect(part: JSONObject, out: MutableList<Pair<String, String>>) {
            val mime = part.optString("mimeType")
            val data = part.optJSONObject("body")?.optString("data").orEmpty()
            if (data.isNotEmpty() && (mime == "text/plain" || mime == "text/html")) {
                out += mime to String(java.util.Base64.getUrlDecoder().decode(data.trimEnd('=')), Charsets.UTF_8)
            }
            val kids: JSONArray? = part.optJSONArray("parts")
            if (kids != null) for (i in 0 until kids.length()) collect(kids.getJSONObject(i), out)
        }
    }
}
