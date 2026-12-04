package com.obdreader.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Talks to an ELM327 adapter over Bluetooth Classic (SPP / RFCOMM).
 * All methods block, so call them from a background thread only.
 */
class Elm327Connection(private val log: (String) -> Unit) : ObdLink {

    @Volatile private var socket: BluetoothSocket? = null
    /** The socket a blocking connect() is waiting on, so [abort] can close it from another thread. */
    @Volatile private var pending: BluetoothSocket? = null
    @Volatile private var aborted = false
    private var input: InputStream? = null
    private var output: OutputStream? = null

    /** OBD protocol number reported by ATDPN (6..9 = CAN). */
    override var protocol: String = "?"
        private set
    override val isCan: Boolean
        get() = protocol.lastOrNull()?.let { it in '6'..'9' || it == 'B' || it == 'C' } ?: false

    override var elmVersion: String = ""
        private set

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
        input = s.inputStream
        output = s.outputStream
        try {
            initialise()
        } catch (e: Exception) {
            // e.g. the car didn't answer: release the adapter, or the next attempt finds it busy
            close()
            throw e
        }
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

    private fun initialise() {
        elmVersion = send("ATZ", 3000).lines().firstOrNull { it.contains("ELM", true) }?.trim() ?: "ELM327"
        send("ATE0")   // echo off
        send("ATL0")   // linefeeds off
        send("ATS0")   // spaces off
        send("ATH0")   // headers off
        send("ATAT1")  // adaptive timing
        send("ATSP0")  // automatic protocol detection
        // First real request makes the adapter search for the car's protocol (can take ~10 s)
        val r = send("0100", 15000)
        if (ObdParser.isError(r)) {
            throw IOException("Adapter connected, but the car did not answer.\n" +
                "Is the ignition ON? Reply was: ${r.trim()}")
        }
        protocol = send("ATDPN").trim().removePrefix("A").ifEmpty { "?" }
        log("Protocol: $protocol (${if (isCan) "CAN" else "legacy"})")
    }

    override fun <T> engineOnly(block: () -> T): T {
        if (!isCan) return block()
        // physical request to the engine ECU, and listen only to its reply address
        send(if (is29bit) "ATSHDA10F1" else "ATSH7E0")
        send(if (is29bit) "ATCRA18DAF110" else "ATCRA7E8")
        try {
            return block()
        } finally {
            // back to broadcast (functional) requests and all reply addresses
            try {
                send("ATAR")
                send(if (is29bit) "ATSHDB33F1" else "ATSH7DF")
            } catch (e: Exception) {
                // the adapter stays engine-only: other modules' codes won't be seen until it reconnects
                log("Couldn't switch back to all modules: ${e.message}")
            }
        }
    }

    /** After a laptop used the bridge: echo, linefeeds, spaces and headers back off. */
    override fun restoreFormat() {
        send("ATE0"); send("ATL0"); send("ATS0"); send("ATH0")
        val p = send("ATDPN").trim().removePrefix("A")
        if (p.isNotEmpty() && p.length <= 2) protocol = p
    }

    /**
     * Send one command and return everything the adapter printed before its ">" prompt.
     */
    @Synchronized
    @Throws(IOException::class)
    override fun send(cmd: String, timeoutMs: Long): String {
        val out = output ?: throw IOException("Not connected")
        val inp = input ?: throw IOException("Not connected")

        // Drop any stale bytes left from a previous command
        while (inp.available() > 0) inp.read()

        log("> $cmd")
        out.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        out.flush()

        val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (inp.available() > 0) {
                val c = inp.read()
                if (c < 0) throw IOException("Connection closed")
                if (c.toChar() == '>') {
                    val reply = sb.toString().replace("\u0000", "").trim()
                    log("< ${reply.replace("\r", " | ")}")
                    return reply
                }
                sb.append(c.toChar())
            } else {
                Thread.sleep(5)
            }
        }
        log("< (timeout) ${sb.toString().trim()}")
        return sb.toString().trim() + "\nNO DATA"
    }

    override fun close() {
        try { socket?.close() } catch (_: IOException) { }
        socket = null; input = null; output = null
        protocol = "?"
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
