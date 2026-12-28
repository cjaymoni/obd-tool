package com.obdreader.app

/** What kind of chip is inside the adapter, as far as [AdapterChip] can tell. */
enum class AdapterKind {
    /** An OBDLink, or another adapter built on an STN chip (answers STI). Fully ELM327-compatible. */
    STN,
    /** Says it's an ELM327 and showed no sign of being a copy. A good clone can't be told apart. */
    ELM327,
    /** A copy of the ELM327: it claims a version that was never made, or lacks commands its version has. */
    CLONE,
}

/**
 * What the adapter turned out to be, for the UI and the log. Read-only. [Elm327Link] works it out while
 * connecting; after that only [refused] can grow (a command refused at an engine-only read), never the verdict.
 */
data class AdapterInfo(
    val kind: AdapterKind,
    /** A short name to show: "OBDLink MX+", "ELM327 v1.4b", "ELM327 v1.5 (clone)", "ELM327 clone". */
    val name: String,
    /** The ELM327 version it claims after a reset ("1.5"), null when it names none. */
    val claimedVersion: String?,
    /** STN chip and firmware from STI ("STN2120 v5.6.19"); null for every other chip. */
    val chip: String?,
    /** STN device name from STDI ("OBDLink MX+ r1.2"); null when not an STN chip or it gave none. */
    val device: String?,
    /** Plain sentences saying why it's taken for a clone; empty when there's no sign of one. */
    val cloneSigns: List<String>,
    /** Commands the adapter answered "?" to (checked twice), in the order found; the app works around them. */
    val refused: List<String>,
    /** True when the faster adaptive timing (ATAT2) is in use. */
    val fastTiming: Boolean,
) {
    /** One plain line for the adapter log. */
    val summary: String
        get() = buildString {
            append("Adapter: ").append(name)
            chip?.let { append(" (").append(it).append(")") }
            if (kind == AdapterKind.STN && claimedVersion != null) append(", answers as ELM327 v").append(claimedVersion)
            if (cloneSigns.isNotEmpty()) append("; clone: ").append(cloneSigns.joinToString("; "))
            if (kind == AdapterKind.ELM327) append("; no clone signs found")
            append("; refused: ").append(refused.ifEmpty { listOf("nothing") }.joinToString(", "))
            append("; timing ").append(if (fastTiming) "ATAT2 (fast)" else "ATAT1")
        }
}

/**
 * Pure rules for telling OBDLink/STN chips, genuine ELM327s and clones apart, for reading the adapter's
 * answers to settings, and for the commands the app falls back from. [Elm327Link] does the talking;
 * everything here is checked on a computer (tools/adapter_check).
 *
 * Sources:
 * - Elm Electronics, "ELM327 AT Commands" summary sheet (2013), which marks the version each command first
 *   appeared in: E0, L0, H0, SH xx yy zz, DPN, I 1.0; AR and AT0/1/2 1.2; S0/S1 and CRA hhh 1.3; CRA (reset)
 *   1.4b; AMC 2.0. Wikipedia's "ELM327" page (version history from the datasheet): v1.4a and v1.5 were never
 *   released; clones mostly run copied v1.4 firmware and may claim any version.
 * - FORScan forum, "Known problems with china clones of ELM327" (2015): a "v1.5" clone answered "?" to
 *   ATPPS, ATR1, ATST32, ATS0, ATAT1, ATCF700 and ATCMF00, while ATE0, ATL0 and ATH0 worked; a "v2.1"
 *   clone refused ATPP and ATR1.
 * - STN11xx/STN21xx Family Reference and Programming Manual (OBD Solutions / ScanTool): STI prints the
 *   firmware ID ("STN1100 v1.2.3"), STDI the device ("OBDLink r1.7"); AT0/AT1/AT2 are supported.
 *   A genuine ELM327 answers "?" to ST commands, like any unknown command.
 */
object AdapterChip {

    /** How the adapter answered: refused ("?"), accepted ("OK" or the text expected), or neither / unclear. */
    enum class Answer { ACCEPTED, REFUSED, NO_ANSWER }

    /** Commands the app sends while connecting. Only [ECHO_OFF] is required: echoed requests would be misread. */
    const val ECHO_OFF = "ATE0"
    const val LINEFEEDS_OFF = "ATL0"
    const val SPACES_OFF = "ATS0"
    const val HEADERS_OFF = "ATH0"
    const val TIMING_NORMAL = "ATAT1"
    /** More aggressive adaptive timing: shorter waits after the last reply, so faster polling. */
    const val TIMING_FAST = "ATAT2"
    /** The adapter's name: harmless, never reaches the car; used to learn the name and to get back in step. */
    const val IDENTIFY = "ATI"
    const val FIRMWARE_ID = "STI"
    const val DEVICE_ID = "STDI"
    /** Activity monitor count: read-only, prints a hex byte; only ELM327 v2.0 and later have it. */
    const val ACTIVITY_COUNT = "ATAMC"
    /** The voltage at the diagnostic socket, measured by the adapter: never reaches the car. */
    const val READ_VOLTAGE = "ATRV"
    /** Back to receiving every address after [CanTarget.filter] (v1.2). */
    const val ALL_ADDRESSES = "ATAR"
    /** Clears the receive filter too (v1.4b): tried when [ALL_ADDRESSES] doesn't take. */
    const val FILTER_RESET = "ATCRA"
    /** Ways to drop a receive filter, oldest first. */
    val CLEAR_FILTERS = listOf(ALL_ADDRESSES, FILTER_RESET)

    private const val REFUSED_REPLY = "?"
    private val VOLTAGE = Regex("(\\d{1,2}(?:\\.\\d{1,2})?)\\s*[Vv]?")
    /** A car's 12V system, from a battery flattened by cranking to an alternator out of control; anything else is a misread. */
    private val VOLTAGE_RANGE = 5.0..20.0
    private const val OK_REPLY = "OK"
    /** Shorter than this isn't taken as the adapter's name (e.g. a stray "OK"). */
    private const val MIN_NAME = 3
    /**
     * In a reply, these mean the command didn't run as asked or the reply belongs to another command: the
     * adapter's own error words ("STOPPED" when a command interrupted the last one, "CAN ERROR", "BUS
     * BUSY", "DATA ERROR", "FB ERROR"…, all containing ERROR) and the "NO DATA" [Elm327Link.send] adds
     * when no prompt came in time.
     */
    private val ERROR_WORDS = listOf("STOPPED", "ERROR", "BUFFER FULL", "BUS BUSY", "NO DATA", "UNABLE TO CONNECT", "LV RESET", "SEARCHING")
    /** In a reply that isn't the adapter's name: a refused, interrupted or failed command, or a bare OK. */
    private val NOT_A_NAME = ERROR_WORDS + listOf(REFUSED_REPLY, OK_REPLY)
    /** The first version that has the activity monitor ([ACTIVITY_COUNT]). */
    private val ACTIVITY_MONITOR_SINCE = Version(2, 0)

    /**
     * The ELM327 version each command first appeared in (Elm's command sheet, above). A clone that refuses a
     * command older than the version it claims gives itself away; one that claims an old version may honestly
     * lack it. Only refusals while connecting are judged, so only the optional settings sent then are listed
     * (ATE0 isn't: refusing it ends the connection).
     */
    private val SINCE = listOf(
        Regex("ATL[01]|ATH[01]") to Version(1, 0),
        Regex("ATAT[012]") to Version(1, 2),
        Regex("ATS[01]") to Version(1, 3),
        Regex(ACTIVITY_COUNT) to ACTIVITY_MONITOR_SINCE,
    )

    /** Versions Elm Electronics never released; only clones claim them (v1.5 is the usual one). */
    private val NEVER_RELEASED = setOf(Version(1, 4, 'a'), Version(1, 5), Version(1, 6), Version(1, 7), Version(1, 8), Version(1, 9))

    private val ELM_VERSION = Regex("""ELM327\s*v?(\d{1,2})\.(\d{1,2})([a-z]?)""", RegexOption.IGNORE_CASE)
    private val STN_ID = Regex("""^STN\d{4}\b.*""", RegexOption.IGNORE_CASE)
    private val HEX_COUNT = Regex("^[0-9A-F]{1,2}$", RegexOption.IGNORE_CASE)
    /** "OBDLink MX+ r1.2" → "OBDLink MX+": the hardware revision isn't part of the name. */
    private val HARDWARE_REVISION = Regex("""\s+r\d+(\.\d+)*$""", RegexOption.IGNORE_CASE)
    /** ATDPN's answer: protocol 0–9, A, B or C, "A" in front when it was found automatically. */
    private val PROTOCOL = Regex("^A?([0-9A-C])$")
    /** A reply to 0100 from one computer: "41 00" and its 4 bytes. */
    private val PIDS_SUPPORTED_REPLY = Regex("^4100[0-9A-F]{8}")

    /** An ELM327 version: 1.4b = (1, 4, 'b'). */
    data class Version(val major: Int, val minor: Int, val letter: Char? = null) : Comparable<Version> {
        override fun compareTo(other: Version): Int =
            compareValuesBy(this, other, Version::major, Version::minor, { it.letter ?: ' ' })
        override fun toString() = "$major.$minor${letter ?: ""}"
    }

    /**
     * Everything the adapter said while connecting, and what it refused. [reset] is its reply to ATZ;
     * [firmware] and [device] its replies to STI and STDI (null = not asked). [refusedAtStart] were refused
     * while connecting and count towards the verdict; [refusedLater] (engine-only commands) are only worked
     * around, since a reply muddled by a busy moment mustn't turn a good adapter into a clone mid-drive.
     */
    data class Findings(
        val reset: String,
        val firmware: String? = null,
        val device: String? = null,
        val refusedAtStart: List<String> = emptyList(),
        val refusedLater: List<String> = emptyList(),
        val fastTiming: Boolean = false,
    )

    /** The reply's lines, trimmed, without blank ones or the echo of [cmd]. */
    private fun replyLines(reply: String, cmd: String) =
        reply.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.equals(cmd, ignoreCase = true) }

    private fun hasErrorWord(lines: List<String>) = lines.any { line -> ERROR_WORDS.any { line.contains(it, ignoreCase = true) } }

    /**
     * How [reply] answers the setting [cmd]: exactly "OK" is accepted, exactly "?" refused. Anything else
     * (nothing, a timeout, STOPPED or another error word, or a mix such as a leftover "?" and an "OK") is
     * NO_ANSWER: it may belong to another command, so it proves nothing either way.
     */
    fun answer(reply: String, cmd: String): Answer = classify(replyLines(reply, cmd)) { it == listOf(OK_REPLY) }

    /** How [reply] answers ATAMC: a hex count is accepted (a genuine v2.x), "?" refused, anything else unclear. */
    fun activityAnswer(reply: String): Answer =
        classify(replyLines(reply, ACTIVITY_COUNT)) { it.size == 1 && HEX_COUNT.matches(it[0]) }

    private fun classify(lines: List<String>, accepted: (List<String>) -> Boolean): Answer = when {
        lines.isEmpty() || hasErrorWord(lines) -> Answer.NO_ANSWER
        lines == listOf(REFUSED_REPLY) -> Answer.REFUSED
        accepted(lines) -> Answer.ACCEPTED
        else -> Answer.NO_ANSWER
    }

    /**
     * The adapter's name in a reply to ATI ("ELM327 v1.5", or a clone's own), null when the reply isn't one
     * (too short, "?", "OK", an error word or a timeout). The echo of ATI is skipped.
     */
    fun adapterName(reply: String): String? =
        replyLines(reply, IDENTIFY).firstOrNull()?.takeIf { isNameLike(it) }

    /** True if [line] could be an adapter's name rather than a refused, failed or bare-OK reply. */
    fun isNameLike(line: String): Boolean = line.length >= MIN_NAME && NOT_A_NAME.none { line.contains(it, ignoreCase = true) }

    /** True if [reply] to ATI carries the adapter's [name] and nothing muddled: the adapter is back in step. */
    fun isSettled(reply: String, name: String): Boolean {
        val lines = cleanIdentify(reply) ?: return false
        return lines.any { it.contains(name, ignoreCase = true) }
    }

    /**
     * [reply] to ATI as its lines when it's clean (no "?", error word or timeout), else null. With no known
     * name, one clean reply proves nothing: it may be the previous command's late "OK". Two equal ones in a
     * row, with a pause between, do.
     */
    fun cleanIdentify(reply: String): List<String>? {
        val lines = replyLines(reply, IDENTIFY)
        return lines.takeUnless { it.isEmpty() || hasErrorWord(it) || REFUSED_REPLY in it }
    }

    /** The adapter's name in its reply to ATZ (the "ELM327 v1.5" line), null when the banner didn't come. */
    fun resetName(reset: String): String? =
        replyLines(reset, "ATZ").firstOrNull { it.contains("ELM", ignoreCase = true) && isNameLike(it) }

    /** The protocol number in a reply to ATDPN ("A6" → "6"), null when the reply isn't one (a timeout, "?"…). */
    fun protocolNumber(reply: String): String? =
        replyLines(reply, "ATDPN").singleOrNull()?.let { PROTOCOL.matchEntire(it.uppercase())?.groupValues?.get(1) }

    /**
     * The voltage in a reply to ATRV ("12.6V"); none for a "?", a timeout or anything that isn't one plain voltage.
     * An ELM327 whose supply dipped too far resets itself and prints "LV RESET" (data sheet, "Error Messages and
     * Alerts"), or its power-up banner. That can come between two commands and be dropped, but the reset also turns
     * echo back on, which the app had turned off: an echoed command says the same.
     */
    fun voltage(reply: String): AdapterVoltage {
        val lines = replyLines(reply, READ_VOLTAGE)
        val restarted = reply.lines().any { it.trim().equals(READ_VOLTAGE, ignoreCase = true) } ||
            lines.any { it.contains("LV RESET", ignoreCase = true) || it.contains("ELM327", ignoreCase = true) }
        val volts = lines.singleOrNull()?.let { VOLTAGE.matchEntire(it)?.groupValues?.get(1)?.toDoubleOrNull() }
        return AdapterVoltage(volts?.takeIf { it in VOLTAGE_RANGE }, restarted)
    }

    /** How many computers answered a 0100 sent with headers off: one "4100…" line each. */
    fun answeringComputers(reply: String): Int =
        reply.lines().count { PIDS_SUPPORTED_REPLY.containsMatchIn(it.replace(" ", "").replace("SEARCHING...", "").trim().uppercase()) }

    /** The ELM327 version claimed in a reply to ATZ or ATI ("ELM327 v1.5"), null when none. */
    fun claimedVersion(reply: String): Version? =
        ELM_VERSION.find(reply)?.destructured?.let { (major, minor, letter) ->
            Version(major.toInt(), minor.toInt(), letter.lowercase().firstOrNull())
        }

    /** The STN chip and firmware from a reply to STI ("STN1110 v4.2.0"), null when it isn't an STN chip. */
    fun stnFirmware(reply: String?): String? =
        reply?.let { replyLines(it, FIRMWARE_ID) }?.firstOrNull { STN_ID.matches(it) }

    /** The device name from a reply to STDI, null when it gave none ("?", "OK", an error or nothing). */
    fun stnDevice(reply: String?): String? =
        reply?.let { replyLines(it, DEVICE_ID) }?.firstOrNull { isNameLike(it) }

    /** True if the reply to STI is a plain answer ("?", "OK" or an STN id); otherwise replies may be out of step. */
    fun isClearFirmwareReply(reply: String): Boolean {
        val lines = replyLines(reply, FIRMWARE_ID)
        return lines == listOf(REFUSED_REPLY) || lines == listOf(OK_REPLY) || stnFirmware(reply) != null
    }

    /** True when the adapter should be asked ATAMC to check a claimed v2.x: not for STN chips. */
    fun shouldCheckActivityMonitor(reset: String, firmware: String?): Boolean =
        stnFirmware(firmware) == null && (claimedVersion(reset)?.let { it >= ACTIVITY_MONITOR_SINCE } ?: false)

    /**
     * Adaptive timing to ask for once the car has answered: ATAT2 on STN chips, whose manual lists it,
     * ATAT1 (the ELM327 default) on everything else, whose timing quality is unknown.
     */
    fun timingFor(firmware: String?): String = if (stnFirmware(firmware) != null) TIMING_FAST else TIMING_NORMAL

    /** What [findings] say about the adapter. */
    fun identify(findings: Findings): AdapterInfo {
        val version = claimedVersion(findings.reset)
        val stn = stnFirmware(findings.firmware)
        val refused = findings.refusedAtStart + findings.refusedLater
        if (stn != null) {
            val device = stnDevice(findings.device)
            return AdapterInfo(AdapterKind.STN, device?.replace(HARDWARE_REVISION, "") ?: stn.substringBefore(' '),
                version?.toString(), stn, device, emptyList(), refused, findings.fastTiming)
        }
        val signs = cloneSigns(version, findings)
        val kind = if (signs.isEmpty()) AdapterKind.ELM327 else AdapterKind.CLONE
        val name = when {
            kind == AdapterKind.ELM327 -> if (version != null) "ELM327 v$version" else "ELM327-compatible adapter"
            version != null -> "ELM327 v$version (clone)"
            else -> "ELM327 clone"
        }
        return AdapterInfo(kind, name, version?.toString(), null, null, signs, refused, findings.fastTiming)
    }

    private fun cloneSigns(version: Version?, findings: Findings): List<String> {
        val signs = mutableListOf<String>()
        if (version != null && version in NEVER_RELEASED) signs += "it claims v$version, which Elm Electronics never released"
        // a genuine ELM327 answers "?" to any command it doesn't have, ST commands included
        if (findings.firmware?.let { replyLines(it, FIRMWARE_ID) } == listOf(OK_REPLY)) {
            signs += "it answered OK to STI, an OBDLink-only command, so it seems to accept anything"
        }
        if (version != null) for (cmd in findings.refusedAtStart) {
            val since = SINCE.firstOrNull { it.first.matches(cmd) }?.second ?: continue
            if (since <= version) signs += "it refused $cmd, which every ELM327 since v$since has"
        }
        return signs
    }

    /** Where requests to one computer go on CAN (the engine, or another for [canTarget]), and the commands to switch there and back. */
    data class CanTarget(val header: String, val filter: String, val broadcast: String)

    /**
     * Engine-only addressing: a physical request to the engine computer (ISO 15765-4: 7E0 on 11-bit,
     * DA10F1 on 29-bit) and its reply address as a receive filter. The header alone is enough for only the
     * engine to answer, so an adapter that refuses ATCRA still reads the engine on its own; the filter
     * only keeps out frames other computers send unasked.
     */
    fun engineTarget(is29bit: Boolean): CanTarget =
        if (is29bit) CanTarget("ATSHDA10F1", "ATCRA18DAF110", "ATSHDB33F1")
        else CanTarget("ATSH7E0", "ATCRA7E8", "ATSH7DF")

    /**
     * Requests to the 11-bit CAN computer at [request] (e.g. "7B0"), listening to its [reply] address ("7B8"),
     * and back to broadcast (7DF) afterwards.
     * @throws IllegalArgumentException unless both are 3 hex digits from 000 to 7FF (11-bit ids), so nothing
     *   else can reach the adapter as part of the command.
     */
    fun canTarget(request: String, reply: String): CanTarget {
        val to = request.uppercase()
        val from = reply.uppercase()
        require(isCan11BitId(to) && isCan11BitId(from)) { "Not 11-bit CAN ids: $request → $reply" }
        return CanTarget("ATSH$to", "ATCRA$from", "ATSH7DF")
    }

    private fun isCan11BitId(id: String): Boolean =
        id.length == CAN_11BIT_DIGITS && id.all(ObdParser::isHex) && id.toInt(16) <= CAN_11BIT_MAX

    private const val CAN_11BIT_DIGITS = 3
    private const val CAN_11BIT_MAX = 0x7FF
}
