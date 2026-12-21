package com.meshcore.voice.gmail

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Asks Gmail who the token belongs to. Covered by the gmail.readonly scope, so sign-in needs no
 * extra "email" permission.
 */
object GmailProfile {
    @Throws(IOException::class)
    fun emailFor(accessToken: String): String {
        val c = URL("https://gmail.googleapis.com/gmail/v1/users/me/profile").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            c.setRequestProperty("Authorization", "Bearer $accessToken")
            val code = c.responseCode
            if (code != 200) throw IOException("profile request failed: http $code")
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getString("emailAddress")
        } finally {
            c.disconnect()
        }
    }
}
