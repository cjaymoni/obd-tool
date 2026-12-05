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
            val data = hexToBytes(line.substring(prefix.length))
            if (data.size < 4) continue
            if (data.take(4).all { it == 0xFF }) continue // filler module claiming "everything"
            for (byteIdx in 0 until 4) for (bit in 0 until 8) {
                if (data[byteIdx] and (0x80 shr bit) != 0) result += basePid + byteIdx * 8 + bit + 1
            }
        }
        return result
    }

    /**
     * Mode 09 text answers (calibration IDs, ECU name…): one string per module/answer.
     * Reply layout: 49 PID count <ASCII…>, possibly split over CAN frames.
     */
    fun parseAscii(raw: String, pid: Int, isCan: Boolean): List<String> {
        val prefix = "49" + "%02X".format(pid)
        val messages = if (isCan) canMessages(raw) else cleanLines(raw)
        val out = mutableListOf<String>()
        if (isCan) {
            for (m in messages) {
                if (!m.startsWith(prefix)) continue
                val text = hexToBytes(m.substring(prefix.length + 2))
                    .map { it.toChar() }.filter { it in ' '..'~' }.joinToString("").trim()
                if (text.isNotEmpty()) out += text
            }
        } else {
            val sb = StringBuilder()
            for (m in messages) if (m.startsWith(prefix)) sb.append(m.substring(prefix.length + 2))
            val text = hexToBytes(sb.toString()).map { it.toChar() }.filter { it in ' '..'~' }.joinToString("").trim()
            if (text.isNotEmpty()) out += text
        }
        return out.distinct()
    }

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
            // Legacy protocols: every line is "43" + 3 codes (6 bytes), padded with 0000.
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
        val sb = StringBuilder()
        for (line in lines) {
            var data = line
            if (data.startsWith("4902")) {
                // CAN: 4902 01 <17 bytes>   Legacy: 4902 0N <4 bytes>
                data = data.substring(6.coerceAtMost(data.length))
            }
            sb.append(data)
        }
        val ascii = hexToBytes(sb.toString())
            .map { it.toChar() }
            .filter { it in '0'..'9' || it in 'A'..'Z' }
            .joinToString("")
        return if (ascii.length >= 17) ascii.takeLast(17) else null
    }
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
