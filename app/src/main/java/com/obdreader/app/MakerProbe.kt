package com.obdreader.app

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

    enum class Outcome { DATA, REFUSED, NO_ANSWER }

    /** What [command] got back: [data] = the bytes after the echoed service and identifier; [nrc] = why it was refused. */
    class Answer(val command: String, val outcome: Outcome, val data: IntArray = IntArray(0), val nrc: Int? = null)

    /** Read the reply (captured with headers on) to [command] from [target]. */
    fun answer(command: String, raw: String, target: Target): Answer {
        val request = ObdParser.hexToBytes(command)
        val messages = Diagnostics.messages(raw, isCan = true, is29bit = false).filter { it.header == target.reply }
        val positive = messages.firstOrNull { m ->
            m.data.size >= request.size && m.data[0] == request[0] + POSITIVE_OFFSET &&
                (1 until request.size).all { m.data[it] == request[it] }
        }
        if (positive != null) return Answer(command, Outcome.DATA, positive.data.copyOfRange(request.size, positive.data.size))
        val refusal = messages.lastOrNull { m ->
            m.data.size >= 3 && m.data[0] == NEGATIVE && m.data[1] == request[0] && m.data[2] != RESPONSE_PENDING
        }
        return if (refusal != null) Answer(command, Outcome.REFUSED, nrc = refusal.data[2]) else Answer(command, Outcome.NO_ANSWER)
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
        val absent: List<Target>,
        val sampled: List<Found>,
        val samples: List<Sample>,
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
                appendLine("  ${f.answer.command}  ${d.size} bytes  ${hex(d)}")
                if (looksLikeText(d)) appendLine("        text: ${ascii(d)}")
            }
            r.skipped[t].orEmpty().forEach { appendLine("Service %02X: not supported, rest not asked".format(it)) }
            r.refused[t].orEmpty().forEach { (nrc, cmds) -> appendLine("Refused (${refusalText(nrc)}): ${ranges(cmds)}") }
            r.silent[t].orEmpty().takeIf { it.isNotEmpty() }?.let { appendLine("No answer: ${ranges(it)}") }
            appendLine()
        }
        appendLine("Sampled ${r.sampled.size} of ${r.found.size} in ${r.samples.size} rounds (see the _samples.csv file).")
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

    // ------------------------------------------------------------------ asking the car

    /**
     * Ask [link] (headers already on, 11-bit CAN) about every target, then sample what answered.
     * Puts the adapter back to broadcast requests and all replies when done, also on failure.
     * [localIds] and [ids] can be narrowed (checks); [progress] gets one line per stage.
     * @throws java.io.IOException when the link fails (the caller treats it as a lost connection).
     */
    fun run(
        link: ObdLink,
        progress: (String) -> Unit,
        localIds: List<String> = LOCAL_IDS,
        ids: List<String> = IDS,
        rounds: Int = SAMPLE_ROUNDS,
        clock: () -> Long = System::currentTimeMillis,
    ): Result {
        val found = mutableListOf<Found>()
        val refused = mutableMapOf<Target, MutableMap<Int?, MutableList<String>>>()
        val silent = mutableMapOf<Target, MutableList<String>>()
        val skipped = mutableMapOf<Target, MutableList<Int>>()
        val absent = mutableListOf<Target>()
        try {
            for (t in TARGETS) {
                progress("Asking the ${t.name.lowercase()} computer…")
                address(link, t)
                var asked = 0
                var answered = 0
                services@ for (commands in listOf(localIds, ids)) {
                    for (cmd in commands) {
                        val a = ask(link, t, cmd)
                        asked++
                        if (a.outcome != Outcome.NO_ANSWER) answered++
                        if (asked == ABSENT_AFTER && answered == 0) { absent += t; break@services }
                        if (serviceUnsupported(a)) {
                            skipped.getOrPut(t) { mutableListOf() } += cmd.take(2).toInt(16)
                            continue@services
                        }
                        when (a.outcome) {
                            Outcome.DATA -> found += Found(t, a)
                            Outcome.REFUSED -> refused.getOrPut(t) { mutableMapOf() }.getOrPut(a.nrc) { mutableListOf() } += cmd
                            Outcome.NO_ANSWER -> silent.getOrPut(t) { mutableListOf() } += cmd
                        }
                    }
                }
            }
            val sampled = found.take(MAX_SAMPLED)
            progress("Sampling ${sampled.size} answers next to standard readings…")
            val samples = sample(link, sampled, rounds, clock)
            return Result(found, refused, silent, skipped, absent, sampled, samples)
        } finally {
            broadcast(link, progress)
        }
    }

    private fun sample(link: ObdLink, sampled: List<Found>, rounds: Int, clock: () -> Long): List<Sample> {
        val start = clock()
        val byTarget = sampled.groupBy { it.target }
        return List(rounds) {
            val time = clock() - start
            address(link, ENGINE)
            val reference = REFERENCE_PIDS.associateWith { pid -> reference(link, pid) }
            val battery = volts(link.send("ATRV"))
            val bytes = mutableMapOf<String, IntArray?>()
            for ((t, list) in byTarget) {
                address(link, t)
                for (f in list) bytes[key(f)] = ask(link, t, f.answer.command).takeIf { it.outcome == Outcome.DATA }?.data
            }
            Sample(time, reference, battery, bytes)
        }
    }

    /** "12.6V" → 12.6; anything else (an adapter without ATRV) → null. */
    internal fun volts(reply: String): Double? =
        Regex("""(\d{1,2}(\.\d+)?)\s*V""", RegexOption.IGNORE_CASE).find(reply)?.groupValues?.get(1)?.toDoubleOrNull()

    private fun ask(link: ObdLink, t: Target, command: String): Answer {
        require(isReadOnly(command)) { "Not a read request: $command" }
        return answer(command, link.send(command, REQUEST_TIMEOUT_MS), t)
    }

    private fun reference(link: ObdLink, pid: Int): Double? {
        val p = Pids.LIVE.firstOrNull { it.pid == pid } ?: return null
        val m = Diagnostics.messages(link.send("01%02X".format(pid), REQUEST_TIMEOUT_MS), isCan = true, is29bit = false)
            .firstOrNull { it.header == ENGINE.reply && it.data.size >= 2 + p.bytes && it.data[0] == 0x41 && it.data[1] == pid }
            ?: return null
        return p.decode(m.data.copyOfRange(2, 2 + p.bytes))
    }

    private fun address(link: ObdLink, t: Target) {
        link.send("ATSH${t.request}")
        link.send("ATCRA${t.reply}")
    }

    /** Back to the app's normal addressing: broadcast requests (7DF), replies from every computer. */
    private fun broadcast(link: ObdLink, log: (String) -> Unit) {
        try {
            link.send("ATAR")
            link.send("ATSH7DF")
        } catch (e: java.io.IOException) {
            // usually the link is gone and the probe's own error says so; if not, the next request will
            log("Couldn't put the adapter back to all computers: ${e.message}")
        }
    }
}
