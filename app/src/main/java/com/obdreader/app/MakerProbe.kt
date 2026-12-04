package com.obdreader.app

import java.io.IOException
import java.util.Locale

/**
 * Finding a car's manufacturer-specific values (issue #5). Car makers don't publish them, and the
 * lists that circulate differ by engine, gearbox and year, so the app first asks the car itself.
 * The probe asks the engine and gearbox computers which identifiers they answer, using only the two
 * read services (Mode 21 "read by local identifier", older Hyundai/Kia; Mode 22 "read by identifier",
 * UDS), then samples the ones that answered next to standard readings, so each byte can be matched to
 * a real value (a byte that follows coolant temperature, one that changes with the gear lever…).
 * Nothing it sends changes anything in the car: [isReadOnly] guards every request.
 *
 * Pure (an [ObdLink] and the clock only), so it runs on a computer against the demo car.
 * 11-bit CAN only; the caller checks.
 */
object MakerProbe {

    /** A computer to ask: requests go to [request], replies come from [reply] (11-bit CAN ids). */
    data class Target(val name: String, val request: String, val reply: String) {
        override fun toString() = "$name ($request → $reply)"
    }

    val ENGINE = Target("Engine", "7E0", "7E8")
    val GEARBOX = Target("Gearbox", "7E1", "7E9")
    val TARGETS = listOf(ENGINE, GEARBOX)

    const val READ_BY_LOCAL_ID = 0x21
    const val READ_BY_ID = 0x22
    private const val POSITIVE_OFFSET = 0x40
    private const val NEGATIVE = 0x7F
    /** "Busy, the answer follows": not the answer itself. */
    private const val RESPONSE_PENDING = 0x78
    private const val SERVICE_NOT_SUPPORTED = 0x11
    private const val SERVICE_NOT_SUPPORTED_IN_SESSION = 0x7F

    /** Mode 21 local identifiers 01–FF. */
    val LOCAL_IDS: List<String> = (0x01..0xFF).map { "21%02X".format(it) }
    /** Mode 22: 0100–01FF (where Hyundai/Kia keep live data blocks) and F180–F19F (part numbers, VIN…). */
    val IDS: List<String> = ((0x0100..0x01FF) + (0xF180..0xF19F)).map { "22%04X".format(it) }

    /** Standard values sampled next to the probed ones, to match bytes against. */
    val REFERENCE_PIDS = listOf(Pids.RPM, Pids.SPEED, 0x05, 0x0F, 0x11, 0x04)

    /** A target that answers none of its first this-many requests isn't there (e.g. no gearbox computer). */
    const val ABSENT_AFTER = 3
    /** Most identifiers sampled; the probe lists the rest without sampling them. */
    const val MAX_SAMPLED = 24
    const val SAMPLE_ROUNDS = 20
    const val REQUEST_TIMEOUT_MS = 2_000L

    /** True only for a well-formed Mode 21 (1 id byte) or Mode 22 (2 id bytes) request. */
    fun isReadOnly(command: String): Boolean {
        val c = command.uppercase()
        if (c.isEmpty() || !c.all(ObdParser::isHex)) return false
        return when (c.take(2).toIntOrNull(16)) {
            READ_BY_LOCAL_ID -> c.length == 4
            READ_BY_ID -> c.length == 6
            else -> false
        }
    }

    /** BUSY = only "busy, the answer follows" came back in time: the computer is there, no answer yet. */
    enum class Outcome { DATA, REFUSED, BUSY, NO_ANSWER }

    /**
     * What [command] got back: [data] = the bytes after the echoed service and identifier; [nrc] = why it
     * was refused; [complete] = false when a long answer came cut short or with a frame missing.
     */
    class Answer(val command: String, val outcome: Outcome, val data: IntArray = IntArray(0), val nrc: Int? = null,
                 val complete: Boolean = true)

    /** Read the reply (captured with headers on) to [command] from [target]. */
    fun answer(command: String, raw: String, target: Target): Answer {
        val request = ObdParser.hexToBytes(command)
        val messages = Diagnostics.messages(raw, isCan = true, is29bit = false).filter { it.header == target.reply }
        val positive = messages.firstOrNull { m ->
            m.data.size >= request.size && m.data[0] == request[0] + POSITIVE_OFFSET &&
                (1 until request.size).all { m.data[it] == request[it] }
        }
        if (positive != null) {
            return Answer(command, Outcome.DATA, positive.data.copyOfRange(request.size, positive.data.size), complete = positive.complete)
        }
        val refusal = messages.lastOrNull { m ->
            m.data.size >= 3 && m.data[0] == NEGATIVE && m.data[1] == request[0] && m.data[2] != RESPONSE_PENDING
        }
        if (refusal != null) return Answer(command, Outcome.REFUSED, nrc = refusal.data[2])
        val busy = messages.any { m -> m.data.size >= 3 && m.data[0] == NEGATIVE && m.data[1] == request[0] && m.data[2] == RESPONSE_PENDING }
        return Answer(command, if (busy) Outcome.BUSY else Outcome.NO_ANSWER)
    }

    /** The computer says it doesn't do this service at all: the rest of its identifiers needn't be asked. */
    fun serviceUnsupported(a: Answer) =
        a.outcome == Outcome.REFUSED && (a.nrc == SERVICE_NOT_SUPPORTED || a.nrc == SERVICE_NOT_SUPPORTED_IN_SESSION)

    /** A refusal code in words (ISO 14229 negative response codes). */
    fun refusalText(nrc: Int?): String = when (nrc) {
        0x10 -> "general reject"
        0x11 -> "service not supported"
        0x12 -> "not supported"
        0x13 -> "wrong length"
        0x22 -> "conditions not correct"
        0x31 -> "out of range"
        0x33 -> "security access denied"
        0x7E -> "not supported in this session"
        0x7F -> "service not supported in this session"
        RESPONSE_PENDING -> "busy, no answer in time"
        null -> "no reason given"
        else -> "code %02X".format(nrc)
    }

    /** Commands as ranges of consecutive identifiers: "2110–211F, 2130". Same service and length only. */
    fun ranges(commands: List<String>): String {
        val sorted = commands.distinct().sortedWith(compareBy({ it.length }, { it.toLong(16) }))
        val out = mutableListOf<String>()
        var start = 0
        for (i in sorted.indices) {
            val next = sorted.getOrNull(i + 1)
            val continues = next != null && next.length == sorted[i].length && next.toLong(16) == sorted[i].toLong(16) + 1
            if (continues) continue
            out += if (start == i) sorted[i] else "${sorted[start]}–${sorted[i]}"
            start = i + 1
        }
        return out.joinToString(", ")
    }

    /** At least [MIN_TEXT] bytes, three quarters of them printable: likely a part number or VIN. */
    fun looksLikeText(bytes: IntArray) = bytes.size >= MIN_TEXT && bytes.count { it in 0x20..0x7E } * 4 >= bytes.size * 3

    private const val MIN_TEXT = 4

    fun hex(bytes: IntArray): String = bytes.joinToString(" ") { "%02X".format(it) }

    /** Printable bytes as text, the rest as "." (part numbers and VINs show up this way). */
    fun ascii(bytes: IntArray): String = bytes.joinToString("") { if (it in 0x20..0x7E) it.toChar().toString() else "." }

    // ------------------------------------------------------------------ results and report

    class Found(val target: Target, val answer: Answer)

    /** One sampling round: [timeMs] since the start, standard readings by PID, probed bytes by "7E0 2101". */
    class Sample(val timeMs: Long, val reference: Map<Int, Double?>, val batteryV: Double?, val bytes: Map<String, IntArray?>)

    class Result(
        val found: List<Found>,
        /** Per target: refusal code → commands refused with it. */
        val refused: Map<Target, Map<Int?, List<String>>>,
        /** Per target: commands that got no answer at all. */
        val silent: Map<Target, List<String>>,
        /** Per target and service: skipped after the computer said it doesn't do that service. */
        val skipped: Map<Target, List<Int>>,
        /** Per target and service: no answer to its first [ABSENT_AFTER] requests, so the rest weren't asked. */
        val silentServices: Map<Target, List<Int>>,
        val absent: List<Target>,
        val sampled: List<Found>,
        val samples: List<Sample>,
        /** The adapter confirmed it's back to every computer; false = reconnect to be sure. */
        val restored: Boolean,
        /** Why sampling stopped before its last round; null = it didn't. */
        val samplingEnded: String? = null,
        /** Things worth knowing about this adapter (e.g. a setting it refused). */
        val notes: List<String> = emptyList(),
        /** The link broke while sampling (the discovery is still whole): the caller treats it as a lost connection. */
        val linkError: IOException? = null,
    )

    fun key(f: Found) = "${f.target.request} ${f.answer.command}"

    /** The probe in words, for the person mapping the values. [intro] lines go first (car, adapter, VIN). */
    fun report(r: Result, intro: List<String>): String = buildString {
        intro.forEach { appendLine(it) }
        appendLine()
        for (t in TARGETS) {
            appendLine("== $t")
            if (t in r.absent) { appendLine("Didn't answer: no such computer, or it doesn't do these services."); appendLine(); continue }
            val found = r.found.filter { it.target == t }
            appendLine("Answered: ${found.size}")
            for (f in found) {
                val d = f.answer.data
                val cut = if (f.answer.complete) "" else "  (cut short or a frame missing: don't read by position)"
                appendLine("  ${f.answer.command}  ${d.size} bytes  ${hex(d)}$cut")
                if (looksLikeText(d)) appendLine("        text: ${ascii(d)}")
            }
            r.skipped[t].orEmpty().forEach { appendLine("Service %02X: not supported, rest not asked".format(it)) }
            r.silentServices[t].orEmpty().forEach { appendLine("Service %02X: no answer to the first $ABSENT_AFTER, rest not asked".format(it)) }
            r.refused[t].orEmpty().forEach { (nrc, cmds) -> appendLine("Refused (${refusalText(nrc)}): ${ranges(cmds)}") }
            r.silent[t].orEmpty().takeIf { it.isNotEmpty() }?.let { appendLine("No answer: ${ranges(it)}") }
            appendLine()
        }
        r.notes.forEach { appendLine("Note: $it") }
        r.samplingEnded?.let { appendLine("Sampling ended early after ${r.samples.size} rounds: $it") }
        appendLine("Sampled ${r.sampled.size} of ${r.found.size} in ${r.samples.size} rounds (see the _samples.csv file);")
        appendLine("identification answers (22F1xx) aren't sampled, and ones that read as text come last.")
        appendLine("Each row's time is when its round began.")
    }

    /** One row per sampling round: time, standard readings, battery, then each probed answer as hex bytes. */
    fun samplesCsv(r: Result): String = buildString {
        val refs = REFERENCE_PIDS.map { p -> Pids.LIVE.firstOrNull { it.pid == p } }
        val header = listOf("time_s") + refs.mapIndexed { i, p -> p?.let { "${it.label} (${it.unit})" } ?: "PID %02X".format(REFERENCE_PIDS[i]) } +
            "Battery (V)" + r.sampled.map(::key)
        appendLine(header.joinToString(",") { csv(it) })
        for (s in r.samples) {
            val cells = listOf(String.format(Locale.US, "%.1f", s.timeMs / 1000.0)) +
                REFERENCE_PIDS.map { p -> s.reference[p]?.let { String.format(Locale.US, "%.1f", it) }.orEmpty() } +
                (s.batteryV?.let { String.format(Locale.US, "%.1f", it) }.orEmpty()) +
                r.sampled.map { f -> s.bytes[key(f)]?.let(::hex).orEmpty() }
            appendLine(cells.joinToString(",") { csv(it) })
        }
    }

    private fun csv(cell: String) = if (cell.any { it == ',' || it == '"' || it == '\n' }) "\"${cell.replace("\"", "\"\"")}\"" else cell

    // ------------------------------------------------------------------ report files

    /** Report and samples file names for a run started at [stamp] ("20261204-134816"). */
    fun fileNames(prefix: String, stamp: String) = listOf("$prefix$stamp.txt", "$prefix${stamp}_samples.csv")

    /** File names grouped by run (report with its samples), newest first; other names are left out. */
    fun runs(names: List<String>, prefix: String): List<List<String>> {
        val ours = Regex(Regex.escape(prefix) + """\d{8}-\d{6}(\.txt|_samples\.csv)""")
        return names.filter { ours.matches(it) }
            .groupBy { it.removeSuffix(".txt").removeSuffix("_samples.csv") }
            .toSortedMap(compareByDescending { it }).values.map { it.sorted() }
    }

    /**
     * Which files to delete so only the [keep] newest runs stay. The run [justWritten] (its base name)
     * is never deleted, even if the clock went back and it sorts as the oldest.
     */
    fun toDelete(names: List<String>, prefix: String, keep: Int, justWritten: String): List<String> {
        val all = runs(names, prefix)
        val mine = all.filter { run -> run.any { it.removeSuffix(".txt").removeSuffix("_samples.csv") == justWritten } }
        return (mine + (all - mine.toSet()).take((keep - mine.size).coerceAtLeast(0))).let { kept ->
            (all - kept.toSet()).flatten()
        }
    }

    // ------------------------------------------------------------------ asking the car

    /**
     * The probe ended early for a reason that isn't a broken link: cancelled, or the car went quiet.
     * [restored] = the adapter confirmed it's back to every computer (false after a cancel: not tried).
     */
    class Stopped(message: String, val restored: Boolean = false, cause: Throwable? = null) : Exception(message, cause)

    /**
     * Ask [link] (11-bit CAN) about every target, then sample what answered. Turns reply headers on
     * first, and puts the adapter back to broadcast requests, all replies and headers off when done, also
     * on failure ([Result.restored] / [Stopped.restored] say whether it confirmed that).
     * If sampling ends early for any reason but the user's, the discovery and the rounds so far are
     * kept ([Result.samplingEnded] says why; [Result.linkError] if the link broke).
     * [localIds] and [ids] can be narrowed (checks); [progress] gets one line per stage; [stop] is asked
     * before every request (true = the user disconnected or connected elsewhere); [pause] waits between
     * attempts to settle a busy adapter; [screen] gets the one line the user should see while it runs
     * (when to rev and move the lever).
     * @throws IOException when the link fails before sampling (the caller treats it as a lost connection).
     * @throws Stopped when [stop] says so, or during discovery: nothing answers any more (ignition off?),
     *   the adapter won't turn headers on ([NO_HEADERS]), switch computers ([NO_ADDRESS]) or settle ([NO_SETTLE]).
     */
    fun run(
        link: ObdLink,
        progress: (String) -> Unit,
        localIds: List<String> = LOCAL_IDS,
        ids: List<String> = IDS,
        rounds: Int = SAMPLE_ROUNDS,
        // monotonic, like the link's own wait: a clock set from the network mustn't hide a timeout
        clock: () -> Long = { System.nanoTime() / NANOS_PER_MS },
        stop: () -> Boolean = { false },
        pause: (Long) -> Unit = { Thread.sleep(it) },
        screen: (String) -> Unit = {},
    ): Result {
        val asker = Asker(link, stop, clock, pause)
        val d = try {
            asker.learnName()
            // headers on: every reply says which computer sent it (put back off by finish)
            // tried twice like every setting: a stray late reply to ATI can't cost the run
            if (!asker.confirmed("ATH1")) throw Stopped(NO_HEADERS)
            discover(asker, progress, localIds, ids)
        } catch (e: Stopped) {
            // the user let go of this adapter: it's being closed, so don't keep it busy putting it back
            if (stop()) throw e
            throw Stopped(e.message ?: QUIET, restored = finish(asker, link, progress), cause = e)
        } catch (e: Throwable) {
            finish(asker, link, progress) // the error on its way out says what happened
            throw e
        }
        val sampled = pickSamples(d.found)
        val samples = mutableListOf<Sample>()
        var ended: String? = null
        var linkError: IOException? = null
        if (sampled.isNotEmpty()) {
            val now = "Sampling ${sampled.size} values now: rev a little, then move the gear lever"
            progress(now)
            screen(now) // the moment the user acts
            try {
                sample(asker, sampled, rounds, clock, samples)
            } catch (e: Stopped) {
                if (stop()) throw e
                ended = (e.message ?: QUIET).removeSuffix(STOPPED_SUFFIX)
                progress("Sampling ended after ${samples.size} of $rounds rounds: $ended")
            } catch (e: IOException) {
                // a dropout while the user revs is likely on a cheap adapter: the discovery is already whole
                linkError = e
                ended = LINK_LOST
                progress("Sampling ended after ${samples.size} of $rounds rounds: $LINK_LOST (${e.message})")
            } catch (e: Throwable) {
                finish(asker, link, progress)
                throw e
            }
        }
        return Result(d.found, d.refused, d.silent, d.skipped, d.silentServices, d.absent, sampled, samples,
            // nothing to put back over a broken link: the caller reconnects
            restored = linkError == null && finish(asker, link, progress), samplingEnded = ended,
            notes = asker.notes.toList(), linkError = linkError)
    }

    /**
     * Put the adapter back ([broadcast]), settling it first if the last request ran out of time; true if
     * confirmed. An adapter that has shown it's out of step isn't trusted to confirm anything: false, so
     * the app reconnects (ATZ is the only reliable reset then).
     */
    private fun finish(asker: Asker, link: ObdLink, log: (String) -> Unit): Boolean {
        if (asker.userLeft()) return false // being closed: nothing to put back
        val inStep = try {
            asker.inStep()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt() // keep the flag for whoever is stopping this thread
            return false
        } catch (e: Exception) {
            // never throws: a finished probe's results are kept whatever happens here
            log("Couldn't settle the adapter before putting it back: ${e.message}")
            return false
        }
        if (asker.userLeft()) return false // left while it was settling: not the adapter's fault
        if (!inStep) { log("The adapter is out of step: not putting it back, so the app reconnects to reset it"); return false }
        return broadcast(link, log)
    }

    private class Discovery {
        val found = mutableListOf<Found>()
        val refused = mutableMapOf<Target, MutableMap<Int?, MutableList<String>>>()
        val silent = mutableMapOf<Target, MutableList<String>>()
        val skipped = mutableMapOf<Target, MutableList<Int>>()
        val silentServices = mutableMapOf<Target, MutableList<Int>>()
        val absent = mutableListOf<Target>()
    }

    private fun discover(asker: Asker, progress: (String) -> Unit, localIds: List<String>, ids: List<String>): Discovery {
        val d = Discovery()
        for (t in TARGETS) {
            progress("Asking the ${t.name.lowercase()} computer…")
            asker.address(t)
            val services = listOf(localIds, ids).filter { it.isNotEmpty() }
            for (commands in services) {
                val service = commands.first().take(2).toInt(16)
                var heard = false
                for ((i, cmd) in commands.withIndex()) {
                    val a = asker.ask(t, cmd)
                    if (a.outcome != Outcome.NO_ANSWER) heard = true
                    // judged per service: a UDS computer may ignore Mode 21 yet answer Mode 22
                    if ((i + 1 == ABSENT_AFTER || i == commands.lastIndex) && !heard) {
                        d.silentServices.getOrPut(t) { mutableListOf() } += service
                        d.silent[t]?.removeAll(commands.take(i)) // said once, as the service
                        break
                    }
                    if (serviceUnsupported(a)) { d.skipped.getOrPut(t) { mutableListOf() } += service; break }
                    when (a.outcome) {
                        Outcome.DATA -> d.found += Found(t, a)
                        Outcome.REFUSED -> d.refused.getOrPut(t) { mutableMapOf() }.getOrPut(a.nrc) { mutableListOf() } += cmd
                        Outcome.BUSY -> d.refused.getOrPut(t) { mutableMapOf() }.getOrPut(RESPONSE_PENDING) { mutableListOf() } += cmd
                        Outcome.NO_ANSWER -> d.silent.getOrPut(t) { mutableListOf() } += cmd
                    }
                }
            }
            if (services.isNotEmpty() && d.silentServices[t]?.size == services.size) d.absent += t
        }
        return d
    }

    /**
     * What to sample: not the identification block (22F180–F19F: part numbers, VIN), and answers that
     * read as text only after the rest (live bytes can look like text too: 5A 00 3C 41), shared between
     * the computers so the gearbox gets its turn even when the engine answers a lot.
     */
    fun pickSamples(found: List<Found>): List<Found> {
        val candidates = found.filter { !it.answer.command.startsWith(IDENTIFICATION) }
        val perTarget = TARGETS.associateWith { t ->
            candidates.filter { it.target == t }.sortedBy { looksLikeText(it.answer.data) } // stable: false first
        }
        val share = MAX_SAMPLED / TARGETS.size
        // each computer its share first, then the slots one didn't need go to the others, in order
        var spare = MAX_SAMPLED - perTarget.values.sumOf { minOf(it.size, share) }
        return TARGETS.flatMap { t ->
            val list = perTarget.getValue(t)
            val extra = list.drop(share).take(spare)
            spare -= extra.size
            list.take(share) + extra
        }
    }

    /**
     * Read [sampled] [rounds] times into [out]. Only whole rounds are added: a half round would show the
     * gearbox as silent when it was never asked.
     */
    private fun sample(asker: Asker, sampled: List<Found>, rounds: Int, clock: () -> Long, out: MutableList<Sample>) {
        val start = clock()
        val byTarget = sampled.groupBy { it.target }
        repeat(rounds) {
            val time = clock() - start
            asker.address(ENGINE)
            val reference = REFERENCE_PIDS.associateWith { pid -> asker.reference(pid) }
            val battery = volts(asker.adapter("ATRV"))
            val bytes = mutableMapOf<String, IntArray?>()
            for ((t, list) in byTarget) {
                asker.address(t)
                for (f in list) {
                    bytes[key(f)] = asker.ask(t, f.answer.command).takeIf { it.outcome == Outcome.DATA && it.complete }?.data
                }
            }
            out += Sample(time, reference, battery, bytes)
        }
    }

    /**
     * Sends the probe's requests: read-only only, [stop] asked before each one, and after [STALL_AFTER]
     * silent answers in a row a check that the engine still answers a standard request (a computer may
     * just ignore identifiers it doesn't have; a car that switched off answers nothing).
     */
    private class Asker(
        private val link: ObdLink,
        private val stop: () -> Boolean,
        private val clock: () -> Long,
        private val pause: (Long) -> Unit,
    ) {
        private var silentInARow = 0
        private var current: Target? = null
        /** The last send ran out of time: the adapter may still be busy with it, or its reply still on the way. */
        private var unsettledAdapter = false
        /** Settling failed: the adapter's replies can't be matched to commands any more. */
        private var outOfStep = false
        /** What this adapter answers to ATI ("ELM327 v1.5", or a clone's own name). */
        private var name = ADAPTER_NAME
        /** Things worth knowing about this adapter, for the report (each once). */
        val notes = linkedSetOf<String>()
        /** A reply filter (ATCRA) is set on the adapter, so another computer's replies would be dropped. */
        private var filterSet = false
        /** Reply filters the adapter refused: not asked again. */
        private val refusedFilters = mutableSetOf<String>()

        fun userLeft() = stop()

        /**
         * Ask the adapter its name while nothing is pending, to recognise it when settling later. A slow
         * answer is asked again (up to [SETTLE_TRIES]): otherwise only an adapter that calls itself ELM
         * could be settled after a timeout.
         */
        fun learnName() {
            var reply = ""
            var wasSlow = false
            for (attempt in 0 until SETTLE_TRIES) {
                if (stop()) throw Stopped(STOPPED)
                if (attempt > 0) pause(SETTLE_PAUSE_MS) // the late answer arrives, and the next send drains it
                // the first line that isn't the command itself (an adapter with echo on repeats it)
                reply = timed(SETTLE).lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.equals(SETTLE, true) }.orEmpty()
                if (unsettledAdapter) { wasSlow = true; continue }
                if (reply.length >= MIN_NAME && NOT_A_NAME.none { reply.contains(it, ignoreCase = true) }) { name = reply; return }
                // after a slow try this may be what was left of it ("?", "STOPPED"): ask again. On the first
                // try it's the adapter's real answer, and asking again won't change that
                if (attempt == 0) break
            }
            // the fallback still recognises an ELM327 that says so: nothing worth reporting. Slow: the last
            // answer may be a leftover, not the adapter's own, and the next request settles it first or stops
            // the probe as busy (NO_SETTLE)
            if (wasSlow || reply.contains(ADAPTER_NAME, ignoreCase = true)) return
            notes += "The adapter's answer to ATI (\"$reply\") wasn't recognised: after a request that runs out of " +
                "time, the probe may stop."
        }

        /**
         * Point requests at [t] and listen to it only. Both must be confirmed (tried twice): a missed
         * header asks the wrong computer, and a missed filter keeps the last computer's, so [t]'s replies
         * are dropped. A filter the adapter refuses is cleared instead (all replies, told apart by header).
         */
        fun address(t: Target) {
            if (!confirmed("ATSH${t.request}")) throw Stopped(NO_ADDRESS)
            current = t
            val filter = "ATCRA${t.reply}"
            if (filter !in refusedFilters) {
                if (confirmed(filter)) { filterSet = true; return }
                refusedFilters += filter
                notes += "The adapter didn't confirm $filter: its replies were told apart by their headers instead."
            }
            // the last computer's filter would drop this one's replies: clear it (ATAR is the oldest way, v1.2)
            if (filterSet) {
                if (CLEAR_FILTERS.none { confirmed(it) }) throw Stopped(NO_ADDRESS)
                filterSet = false
            }
        }

        /** [cmd] answered OK, tried twice. */
        fun confirmed(cmd: String) = (1..2).any { adapter(cmd).contains("OK") }

        /** False once settling failed, or if the last send ran out of time and settling it now fails. */
        fun inStep(): Boolean {
            if (outOfStep) return false
            if (!unsettledAdapter) return true
            return try { settle(); true } catch (e: Stopped) { false }
        }

        /**
         * Send [cmd]. After a send that ran out of time, a throw-away command goes first: it takes the
         * adapter's "STOPPED" or the late reply, so neither lands on [cmd] (whoever sends it).
         */
        fun adapter(cmd: String): String {
            if (stop()) throw Stopped(STOPPED)
            if (unsettledAdapter) settle()
            return timed(cmd)
        }

        /**
         * Ask the adapter its name until it answers with it: whatever it was still printing ("STOPPED", a
         * late reply, a "?" for the rest of an interrupted command) is taken by these, not a real command.
         */
        private fun settle() {
            repeat(SETTLE_TRIES) { attempt ->
                if (stop()) throw Stopped(STOPPED)
                // a moment between tries: whatever is still on its way arrives, and the next send drains it
                if (attempt > 0) pause(SETTLE_PAUSE_MS)
                val reply = timed(SETTLE)
                if (!unsettledAdapter && reply.contains(name, ignoreCase = true)) return
            }
            outOfStep = true
            throw Stopped(NO_SETTLE)
        }

        private fun timed(cmd: String): String {
            val started = clock()
            return link.send(cmd, REQUEST_TIMEOUT_MS).also { unsettledAdapter = clock() - started >= REQUEST_TIMEOUT_MS }
        }

        fun ask(t: Target, command: String): Answer {
            require(isReadOnly(command)) { "Not a read request: $command" }
            val raw = adapter(command)
            val first = answer(command, raw, t)
            // only "busy" in time, or this request cut the adapter's last one off: ask the same id again
            val a = if (unsettled(raw, first)) answer(command, adapter(command), t) else first
            silentInARow = if (a.outcome == Outcome.NO_ANSWER) silentInARow + 1 else 0
            if (silentInARow >= STALL_AFTER) {
                if (!engineAnswers()) throw Stopped(QUIET)
                silentInARow = 0
            }
            return a
        }

        private fun unsettled(raw: String, a: Answer) = a.outcome == Outcome.BUSY || raw.contains(ADAPTER_STOPPED)

        private fun engineAnswers(): Boolean {
            val back = current
            address(ENGINE)
            val ok = Diagnostics.messages(adapter("0100"), isCan = true, is29bit = false)
                .any { it.header == ENGINE.reply && it.data.size >= 2 && it.data[0] == 0x41 && it.data[1] == 0x00 }
            if (back != null && back != ENGINE) address(back)
            return ok
        }

        fun reference(pid: Int): Double? {
            val p = Pids.LIVE.firstOrNull { it.pid == pid } ?: return null
            val m = Diagnostics.messages(adapter("01%02X".format(pid)), isCan = true, is29bit = false)
                .firstOrNull { it.header == ENGINE.reply && it.data.size >= 2 + p.bytes && it.data[0] == 0x41 && it.data[1] == pid }
                ?: return null
            return p.decode(m.data.copyOfRange(2, 2 + p.bytes))
        }
    }

    const val STOPPED = "Probe stopped"
    const val NO_HEADERS = "The adapter didn't switch on reply headers, which the probe needs. Probe stopped."
    const val NO_ADDRESS = "The adapter didn't switch to the engine or gearbox computer. Probe stopped."
    const val NO_SETTLE = "The adapter stayed busy and didn't answer like itself. Probe stopped."
    /** Asks the adapter its name: harmless, and doesn't reach the car. */
    private const val SETTLE = "ATI"
    internal const val SETTLE_TRIES = 3
    private const val NANOS_PER_MS = 1_000_000L
    /** What to recognise when the adapter's own ATI answer couldn't be learned. */
    private const val ADAPTER_NAME = "ELM"
    /** Shorter than this isn't taken as the adapter's name (e.g. a stray "OK"). */
    private const val MIN_NAME = 3
    /** In a reply that isn't the adapter's name (an interrupted or refused command). */
    private val NOT_A_NAME = listOf("?", "STOPPED", "NO DATA", "ERROR", "OK")
    private const val SETTLE_PAUSE_MS = 300L
    /** Ways to drop a reply filter: automatic receive (ELM327 v1.2), then bare ATCRA (v1.4b). */
    private val CLEAR_FILTERS = listOf("ATAR", "ATCRA")
    internal const val STOPPED_SUFFIX = " Probe stopped."
    const val LINK_LOST = "The connection to the adapter was lost."
    const val QUIET = "The car stopped answering (ignition off, or the adapter lost the car). Probe stopped."
    /** Silent answers in a row before checking the car is still there. */
    const val STALL_AFTER = 30
    private const val IDENTIFICATION = "22F1"
    /** What an ELM327 prints when a new command interrupts the one it was still waiting on. */
    private const val ADAPTER_STOPPED = "STOPPED"

    /** "12.6V" → 12.6; anything else (an adapter without ATRV) → null. */
    internal fun volts(reply: String): Double? =
        Regex("""(\d{1,2}(\.\d+)?)\s*V""", RegexOption.IGNORE_CASE).find(reply)?.groupValues?.get(1)?.toDoubleOrNull()

    /**
     * Back to the app's normal addressing: broadcast requests (7DF), replies from every computer, headers
     * off. Each command is tried twice; true if the adapter said OK to all three. Never throws: a finished
     * probe's results are kept whatever happens here.
     */
    private fun broadcast(link: ObdLink, log: (String) -> Unit): Boolean = try {
        // all three are sent even if one fails, so headers go off whatever happened to the addressing
        val ok = listOf("ATAR", "ATSH7DF", "ATH0").map { cmd -> (1..2).any { link.send(cmd).contains("OK") } }.all { it }
        if (!ok) log("The adapter didn't confirm going back to normal (all computers, no headers)")
        ok
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt() // keep the flag for whoever is stopping this thread
        log("Putting the adapter back was interrupted")
        false
    } catch (e: Exception) {
        // usually the link is gone and the probe's own error says so; either way it isn't confirmed,
        // and a finished probe's results aren't thrown away for it
        log("Couldn't put the adapter back to all computers: ${e.message}")
        false
    }
}
