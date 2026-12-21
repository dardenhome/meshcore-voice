package com.meshcore.voice.bridge

import java.util.concurrent.TimeUnit

/** Every tunable number in one place. Do not copy these values inline. */
object Limits {
    /** Mesh channel text cap: sender name, ": ", and text together. Verify against firmware with Probe. */
    const val MESH_LINE_CAP_BYTES = 160
    const val SMS_BODY_CAP = 160

    val POLL_INTERVAL_MS = TimeUnit.SECONDS.toMillis(20)
    const val OUTBOUND_QUEUE_SIZE = 20
    val OUTBOUND_RETRY_WINDOW_MS = TimeUnit.MINUTES.toMillis(15)
    const val INBOX_SIZE = 30
    const val INBOX_REPLY_COUNT = 5
    const val MAX_REPLY_LINES = 8
    val DEDUPE_WINDOW_MS = TimeUnit.MINUTES.toMillis(10)
    val STALE_COMMAND_MS = TimeUnit.MINUTES.toMillis(10)
    val FUTURE_SKEW_CAP_MS = TimeUnit.HOURS.toMillis(24)
    val OWN_POST_ECHO_WINDOW_MS = TimeUnit.MINUTES.toMillis(5)
    val OUTBOUND_ECHO_WINDOW_MS = TimeUnit.MINUTES.toMillis(5)
    const val SMS_LIMIT_PER_CONTACT_PER_HOUR = 10
    const val SMS_LIMIT_TOTAL_PER_HOUR = 30
    val RATE_WINDOW_MS = TimeUnit.HOURS.toMillis(1)
    val DEFAULT_HEARTBEAT_MS = TimeUnit.HOURS.toMillis(6)
    val BOUNCE_REPORT_WINDOW_MS = TimeUnit.MINUTES.toMillis(10)
    const val PROCESSED_ID_MEMORY = 500
}
