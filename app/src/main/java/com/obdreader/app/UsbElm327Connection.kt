package com.obdreader.app

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import java.io.IOException
import java.io.OutputStream

/**
 * An ELM327 adapter on a USB cable (USB-OTG). The USB-serial chip is driven by usb-serial-for-android;
 * the conversation itself is in [Elm327Link]. Replies are read on the library's own thread and queued
 * ([ByteQueueInputStream]), so they're read the same way as a socket's.
 * All methods block, so call them from a background thread only. Needs the USB permission for the device.
 */
class UsbElm327Connection(private val manager: UsbManager, log: (String) -> Unit) : Elm327Link(log) {

    @Volatile private var port: UsbSerialPort? = null
    @Volatile private var io: SerialInputOutputManager? = null
    @Volatile private var replies: ByteQueueInputStream? = null
    @Volatile private var aborted = false

    override val isConnected: Boolean get() = port?.isOpen == true

    @Throws(IOException::class)
    fun connect(device: UsbDevice) {
        close()
        val driver = UsbSerialProber.getDefaultProber().probeDevice(device) ?: throw IOException(NOT_SERIAL)
        if (!manager.hasPermission(device)) throw IOException(NO_PERMISSION)
        val connection = manager.openDevice(device) ?: throw IOException(CANT_OPEN)
        val p = driver.ports.firstOrNull() ?: run { connection.close(); throw IOException(NOT_SERIAL) }
        try {
            p.open(connection)
        } catch (e: IOException) {
            connection.close()
            throw IOException("Couldn't open the USB adapter (${e.message}). Unplug it and plug it in again.", e)
        }
        port = p
        if (aborted) { close(); throw IOException(CANCELLED) }
        log("USB adapter: ${UsbAdapter.chipName(driver.javaClass.simpleName)} chip, " +
            "vendor %04X product %04X".format(device.vendorId, device.productId))
        setControlLines(p)
        val baud = findBaudRate(p) ?: run {
            close()
            throw IOException("The USB device didn't answer like an OBD adapter at any speed. Is it an OBD cable, " +
                "and is it plugged into the car?")
        }
        log("USB adapter answers at $baud baud")
        val queue = ByteQueueInputStream()
        replies = queue
        val reader = SerialInputOutputManager(p, object : SerialInputOutputManager.Listener {
            override fun onNewData(data: ByteArray) = queue.offer(data)
            override fun onRunError(e: Exception) {
                log("USB adapter stopped answering: ${e.message}")
                queue.close() // the next request then fails at once, so the connection is reported lost
            }
        })
        io = reader
        reader.start()
        if (aborted) { close(); throw IOException(CANCELLED) }
        start(queue, PortOutputStream(p))
    }

    /** Some cables only talk once DTR and RTS are on; chips that don't have them just log it. */
    private fun setControlLines(p: UsbSerialPort) {
        try {
            p.dtr = true
            p.rts = true
        } catch (e: UnsupportedOperationException) {
            log("USB adapter has no DTR/RTS lines: ${e.message}")
        }
    }

    /** The speed the adapter answers "ATI" at, or null. Reads the port directly: the reply thread isn't running yet. */
    private fun findBaudRate(p: UsbSerialPort): Int? {
        for (rate in UsbAdapter.BAUD_RATES) {
            if (aborted) throw IOException(CANCELLED)
            p.setParameters(rate, DATA_BITS, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            drain(p)
            // the first CR ends any half-command the adapter saw at the last speed
            p.write("\rATI\r".toByteArray(Charsets.US_ASCII), WRITE_TIMEOUT_MS)
            val reply = readUntilPrompt(p)
            log("USB adapter at $rate baud: ${reply.trim().replace("\r", " | ").take(LOG_REPLY_CHARS)}")
            if (UsbAdapter.answersAsAdapter(reply)) return rate
        }
        return null
    }

    private fun drain(p: UsbSerialPort) {
        try {
            p.purgeHwBuffers(true, true)
        } catch (e: UnsupportedOperationException) {
            // not every chip can: read what's waiting instead
        }
        val buf = ByteArray(READ_BUFFER)
        while (p.read(buf, DRAIN_READ_MS) > 0) Unit
    }

    private fun readUntilPrompt(p: UsbSerialPort): String {
        val sb = StringBuilder()
        val buf = ByteArray(READ_BUFFER)
        val deadline = System.nanoTime() + PROBE_TIMEOUT_MS * NANOS_PER_MS
        while (System.nanoTime() - deadline < 0) {
            val n = p.read(buf, PROBE_READ_MS)
            for (i in 0 until n) sb.append((buf[i].toInt() and BYTE_MASK).toChar())
            if (sb.contains('>')) break
        }
        return sb.toString()
    }

    /**
     * Cancel from another thread: a connect in progress fails with an IOException, and an open
     * connection is closed. An aborted instance can't be reused.
     */
    fun abort() {
        aborted = true
        closeTransport()
    }

    override fun closeTransport() {
        io?.let { it.listener = null; it.stop() }
        io = null
        replies?.close()
        replies = null
        port?.let {
            try { it.close() } catch (e: IOException) { log("Closing the USB adapter failed: ${e.message}") }
        }
        port = null
    }

    /** Writes go straight to the port; [Elm327Link] writes one command at a time. */
    private class PortOutputStream(private val port: UsbSerialPort) : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) = port.write(b.copyOfRange(off, off + len), WRITE_TIMEOUT_MS)
    }

    companion object {
        const val NOT_SERIAL = "This USB device isn't an OBD adapter the app can use."
        const val NO_PERMISSION = "The app wasn't allowed to use the USB adapter."
        const val CANT_OPEN = "Couldn't open the USB adapter. Unplug it and plug it in again."
        private const val CANCELLED = "Connection cancelled"
        private const val DATA_BITS = 8
        private const val WRITE_TIMEOUT_MS = 2_000
        private const val PROBE_TIMEOUT_MS = 1_200L
        private const val PROBE_READ_MS = 100
        private const val DRAIN_READ_MS = 50
        private const val READ_BUFFER = 256
        private const val LOG_REPLY_CHARS = 60
        private const val BYTE_MASK = 0xFF
        private const val NANOS_PER_MS = 1_000_000L
    }
}
