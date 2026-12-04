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
        val s = socketFactory.createSocket()
        socket = s // before connecting, so abort() can close it while connect() waits
        try {
            if (aborted) throw IOException("Connection cancelled")
            s.tcpNoDelay = true // one short command at a time: don't hold it back to fill a packet
            s.connect(InetSocketAddress(address.host, address.port), CONNECT_TIMEOUT_MS)
            if (aborted) throw IOException("Connection cancelled")
        } catch (e: IOException) {
            close()
            throw if (aborted) IOException("Connection cancelled") else
                IOException("Couldn't reach the Wi-Fi adapter at $address. Is the phone on the adapter's Wi-Fi? (${e.message})", e)
        }
        start(s.getInputStream(), s.getOutputStream())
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

    private companion object {
        /** An adapter on the same Wi-Fi answers in well under a second; this is for a slow phone. */
        const val CONNECT_TIMEOUT_MS = 5_000
    }
}
