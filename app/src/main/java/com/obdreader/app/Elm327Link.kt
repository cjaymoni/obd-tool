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

    @Volatile private var input: InputStream? = null
    @Volatile private var output: OutputStream? = null

    /** OBD protocol number reported by ATDPN (6..9 = CAN). */
    final override var protocol: String = "?"
        private set
    override val isCan: Boolean
        get() = protocol.lastOrNull()?.let { it in '6'..'9' || it == 'B' || it == 'C' } ?: false

    final override var elmVersion: String = ""
        private set

    /** The car answered OBD on UDS (SAE J1979-2) instead of 0100; set while connecting (see [ObdOnUds.detect]). */
    @Volatile final override var usesObdOnUds: Boolean = false
        private set

    /**
     * What the adapter turned out to be (see [AdapterChip]): null until the reset and echo-off have run, set
     * partway through connecting and complete when [start] returns. Later only its refused list can grow.
     */
    @Volatile final override var adapterInfo: AdapterInfo? = null
        private set
    /** What the adapter said and refused, behind [adapterInfo]. */
    @Volatile private var findings: AdapterChip.Findings? = null
    private val findingsLock = Any()
    /** True while [initialise] runs: only refusals found then count towards the clone verdict. */
    @Volatile private var starting = false
    /** What the adapter answers to ATI, to recognise it when getting back in step; null = not known. */
    @Volatile private var adapterName: String? = null
    /** True once the adapter has finished a reply with its ">" prompt since [start]: it's there and talking. */
    @Volatile protected var adapterAnswered = false
        private set
    /** True once the car has answered the first request during [start]. */
    @Volatile protected var carAnswered = false
        private set

    /** True from a [restoreFormat] that had to stop until one finishes: the format may still be a laptop's. */
    @Volatile final override var formatRestorePending = false
        private set

    /**
     * How long to wait for AT/ST commands, between tries to get back in step, for the reset (ATZ) and for
     * ATDPN, and until when [restoreFormat] may start another step. Settable so the checks can use short waits.
     */
    internal data class Timing(
        val settingMs: Long = SETTING_TIMEOUT_MS,
        val settlePauseMs: Long = SETTLE_PAUSE_MS,
        val resetMs: Long = RESET_TIMEOUT_MS,
        val protocolMs: Long = PROTOCOL_TIMEOUT_MS,
        val restoreStepsWithinMs: Long = RESTORE_STEPS_WITHIN_MS,
        val searchMs: Long = SEARCH_TIMEOUT_MS,
    )
    @Volatile internal var timing = Timing()

    /** Close the underlying connection (socket); must not throw. */
    protected abstract fun closeTransport()

    /**
     * Use [input] and [output] and set the adapter up for the app. On failure the connection is
     * closed (a half-open adapter would be found busy by the next attempt) and the error rethrown,
     * an I/O error as a [ConnectFailedException] saying which step failed (see [setupFailed]).
     */
    @Throws(IOException::class)
    protected fun start(input: InputStream, output: OutputStream) {
        this.input = input
        this.output = output
        adapterAnswered = false
        carAnswered = false
        try {
            initialise()
        } catch (e: Exception) {
            close()
            throw if (e is IOException && e !is ConnectFailedException) setupFailed(e) else e
        }
    }

    /**
     * An I/O error [e] while setting the adapter up, as a plain reason for the step it stopped at; the raw
     * message goes to the log. A subclass can say more about its own connection's errors.
     */
    protected open fun setupFailed(e: IOException): ConnectFailedException {
        log("Set-up stopped: ${e.message ?: e.javaClass.simpleName}")
        return ConnectFailedException(ConnectFailure.duringSetup(adapterAnswered, carAnswered), e)
    }

    /**
     * Reset, identify the chip ([adapterInfo]) and set the adapter up. Settings a clone refuses are worked
     * around and logged; only echo off is required.
     * @throws IOException when echo can't be turned off or the car doesn't answer.
     */
    private fun initialise() {
        starting = true
        try {
            identifyAndSetUp()
        } finally {
            starting = false
        }
    }

    private fun identifyAndSetUp() {
        val reset = send("ATZ", timing.resetMs)
        elmVersion = reset.lines().firstOrNull { it.contains("ELM", true) }?.trim() ?: "ELM327"
        // known before the first settle: a banner that came late leaves no name, and settle() then asks for
        // two equal answers in a row instead
        val bannerName = AdapterChip.resetName(reset)
        adapterName = bannerName
        // echoed requests would be read as replies, so this is the one setting the app can't do without
        if (ask(AdapterChip.ECHO_OFF) == Answer.REFUSED) {
            log("The adapter refused to turn echo off (${AdapterChip.ECHO_OFF}), so its replies can't be read")
            throw ConnectFailedException(ConnectFailure.NOT_AN_ADAPTER)
        }
        val identity = if (bannerName != null) {
            AdapterChip.adapterName(send(AdapterChip.IDENTIFY, timing.settingMs))?.let { adapterName = it }
            reset
        } else {
            // the banner came too late (or never): what the adapter answers to ATI says the same, but only once
            // settle() has confirmed it (two equal answers and quiet after), since a single one may be a leftover
            if (settle()) adapterName.orEmpty() else ""
        }
        if (bannerName == null) AdapterChip.claimedVersion(identity)?.let { elmVersion = identity }
        update { AdapterChip.Findings(identity) }
        trySetting(AdapterChip.LINEFEEDS_OFF, "replies keep their line feeds, which the app skips")
        // OBDLink/STN chips name themselves; anything else should answer "?"
        var firmware = send(AdapterChip.FIRMWARE_ID, timing.settingMs)
        // a muddled answer (a search, a timeout, a leftover): get back in step and ask once more
        if (!AdapterChip.isClearFirmwareReply(firmware) && settle()) firmware = send(AdapterChip.FIRMWARE_ID, timing.settingMs)
        val device = if (AdapterChip.stnFirmware(firmware) != null) send(AdapterChip.DEVICE_ID, timing.settingMs) else null
        update { it.copy(firmware = firmware, device = device) }
        trySetting(AdapterChip.SPACES_OFF, "replies keep their spaces, which the app removes")
        trySetting(AdapterChip.HEADERS_OFF, "headers stay as they are (off after a reset)")
        trySetting(AdapterChip.TIMING_NORMAL, "the adapter keeps its own reply timing")
        if (AdapterChip.shouldCheckActivityMonitor(identity, firmware)) checkActivityMonitor()
        send("ATSP0", timing.settingMs)  // automatic protocol detection
        // First real request makes the adapter search for the car's protocol (can take ~10 s)
        val r = send("0100", timing.searchMs)
        // a newer car may answer only OBD on UDS: asked only when 0100 got no classic answer, and only of an
        // adapter that has answered something (a mute one would just wait out every probe, about 11 s)
        usesObdOnUds = adapterAnswered && ObdOnUds.detect(r, { cmd, timeout -> send(cmd, timeout) }, log)
        if (ObdParser.isError(r) && !usesObdOnUds) throw carDidNotAnswer(r)
        carAnswered = true
        protocol = readProtocol() ?: UNKNOWN_PROTOCOL.also {
            log("Couldn't read which protocol the car uses (ATDPN): treated as unknown, so as not CAN, until it reconnects")
        }
        if (usesObdOnUds && protocol == UNKNOWN_PROTOCOL) {
            // the car answered 22 F400, but the adapter won't say on which protocol, so its answers can't be read
            log("The car answered OBD on UDS, but the adapter didn't say which protocol (ATDPN): can't carry on")
            throw ConnectFailedException(ConnectFailure.ADAPTER_STOPPED)
        }
        if (usesObdOnUds && !isCan) {
            // OBD on UDS runs on ISO 15765-4 CAN only (and the app reads its answers as CAN frames)
            log("A 22 F400 answer came on protocol $protocol, which isn't CAN: not taken as OBD on UDS")
            usesObdOnUds = false
            // after the probes (the search found nothing) there's no classic car to carry on with
            if (ObdParser.isError(r)) throw carDidNotAnswer(r)
        }
        // the faster timing is checked with 0100, which an OBD-on-UDS car doesn't answer
        if (!usesObdOnUds && AdapterChip.timingFor(firmware) == AdapterChip.TIMING_FAST) useFastTiming(AdapterChip.answeringComputers(r))
        adapterInfo?.let { log(it.summary) }
        log("Protocol: $protocol (${if (isCan) "CAN" else "legacy"})" + if (usesObdOnUds) ", OBD on UDS (SAE J1979-2)" else "")
    }

    /**
     * The failure when the car didn't answer the first request (0100). The raw reply (NO DATA, UNABLE TO CONNECT,
     * BUS INIT: ...ERROR) is for the log, not the message.
     */
    private fun carDidNotAnswer(r: String): ConnectFailedException {
        log("The car didn't answer the first request (0100): ${r.trim().replace("\n", " | ").ifEmpty { "nothing" }}")
        return ConnectFailedException(ConnectFailure.carSilent(adapterAnswered))
    }

    /** ATDPN's protocol number, asked once more after getting back in step; null when no clear answer came. */
    private fun readProtocol(): String? {
        AdapterChip.protocolNumber(send("ATDPN", timing.protocolMs))?.let { return it }
        if (!settle()) return null
        return AdapterChip.protocolNumber(send("ATDPN", timing.protocolMs))
    }

    /** Read-only ATAMC: a genuine v2.x prints a count, a clone of the v1.4 firmware answers "?". */
    private fun checkActivityMonitor() {
        val cmd = AdapterChip.ACTIVITY_COUNT
        when (ask(cmd) { AdapterChip.activityAnswer(it) }) {
            Answer.REFUSED -> { noteRefused(cmd); log("Adapter refused $cmd, which an ELM327 v2.0 or later has") }
            Answer.NO_ANSWER, null -> log("Adapter gave no clear answer to $cmd: not counted either way")
            Answer.ACCEPTED -> Unit
        }
    }

    /**
     * ATAT2 on chips whose manual lists it (STN): shorter waits after the last reply. Set only once the car
     * has answered with ATAT1, then checked with one more 0100: if fewer computers answer than the
     * [answeringBefore] that did with ATAT1 (a slower second computer cut off), ATAT1 goes back. The check is
     * one 0100, so a computer that's only sometimes slow can slip through; every doubt falls back to ATAT1,
     * which is the safe direction (slower, never missing a reply).
     */
    private fun useFastTiming(answeringBefore: Int) {
        when (trySetting(AdapterChip.TIMING_FAST, "staying on ${AdapterChip.TIMING_NORMAL}")) {
            Answer.ACCEPTED -> Unit
            // no clear answer: it may have taken, so put the usual timing back to be sure
            Answer.NO_ANSWER -> { backToNormalTiming(); return }
            Answer.REFUSED, null -> return
        }
        val reply = send("0100")
        val answering = AdapterChip.answeringComputers(reply)
        if (ObdParser.isError(reply) || answering < answeringBefore) {
            backToNormalTiming()
            log("With ${AdapterChip.TIMING_FAST} $answering computer(s) answered, with ${AdapterChip.TIMING_NORMAL} " +
                "$answeringBefore: back to ${AdapterChip.TIMING_NORMAL}")
            return
        }
        update { it.copy(fastTiming = true) }
    }

    private fun backToNormalTiming() {
        if (!isRefused(AdapterChip.TIMING_NORMAL)) send(AdapterChip.TIMING_NORMAL, timing.settingMs)
    }

    override fun <T> engineOnly(block: () -> T): T {
        if (!isCan) return block()
        return addressed(AdapterChip.engineTarget(is29bit), "the engine",
            "may be asking every computer (long replies may overflow a cheap adapter)", remember = true) { block() }
    }

    /**
     * Like [engineOnly], for any 11-bit computer; on another protocol nothing is switched and [block] gets false.
     * A refusal here isn't remembered: one computer's header refused (say ATSH7E0 while the adapter was busy)
     * mustn't turn off the engine-only addressing the VIN read relies on.
     */
    override fun <T> toComputer(target: AdapterChip.CanTarget, block: (addressed: Boolean) -> T): T {
        if (!isCan || is29bit) return block(false)
        return addressed(target, "that computer", "that computer isn't asked", remember = false, block)
    }

    /**
     * Run [block] with requests sent to [target] and only its replies taken; [block] gets whether the adapter
     * confirmed the request header. Whatever was sent is undone afterwards, also when [block] throws.
     * @param who the computer in words, for the log ("the engine").
     * @param headerFallback what happens when the header doesn't take, for the log.
     * @param remember note a refused setting in [adapterInfo] (and don't send it again); see [trySetting].
     */
    private fun <T> addressed(
        target: AdapterChip.CanTarget,
        who: String,
        headerFallback: String,
        remember: Boolean,
        block: (addressed: Boolean) -> T,
    ): T {
        // null = not sent. Set inside the try, so whatever was sent is undone even if setting up fails part-way
        var header: Answer? = null
        var filter: Answer? = null
        try {
            // a physical request to the computer: on its own this already means only it answers
            header = trySetting(target.header, headerFallback, remember)
            // and listen only to its reply address, so other computers' frames can't fill the adapter. There's
            // always a way back: the switch-back commands are never remembered as refused, so they're always sent.
            if (header == Answer.ACCEPTED) filter = trySetting(target.filter, "asking $who only, without a reply filter", remember)
            return block(header == Answer.ACCEPTED)
        } finally {
            // whatever was sent is undone, whatever its reply was: an unclear reply may still have taken
            switchBack(buildList {
                if (filter != null) add(AdapterChip.CLEAR_FILTERS to "other computers' replies stay filtered out")
                if (header != null) add(listOf(target.broadcast) to "requests still go to $who only")
            })
        }
    }

    /**
     * After a laptop used the bridge: echo, linefeeds, spaces, headers and timing back to the app's, and on
     * CAN every reply address and broadcast requests again (laptop tools set ATSH and ATCRA).
     *
     * Each command is asked like a setting ([ask]: a muddled reply, such as STOPPED from a monitor the laptop
     * left running, is settled and asked again) but a refusal isn't remembered. One that still gets no clear
     * answer is logged and the rest go on. When the adapter can't be brought back in step, or no time is left
     * for another step ([Timing.restoreStepsWithinMs], so the whole thing fits the bridge's 15 s wait), it stops
     * and [formatRestorePending] stays true: the controller then ends the connection like a dropped link, and the
     * reconnect's ATZ resets whatever the laptop changed.
     */
    override fun restoreFormat() {
        formatRestorePending = true
        val started = System.nanoTime()
        fun timeLeft() = (System.nanoTime() - started) / NANOS_PER_MS < timing.restoreStepsWithinMs
        val timingCmd = if (adapterInfo?.fastTiming == true) AdapterChip.TIMING_FAST else AdapterChip.TIMING_NORMAL
        val settings = listOf(AdapterChip.ECHO_OFF, AdapterChip.LINEFEEDS_OFF, AdapterChip.SPACES_OFF, AdapterChip.HEADERS_OFF, timingCmd)
        for (cmd in settings.filterNot { isRefused(it) }) {
            if (!timeLeft()) return stopRestoring(cmd)
            when (ask(cmd)) {
                Answer.ACCEPTED -> Unit
                Answer.REFUSED, Answer.NO_ANSWER -> log("The adapter gave no clear answer to $cmd after the bridge; going on")
                null -> return stopRestoring(cmd)
            }
        }
        if (!timeLeft()) return stopRestoring("ATDPN")
        val p = AdapterChip.protocolNumber(send("ATDPN", timing.protocolMs))
        if (p != null) protocol = p else log("Couldn't read the protocol after the bridge: kept $protocol")
        if (isCan) {
            val steps = listOf(
                AdapterChip.CLEAR_FILTERS to "a laptop's reply filter stays on",
                listOf(AdapterChip.engineTarget(is29bit).broadcast) to "requests still go where the laptop sent them",
            )
            for ((commands, consequence) in steps) {
                if (!undo(commands, consequence, ::timeLeft)) return stopRestoring(commands.first())
            }
        }
        formatRestorePending = false
    }

    private fun stopRestoring(at: String) {
        log("Stopped putting the adapter back after the bridge at $at: the app reconnects to reset it")
    }

    /**
     * Send the optional setting [cmd] unless the adapter refused it before. A refusal (a clean "?" twice, see
     * [ask]) is remembered (see [adapterInfo]) and logged with [fallback], what happens instead.
     * @param remember false: a refusal is only logged, not remembered (it's still skipped if remembered before).
     * @return how the adapter answered (NO_ANSWER also when it's out of step), or null when it wasn't sent.
     */
    private fun trySetting(cmd: String, fallback: String, remember: Boolean = true): Answer? {
        if (isRefused(cmd)) return null
        val answer = ask(cmd) ?: Answer.NO_ANSWER
        when (answer) {
            Answer.REFUSED -> { if (remember) noteRefused(cmd); log("Adapter refused $cmd: $fallback") }
            Answer.NO_ANSWER -> log("Adapter gave no clear answer to $cmd: $fallback")
            Answer.ACCEPTED -> Unit
        }
        return answer
    }

    /**
     * Send [cmd] and judge the reply with [judge]. Anything but a clear yes is checked: a "?" may be the
     * leftover of an interrupted command and no answer one still on its way, so replies are first brought
     * back in step ([settle]) and [cmd] is sent once more; only that clean second reply counts.
     * @return the answer, or null when the adapter couldn't be brought back in step (busy, or gone).
     */
    private fun ask(cmd: String, judge: (String) -> Answer = { AdapterChip.answer(it, cmd) }): Answer? {
        val first = judge(send(cmd, timing.settingMs))
        if (first == Answer.ACCEPTED) return first
        // a clean "?" is the adapter refusing, not a sign of being out of step: no need to wait for late replies
        if (!settle(checkQuiet = first != Answer.REFUSED)) return null
        return judge(send(cmd, timing.settingMs))
    }

    /**
     * Ask the adapter its name until it answers with it, so whatever it was still printing ("STOPPED", a
     * late reply, a "?" for the rest of an interrupted command) is taken by these rather than by a real
     * command. With the name not known yet, one clean answer may still be the previous command's late reply,
     * so two equal clean answers in a row are needed, and the name is learned from them. At most
     * [SETTLE_TRIES] tries of [Timing.settingMs], so this can't hold the worker for long.
     * @param checkQuiet also make sure no reply is still on its way after one that looks settled
     *   ([quietAfterReply]); false when nothing suggests replies are late.
     * @return false when it never answered like itself.
     */
    private fun settle(checkQuiet: Boolean = true): Boolean {
        var previous: List<String>? = null
        for (attempt in 1..SETTLE_TRIES) {
            // a moment between tries: whatever is still on its way arrives, and the next send drains it
            if (attempt > 1) Thread.sleep(timing.settlePauseMs)
            val sentAt = System.nanoTime()
            val reply = send(AdapterChip.IDENTIFY, timing.settingMs)
            val roundTripMs = (System.nanoTime() - sentAt) / NANOS_PER_MS
            fun quiet() = !checkQuiet || quietAfterReply(roundTripMs)
            val name = adapterName
            if (name != null) {
                if (AdapterChip.isSettled(reply, name) && quiet()) return true
                continue
            }
            val clean = AdapterChip.cleanIdentify(reply)
            if (clean != null && clean == previous && quiet()) {
                adapterName = AdapterChip.adapterName(reply)
                return true
            }
            previous = clean
        }
        log("The adapter's replies are out of step: it didn't answer ${AdapterChip.IDENTIFY} like itself")
        return false
    }

    /**
     * After an ATI answer that looks right: nothing more may arrive. When the adapter's round trip is longer
     * than the settle pause, that answer was the previous ATI's and this one's is still on its way. It comes
     * about one try later (the answered send's [roundTripMs] plus the pause), so the wait is twice the round
     * trip plus the pause, never more than [Timing.settingMs]. Anything that arrives is dropped and the try
     * doesn't count. Only after an unclear reply, so it costs nothing on a clean connection.
     * The drain is partial on purpose: a reply still arriving after it is dropped by the next send, which
     * empties the input before writing.
     * @return true if nothing arrived.
     */
    @Synchronized
    private fun quietAfterReply(roundTripMs: Long): Boolean {
        val inp = input ?: return false
        val waitMs = (2 * roundTripMs + timing.settlePauseMs).coerceAtMost(timing.settingMs)
        val deadline = System.nanoTime() + waitMs * NANOS_PER_MS
        while (System.nanoTime() - deadline < 0) {
            if (inp.available() > 0) {
                Thread.sleep(timing.settlePauseMs) // let the rest of it come, then drop what's there
                while (inp.available() > 0) inp.read()
                return false
            }
            Thread.sleep(POLL_SLEEP_MS)
        }
        return true
    }

    /**
     * Undo settings: each step is a list of commands, the first the adapter takes wins. Each step is tried on
     * its own, so one not taking doesn't skip the next. Stops when the adapter can't be brought back in step,
     * or the connection is gone; never throws, so an engine-only read's own error comes through.
     */
    private fun switchBack(steps: List<Pair<List<String>, String>>) {
        try {
            for ((commands, consequence) in steps) {
                if (!undo(commands, consequence)) return
            }
        } catch (e: IOException) {
            log("Couldn't switch the adapter back to all computers: ${e.message}")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt() // keep the flag for whoever is stopping this thread
            log("Switching the adapter back to all computers was interrupted")
        }
    }

    /**
     * One step of [switchBack] or [restoreFormat]. Never remembered as refused: the way back must always be tried.
     * [timeLeft] is checked before each command (the restore has a deadline). False = stop.
     */
    private fun undo(commands: List<String>, consequence: String, timeLeft: () -> Boolean = { true }): Boolean {
        for (cmd in commands) {
            if (!timeLeft()) {
                log("Stopped switching back at $cmd: out of time, so $consequence for now")
                return false
            }
            when (ask(cmd)) {
                Answer.ACCEPTED -> return true
                Answer.REFUSED, Answer.NO_ANSWER -> continue
                null -> {
                    log("Stopped switching back at $cmd: the adapter isn't answering clearly, so $consequence for now")
                    return false
                }
            }
        }
        log("The adapter didn't take ${commands.joinToString(" or ")}: $consequence until it reconnects")
        return true
    }

    private fun isRefused(cmd: String) = findings?.let { cmd in it.refusedAtStart || cmd in it.refusedLater } == true

    /** Remember a refusal: while connecting it counts towards the verdict, later it's only worked around. */
    // on a closed link update() drops this on purpose: a closed link has no adapter info to add to
    private fun noteRefused(cmd: String) = update {
        when {
            cmd in it.refusedAtStart || cmd in it.refusedLater -> it
            starting -> it.copy(refusedAtStart = it.refusedAtStart + cmd)
            else -> it.copy(refusedLater = it.refusedLater + cmd)
        }
    }

    /**
     * Change what's known about the adapter and work [adapterInfo] out again. Not once closed: [close] clears
     * them under the same lock after letting go of the streams, so a closed link never gets them back.
     */
    private fun update(change: (AdapterChip.Findings) -> AdapterChip.Findings) = synchronized(findingsLock) {
        if (output == null) return@synchronized
        val now = change(findings ?: AdapterChip.Findings(reset = ""))
        findings = now
        adapterInfo = AdapterChip.identify(now)
    }

    override fun readVoltage(timeoutMs: Long): AdapterVoltage = AdapterChip.voltage(send(AdapterChip.READ_VOLTAGE, timeoutMs))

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
                    adapterAnswered = true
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
        /** ATDPN, as before the AT timeout was shortened: a wrong answer here would last the whole session. */
        const val PROTOCOL_TIMEOUT_MS = 4_000L
        /**
         * No new [restoreFormat] step starts after this. One step takes at most about 9.5 s (a setting that times
         * out, three settle tries each with its quiet wait and the pause to drain a late reply, and the second
         * try), so the restore ends inside the bridge's 15 s wait.
         */
        const val RESTORE_STEPS_WITHIN_MS = 4_000L
        /** What [protocol] is when the adapter didn't say: not CAN. */
        const val UNKNOWN_PROTOCOL = "?"
        const val SEARCH_TIMEOUT_MS = 15_000L
        const val POLL_SLEEP_MS = 5L
        /** AT and ST commands: a real chip answers in milliseconds; this leaves room for Bluetooth's delays. */
        const val SETTING_TIMEOUT_MS = 1_000L
        /** Between tries to get back in step: whatever is still on its way arrives meanwhile. */
        const val SETTLE_PAUSE_MS = 300L
        const val SETTLE_TRIES = 3
        const val NANOS_PER_MS = 1_000_000L
    }
}
