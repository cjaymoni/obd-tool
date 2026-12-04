package com.obdreader.app

import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/**
 * Wi-Fi bridge: makes the phone behave like a Wi-Fi ELM327 adapter (TCP port 35000).
 *
 * A laptop on the same network connects, sends ELM327 commands ending in '\r', and gets the
 * adapter's reply followed by the '>' prompt, exactly as if it were talking to the adapter.
 * Commands go through Session.worker, so they never collide with the app's own requests.
 * One laptop at a time; while it is connected the app pauses its own live polling.
 */
class BridgeServer(val port: Int = DEFAULT_PORT) {

    @Volatile var isRunning = false
        private set
    @Volatile var clientAddress: String? = null
        private set
    @Volatile var commandCount = 0
        private set
    @Volatile var error: String? = null
        private set

    @Volatile private var server: ServerSocket? = null
    @Volatile private var client: Socket? = null
    @Volatile private var stopping = false

    fun start() {
        if (isRunning) return
        stopping = false
        error = null
        isRunning = true
        Thread({ acceptLoop() }, "obd-bridge").apply { isDaemon = true }.start()
        changed()
    }

    fun stop() {
        stopping = true
        try { client?.close() } catch (_: IOException) { }
        try { server?.close() } catch (_: IOException) { }
    }

    private fun acceptLoop() {
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(port))
            server = ss
            Session.log("Bridge listening on port $port")
            while (!stopping) {
                val s = ss.accept()
                s.tcpNoDelay = true
                client = s
                clientAddress = s.inetAddress.hostAddress
                commandCount = 0
                Session.bridgeBusy = true
                Session.log("Bridge: laptop connected from $clientAddress")
                changed()
                try {
                    serve(s)
                } catch (_: IOException) {
                    // laptop went away
                } finally {
                    try { s.close() } catch (_: IOException) { }
                    Session.log("Bridge: laptop disconnected")
                    client = null
                    clientAddress = null
                    restoreAppFormat()
                    Session.bridgeBusy = false
                    changed()
                }
            }
        } catch (e: IOException) {
            if (!stopping) {
                error = e.message ?: "Could not open port $port"
                Session.log("Bridge error: $error")
            }
        } finally {
            try { server?.close() } catch (_: IOException) { }
            server = null
            isRunning = false
            Session.bridgeBusy = false
            changed()
        }
    }

    /** Read '\r'-terminated commands, relay each one, answer like an ELM327. */
    private fun serve(s: Socket) {
        val input = s.getInputStream()
        val output = s.getOutputStream()
        val line = StringBuilder()
        var last = ""
        var prevWasCr = false

        while (!stopping) {
            val b = input.read()
            if (b < 0) return
            val ch = b.toChar()
            if (ch == '\r' || ch == '\n') {
                // treat "\r\n" as one line ending
                if (ch == '\n' && prevWasCr) { prevWasCr = false; continue }
                prevWasCr = ch == '\r'
                var cmd = line.toString().replace(" ", "").uppercase()
                line.setLength(0)
                if (cmd.isEmpty()) {
                    // a bare CR repeats the previous command on a real ELM327
                    if (last.isEmpty()) { output.write(">".toByteArray()); output.flush(); continue }
                    cmd = last
                }
                last = cmd
                val reply = relay(cmd)
                output.write((reply + "\r\r>").toByteArray(Charsets.US_ASCII))
                output.flush()
                commandCount++
                changed()
            } else {
                prevWasCr = false
                if (b in 32..126) line.append(ch)
            }
        }
    }

    private fun relay(cmd: String): String {
        val link = Session.link ?: return "UNABLE TO CONNECT"
        val timeout = if (cmd.startsWith("AT")) 4000L else 12000L
        val future = Session.worker.submit(Callable { link.send(cmd, timeout) })
        return try {
            future.get(timeout + 5000, TimeUnit.MILLISECONDS)
                .replace("\r\n", "\r").replace('\n', '\r').trim()
        } catch (e: Exception) {
            // the app had the adapter busy (e.g. a probe): drop the command, or it would run later, out of turn
            future.cancel(false)
            Session.log("Bridge relay failed for $cmd: ${e.cause?.message ?: e.message}")
            "CAN ERROR"
        }
    }

    /** The laptop may have turned on echo/spaces/headers; put back what the app's parser expects. */
    private fun restoreAppFormat() {
        val link = Session.link ?: return
        try {
            Session.worker.submit(Runnable { try { link.restoreFormat() } catch (_: Exception) { } })
                .get(15, TimeUnit.SECONDS)
        } catch (_: Exception) { }
    }

    private fun changed() = Session.onBridge?.invoke()

    companion object {
        const val DEFAULT_PORT = 35000

        /** IPv4 addresses a laptop could reach: (label, address). */
        fun localAddresses(): List<Pair<String, String>> {
            val result = mutableListOf<Pair<String, String>>()
            try {
                for (nif in NetworkInterface.getNetworkInterfaces()) {
                    if (!nif.isUp || nif.isLoopback) continue
                    val name = nif.name.lowercase()
                    // mobile-data interfaces are not reachable from a laptop
                    if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy") ||
                        name.startsWith("tun") || name.startsWith("ipsec")) continue
                    val label = when {
                        name.startsWith("swlan") || name.startsWith("ap") || name.contains("softap") -> "Hotspot"
                        name.startsWith("wlan") -> "Wi-Fi"
                        name.startsWith("eth") -> "Ethernet"
                        else -> name
                    }
                    for (addr in nif.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            result += label to (addr.hostAddress ?: continue)
                        }
                    }
                }
            } catch (_: Exception) { }
            return result.sortedBy { if (it.first == "Wi-Fi") 0 else if (it.first == "Hotspot") 1 else 2 }
        }
    }
}
