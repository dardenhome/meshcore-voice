package com.meshcore.voice.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import com.meshcore.voice.mesh.Transport
import com.meshcore.voice.mesh.TransportListener
import java.io.IOException

/** [Transport] over a USB serial radio, using usb-serial-for-android. Needs USB permission already granted. */
class AndroidUsbTransport(private val context: Context, private val device: UsbDevice) : Transport {
    private var port: UsbSerialPort? = null
    private var io: SerialInputOutputManager? = null

    override fun open(listener: TransportListener) {
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val driver = UsbSerialProber.getDefaultProber().probeDevice(device)
            ?: throw IOException("no serial driver for this USB device")
        val connection = usb.openDevice(device) ?: throw IOException("USB permission not granted")
        val p = driver.ports[0]
        p.open(connection)
        p.setParameters(115_200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
        // The radio's CDC serial only talks once the host raises DTR, as a PC serial program does.
        p.setDTR(true)
        p.setRTS(true)
        port = p
        io = SerialInputOutputManager(p, object : SerialInputOutputManager.Listener {
            override fun onNewData(data: ByteArray) = listener.onBytes(data)
            override fun onRunError(e: Exception) = listener.onClosed(e)
        }).also { it.start() }
    }

    override fun write(bytes: ByteArray) {
        val p = port ?: throw IOException("port not open")
        p.write(bytes, 2_000)
    }

    override fun close() {
        io?.stop()
        io = null
        runCatching { port?.close() }
        port = null
    }
}
