package com.meshcore.voice.gmail

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Supplies a current OAuth access token for the signed-in account. */
interface AuthTokenSource {
    /** Throws [GmailAuthException] if the operator must sign in again, [IOException] on a network problem. */
    @Throws(Exception::class)
    fun accessToken(): String
}

object GmailScopes {
    const val SEND = "https://www.googleapis.com/auth/gmail.send"
    const val READONLY = "https://www.googleapis.com/auth/gmail.readonly"

    fun request(email: String? = null): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SEND), Scope(READONLY)))
            .also { b -> if (!email.isNullOrEmpty()) b.setAccount(Account(email, "com.google")) }
            .build()
}

/**
 * Silent token source for the background service. It never shows UI. If Google needs the operator
 * (consent withdrawn, password changed) it throws [GmailAuthException].
 */
class PlayAuthTokenSource(private val context: Context, private val email: String) : AuthTokenSource {
    override fun accessToken(): String {
        val result: AuthorizationResult = try {
            Tasks.await(Identity.getAuthorizationClient(context).authorize(GmailScopes.request(email)), 20, TimeUnit.SECONDS)
        } catch (e: java.util.concurrent.ExecutionException) {
            throw IOException("authorization failed: ${e.cause?.javaClass?.simpleName}", e)
        } catch (e: java.util.concurrent.TimeoutException) {
            throw IOException("authorization timed out", e)
        }
        if (result.hasResolution()) throw GmailAuthException("sign-in needed")
        return result.accessToken ?: throw GmailAuthException("no access token")
    }
}
