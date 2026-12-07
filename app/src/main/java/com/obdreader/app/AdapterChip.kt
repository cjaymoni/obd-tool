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
 * What the adapter turned out to be, for the UI and the log. Read-only; [Elm327Link] replaces it when it
 * learns more (a command refused later, e.g. the first engine-only read after connecting).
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
    /** Commands the adapter answered "?" to, in the order found, so the app worked around them. */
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
 * Pure rules for telling OBDLink/STN chips, genuine ELM327s and clones apart, and for the commands the
 * app falls back from. [Elm327Link] does the talking; everything here is checked on a computer
 * (tools/adapter_check).
 *
 * Sources:
 * - ELM327 version history (Elm Electronics' datasheet, summarised on Wikipedia's "ELM327" page): adaptive
 *   timing (AT0/1/2) came in v1.2, CAN receive address (CRA) and space control (S0/S1) in v1.3, the
 *   activity monitor (AMC) in v2.0; v1.4a and v1.5 were never released. Clones mostly run copied v1.4
 *   firmware and may claim any version.
 * - FORScan forum, "Known problems with china clones of ELM327" (2015): a "v1.5" clone answered "?" to
 *   ATPPS, ATR1, ATST32, ATS0, ATAT1, ATCF700 and ATCMF00, while ATE0, ATL0 and ATH0 worked; a "v2.1"
 *   clone refused ATPP and ATR1.
 * - STN11xx/STN21xx Family Reference and Programming Manual (OBD Solutions / ScanTool): STI prints the
 *   firmware ID ("STN1100 v1.2.3"), STDI the device ("OBDLink r1.7"); AT0/AT1/AT2 are supported.
 *   A genuine ELM327 answers "?" to ST commands, like any unknown command.
 */
object AdapterChip {

    /** How the adapter answered an AT or ST command. */
    enum class Answer { ACCEPTED, REFUSED, NO_ANSWER }

    /** Commands the app sends while connecting. Only [ECHO_OFF] is required: echoed requests would be misread. */
    const val ECHO_OFF = "ATE0"
    const val LINEFEEDS_OFF = "ATL0"
    const val SPACES_OFF = "ATS0"
    const val HEADERS_OFF = "ATH0"
    const val TIMING_NORMAL = "ATAT1"
    /** More aggressive adaptive timing: shorter waits after the last reply, so faster polling. */
    const val TIMING_FAST = "ATAT2"
    const val FIRMWARE_ID = "STI"
    const val DEVICE_ID = "STDI"
    /** Activity monitor count: read-only, prints a hex byte; only ELM327 v2.0 and later have it. */
    const val ACTIVITY_COUNT = "ATAMC"
    /** Back to receiving every address after [EngineTarget.filter]. */
    const val ALL_ADDRESSES = "ATAR"
    /** Clears the receive filter too (v1.4b): tried when [ALL_ADDRESSES] doesn't take. */
    const val FILTER_RESET = "ATCRA"

    private const val REFUSED_REPLY = "?"
    private const val OK_REPLY = "OK"
    /** What Elm327Link.send adds when no prompt came in time. */
    private const val TIMED_OUT = "NO DATA"
    /** The first version that has the activity monitor ([ACTIVITY_COUNT]). */
    private val ACTIVITY_MONITOR_SINCE = Version(2, 0)

    /**
     * The ELM327 version each command first appeared in (see the sources above). A clone that refuses a
     * command older than the version it claims gives itself away; one that claims an old version may
     * honestly lack it. Commands not listed are left out of the judgement.
     */
    private val SINCE = listOf(
        Regex("ATE[01]|ATL[01]|ATH[01]") to Version(1, 0),
        Regex("ATAT[012]") to Version(1, 2),
        Regex("ATS[01]") to Version(1, 3),
        Regex("ATCRA[0-9A-FX]+") to Version(1, 3),
        Regex(FILTER_RESET) to Version(1, 4, 'b'),
        Regex(ACTIVITY_COUNT) to ACTIVITY_MONITOR_SINCE,
    )

    /** Versions Elm Electronics never released; only clones claim them (v1.5 is the usual one). */
    private val NEVER_RELEASED = setOf(Version(1, 4, 'a'), Version(1, 5), Version(1, 6), Version(1, 7), Version(1, 8), Version(1, 9))

    private val ELM_VERSION = Regex("""ELM327\s*v?(\d{1,2})\.(\d{1,2})([a-z]?)""", RegexOption.IGNORE_CASE)
    private val STN_ID = Regex("""^STN\d{4}\b.*""", RegexOption.IGNORE_CASE)
    /** "OBDLink MX+ r1.2" → "OBDLink MX+": the hardware revision isn't part of the name. */
    private val HARDWARE_REVISION = Regex("""\s+r\d+(\.\d+)*$""", RegexOption.IGNORE_CASE)

    /** An ELM327 version: 1.4b = (1, 4, 'b'). */
    data class Version(val major: Int, val minor: Int, val letter: Char? = null) : Comparable<Version> {
        override fun compareTo(other: Version): Int =
            compareValuesBy(this, other, Version::major, Version::minor, { it.letter ?: ' ' })
        override fun toString() = "$major.$minor${letter ?: ""}"
    }

    /**
     * Everything the adapter said while connecting, plus what it refused later. [reset] is its reply to
     * ATZ; [firmware], [device] and [activityCount] are its replies to STI, STDI and ATAMC (null = not asked).
     */
    data class Findings(
        val reset: String,
        val firmware: String? = null,
        val device: String? = null,
        val activityCount: String? = null,
        val refused: List<String> = emptyList(),
        val fastTiming: Boolean = false,
    )

    /** How [reply] answers an AT/ST command: "?" is refused, "OK" (or any other text) accepted. */
    fun answer(reply: String): Answer {
        val lines = reply.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return when {
            lines.any { it == REFUSED_REPLY } -> Answer.REFUSED
            lines.any { it == OK_REPLY } -> Answer.ACCEPTED
            // Elm327Link.send marks a command that got no prompt in time with a final "NO DATA"
            lines.isEmpty() || lines.last() == TIMED_OUT -> Answer.NO_ANSWER
            else -> Answer.ACCEPTED
        }
    }

    /** The ELM327 version claimed in a reply to ATZ or ATI ("ELM327 v1.5"), null when none. */
    fun claimedVersion(reply: String): Version? =
        ELM_VERSION.find(reply)?.destructured?.let { (major, minor, letter) ->
            Version(major.toInt(), minor.toInt(), letter.lowercase().firstOrNull())
        }

    /** The STN chip and firmware from a reply to STI ("STN1110 v4.2.0"), null when it isn't an STN chip. */
    fun stnFirmware(reply: String?): String? =
        reply?.lines()?.map { it.trim() }?.firstOrNull { STN_ID.matches(it) }

    /** The device name from a reply to STDI, null when it gave none ("?", "OK" or nothing). */
    fun stnDevice(reply: String?): String? =
        reply?.lines()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() && it != REFUSED_REPLY && it != OK_REPLY && it != TIMED_OUT }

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
        if (stn != null) {
            val device = stnDevice(findings.device)
            return AdapterInfo(AdapterKind.STN, device?.replace(HARDWARE_REVISION, "") ?: stn.substringBefore(' '),
                version?.toString(), stn, device, emptyList(), findings.refused, findings.fastTiming)
        }
        val signs = cloneSigns(version, findings)
        val kind = if (signs.isEmpty()) AdapterKind.ELM327 else AdapterKind.CLONE
        val name = when {
            kind == AdapterKind.ELM327 -> if (version != null) "ELM327 v$version" else "ELM327-compatible adapter"
            version != null -> "ELM327 v$version (clone)"
            else -> "ELM327 clone"
        }
        return AdapterInfo(kind, name, version?.toString(), null, null, signs, findings.refused, findings.fastTiming)
    }

    private fun cloneSigns(version: Version?, findings: Findings): List<String> {
        val signs = mutableListOf<String>()
        if (version != null && version in NEVER_RELEASED) signs += "it claims v$version, which Elm Electronics never released"
        // a genuine ELM327 answers "?" to any command it doesn't have, ST commands included
        if (findings.firmware?.lines()?.any { it.trim() == OK_REPLY } == true)
            signs += "it answered OK to STI, an OBDLink-only command, so it seems to accept anything"
        if (version != null) for (cmd in findings.refused) {
            val since = SINCE.firstOrNull { it.first.matches(cmd) }?.second ?: continue
            if (since <= version) signs += "it refused $cmd, which every ELM327 since v$since has"
        }
        return signs
    }

    /** Where engine-only requests go on CAN, and the commands to switch there and back. */
    data class EngineTarget(val header: String, val filter: String, val broadcast: String)

    /**
     * Engine-only addressing: a physical request to the engine computer (ISO 15765-4: 7E0 on 11-bit,
     * DA10F1 on 29-bit) and its reply address as a receive filter. The header alone is enough for only the
     * engine to answer, so an adapter that refuses ATCRA still reads the engine on its own; the filter
     * only keeps out frames other computers send unasked.
     */
    fun engineTarget(is29bit: Boolean): EngineTarget =
        if (is29bit) EngineTarget("ATSHDA10F1", "ATCRA18DAF110", "ATSHDB33F1")
        else EngineTarget("ATSH7E0", "ATCRA7E8", "ATSH7DF")
}
