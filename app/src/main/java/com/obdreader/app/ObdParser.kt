package com.obdreader.app

/**
 * Pure parsing / decoding helpers for ELM327 responses.
 * No Android imports, so this file is easy to unit-test on a plain JVM.
 *
 * The ELM327 is configured with echo off, spaces off and headers off,
 * so a typical reply looks like "410C1AF8".
 */
object ObdParser {

    /** Error words an ELM327 (or clone) may print instead of data. */
    private val ERROR_WORDS = listOf(
        "NO DATA", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS BUSY",
        "DATA ERROR", "STOPPED", "ERROR", "FB ERROR", "LV RESET", "BUFFER FULL", "?"
    )

    /**
     * Turn the raw text of one reply into clean lines of hex.
     * - drops "SEARCHING...", "BUS INIT: ...OK" noise
     * - strips CAN multi-frame indices like "0:" "1:"
     * - drops the lone byte-count line that precedes multi-frame CAN replies (e.g. "014")
     */
    fun cleanLines(raw: String): List<String> {
        return raw.split('\r', '\n')
            .map { it.trim().replace(" ", "").uppercase() }
            .map { it.replace("SEARCHING...", "").replace(Regex("BUSINIT:?\\.*(OK)?"), "") }
            .map { it.replace(Regex("^[0-9A-F]:"), "") }   // multi-frame index
            .filter { it.isNotEmpty() && it != ">" }
            .filter { !(it.length == 3 && it.all(::isHex)) } // CAN length header line
    }

    /**
     * Group CAN reply lines into whole messages.
     * Multi-frame replies look like:  "014" / "0:4902014A4D31" / "1:5A4B4E3836" / "2:..."
     * Frames "1:".."F:" continue the previous message; anything else starts a new one.
     */
    fun canMessages(raw: String): List<String> {
        val messages = mutableListOf<StringBuilder>()
        for (rawLine in raw.split('\r', '\n')) {
            var line = rawLine.trim().replace(" ", "").uppercase()
                .replace("SEARCHING...", "")
            if (line.isEmpty() || line == ">") continue
            if (line.length == 3 && line.all(::isHex)) continue // byte-count header
            val m = Regex("^([0-9A-F]):(.*)$").find(line)
            if (m != null) {
                val idx = m.groupValues[1]
                line = m.groupValues[2]
                if (idx != "0" && messages.isNotEmpty()) {
                    messages.last().append(line)
                    continue
                }
            }
            messages += StringBuilder(line)
        }
        return messages.map { it.toString() }.filter { it.all(::isHex) }
    }

    fun isError(raw: String): Boolean {
        val up = raw.uppercase()
        val lines = cleanLines(up)
        if (lines.isEmpty()) return true
        return lines.all { line -> ERROR_WORDS.any { line.contains(it.replace(" ", "")) } || !line.all(::isHex) }
    }

    /** True if any line of [raw] is an adapter error or timeout, e.g. a multi-part reply cut off by "NO DATA". */
    fun hasErrorLine(raw: String): Boolean =
        cleanLines(raw.uppercase()).any { line -> ERROR_WORDS.any { line.contains(it.replace(" ", "")) } }

    fun isHex(c: Char) = c in '0'..'9' || c in 'A'..'F'

    fun hexToBytes(hex: String): IntArray {
        val clean = hex.filter(::isHex)
        return IntArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16) }
    }

    /**
     * Returns the data bytes for a reply that starts with [prefix] (e.g. "410C"), or null.
     *
     * Cars often have several modules answering the same request. Some answer with filler
     * (all 0xFF = "not available"), so: ignore all-FF answers when a real one exists, then
     * take the answer given most often.
     */
    fun bestData(raw: String, prefix: String, minBytes: Int = 1): IntArray? {
        val answers = answers(raw, prefix, minBytes)
        if (answers.isEmpty()) return null
        val real = answers.filter { a -> !a.all { it == 0xFF } }
        val pool = real.ifEmpty { answers }
        return pool.groupBy { it.toList() }.maxByOrNull { it.value.size }!!.value.first()
    }

    /**
     * Every computer's own answer to a request (data bytes after [prefix]), without "not available"
     * filler (all FF): for values each computer reports for itself, which are combined, not chosen.
     */
    fun allData(raw: String, prefix: String, minBytes: Int = 1): List<IntArray> =
        answers(raw, prefix, minBytes).filter { a -> !a.all { it == 0xFF } }

    /** Every answer's data bytes after [prefix], filler included, at least [minBytes] long. */
    private fun answers(raw: String, prefix: String, minBytes: Int): List<IntArray> =
        cleanLines(raw)
            .filter { it.startsWith(prefix) && it.all(::isHex) }
            .map { hexToBytes(it.substring(prefix.length)) }
            .filter { it.size >= minBytes }

    /** Mode 01 data bytes for [pid] (after "41 PID"). */
    fun mode01Data(raw: String, pid: Int, minBytes: Int = 1): IntArray? =
        bestData(raw, "41" + "%02X".format(pid), minBytes)

    /** Mode 02 (freeze frame 0) data bytes for [pid] (after "42 PID 00"). */
    fun freezeData(raw: String, pid: Int, minBytes: Int = 1): IntArray? =
        bestData(raw, "42" + "%02X".format(pid) + "00", minBytes)

    /**
     * Decode a supported-PIDs bitmask reply (PIDs 00, 20, 40 ...).
     * Returns the set of supported PID numbers.
     */
    fun supportedPids(raw: String, basePid: Int, responsePrefix: String = "41"): Set<Int> {
        // union of what every module supports
        val prefix = responsePrefix + "%02X".format(basePid) + if (responsePrefix == "42") "00" else ""
        val result = mutableSetOf<Int>()
        for (line in cleanLines(raw)) {
            if (!line.startsWith(prefix) || !line.all(::isHex)) continue
            val data = withoutMessageCount(hexToBytes(line.substring(prefix.length)), responsePrefix)
            if (data.size < 4) continue
            if (data.take(4).all { it == 0xFF }) continue // filler module claiming "everything"
            for (byteIdx in 0 until 4) for (bit in 0 until 8) {
                if (data[byteIdx] and (0x80 shr bit) != 0) result += basePid + byteIdx * 8 + bit + 1
            }
        }
        return result
    }

    /**
     * A Mode 09 PID 00 answer from an older (non-CAN) car can carry a message-count byte (01) before
     * its 4 bitmap bytes, the way non-CAN Mode 09 answers are numbered (SAE J1979, non-ISO 15765-4
     * layout: 49 InfoType MessageCount data). A CAN answer never has 5 bytes here, so a 5-byte answer
     * starting 01 is read without it; a 4-byte one is taken as it is, since cars differ.
     */
    private fun withoutMessageCount(data: IntArray, responsePrefix: String): IntArray =
        if (responsePrefix == MODE09_REPLY && data.size == LEGACY_MODE09_00_BYTES && data[0] == 1) data.copyOfRange(1, data.size)
        else data

    /**
     * Mode 09 text answers (calibration IDs, ECU name…): one string per item, per module.
     * CAN: 49 PID count <items…>, possibly split over frames; one message per module.
     * Older (non-CAN) cars: one line per 4 bytes, 49 PID n <4 bytes> with n counting from 01, every
     * module answering (see [legacyPayloads]); a module with a part missing is left out.
     * A module with several calibration IDs sends them back to back, 16 bytes each (ECU name: 20),
     * so the payload is cut into items (SAE J1979, InfoTypes 04 and 0A). On CAN the count byte says
     * how many: the payload is split evenly by it when it divides, else into the standard size.
     */
    fun parseAscii(raw: String, pid: Int, isCan: Boolean): List<String> {
        val prefix = MODE09_REPLY + "%02X".format(pid)
        val standard = ASCII_ITEM_BYTES[pid]
        // each payload with the size of its items (null = the payload is one item)
        val payloads: List<Pair<List<Int>, Int?>> = if (isCan) {
            canMessages(raw)
                .filter { it.startsWith(prefix) && it.length > prefix.length + 2 } // + 2: the count byte
                .map { m ->
                    val count = m.substring(prefix.length, prefix.length + 2).toInt(16)
                    val bytes = hexToBytes(m.substring(prefix.length + 2)).toList()
                    bytes to if (count > 0 && bytes.isNotEmpty() && bytes.size % count == 0) bytes.size / count else standard
                }
        } else {
            legacyPayloads(cleanLines(raw), prefix, completeOnly = true).map { it.toList() to standard }
        }
        return payloads
            .flatMap { (p, itemBytes) -> if (itemBytes == null) listOf(p) else p.chunked(itemBytes) }
            .map { bytes -> bytes.map { it.toChar() }.filter { it in ' '..'~' }.joinToString("").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    /**
     * The payloads of a numbered multi-line answer from an older (non-CAN) car, one per module.
     * Each line is [prefix] (e.g. "4902"), a sequence number counting from 01, then the data (4 bytes
     * in Mode 09; SAE J1979 non-CAN Mode 09, and the 5-line VIN example in the ELM327 datasheet).
     * With headers off nothing says which module sent a line, so the lines are only split into
     * modules when there's one way to do it ([splitModules]); otherwise nothing comes back rather
     * than parts of two modules glued together. The app reads an older car's Mode 09 with headers on
     * ([LegacyInfo]); this is for replies that only exist headers off.
     * Each module's parts are joined in sequence order.
     * @param completeOnly keep only modules whose parts run 1, 2, 3… without a gap.
     */
    internal fun legacyPayloads(lines: List<String>, prefix: String, completeOnly: Boolean): List<IntArray> {
        val parts = lines
            .filter { it.startsWith(prefix) && it.length >= prefix.length + 2 && it.all(::isHex) }
            .map { it.substring(prefix.length, prefix.length + 2).toInt(16) to hexToBytes(it.substring(prefix.length + 2)) }
        if (parts.isEmpty()) return emptyList()
        val modules = splitModules(parts) ?: return emptyList()
        return modules
            .filter { m -> !completeOnly || m.keys.sorted() == (1..m.size).toList() }
            .map { m -> m.toSortedMap().values.flatMap { it.toList() }.toIntArray() }
    }

    /**
     * Numbered parts (sequence number, data) split into modules, or null if that would be a guess.
     * Every number must come the same number of times k (a lost line from one of two modules can't
     * be placed), and then: k = 1 is one module (in any order); otherwise the modules answered one
     * after the other (1 2 3 1 2 3) or strictly in turn (1 1 2 2 3 3). Anything else is a guess.
     */
    private fun splitModules(parts: List<Pair<Int, IntArray>>): List<Map<Int, IntArray>>? {
        val counts = parts.groupingBy { it.first }.eachCount()
        val k = counts.values.first()
        if (counts.values.any { it != k }) return null
        if (k == 1) return listOf(parts.toMap())
        val numbers = counts.keys.sorted()
        val order = parts.map { it.first }
        return when (order) {
            List(k) { numbers }.flatten() -> parts.chunked(numbers.size).map { it.toMap() }
            numbers.flatMap { n -> List(k) { n } } -> List(k) { m -> parts.filterIndexed { i, _ -> i % k == m }.toMap() }
            else -> null
        }
    }

    /** True if [lines] are an older car's numbered answer to [prefix]: more than one line, each starting with it. */
    private fun isLegacyNumbered(lines: List<String>, prefix: String): Boolean =
        lines.size > 1 && lines.all { it.startsWith(prefix) }

    /** Convert two DTC bytes into a code like "P0301". Returns null for padding (0000). */
    fun decodeDtc(b0: Int, b1: Int): String? {
        if (b0 == 0 && b1 == 0) return null
        val letter = when ((b0 shr 6) and 0x03) {
            0 -> 'P'; 1 -> 'C'; 2 -> 'B'; else -> 'U'
        }
        val d1 = (b0 shr 4) and 0x03
        // Locale.ROOT: %d would print Persian or Arabic digits on phones set to those languages
        return String.format(java.util.Locale.ROOT, "%c%d%X%02X", letter, d1, b0 and 0x0F, b1)
    }

    /**
     * Parse a mode 03 (stored) or mode 07 (pending) or 0A (permanent) reply.
     * @param responseMode "43", "47" or "4A"
     * @param isCan true if the vehicle uses a CAN protocol (ATDPN = 6..9)
     */
    fun parseDtcs(raw: String, responseMode: String, isCan: Boolean): List<String> {
        val lines = cleanLines(raw)
        val codes = linkedSetOf<String>()

        if (isCan) {
            for (s in canMessages(raw)) {
                if (!s.startsWith(responseMode)) continue
                val bytes = hexToBytes(s.substring(2))
                if (bytes.isEmpty()) continue
                val count = bytes[0]
                var i = 1
                var found = 0
                while (i + 1 < bytes.size && found < count) {
                    decodeDtc(bytes[i], bytes[i + 1])?.let { codes += it }
                    i += 2; found++
                }
            }
        } else {
            // Legacy protocols: every line is "43" + 3 codes (6 bytes), no count byte, the last one
            // padded with 0000; a module with more codes sends more lines (SAE J1979, non-CAN Mode 03)
            for (line in lines) {
                if (!line.startsWith(responseMode)) continue
                val bytes = hexToBytes(line.substring(2))
                var i = 0
                while (i + 1 < bytes.size) {
                    decodeDtc(bytes[i], bytes[i + 1])?.let { codes += it }
                    i += 2
                }
            }
        }
        return codes.toList()
    }

    /** Parse VIN from a "0902" reply. Returns null if it can't be read. */
    fun parseVin(raw: String): String? {
        val lines = cleanLines(raw)
        // older cars: 5 numbered lines (49 02 01 00 00 00 31 … 49 02 05 …), maybe from more than one
        // module or out of order; the first module with a whole VIN counts
        if (isLegacyNumbered(lines, VIN_REPLY)) {
            return legacyPayloads(lines, VIN_REPLY, completeOnly = false).firstNotNullOfOrNull(::vinText)
        }
        val sb = StringBuilder()
        for (line in lines) {
            var data = line
            if (data.startsWith("4902")) {
                // CAN: 4902 01 <17 bytes>   Legacy: 4902 0N <4 bytes>
                data = data.substring(6.coerceAtMost(data.length))
            }
            sb.append(data)
        }
        return vinText(hexToBytes(sb.toString()))
    }

    /** The VIN in [bytes] (padding dropped), or null if there aren't 17 VIN characters. */
    private fun vinText(bytes: IntArray): String? {
        val ascii = bytes
            .map { it.toChar() }
            .filter { it in '0'..'9' || it in 'A'..'Z' }
            .joinToString("")
        return if (ascii.length >= VIN_CHARS) ascii.takeLast(VIN_CHARS) else null
    }

    /** ISO 9141-2 / ISO 14230-2 check byte: the sum of the bytes, modulo 256. */
    fun sumCheck(bytes: List<Int>): Int = bytes.sum() and BYTE_MASK

    /**
     * SAE J1850 check byte: CRC-8, polynomial x⁸+x⁴+x³+x²+1 (0x1D), starting at FF, result inverted
     * (catalogued as CRC-8/SAE-J1850; "123456789" gives 4B).
     */
    fun j1850Crc(bytes: List<Int>): Int {
        var crc = BYTE_MASK
        for (b in bytes) {
            crc = crc xor b
            repeat(Byte.SIZE_BITS) { crc = if (crc and TOP_BIT != 0) ((crc shl 1) xor J1850_POLY) and BYTE_MASK else (crc shl 1) and BYTE_MASK }
        }
        return crc xor BYTE_MASK
    }

    private const val BYTE_MASK = 0xFF
    private const val TOP_BIT = 0x80
    private const val J1850_POLY = 0x1D
    private const val MODE09_REPLY = "49"
    private const val VIN_REPLY = "4902"
    private const val VIN_CHARS = 17
    /** 49 00 answer on an older car: message count 01, then the 4 bitmap bytes. */
    private const val LEGACY_MODE09_00_BYTES = 5
    /** Bytes per item in Mode 09 text answers: calibration ID (04) 16, ECU name (0A) 20 (SAE J1979). */
    private val ASCII_ITEM_BYTES = mapOf(0x04 to 16, 0x0A to 20)
}

/** A live-data parameter that can be polled with mode 01. */
class Pid(
    val pid: Int,
    val label: String,
    val unit: String,
    val decimals: Int,
    val bytes: Int,
    /** Range for dials and bars; also what an all-FF answer must fall within to count ([valueOf]). */
    val min: Double,
    val max: Double,
    val decode: (IntArray) -> Double,
    /** optional second line, e.g. an O2 sensor's fuel trim */
    val extra: ((IntArray) -> String?)? = null
) {
    /**
     * The reading in [data], or null when it's only the "not available" filler some computers send
     * (every byte FF) and reads as something this value can't be: coolant 215 °C, 16 384 rpm. That's
     * what's left when the computer that has the value missed a request and only the filler arrived.
     * An all-FF answer within range is kept: FF is a real 100 % throttle or engine load.
     */
    fun valueOf(data: IntArray): Double? {
        val v = decode(data)
        val filler = data.size >= bytes && (0 until bytes).all { data[it] == 0xFF }
        return if (filler && (v < min || v > max)) null else v
    }
}
