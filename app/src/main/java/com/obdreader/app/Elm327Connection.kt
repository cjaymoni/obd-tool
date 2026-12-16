package com.obdreader.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.UUID

/**
 * An ELM327 adapter over Bluetooth Classic (SPP / RFCOMM). The conversation itself is in [Elm327Link].
 * All methods block, so call them from a background thread only.
 */
class Elm327Connection(log: (String) -> Unit) : Elm327Link(log) {

    @Volatile private var socket: BluetoothSocket? = null
    /** The socket a blocking connect() is waiting on, so [abort] can close it from another thread. */
    @Volatile private var pending: BluetoothSocket? = null
    @Volatile private var aborted = false

    override val isConnected: Boolean get() = socket?.isConnected == true

    @SuppressLint("MissingPermission") // permission checked in MainActivity
    @Throws(IOException::class)
    fun connect(device: BluetoothDevice) {
        close()
        val s = try {
            openSocket { device.createRfcommSocketToServiceRecord(SPP_UUID) }
        } catch (e: IOException) {
            if (aborted) throw e
            // Many cheap clones only answer on RFCOMM channel 1 via this hidden API.
            log("Standard connect failed (${e.message}), trying fallback channel 1…")
            openFallbackSocket(device)
        }
        socket = s
        // an abort() between openSocket() returning and the line above found nothing to close
        if (aborted) { close(); throw IOException(CANCELLED) }
        try {
            start(s.inputStream, s.outputStream)
        } catch (e: IOException) {
            // start() has closed it; a cancel during set-up shows as a closed socket, so say what it was
            throw if (aborted) IOException(CANCELLED) else e
        }
    }

    /**
     * The hidden-API socket on RFCOMM channel 1, connected. Android's own error (and a phone that has no such
     * method) goes to the log; the failure says in plain words that the phone couldn't reach the adapter.
     */
    private fun openFallbackSocket(device: BluetoothDevice): BluetoothSocket = try {
        val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
        openSocket { m.invoke(device, 1) as BluetoothSocket }
    } catch (e: Exception) {
        // reflection wraps the socket's own error: log the one that says what happened
        val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
        if (aborted) throw IOException(CANCELLED, cause)
        if (cause is SecurityException) throw cause // a missing permission is a bug to see, not "can't reach"
        log("Fallback connect failed too: ${cause.message ?: cause.javaClass.simpleName}")
        throw ConnectFailedException(ConnectFailure.BLUETOOTH_UNREACHABLE, cause)
    }

    /** Connects a new socket; closes it if the connect fails or [abort] was called meanwhile. */
    @SuppressLint("MissingPermission")
    private fun openSocket(create: () -> BluetoothSocket): BluetoothSocket {
        val s = create()
        pending = s
        try {
            if (aborted) throw IOException(CANCELLED)
            s.connect()
            if (aborted) throw IOException(CANCELLED)
            return s
        } catch (e: IOException) {
            closeQuietly(s)
            throw e
        } finally {
            pending = null
        }
    }

    /**
     * Cancel from another thread: a connect() in progress fails at once with an IOException,
     * and a connection that is already open is closed. An aborted instance can't be reused.
     */
    fun abort() {
        aborted = true
        pending?.let { closeQuietly(it) }
        socket?.let { closeQuietly(it) }
    }

    private fun closeQuietly(s: BluetoothSocket) {
        try { s.close() } catch (e: IOException) { log("Closing socket failed: ${e.message}") }
    }

    override fun closeTransport() {
        try { socket?.close() } catch (e: IOException) { log("Closing socket failed: ${e.message}") }
        socket = null
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val CANCELLED = "Connection cancelled"
    }
}
