package com.meshcore.voice.harness

import com.meshcore.voice.bridge.GmailClient
import com.meshcore.voice.bridge.SendResult
import com.meshcore.voice.gmail.ReplyAddress

/** Stand-in for Gmail on the Mac. Never sends anything. */
class FakeGmailClient(@Volatile var mode: String = "accept") : GmailClient {
    override fun send(to: ReplyAddress, body: String): SendResult {
        println("MCV fake-gmail ${mode}: send to …${to.theirNumber.takeLast(4)} (${body.length} chars)")
        return when (mode) {
            "accept" -> SendResult.Accepted
            "fail" -> SendResult.Failed("simulated failure")
            "auth" -> SendResult.AuthExpired
            else -> error("unknown gmail mode $mode")
        }
    }
}
