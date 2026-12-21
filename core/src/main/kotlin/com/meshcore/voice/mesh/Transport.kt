package com.meshcore.voice.mesh

/** A raw byte pipe to a companion radio. The frame codec and client sit above it. */
interface Transport {
    /** Opens the port and starts delivering received bytes to [listener]. Throws on failure. */
    fun open(listener: TransportListener)

    fun write(bytes: ByteArray)

    fun close()
}

interface TransportListener {
    fun onBytes(bytes: ByteArray)

    /** The pipe ended (unplugged or closed). [cause] is null for a normal close. */
    fun onClosed(cause: Throwable?)
}
