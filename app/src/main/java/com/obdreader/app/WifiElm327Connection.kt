package com.obdreader.app

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * An ELM327 adapter over Wi-Fi (TCP). The conversation itself is in [Elm327Link].
 *
 * [socketFactory] should make sockets on the adapter's Wi-Fi network: that network has no internet,
 * so Android keeps mobile data as the default and a plain socket would never reach the adapter.
 * All methods block, so call them from a background thread only.
 */
class WifiElm327Connection(
    log: (String) -> Unit,
    private val socketFactory: SocketFactory = SocketFactory.getDefault(),
) : Elm327Link(log) {

    @Volatile private var socket: Socket? = null
    @Volatile private var aborted = false

    override val isConnected: Boolean get() = socket?.let { it.isConnected && !it.isClosed } == true

    @Throws(IOException::class)
    fun connect(address: WifiAddress) {
        close()
        val streams = try {
            // a factory bound to a network fails here if that Wi-Fi went away meanwhile
            val s = socketFactory.createSocket()
            socket = s // before connecting, so abort() can close it while connect() waits
            if (aborted) throw IOException(CANCELLED)
            s.tcpNoDelay = true // one short command at a time: don't hold it back to fill a packet
            s.connect(InetSocketAddress(address.host, address.port), CONNECT_TIMEOUT_MS)
            if (aborted) throw IOException(CANCELLED)
            s.getInputStream() to s.getOutputStream()
        } catch (e: Exception) {
            close() // whatever went wrong (a network-bound factory can also throw SecurityException…)
            if (e !is IOException) throw e
            if (aborted) throw IOException(CANCELLED)
            log("Wi-Fi connect to $address failed: ${e.message ?: e.javaClass.simpleName}")
            throw ConnectFailedException(unreachable(address), e)
        }
        try {
            start(streams.first, streams.second)
        } catch (e: IOException) {
            // start() has closed it; a cancel during set-up shows as a closed socket, so say what it was
            throw if (aborted) IOException(CANCELLED) else e
        }
    }

    /**
     * Cancel from another thread: a connect() in progress fails at once with an IOException,
     * and a connection that is already open is closed. An aborted instance can't be reused.
     */
    fun abort() {
        aborted = true
        closeTransport()
    }

    override fun closeTransport() {
        val s = socket ?: return
        socket = null
        try { s.close() } catch (e: IOException) { log("Closing Wi-Fi socket failed: ${e.message}") }
    }

    companion object {
        /** The phone couldn't reach the Wi-Fi adapter at [address]: what to check. */
        fun unreachable(address: WifiAddress) =
            "The phone couldn't reach the Wi-Fi adapter at $address. Is the phone on the adapter's Wi-Fi?"
        private const val CANCELLED = "Connection cancelled"
        /** An adapter on the same Wi-Fi answers in well under a second; this is for a slow phone. */
        private const val CONNECT_TIMEOUT_MS = 5_000
    }
}
