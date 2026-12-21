package com.meshcore.voice.harness

import com.fazecast.jSerialComm.SerialPort
import com.meshcore.voice.mesh.Transport
import com.meshcore.voice.mesh.TransportListener
import java.io.IOException
import kotlin.concurrent.thread

/** [Transport] over a serial port on the Mac. Same bytes as the phone's USB serial, different library. */
class JvmSerialTransport(private val portPath: String, private val baud: Int = 115_200) : Transport {
    private var port: SerialPort? = null
    @Volatile private var running = false

    override fun open(listener: TransportListener) {
        val p = SerialPort.getCommPort(portPath)
        p.setComPortParameters(baud, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY)
        p.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 200, 0)
        if (!p.openPort()) throw IOException("cannot open $portPath (is another program using it?)")
        port = p
        running = true
        thread(name = "serial-reader", isDaemon = true) {
            val buf = ByteArray(1024)
            while (running) {
                val n = p.readBytes(buf, buf.size)
                when {
                    n > 0 -> listener.onBytes(buf.copyOf(n))
                    n < 0 -> {
                        if (running) listener.onClosed(IOException("serial read failed ($n)"))
                        return@thread
                    }
                }
            }
            listener.onClosed(null)
        }
    }

    override fun write(bytes: ByteArray) {
        val p = port ?: throw IOException("port not open")
        val n = p.writeBytes(bytes, bytes.size)
        if (n != bytes.size) throw IOException("short write: $n of ${bytes.size}")
    }

    fun setDtr(on: Boolean) {
        val p = port ?: return
        if (on) p.setDTR() else p.clearDTR()
    }

    override fun close() {
        running = false
        port?.closePort()
        port = null
    }

    companion object {
        /** Serial devices that look like a radio. */
        fun candidates(): List<String> =
            SerialPort.getCommPorts().map { it.systemPortPath }.filter { it.contains("usbmodem") || it.contains("usbserial") }
                .filter { !it.contains("/tty.") } // macOS lists each port as tty.* and cu.*; use cu.*
    }
}
