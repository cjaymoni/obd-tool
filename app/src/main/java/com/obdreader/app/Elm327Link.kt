package com.obdreader.app

import com.obdreader.app.AdapterChip.Answer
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

    /** What the adapter turned out to be (see [AdapterChip]); null until the start-up commands have run. */
    @Volatile final override var adapterInfo: AdapterInfo? = null
        private set
    /** What the adapter said and refused, behind [adapterInfo]. */
    @Volatile private var findings: AdapterChip.Findings? = null
    private val findingsLock = Any()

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

    /**
     * Reset, identify the chip ([adapterInfo]) and set the adapter up. Settings a clone refuses are worked
     * around and logged; only echo off is required.
     * @throws IOException when echo can't be turned off or the car doesn't answer.
     */
    private fun initialise() {
        val reset = send("ATZ", RESET_TIMEOUT_MS)
        elmVersion = reset.lines().firstOrNull { it.contains("ELM", true) }?.trim() ?: "ELM327"
        // echoed requests would be read as replies, so this is the one setting the app can't do without
        if (AdapterChip.answer(send(AdapterChip.ECHO_OFF)) == Answer.REFUSED) {
            throw IOException("The adapter refused to turn echo off (${AdapterChip.ECHO_OFF}), so its replies can't be read. " +
                "It may not be an OBD adapter.")
        }
        update { AdapterChip.Findings(reset) }
        trySetting(AdapterChip.LINEFEEDS_OFF, "replies keep their line feeds, which the app skips")
        // OBDLink/STN chips name themselves; anything else should answer "?" (echo is off, so nothing to skip)
        val firmware = send(AdapterChip.FIRMWARE_ID)
        val device = if (AdapterChip.stnFirmware(firmware) != null) send(AdapterChip.DEVICE_ID) else null
        update { it.copy(firmware = firmware, device = device) }
        trySetting(AdapterChip.SPACES_OFF, "replies keep their spaces, which the app removes")
        trySetting(AdapterChip.HEADERS_OFF, "headers stay as they are (off after a reset)")
        trySetting(AdapterChip.TIMING_NORMAL, "the adapter keeps its own reply timing")
        if (AdapterChip.shouldCheckActivityMonitor(reset, firmware)) {
            // read-only: a genuine v2.x prints a count, a clone of the v1.4 firmware answers "?"
            val count = send(AdapterChip.ACTIVITY_COUNT)
            update { it.copy(activityCount = count) }
            if (AdapterChip.answer(count) == Answer.REFUSED) noteRefused(AdapterChip.ACTIVITY_COUNT)
        }
        send("ATSP0")  // automatic protocol detection
        // First real request makes the adapter search for the car's protocol (can take ~10 s)
        val r = send("0100", SEARCH_TIMEOUT_MS)
        if (ObdParser.isError(r)) {
            throw IOException("Adapter connected, but the car did not answer.\n" +
                "Is the ignition ON? Reply was: ${r.trim()}")
        }
        protocol = send("ATDPN").trim().removePrefix("A").ifEmpty { "?" }
        if (AdapterChip.timingFor(firmware) == AdapterChip.TIMING_FAST) useFastTiming()
        adapterInfo?.let { log(it.summary) }
        log("Protocol: $protocol (${if (isCan) "CAN" else "legacy"})")
    }

    /**
     * ATAT2 on chips whose manual lists it (STN): shorter waits after the last reply. Set only once the
     * car has answered with ATAT1, then checked with one more request: if the car stops answering,
     * ATAT1 goes back.
     */
    private fun useFastTiming() {
        if (trySetting(AdapterChip.TIMING_FAST, "staying on ${AdapterChip.TIMING_NORMAL}") != Answer.ACCEPTED) return
        if (ObdParser.isError(send("0100"))) {
            send(AdapterChip.TIMING_NORMAL)
            log("The car didn't answer with ${AdapterChip.TIMING_FAST}: back to ${AdapterChip.TIMING_NORMAL}")
            return
        }
        update { it.copy(fastTiming = true) }
    }

    override fun <T> engineOnly(block: () -> T): T {
        if (!isCan) return block()
        val target = AdapterChip.engineTarget(is29bit)
        // a physical request to the engine computer: on its own this already means only the engine answers
        val header = trySetting(target.header, "asking every computer instead (long replies may overflow a cheap adapter)")
        // and listen only to its reply address, so other computers' frames can't fill the adapter
        val filter = if (header == Answer.ACCEPTED) trySetting(target.filter, "asking the engine only, without a reply filter") else null
        try {
            return block()
        } finally {
            // back to broadcast requests and all reply addresses. Each step on its own, so one failing
            // doesn't skip the other; a setting that got no answer may have taken, so it's undone too.
            if (filter != null && filter != Answer.REFUSED) {
                restore(listOf(AdapterChip.ALL_ADDRESSES, AdapterChip.FILTER_RESET), "other computers' replies stay filtered out")
            }
            if (header != null && header != Answer.REFUSED) restore(listOf(target.broadcast), "requests still go to the engine only")
        }
    }

    /** After a laptop used the bridge: echo, linefeeds, spaces, headers and timing back to the app's. */
    override fun restoreFormat() {
        send(AdapterChip.ECHO_OFF)
        val timing = if (adapterInfo?.fastTiming == true) AdapterChip.TIMING_FAST else AdapterChip.TIMING_NORMAL
        for (cmd in listOf(AdapterChip.LINEFEEDS_OFF, AdapterChip.SPACES_OFF, AdapterChip.HEADERS_OFF, timing)) {
            if (!isRefused(cmd)) send(cmd)
        }
        val p = send("ATDPN").trim().removePrefix("A")
        if (p.isNotEmpty() && p.length <= 2) protocol = p
    }

    /**
     * Send the optional setting [cmd] unless the adapter refused it before. A refusal is remembered (see
     * [adapterInfo]) and logged with [fallback], what happens instead.
     * @return how the adapter answered, or null when it wasn't sent (refused before).
     */
    private fun trySetting(cmd: String, fallback: String): Answer? {
        if (isRefused(cmd)) return null
        val answer = AdapterChip.answer(send(cmd))
        when (answer) {
            Answer.REFUSED -> { noteRefused(cmd); log("Adapter refused $cmd: $fallback") }
            Answer.NO_ANSWER -> log("Adapter didn't answer $cmd: $fallback")
            Answer.ACCEPTED -> Unit
        }
        return answer
    }

    /**
     * Undo an engine-only setting with the first of [commands] the adapter takes, each tried up to
     * [RESTORE_ATTEMPTS] times. Never throws: a lost connection is logged, and the next request fails
     * and reports it.
     */
    private fun restore(commands: List<String>, consequence: String) {
        for (cmd in commands) {
            for (attempt in 1..RESTORE_ATTEMPTS) {
                if (isRefused(cmd)) break
                val answer = try {
                    AdapterChip.answer(send(cmd))
                } catch (e: IOException) {
                    log("Couldn't send $cmd: ${e.message}; $consequence until the adapter reconnects")
                    return
                }
                if (answer == Answer.ACCEPTED) return
                if (answer == Answer.REFUSED) noteRefused(cmd)
            }
        }
        log("The adapter didn't take ${commands.joinToString(" or ")}: $consequence until it reconnects")
    }

    private fun isRefused(cmd: String) = findings?.refused?.contains(cmd) == true

    private fun noteRefused(cmd: String) = update { if (cmd in it.refused) it else it.copy(refused = it.refused + cmd) }

    /** Change what's known about the adapter and work [adapterInfo] out again. */
    private fun update(change: (AdapterChip.Findings) -> AdapterChip.Findings) = synchronized(findingsLock) {
        val now = change(findings ?: AdapterChip.Findings(reset = ""))
        findings = now
        adapterInfo = AdapterChip.identify(now)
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
        synchronized(findingsLock) { findings = null; adapterInfo = null }
    }

    private companion object {
        const val RESET_TIMEOUT_MS = 3_000L
        const val SEARCH_TIMEOUT_MS = 15_000L
        const val POLL_SLEEP_MS = 5L
        /** Tries per command when undoing engine-only addressing: a clone busy with leftover frames can miss one. */
        const val RESTORE_ATTEMPTS = 2
        const val NANOS_PER_MS = 1_000_000L
    }
}
