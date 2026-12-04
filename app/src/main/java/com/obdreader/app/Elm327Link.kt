package com.obdreader.app

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The ELM327 conversation, whatever carries it: start-up commands, one command at a time up to the
 * ">" prompt, engine-only addressing. A subclass opens the connection (Bluetooth Classic, Wi-Fi…),
 * hands its streams to [start] and closes it in [closeTransport].
 * All methods block, so call them from a background thread only.
 */
abstract class Elm327Link(protected val log: (String) -> Unit) : ObdLink {

    private var input: InputStream? = null
    private var output: OutputStream? = null

    /** OBD protocol number reported by ATDPN (6..9 = CAN). */
    final override var protocol: String = "?"
        private set
    override val isCan: Boolean
        get() = protocol.lastOrNull()?.let { it in '6'..'9' || it == 'B' || it == 'C' } ?: false

    final override var elmVersion: String = ""
        private set

    /** Close the underlying connection (socket); must not throw. */
    protected abstract fun closeTransport()

    /**
     * Use [input] and [output] and set the adapter up for the app. On failure the connection is
     * closed (a half-open adapter would be found busy by the next attempt) and the error rethrown.
     */
    @Throws(IOException::class)
    protected fun start(input: InputStream, output: OutputStream) {
        this.input = input
        this.output = output
        try {
            initialise()
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun initialise() {
        elmVersion = send("ATZ", RESET_TIMEOUT_MS).lines().firstOrNull { it.contains("ELM", true) }?.trim() ?: "ELM327"
        send("ATE0")   // echo off
        send("ATL0")   // linefeeds off
        send("ATS0")   // spaces off
        send("ATH0")   // headers off
        send("ATAT1")  // adaptive timing
        send("ATSP0")  // automatic protocol detection
        // First real request makes the adapter search for the car's protocol (can take ~10 s)
        val r = send("0100", SEARCH_TIMEOUT_MS)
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
        // the monotonic clock: the phone setting its time from the network mustn't end (or stretch) a wait
        val deadline = System.nanoTime() + timeoutMs * NANOS_PER_MS
        while (System.nanoTime() - deadline < 0) {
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
                Thread.sleep(POLL_SLEEP_MS)
            }
        }
        log("< (timeout) ${sb.toString().trim()}")
        return sb.toString().trim() + "\nNO DATA"
    }

    override fun close() {
        closeTransport()
        input = null; output = null
        protocol = "?"
    }

    private companion object {
        const val RESET_TIMEOUT_MS = 3_000L
        const val SEARCH_TIMEOUT_MS = 15_000L
        const val POLL_SLEEP_MS = 5L
        const val NANOS_PER_MS = 1_000_000L
    }
}
