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
    /**
     * Guards opening and closing the transport. Not `this`: [Elm327Link.send] holds that for a whole
     * command (up to 15 s for the protocol search), and closing must not wait for it, since closing is
     * what makes it fail at once.
     */
    private val transportLock = Any()

    override val isConnected: Boolean get() = port?.isOpen == true

    @Throws(IOException::class)
    fun connect(device: UsbDevice) {
        close()
        val driver = UsbSerialProber.getDefaultProber().probeDevice(device) ?: throw ConnectFailedException(NOT_SERIAL)
        if (!manager.hasPermission(device)) throw ConnectFailedException(NO_PERMISSION)
        val connection = manager.openDevice(device) ?: throw ConnectFailedException(CANT_OPEN)
        val p = driver.ports.firstOrNull() ?: run { connection.close(); throw ConnectFailedException(NOT_SERIAL) }
        try {
            p.open(connection)
        } catch (e: IOException) {
            connection.close()
            log("Opening the USB adapter failed: ${e.message ?: e.javaClass.simpleName}")
            throw ConnectFailedException(CANT_OPEN, e)
        }
        port = p
        // from here on the port is open: anything that goes wrong closes it, or the cable stays claimed
        try {
            if (aborted) throw IOException(CANCELLED)
            log("USB adapter: ${UsbAdapter.chipName(driver.javaClass.simpleName)} chip, " +
                "vendor %04X product %04X".format(device.vendorId, device.productId))
            setControlLines(p)
            val baud = BaudProbe(ProbePort(p), { aborted }, log).find() ?: throw ConnectFailedException(NO_ANSWER)
            log("USB adapter answers at $baud baud")
            startReading(p)
        } catch (e: Exception) {
            close()
            if (aborted || e !is IOException || e is ConnectFailedException) throw e
            // the cable's own error (a speed it can't take, a read that failed) is for the log
            log("The USB adapter failed while finding its speed: ${e.message ?: e.javaClass.simpleName}")
            throw ConnectFailedException(STOPPED, e)
        }
        try {
            start(replies ?: throw IOException(CANCELLED), PortOutputStream(p))
        } catch (e: IOException) {
            // start() has closed it; a cancel during set-up shows as a closed port, so say what it was
            throw if (aborted) IOException(CANCELLED) else e
        }
    }

    /** Replies from now on arrive on the library's thread and are queued for [Elm327Link.send]. */
    private fun startReading(p: UsbSerialPort) {
        val queue = ByteQueueInputStream()
        replies = queue
        val reader = SerialInputOutputManager(p, object : SerialInputOutputManager.Listener {
            override fun onNewData(data: ByteArray) = queue.offer(data)
            override fun onRunError(e: Exception) {
                log("USB adapter stopped answering: ${e.message}")
                queue.close() // the next request then fails at once, so the connection is reported lost
            }
        })
        synchronized(transportLock) {
            if (aborted) throw IOException(CANCELLED)
            io = reader
        }
        reader.start()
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

    /**
     * Cancel from another thread: a connect in progress fails with an IOException, and an open
     * connection is closed. While the speed is still being found, the connecting thread is in a blocking
     * read on the port, which mustn't be closed under it: it sees [aborted] within 50 ms and closes it
     * itself. An aborted instance can't be reused.
     */
    fun abort() {
        val reading = synchronized(transportLock) {
            aborted = true
            io != null
        }
        if (reading) closeTransport()
    }

    /** Locked: [abort] and a failing connect can both close, and the port must only be closed once. */
    override fun closeTransport() = synchronized(transportLock) {
        io?.let { it.listener = null; it.stop() }
        io = null
        replies?.close()
        replies = null
        port?.let {
            try { it.close() } catch (e: IOException) { log("Closing the USB adapter failed: ${e.message}") }
        }
        port = null
    }

    /** The port as [BaudProbe] uses it. */
    private class ProbePort(private val port: UsbSerialPort) : BaudProbe.Port {
        override fun setRate(rate: Int) = port.setParameters(rate, DATA_BITS, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
        override fun write(bytes: ByteArray) = port.write(bytes, WRITE_TIMEOUT_MS)
        override fun read(buf: ByteArray, timeoutMs: Int): Int = port.read(buf, timeoutMs)
        override fun purge() {
            try {
                port.purgeHwBuffers(true, true)
            } catch (e: UnsupportedOperationException) {
                // not every chip can: the probe reads what's waiting instead
            }
        }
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
        const val STOPPED = "The USB adapter stopped answering while the app was finding its speed. " +
            "Unplug it and plug it in again."
        const val NO_ANSWER =
            "The USB device didn't answer like an OBD adapter at any speed. Is it an OBD cable, and is it plugged into the car?"
        private const val CANCELLED = "Connection cancelled"
        private const val DATA_BITS = 8
        private const val WRITE_TIMEOUT_MS = 2_000
    }
}
