package com.obdreader.app

/**
 * OBD on UDS (SAE J1979-2): how newer cars may answer the standard OBD requests. California's OBD II rule allows it
 * for model years 2023–2026 and requires it from 2027 on cars using ISO 15765-4 CAN (13 CCR 1968.2 (d)(9.2), 2021
 * amendments). Such a car may not answer the classic modes (01, 03, 09…) at all; the same data comes through UDS
 * (ISO 14229-1) services, which this file asks for and turns back into the classic replies the rest of the app reads:
 * - current data, Mode 01 PID xx → service 22 (read data by identifier) DID F4xx, the same data bytes and scaling
 *   ([Pids]): 22 F4 0C → 62 F4 0C 1A F8. DID F400 is the PID 01–20 support bitmap, F420 the next, and so on;
 * - vehicle information, Mode 09 InfoType xx → 22 F8xx (VIN at F802, calibration IDs F804, ECU name F80A);
 * - stored (03) and pending (07) codes → 19 42 33 <status mask> 02 (report WWH-OBD DTCs by mask record, emissions
 *   functional group 33, status mask 08 confirmed or 04 pending, severity mask 02). The reply is 59 42 33
 *   <status availability> <severity availability> <DTC format>, then 5-byte records: <severity> <DTC high, middle,
 *   low> <status>. Format 04 is SAE J2012-DA's 3-byte DTC (2 bytes as in Mode 03, then the failure type);
 * - permanent codes (0A) → 19 55 33: reply 59 55 33 <status availability> <DTC format>, then 4-byte records
 *   <DTC high, middle, low> <status>;
 * - clearing (04) → 14 FF FF 33 (clear the emissions group), positive reply 54.
 *
 * Sources: CARB, 13 CCR 1968.2 final regulation order (2021), (d)(9.2), for the model years; PEAK-System, PCAN-OBDonUDS
 * API user manual 1.0.0 (2024), which lists the DID ranges F4xx/F5xx/F6xx/F8xx, services 22/19/14/31, sub-functions
 * 42/55/04/1A/56, functional group 33, status masks 08/04, severity mask 02, group of DTC FFFF33 and VIN DID F802;
 * Bosch, "GST implementation of J1979-2" (IM Solutions OBD communication webinar, June 2020), which shows the
 * request 19 42 33 08 02, the reply 59 42 33 FF 02 04 … and DTC format 04 for cars (02 for heavy trucks, SAE J1939-73).
 *
 * NOT CONFIRMED (no public copy of SAE J1979-2 or J1979-DA was found; checked against neither):
 * - that DID F401 carries the same 4 bytes as Mode 01 PID 01 (light, code count, readiness): J1979-2 also brings
 *   new readiness groups (DIDs F5xx, service 19 56), which the app doesn't read yet;
 * - whether an F8xx text answer starts with the item count byte Mode 09 has on CAN (49 02 01 …): both are read;
 * - how a J1979-2 car answers a classic 0100 (nothing, or a refusal): both are handled;
 * - which CAN speeds and ID lengths to try when the adapter's own search finds nothing: the four ISO 15765-4 ones.
 * Freeze frames (19 04) and self-test results (22 F6xx) aren't read yet.
 */
object ObdOnUds {

    /** Asks which DIDs F401–F420 (PIDs 01–20) the car has: what a car on OBD on UDS answers, and 0100 may not get. */
    const val SUPPORT_REQUEST = "22F400"
    private const val SUPPORT_REPLY = "62F400"
    /** The support bitmap's 4 bytes. */
    private const val BITMAP_BYTES = 4
    /** ISO 15765-4's protocols as ELM327 numbers: 11-bit 500 kbit/s (most cars), 29-bit 500, 11-bit 250, 29-bit 250. */
    private val CAN_PROTOCOLS = listOf("6", "7", "8", "9")
    private const val AUTO_PROTOCOL = "ATSP0"
    /** The adapter ends a missing answer itself (NO DATA, CAN ERROR) well within this; it only bounds a hung one. */
    private const val PROBE_TIMEOUT_MS = 1_500L
    private const val SETTING_TIMEOUT_MS = 1_000L
    private const val CODES_TIMEOUT_MS = 6_000L
    private const val NO_DATA = "NO DATA"

    // ------------------------------------------------------------------ requests and reply bytes

    private const val READ_DATA = 0x22
    private const val READ_DATA_REPLY = 0x62
    private const val READ_CODES = 0x19
    private const val READ_CODES_REPLY = 0x59
    private const val CLEAR = 0x14
    private const val CLEAR_REPLY = 0x54
    private const val NEGATIVE_REPLY = 0x7F
    /** "Busy, the answer follows": not an answer in itself. */
    private const val RESPONSE_PENDING = 0x78
    private const val CURRENT_DATA_DID = 0xF4
    private const val VEHICLE_INFO_DID = 0xF8
    private const val BY_MASK_RECORD = 0x42
    private const val PERMANENT_RECORD = 0x55
    private const val EMISSIONS_GROUP = 0x33
    /** SAE J2012-DA DTC format 04: the 3-byte DTC (failure type in the third byte). */
    private const val J2012_FORMAT = 0x04
    /** ISO 14229-1 DTC status bits used as masks: confirmed (stored) and pending. */
    private const val STATUS_CONFIRMED = 0x08
    private const val STATUS_PENDING = 0x04
    /** DTC severity mask in the request: class 1, as in both sources above. */
    private const val SEVERITY_MASK = 0x02

    private fun hex(vararg bytes: Int) = bytes.joinToString("") { "%02X".format(it) }

    private val CONFIRMED_CODES_REQUEST = hex(READ_CODES, BY_MASK_RECORD, EMISSIONS_GROUP, STATUS_CONFIRMED, SEVERITY_MASK)
    private val PENDING_CODES_REQUEST = hex(READ_CODES, BY_MASK_RECORD, EMISSIONS_GROUP, STATUS_PENDING, SEVERITY_MASK)
    private val PERMANENT_CODES_REQUEST = hex(READ_CODES, PERMANENT_RECORD, EMISSIONS_GROUP)
    private val CLEAR_REQUEST = hex(CLEAR, 0xFF, 0xFF, EMISSIONS_GROUP)

    // classic replies (SAE J1979)
    private const val MODE01_REPLY = 0x41
    private const val MODE09_REPLY = 0x49
    private const val CLEAR_DONE = 0x44

    /** Bytes of one item in Mode 09 text answers: VIN 17, calibration ID 16, ECU name 20 (SAE J1979). */
    private val TEXT_ITEM_BYTES = mapOf(0x02 to 17, 0x04 to 16, 0x0A to 20)
    /** InfoType support bitmaps (00, 20, 40…): every 32nd. */
    private const val BITMAP_STEP = 0x20

    // ------------------------------------------------------------------ detection

    /** True when [reply0100] has a classic answer ("41 00 …"): the car speaks classic OBD. */
    fun answersClassic(reply0100: String): Boolean = ObdParser.cleanLines(reply0100).any { it.startsWith("4100") }

    /** True when [raw] (headers off) holds a support bitmap answer to [SUPPORT_REQUEST]. */
    fun answersUds(raw: String): Boolean =
        ObdParser.canMessages(raw).any { it.startsWith(SUPPORT_REPLY) && it.length >= SUPPORT_REPLY.length + BITMAP_BYTES * 2 }

    /**
     * Whether the car uses OBD on UDS, asked only when [reply0100] (the connection's first 0100, headers off) has no
     * classic answer, so a classic car's connection sends nothing more. When the adapter found the car's protocol
     * but got no "41 00" (a refusal, say), 22 F400 is asked on it. When its search found nothing, each ISO 15765-4
     * protocol is tried with 22 F400; if none answers, the adapter is put back on automatic search (ATSP0) as before.
     * @param send sends a command with a reply timeout and returns the raw reply.
     * @return true if the car answered 22 F400; the adapter is then left on the protocol it answered on.
     */
    fun detect(reply0100: String, send: (String, Long) -> String, log: (String) -> Unit): Boolean {
        if (answersClassic(reply0100)) return false
        if (!ObdParser.isError(reply0100)) {
            val uds = answersUds(send(SUPPORT_REQUEST, PROBE_TIMEOUT_MS))
            if (uds) log("The car answered $SUPPORT_REQUEST but not 0100: it uses OBD on UDS (SAE J1979-2)")
            return uds
        }
        for (protocol in CAN_PROTOCOLS) {
            send("ATSP$protocol", SETTING_TIMEOUT_MS)
            if (answersUds(send(SUPPORT_REQUEST, PROBE_TIMEOUT_MS))) {
                log("No answer to 0100, but $SUPPORT_REQUEST answered on protocol $protocol: the car uses OBD on UDS (SAE J1979-2)")
                return true
            }
        }
        send(AUTO_PROTOCOL, SETTING_TIMEOUT_MS)
        return false
    }

    /** [car] as the app talks to it: through [Link] if it uses OBD on UDS, else as it is. */
    fun linkFor(car: ObdLink, log: (String) -> Unit): ObdLink = if (car.usesObdOnUds && car !is Link) Link(car, log) else car

    // ------------------------------------------------------------------ translating requests

    /** What a classic request is on an OBD-on-UDS car. */
    internal enum class Kind(val udsService: Int) {
        CURRENT_DATA(READ_DATA), VEHICLE_INFO(READ_DATA), CONFIRMED_CODES(READ_CODES), PENDING_CODES(READ_CODES),
        PERMANENT_CODES(READ_CODES), CLEAR_CODES(CLEAR),
    }

    /** How one request is sent. */
    internal sealed interface Route {
        /** Not a classic OBD request (AT, UDS, Mode 21…): sent as it is. */
        data object AsIs : Route
        /** A classic request with no OBD-on-UDS equivalent here (freeze frame, Mode 06, several PIDs at once). */
        data object Unanswered : Route
        /** [request] asks for the same; [id] is the PID or InfoType, [mode] the classic mode byte. */
        data class Translated(val request: String, val kind: Kind, val mode: Int, val id: Int = 0) : Route
    }

    /** The route for [cmd] (upper case, no spaces). */
    internal fun route(cmd: String): Route {
        if (cmd.length < 2 || !cmd.all(ObdParser::isHex)) return Route.AsIs
        val mode = cmd.substring(0, 2).toInt(16)
        val id = if (cmd.length >= 4) cmd.substring(2, 4).toInt(16) else 0
        return when (mode) {
            // "010C1": an ELM327 response-count suffix, one digit
            0x01 -> if (cmd.length == 4 || cmd.length == 5) Route.Translated(hex(READ_DATA, CURRENT_DATA_DID, id), Kind.CURRENT_DATA, mode, id)
                else Route.Unanswered
            0x09 -> if (cmd.length == 4) Route.Translated(hex(READ_DATA, VEHICLE_INFO_DID, id), Kind.VEHICLE_INFO, mode, id)
                else Route.Unanswered
            0x03 -> codes(cmd, CONFIRMED_CODES_REQUEST, Kind.CONFIRMED_CODES, mode)
            0x07 -> codes(cmd, PENDING_CODES_REQUEST, Kind.PENDING_CODES, mode)
            0x0A -> codes(cmd, PERMANENT_CODES_REQUEST, Kind.PERMANENT_CODES, mode)
            0x04 -> codes(cmd, CLEAR_REQUEST, Kind.CLEAR_CODES, mode)
            0x02, 0x05, 0x06, 0x08 -> Route.Unanswered
            else -> Route.AsIs
        }
    }

    private fun codes(cmd: String, request: String, kind: Kind, mode: Int): Route =
        if (cmd.length == 2) Route.Translated(request, kind, mode) else Route.Unanswered

    // ------------------------------------------------------------------ code records

    /** One code record: the DTC's 3 bytes (the third the failure type) and its ISO 14229-1 status byte. */
    data class CodeRecord(val high: Int, val middle: Int, val failureType: Int, val status: Int) {
        /** The base code ("P0301"), or null for 00 00 (padding). */
        val code: String? get() = ObdParser.decodeDtc(high, middle)
    }

    /**
     * The records in one computer's answer to 19 42 or 19 55 ([data] from the reply byte on), or null when it isn't
     * one, its length doesn't fit whole records (a frame missing would shift every code), or its DTC format isn't
     * SAE J2012-DA's (heavy trucks' J1939 codes aren't P-codes).
     */
    fun codeRecords(data: IntArray): List<CodeRecord>? {
        if (data.size < 3 || data[0] != READ_CODES_REPLY || data[2] != EMISSIONS_GROUP) return null
        // 59 42 33 <status avail.> <severity avail.> <format>, records <severity> <DTC 3> <status>
        // 59 55 33 <status avail.> <format>, records <DTC 3> <status>
        val (formatAt, recordBytes, dtcAt) = when (data[1]) {
            BY_MASK_RECORD -> Triple(5, 5, 1)
            PERMANENT_RECORD -> Triple(4, 4, 0)
            else -> return null
        }
        if (data.size <= formatAt || data[formatAt] != J2012_FORMAT) return null
        val start = formatAt + 1
        if ((data.size - start) % recordBytes != 0) return null
        return (start until data.size step recordBytes).map { i ->
            CodeRecord(data[i + dtcAt], data[i + dtcAt + 1], data[i + dtcAt + 2], data[i + dtcAt + 3])
        }
    }

    /**
     * The codes of [kind] in [raw], a reply read with headers on to the request for that kind, each tagged with the
     * computer that sent it and keeping its failure type and status. Cut-off answers are left out.
     * @return null when any computer's answer (other than a refusal) can't be read: "no codes" would be a false
     *   all-clear, and the engine's unreadable answer mustn't hide behind a gearbox's readable empty one. Each answer
     *   that can't be read is logged with its bytes.
     */
    fun codesFrom(raw: String, kind: Dtc.Kind, is29bit: Boolean, log: (String) -> Unit = {}): List<Dtc>? {
        // by address: interleaved multi-frame answers end in any order
        val messages = Diagnostics.messages(raw, isCan = true, is29bit = is29bit).sortedBy { it.header }
        val answers = messages.filter { it.data.isNotEmpty() && it.data[0] != NEGATIVE_REPLY }
        var readable = 0
        val codes = answers.flatMap { m ->
            val records = if (m.complete) codeRecords(m.data) else null
            if (records == null) {
                log("OBD on UDS: ${kind.name.lowercase()} code answer from ${m.header} not understood" +
                    "${if (m.complete) "" else " (cut off)"}: ${m.data.joinToString("") { "%02X".format(it) }}")
                return@flatMap emptyList()
            }
            readable++
            val module = Diagnostics.moduleName(m.header, isCan = true, is29bit = is29bit)
            records.filter { r -> kind == Dtc.Kind.PERMANENT || r.status and statusMask(kind) != 0 }.mapNotNull { r ->
                val code = r.code ?: return@mapNotNull null
                Dtc(code, kind, module, address = m.header, failureType = r.failureType, status = r.status)
            }
        }.distinct()
        return if (readable != answers.size) null else codes
    }

    private fun statusMask(kind: Dtc.Kind) = if (kind == Dtc.Kind.STORED) STATUS_CONFIRMED else STATUS_PENDING

    /**
     * Stored, pending and permanent codes of an OBD-on-UDS car with their failure types, like the classic scan's
     * Mode 03 / 07 / 0A. [send] must reach the car as it is (not translated) with headers on.
     * @throws Unreadable when the car answered one of the requests but no answer could be read (see [codesFrom]),
     *   so a scan isn't taken (and saved) as "no codes".
     */
    fun readEmissionCodes(send: (String, Long) -> String, is29bit: Boolean, log: (String) -> Unit = {}): List<Dtc> =
        listOf(CONFIRMED_CODES_REQUEST to Dtc.Kind.STORED, PENDING_CODES_REQUEST to Dtc.Kind.PENDING,
            PERMANENT_CODES_REQUEST to Dtc.Kind.PERMANENT)
            .flatMap { (request, kind) ->
                codesFrom(send(request, CODES_TIMEOUT_MS), kind, is29bit, log) ?: throw Unreadable(request)
            }

    /** The car answered [request] in a way the app can't read (the Log tab has the bytes). */
    class Unreadable(request: String) : IllegalStateException("The car's answer to $request couldn't be read (OBD on UDS)")

    // ------------------------------------------------------------------ translating replies

    /** One computer's answer: its header (null with headers off) and its bytes from the reply byte on. */
    private class Answer(val header: String?, val data: IntArray)

    private fun answersIn(raw: String, headers: Boolean, is29bit: Boolean): List<Answer> =
        if (headers) Diagnostics.messages(raw, isCan = true, is29bit = is29bit).filter { it.complete }.sortedBy { it.header }
            .map { Answer(it.header, it.data) }
        else ObdParser.canMessages(raw).map { Answer(null, ObdParser.hexToBytes(it)) }

    /**
     * One computer's answer [d] to [t] in the classic layout, or null if it isn't an answer to it. A refusal becomes
     * the classic refusal (7F <mode> <reason>); "busy, the answer follows" is dropped.
     */
    private fun classic(d: IntArray, t: Route.Translated): IntArray? {
        if (d.size >= 3 && d[0] == NEGATIVE_REPLY && d[1] == t.kind.udsService) {
            return if (d[2] == RESPONSE_PENDING) null else intArrayOf(NEGATIVE_REPLY, t.mode, d[2])
        }
        return when (t.kind) {
            Kind.CURRENT_DATA -> dataAfter(d, CURRENT_DATA_DID, t.id)?.let { intArrayOf(MODE01_REPLY, t.id) + it }
            Kind.VEHICLE_INFO -> dataAfter(d, VEHICLE_INFO_DID, t.id)?.let { vehicleInfo(t.id, it) }
            Kind.CONFIRMED_CODES, Kind.PENDING_CODES, Kind.PERMANENT_CODES -> classicCodes(d, t)
            Kind.CLEAR_CODES -> if (d.isNotEmpty() && d[0] == CLEAR_REPLY) intArrayOf(CLEAR_DONE) else null
        }
    }

    /** The data in a 62 <range> <id> answer, or null if [d] isn't one. */
    private fun dataAfter(d: IntArray, range: Int, id: Int): IntArray? =
        if (d.size >= 3 && d[0] == READ_DATA_REPLY && d[1] == range && d[2] == id) d.copyOfRange(3, d.size) else null

    /**
     * Mode 09 on CAN: support bitmaps as they are; text items (VIN, calibration IDs, ECU name) with the item count
     * before them, added unless the car sent one (see the class comment); other InfoTypes as the car sent them.
     */
    private fun vehicleInfo(id: Int, data: IntArray): IntArray {
        val head = intArrayOf(MODE09_REPLY, id)
        val itemBytes = TEXT_ITEM_BYTES[id]
        if (id % BITMAP_STEP == 0 || itemBytes == null || data.isEmpty()) return head + data
        val hasCount = data.size % itemBytes == 1 && data[0] == data.size / itemBytes
        if (hasCount) return head + data
        val count = if (data.size % itemBytes == 0) data.size / itemBytes else 1
        return head + intArrayOf(count) + data
    }

    /** A code answer as Mode 03 / 07 / 0A on CAN: <mode> <count> then 2 bytes per code; failure types are dropped. */
    private fun classicCodes(d: IntArray, t: Route.Translated): IntArray? {
        val records = codeRecords(d) ?: return null
        val kind = when (t.kind) { Kind.CONFIRMED_CODES -> Dtc.Kind.STORED; Kind.PENDING_CODES -> Dtc.Kind.PENDING; else -> Dtc.Kind.PERMANENT }
        val codes = records
            .filter { kind == Dtc.Kind.PERMANENT || it.status and statusMask(kind) != 0 }
            .filter { it.code != null }
            .map { it.high to it.middle }
            .distinct()
            .take(MAX_COUNT)
        return intArrayOf(t.mode + CLASSIC_REPLY_OFFSET, codes.size) + codes.flatMap { listOf(it.first, it.second) }
    }

    private const val CLASSIC_REPLY_OFFSET = 0x40
    private const val MAX_COUNT = 0xFF
    private const val SINGLE_FRAME_MAX = 7
    private const val FIRST_FRAME_BYTES = 6
    private const val CONSECUTIVE_BYTES = 7
    private const val FIRST_FRAME = 0x10
    private const val CONSECUTIVE_FRAME = 0x20
    private const val SEQUENCE_WRAP = 16
    private val INDEXED_LINE = Regex("^[0-9A-F]:")

    /**
     * Print [answers] the way an ELM327 would print classic ones: headers off, one line of bytes per computer (the
     * app's parsers read a long line as one message); headers on, ISO-TP frames after each header.
     */
    private fun elmLines(answers: List<Pair<String?, IntArray>>, spaces: Boolean): List<String> {
        val sep = if (spaces) " " else ""
        fun bytes(b: List<Int>) = b.joinToString(sep) { "%02X".format(it) }
        return answers.flatMap { (header, data) ->
            if (header == null) return@flatMap listOf(bytes(data.toList()))
            val d = data.toList()
            if (d.size <= SINGLE_FRAME_MAX) return@flatMap listOf(header + sep + bytes(listOf(d.size) + d))
            val first = header + sep + bytes(listOf(FIRST_FRAME or (d.size shr 8), d.size and 0xFF) + d.take(FIRST_FRAME_BYTES))
            listOf(first) + d.drop(FIRST_FRAME_BYTES).chunked(CONSECUTIVE_BYTES).mapIndexed { i, chunk ->
                header + sep + bytes(listOf(CONSECUTIVE_FRAME or ((i + 1) % SEQUENCE_WRAP)) + chunk)
            }
        }
    }

    /** The adapter's own words in [raw] ("BUFFER FULL", "LV RESET", a restart banner…), kept in a translated reply. */
    private fun adapterNotices(raw: String): List<String> =
        raw.split('\r', '\n').map { it.trim() }.filter { line ->
            val s = line.replace(" ", "").uppercase()
            s.isNotEmpty() && s != ">" && !s.all(ObdParser::isHex) && !INDEXED_LINE.containsMatchIn(s)
        }

    /**
     * [raw], the car's reply to [t]'s request, as the classic reply: every computer's answer turned back, plus the
     * adapter's own notices. Nothing to turn back: an adapter error as it came, else "NO DATA".
     */
    internal fun classicReply(raw: String, t: Route.Translated, headers: Boolean, spaces: Boolean, is29bit: Boolean): String {
        val answers = answersIn(raw, headers, is29bit).mapNotNull { a -> classic(a.data, t)?.let { a.header to it } }
        if (answers.isEmpty()) {
            if (ObdParser.isError(raw)) return raw.trim()
            // a restart banner or "LV RESET" after a stray fragment must still be seen (VinAutoRead.restartIn)
            return (listOf(NO_DATA) + adapterNotices(raw)).joinToString("\r")
        }
        return (elmLines(answers, spaces) + adapterNotices(raw)).joinToString("\r")
    }

    // ------------------------------------------------------------------ the link

    /**
     * A car on OBD on UDS as the app talks to it: classic requests are sent as their UDS equivalents (see the class
     * comment) and the answers come back in the classic layout, so live values, readiness, the VIN, code counts and
     * clearing work unchanged. Anything else (AT commands, UDS requests, Mode 21) reaches [car] as it is, and so do
     * engine-only and one-computer addressing. Replies follow the headers setting (ATH0/ATH1) sent through it; the
     * app runs with echo and spaces off, but a laptop on the bridge may turn them on, so those are followed too.
     * Classic requests with no equivalent here (freeze frame, Mode 06, several PIDs at once) get "NO DATA" without
     * reaching the car. Failure types are dropped from these code answers: [readEmissionCodes] keeps them.
     */
    class Link(private val car: ObdLink, private val log: (String) -> Unit) : ObdLink by car {
        @Volatile private var headers = false
        @Volatile private var spaces = false
        @Volatile private var echo = false

        override val usesObdOnUds: Boolean get() = true

        override fun send(cmd: String, timeoutMs: Long): String {
            val c = cmd.trim().uppercase().replace(" ", "")
            follow(c)
            val reply = when (val r = route(c)) {
                Route.AsIs -> return car.send(cmd, timeoutMs)
                Route.Unanswered -> { log("> $cmd (not asked: no OBD on UDS equivalent yet)"); NO_DATA }
                is Route.Translated -> classicReply(car.send(r.request, timeoutMs), r, headers, spaces, car.is29bit)
            }
            return if (echo) cmd + "\r" + reply else reply
        }

        /** Keep up with the output settings, which [car] applies to the replies this turns back. */
        private fun follow(c: String) {
            when (c) {
                "ATH0" -> headers = false
                "ATH1" -> headers = true
                "ATS0" -> spaces = false
                "ATS1" -> spaces = true
                "ATE0" -> echo = false
                "ATE1" -> echo = true
                // an ELM327 reset: echo and spaces on, headers off (ELM327 datasheet, defaults)
                "ATZ", "ATWS" -> { echo = true; spaces = true; headers = false }
                "ATD" -> { spaces = true; headers = false }
            }
        }

        override fun restoreFormat() {
            headers = false; spaces = false; echo = false
            car.restoreFormat()
        }
    }
}
