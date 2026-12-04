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
            val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            openSocket { m.invoke(device, 1) as BluetoothSocket }
        }
        socket = s
        // an abort() between openSocket() returning and the line above found nothing to close
        if (aborted) { close(); throw IOException("Connection cancelled") }
        start(s.inputStream, s.outputStream)
    }

    /** Connects a new socket; closes it if the connect fails or [abort] was called meanwhile. */
    @SuppressLint("MissingPermission")
    private fun openSocket(create: () -> BluetoothSocket): BluetoothSocket {
        val s = create()
        pending = s
        try {
            if (aborted) throw IOException("Connection cancelled")
            s.connect()
            if (aborted) throw IOException("Connection cancelled")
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
    }
}
