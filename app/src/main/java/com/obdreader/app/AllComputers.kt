package com.obdreader.app

import java.io.IOException

/**
 * Fault codes from every computer in the car (issue #51), not only the engine and gearbox: ABS, airbag, body,
 * instruments… (C, B and U codes). The emissions requests (Mode 03 / 07 / 0A) reach only the computers that
 * take part in emissions; the others answer UDS (ISO 14229-1) service 19 "read DTC information", sent to each
 * computer at its own address. That needs 11-bit CAN; an older car only lets the app read the engine.
 *
 * Read-only: the one request sent is [REQUEST] (19 02, report codes by status mask). Nothing here clears codes
 * (service 14), opens a diagnostic session (10), writes or starts a routine. A computer that answers only in an
 * extended diagnostic session (refusal 7F 19 7F) is reported as refused; opening that session is left for later.
 *
 * Which addresses are asked: the standard diagnostic range 7E0–7E7 (replies 7E8–7EF, ISO 15765-4) on every
 * car, plus the other computers of makes listed in [MAKER_COMPUTERS], chosen from the VIN. Only makes whose
 * computers reply at their request address + 8 are listed: there the ELM327's automatic flow control (which
 * long, multi-frame replies need) goes to the right computer. Makes that use other pairs (VW group, Nissan, GM)
 * or extended addressing (BMW, Mercedes, Toyota's body computer) need the flow control set by hand; not yet.
 *
 * Pure apart from the [ObdLink] it's given, so it runs on a computer against the demo car (tools/dtc_check).
 */
object AllComputers {

    /** ISO 14229-1 service 19, ReadDTCInformation. */
    const val READ_DTC_INFORMATION = 0x19
    /** Sub-function 02, reportDTCByStatusMask. */
    const val REPORT_BY_STATUS_MASK = 0x02

    // DTC status bits (ISO 14229-1, annex D.2)
    const val TEST_FAILED = 0x01
    const val TEST_FAILED_THIS_CYCLE = 0x02
    const val PENDING = 0x04
    const val CONFIRMED = 0x08
    const val WARNING_INDICATOR = Dtc.WARNING_INDICATOR

    /**
     * The codes asked for: failing now, failed this drive, pending or confirmed. Not the "not completed" or
     * "failed since the last clear" bits: with those, a computer lists every code it has ever had or not yet tested.
     */
    const val STATUS_MASK = TEST_FAILED or TEST_FAILED_THIS_CYCLE or PENDING or CONFIRMED

    /** The only request this sends: "19 02 0F". */
    val REQUEST = "%02X%02X%02X".format(READ_DTC_INFORMATION, REPORT_BY_STATUS_MASK, STATUS_MASK)

    /** What a positive answer echoes (59 02), so [MakerProbe.answer] can match it: the mask byte isn't echoed. */
    private val ANSWER_ECHO = "%02X%02X".format(READ_DTC_INFORMATION, REPORT_BY_STATUS_MASK)

    /** Bytes per code in an answer: 2 for the code, 1 failure type, 1 status. */
    private const val RECORD_BYTES = 4
    /** The availability mask byte that comes before the codes. */
    private const val AVAILABILITY_MASK_BYTES = 1

    /** Waits for one answer. A computer that's not there costs the adapter's own timeout (about 0.2 s), not this. */
    const val REQUEST_TIMEOUT_MS = 3_000L
    /** "Busy, the answer follows" (7F 19 78) with no answer in time: asked again this many times. */
    const val BUSY_RETRIES = 2
    /** Before asking a busy computer again. ISO 14229-2 lets it take up to 5 s once it has said busy. */
    const val BUSY_PAUSE_MS = 1_000L

    /** True only for [REQUEST]: nothing else is ever sent to a computer. */
    fun isReadOnly(command: String): Boolean = command.trim().uppercase() == REQUEST

    // ------------------------------------------------------------------ which computers

    /** A computer to ask: requests to [request], replies from [reply] (11-bit CAN ids). */
    data class Computer(val name: String, val system: Dtc.System, val request: String, val reply: String) {
        override fun toString() = "$name ($request → $reply)"
    }

    /** ISO 15765-4's diagnostic range: 7E0–7E7, answering from 7E8–7EF. Named the way the emissions scan names them. */
    val STANDARD: List<Computer> = (0..7).map { i ->
        val reply = "%03X".format(STANDARD_REPLY_BASE + i)
        val name = Diagnostics.moduleName(reply, isCan = true, is29bit = false)
        Computer(name, Dtc.System.of(name), "%03X".format(STANDARD_REQUEST_BASE + i), reply)
    }

    /** Reply addresses of [STANDARD], the engine and gearbox range. */
    private val ENGINE_RANGE_REPLIES: Set<String> = STANDARD.map { it.reply }.toSet()

    /**
     * Other computers per make, at the addresses commonly listed for them in public scan-tool address lists (to be
     * confirmed on real cars). Each replies at its request address + 8. A computer one car doesn't have just
     * doesn't answer, which costs a fraction of a second.
     *
     * Tyre pressure (docs/tpms-research.md): Ford and newer Hyundai/Kia keep it in the body computer (726, 7A0),
     * already asked. Some Hyundai/Kia have a tyre computer of their own at 7D6, from one unconfirmed source: not asked
     * until a real car shows it, since every car without it would list it as not answering. Toyota's tyre computer is
     * at 750 with extended address 2A, which this read can't reach yet; its tyre codes don't show.
     */
    val MAKER_COMPUTERS: Map<DtcDescriptions.Make, List<Computer>> = mapOf(
        DtcDescriptions.Make.TOYOTA to listOf(
            Computer("Brakes (ABS)", Dtc.System.BRAKES, "7B0", "7B8"),
            Computer("Airbags (SRS)", Dtc.System.AIRBAG, "780", "788"),
            Computer("Instruments (meter)", Dtc.System.INSTRUMENTS, "7C0", "7C8"),
        ),
        DtcDescriptions.Make.HYUNDAI_KIA to listOf(
            Computer("Brakes (ABS / ESC)", Dtc.System.BRAKES, "7D1", "7D9"),
            Computer("Airbags (SRS)", Dtc.System.AIRBAG, "7D2", "7DA"),
            Computer("Body (BCM)", Dtc.System.BODY, "7A0", "7A8"),
            Computer("Instruments (cluster)", Dtc.System.INSTRUMENTS, "7C6", "7CE"),
        ),
        DtcDescriptions.Make.FORD to listOf(
            Computer("Brakes (ABS)", Dtc.System.BRAKES, "760", "768"),
            Computer("Airbags (RCM)", Dtc.System.AIRBAG, "737", "73F"),
            Computer("Body (BCM)", Dtc.System.BODY, "726", "72E"),
            Computer("Instruments (IPC)", Dtc.System.INSTRUMENTS, "720", "728"),
        ),
    )

    /**
     * Whether the app knows where [make] keeps its other computers (so more than the standard range is asked). A
     * make can be known from the VIN without that: Mercedes-Benz, for one, has fault-code lists but no addresses.
     */
    fun knowsComputersOf(make: DtcDescriptions.Make?): Boolean = make != null && make in MAKER_COMPUTERS

    /** Every computer to ask on a car of [make] (null = not known: the standard range only). */
    fun computersFor(make: DtcDescriptions.Make?): List<Computer> =
        (STANDARD + MAKER_COMPUTERS[make].orEmpty()).distinctBy { it.request }

    /**
     * The demo car's other computers answer at this make's addresses ([DemoLink] ABS 7B0, airbag 780); its VIN is
     * a Honda's, which has no computers listed.
     */
    val DEMO_MAKE = DtcDescriptions.Make.TOYOTA

    /**
     * The car's make: from the VIN, else from the make typed for the saved car ("Kia", "Lexus"), matched word for
     * word against the makes' names. Null when neither says.
     */
    fun makeOf(vin: String?, carMake: String?): DtcDescriptions.Make? {
        DtcDescriptions.Make.fromVin(vin)?.let { return it }
        val words = carMake?.split(NOT_A_LETTER)?.filter { it.isNotEmpty() }?.map { it.lowercase() }.orEmpty()
        if (words.isEmpty()) return null
        return DtcDescriptions.Make.entries.firstOrNull { make ->
            make.label.split(NOT_A_LETTER).any { name -> name.isNotEmpty() && name.lowercase() in words }
        }
    }

    private val NOT_A_LETTER = Regex("[^\\p{L}]+")

    /**
     * Why the other computers can't be read on this car, as a sentence to show; null when they can (11-bit CAN).
     * @param isCan the car talks CAN (most 2008 and newer).
     * @param is29bit its CAN uses 29-bit ids (protocols 7 and 9).
     */
    fun unavailableReason(isCan: Boolean, is29bit: Boolean): String? = when {
        !isCan -> ENGINE_ONLY
        is29bit -> NO_29BIT
        else -> null
    }

    const val ENGINE_ONLY = "On this car only the engine's codes can be read. Older cars (without CAN, most from before " +
        "2008) don't let the app reach their other computers, such as the ABS or airbags."
    const val NO_29BIT = "This car's other computers can't be read yet: it uses 29-bit CAN, and the app only asks " +
        "computers one at a time on 11-bit CAN."

    // ------------------------------------------------------------------ reading answers

    /**
     * Our kind for a UDS status byte:
     * - confirmed (bit 3) → STORED, whatever else is set;
     * - pending (bit 2) → PENDING;
     * - only failed now or this drive (bits 0, 1) → PENDING too: a fault seen but not yet confirmed, like an
     *   OBD pending code;
     * - anything else (only "failed since the last clear", "not completed" or warning-light bits) → null, not
     *   a current fault.
     * Service 19 02 has no "permanent" status (that needs another request, 19 15), so these are never PERMANENT.
     */
    fun kindOf(status: Int): Dtc.Kind? = when {
        status and CONFIRMED != 0 -> Dtc.Kind.STORED
        status and PENDING != 0 -> Dtc.Kind.PENDING
        status and (TEST_FAILED or TEST_FAILED_THIS_CYCLE) != 0 -> Dtc.Kind.PENDING
        else -> null
    }

    /**
     * How a computer answered:
     * ANSWERED its codes (maybe none); REFUSED with a reason ([Report.nrc]); BUSY, only "busy, the answer
     * follows" even after asking again; NO_ANSWER, nothing (no such computer at that address); UNREADABLE, an
     * answer cut short, with a frame missing or the wrong length (its codes aren't trusted); NOT_ASKED, the
     * adapter didn't switch to that address.
     */
    enum class Outcome { ANSWERED, REFUSED, BUSY, NO_ANSWER, UNREADABLE, NOT_ASKED }

    /** How one computer answered. Its codes are the [Scan.codes] with its reply address. */
    data class Report(val computer: Computer, val outcome: Outcome, val nrc: Int? = null) {
        /** The outcome in words, e.g. "no codes", "refused (service not supported)". */
        fun text(codes: Int): String = when (outcome) {
            Outcome.ANSWERED -> if (codes == 0) "no codes" else "$codes code(s)"
            Outcome.REFUSED -> "refused (${MakerProbe.refusalText(nrc)})"
            Outcome.BUSY -> "busy, no answer in time"
            Outcome.NO_ANSWER -> "no answer"
            Outcome.UNREADABLE -> "answer cut short, not read"
            Outcome.NOT_ASKED -> "not asked (the adapter didn't switch to it)"
        }
    }

    /** One answer read: how it went and the codes in it. */
    data class Answer(val report: Report, val codes: List<Dtc>)

    /**
     * Read the reply (captured with headers on) to [REQUEST] from [computer]. Replies from other addresses are
     * ignored. A code of 00 00 and records whose status isn't a current fault ([kindOf]) are left out.
     */
    fun answer(raw: String, computer: Computer): Answer {
        val a = MakerProbe.answer(ANSWER_ECHO, raw, MakerProbe.Target(computer.name, computer.request, computer.reply))
        return when (a.outcome) {
            MakerProbe.Outcome.REFUSED -> Answer(Report(computer, Outcome.REFUSED, a.nrc), emptyList())
            MakerProbe.Outcome.BUSY -> Answer(Report(computer, Outcome.BUSY), emptyList())
            MakerProbe.Outcome.NO_ANSWER -> Answer(Report(computer, Outcome.NO_ANSWER), emptyList())
            MakerProbe.Outcome.DATA -> {
                val records = a.data.size - AVAILABILITY_MASK_BYTES
                // a frame missing would shift every later code: none of them is trusted
                if (!a.complete || records < 0 || records % RECORD_BYTES != 0) {
                    Answer(Report(computer, Outcome.UNREADABLE), emptyList())
                } else {
                    Answer(Report(computer, Outcome.ANSWERED), codesIn(a.data, computer))
                }
            }
        }
    }

    private fun codesIn(data: IntArray, computer: Computer): List<Dtc> =
        (AVAILABILITY_MASK_BYTES until data.size step RECORD_BYTES).mapNotNull { i ->
            val code = ObdParser.decodeDtc(data[i], data[i + 1]) ?: return@mapNotNull null
            val status = data[i + 3]
            val kind = kindOf(status) ?: return@mapNotNull null
            // a tyre code goes under tyres, except from the engine range, whose codes stay with the engine and gearbox
            val system = if (computer.reply in ENGINE_RANGE_REPLIES) computer.system else Dtc.System.forCode(code, computer.system)
            Dtc(code, kind, computer.name, system, Dtc.Source.UDS, computer.reply, failureType = data[i + 2], status = status)
        }.distinct()

    // ------------------------------------------------------------------ asking the car

    /**
     * What a read found. [reports] = one per computer asked, in order; [codes] = every code found;
     * [knowsMake] = the make's own computers were asked too (false: the standard range only);
     * [stoppedEarly] = it stopped before the last computer (the user left, or a laptop took the adapter);
     * [restored] = the adapter confirmed headers are off again (false: reconnect to be sure).
     */
    data class Scan(
        val reports: List<Report>,
        val codes: List<Dtc>,
        val knowsMake: Boolean,
        val stoppedEarly: Boolean = false,
        val restored: Boolean = true,
        /**
         * One plain line for the user about the read as it was made, e.g. "Asked 11 computers: 3 answered, 2 with
         * codes (3 codes). 1 refused." Worked out when the read is made, so [afterEmissionsScan] keeps its counts
         * (and adds a sentence saying the engine range's results were replaced).
         */
        val summary: String = describe(reports, codes, knowsMake, stoppedEarly),
    ) {

        /** How each computer answered, one line each, for the log or a developer screen. */
        fun lines(): List<String> = reports.map { r ->
            "${r.computer}: ${r.text(codes.count { it.address == r.computer.reply })}"
        }

        /**
         * This read after an emissions scan or code clear (Mode 03 / 07 / 0A or 04): the engine-range computers
         * (7E0–7E7) now have newer word from that scan, and a clear wipes their codes, so their reports and codes
         * are dropped; the other computers' (ABS, airbag…), which those requests don't reach, stay as read.
         */
        fun afterEmissionsScan(): Scan {
            val kept = reports.filter { it.computer.reply !in ENGINE_RANGE_REPLIES }
            if (kept.size == reports.size) return this
            return copy(reports = kept, codes = codes.filter { it.address !in ENGINE_RANGE_REPLIES }, summary = summary + REPLACED)
        }
    }

    /** Added to [Scan.summary] once the engine range's results are dropped by [Scan.afterEmissionsScan]. */
    const val REPLACED = " The engine and gearbox results (7E0–7E7) have since been replaced by a later code scan."

    private fun describe(reports: List<Report>, codes: List<Dtc>, knowsMake: Boolean, stoppedEarly: Boolean): String = buildString {
        val answered = reports.count { it.outcome == Outcome.ANSWERED }
        val withCodes = codes.mapNotNull { it.address }.distinct().size
        append("Asked ${reports.size} computers: $answered answered")
        append(if (codes.isEmpty()) ", no codes." else ", $withCodes with codes (${codes.size} codes).")
        val refused = reports.count { it.outcome == Outcome.REFUSED }
        if (refused > 0) append(" $refused refused.")
        val unread = reports.count { it.outcome == Outcome.UNREADABLE || it.outcome == Outcome.BUSY || it.outcome == Outcome.NOT_ASKED }
        if (unread > 0) append(" $unread couldn't be read.")
        if (!knowsMake) append(" Only the standard addresses were asked: the app doesn't know where this make keeps its other computers.")
        if (stoppedEarly) append(" Stopped before the last one.")
    }

    /**
     * The read broke off with an error that isn't a lost link (a bug): [restored] says whether the adapter
     * confirmed it's back to every computer with headers off, so the caller knows whether to reset it.
     */
    class Failed(cause: Exception, val restored: Boolean) : Exception(cause.message, cause)

    /**
     * Ask each of [computers] for its codes over [link] (11-bit CAN): headers on, then each computer in turn at
     * its own address ([ObdLink.toComputer], which switches back to every computer after each), then the adapter
     * is put back ([putBack]: every reply address, broadcast requests, headers off), each confirmed; [Scan.restored]
     * is false unless all three were.
     * [stop] is asked before each computer and before asking a busy one again (true = the user left this adapter,
     * or a laptop took it).
     * @param knowsMake passed through to [Scan.knowsMake].
     * @param pause waits before asking a busy computer again (checks pass one that doesn't wait).
     * @throws IOException when the link breaks (the adapter is put back first, if the link still takes commands).
     * @throws Failed for any other error, saying whether the adapter was put back (never after an interrupt,
     *   when nothing more is sent: the thread keeps its interrupt flag).
     * On a link that isn't 11-bit CAN nothing is sent at all: every computer comes back NOT_ASKED.
     */
    fun run(
        link: ObdLink,
        computers: List<Computer>,
        knowsMake: Boolean,
        log: (String) -> Unit,
        stop: () -> Boolean = { false },
        pause: (Long) -> Unit = { Thread.sleep(it) },
    ): Scan {
        // an older car's or 29-bit CAN's headers aren't these: ATSH7DF would set a wrong one, so touch nothing
        if (!link.isCan || link.is29bit) {
            log("All computers: not an 11-bit CAN car, nothing asked")
            return Scan(computers.map { Report(it, Outcome.NOT_ASKED) }, emptyList(), knowsMake)
        }
        if (!confirmed(link, HEADERS_ON)) {
            log("All computers: the adapter didn't switch reply headers on, which this read needs")
            return Scan(computers.map { Report(it, Outcome.NOT_ASKED) }, emptyList(), knowsMake, restored = putBack(link, log))
        }
        val reports = mutableListOf<Report>()
        val codes = mutableListOf<Dtc>()
        var stoppedEarly = false
        try {
            for (c in computers) {
                if (stop()) { stoppedEarly = true; break }
                val a = link.toComputer(AdapterChip.canTarget(c.request, c.reply)) { addressed ->
                    if (addressed) ask(link, c, stop, pause) else Answer(Report(c, Outcome.NOT_ASKED), emptyList())
                }
                log("All computers: ${a.report.computer}: ${a.report.text(a.codes.size)}")
                reports += a.report
                codes += a.codes
            }
        } catch (e: IOException) {
            putBack(link, log) // the error on its way out says what happened
            throw e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt() // keep the flag for whoever is stopping this thread; nothing more is sent
            throw Failed(e, restored = false) // not put back, so the caller resets the adapter
        } catch (e: Exception) {
            throw Failed(e, restored = putBack(link, log))
        }
        return Scan(reports, codes.distinct(), knowsMake, stoppedEarly, restored = putBack(link, log))
    }

    /** Ask [computer] (already addressed), again while it only says it's busy, unless [stop] says to stop. */
    private fun ask(link: ObdLink, computer: Computer, stop: () -> Boolean, pause: (Long) -> Unit): Answer {
        var a = answer(request(link), computer)
        var retries = 0
        while (a.report.outcome == Outcome.BUSY && retries < BUSY_RETRIES && !stop()) {
            pause(BUSY_PAUSE_MS)
            retries++
            a = answer(request(link), computer)
        }
        return a
    }

    /** The one place a request reaches a computer: only [REQUEST], which is read-only. */
    private fun request(link: ObdLink): String {
        check(isReadOnly(REQUEST)) { "Not a read request: $REQUEST" }
        return link.send(REQUEST, REQUEST_TIMEOUT_MS)
    }

    /** [cmd] answered OK, tried twice (a stray late reply can take the first). */
    private fun confirmed(link: ObdLink, cmd: String) = (1..2).any { link.send(cmd).contains(OK) }

    /**
     * Back to the app's normal addressing: every reply address ([AdapterChip.CLEAR_FILTERS]), broadcast requests
     * and headers off. [ObdLink.toComputer] switches back after each computer but can't say whether that took, so
     * it's done again here and confirmed, all three even if one fails (as MakerProbe does). Never throws: the
     * read's own result or error matters more. True only if the adapter confirmed all three.
     */
    private fun putBack(link: ObdLink, log: (String) -> Unit): Boolean = try {
        val steps = listOf(AdapterChip.CLEAR_FILTERS, listOf(BROADCAST), listOf(AdapterChip.HEADERS_OFF))
        val ok = steps.map { ways -> ways.any { confirmed(link, it) } }.all { it }
        if (!ok) log("All computers: the adapter didn't confirm going back to every computer with headers off")
        ok
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt() // keep the flag for whoever is stopping this thread
        log("All computers: putting the adapter back was interrupted")
        false
    } catch (e: IOException) {
        log("All computers: couldn't put the adapter back: ${e.message}")
        false
    }

    private const val HEADERS_ON = "ATH1"
    /** 11-bit CAN requests to every computer (ISO 15765-4 functional address 7DF). */
    private const val BROADCAST = "ATSH7DF"
    private const val OK = "OK"
    private const val STANDARD_REQUEST_BASE = 0x7E0
    private const val STANDARD_REPLY_BASE = 0x7E8
}
