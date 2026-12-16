package com.obdreader.app

import kotlin.math.ceil
import kotlin.math.log10

/**
 * Deeper diagnostics: which modules (ECUs) answer, fault codes per module, and Mode 06
 * on-board test results. Pure Kotlin (no Android), so it can be unit-tested on a JVM.
 */

/** A computer in the car that answers OBD requests. */
data class Module(
    /** Address as printed by the adapter with headers on, e.g. "7E8", "18DAF110", "10". */
    val address: String,
    /** Friendly name, e.g. "Engine (ECM)". */
    val name: String,
    /** How many Mode 01 PIDs this module says it supports (0 if unknown). */
    val pidCount: Int = 0,
)

/**
 * A fault code with where it came from. The first three fields are all an emissions scan (Mode 03 / 07 / 0A)
 * gives; codes read from one computer at a time with UDS service 19 ([AllComputers]) also fill the rest.
 * Older callers and saved checks build it with the first three only.
 */
data class Dtc(
    val code: String,
    val kind: Kind,
    /** The computer's name, e.g. "Engine (ECM)", "Brakes (ABS)"; "Unknown module" when the reply didn't say. */
    val module: String,
    /** Which part of the car that computer looks after; worked out from [module] unless given. */
    val system: System = System.of(module),
    /** How the code was read. */
    val source: Source = Source.OBD,
    /** Reply address of the computer that sent it ("7B8"), for [Source.UDS] codes; null for emissions-scan codes. */
    val address: String? = null,
    /**
     * UDS failure-type byte (the third DTC byte, SAE J2012-DA): what kind of fault, e.g. 0x1C "circuit voltage out
     * of range"; 0 = no detail. Null for [Source.OBD] codes, which have no such byte.
     */
    val failureType: Int? = null,
    /** UDS status byte as the computer sent it (ISO 14229-1, DTC status bits); null for [Source.OBD] codes. */
    val status: Int? = null,
) {
    enum class Kind { STORED, PENDING, PERMANENT }

    /**
     * How a code was read. OBD: the emissions requests (Mode 03 / 07 / 0A) every engine and gearbox computer
     * answers. UDS: service 19 sent to one computer at its own address, the only way to reach ABS, airbag and
     * body computers.
     */
    enum class Source { OBD, UDS }

    /** The part of the car a computer looks after, for grouping codes. */
    enum class System(val label: String) {
        ENGINE("Engine"),
        TRANSMISSION("Gearbox"),
        BRAKES("Brakes (ABS)"),
        /**
         * Tyre pressure monitoring. A code is put here by what it means ([forCode]), whichever computer sent it: most
         * cars keep the tyre warning in the body computer or the ABS, and only some have a computer of their own.
         */
        TYRES("Tyres (TPMS)"),
        AIRBAG("Airbags"),
        BODY("Body"),
        INSTRUMENTS("Instruments"),
        /** Any other computer, or one the reply didn't name. */
        OTHER("Other computer");

        companion object {
            /** The system a module name stands for (the names [Diagnostics.moduleName] gives); OTHER for the rest. */
            fun of(module: String): System = when (module) {
                Diagnostics.ENGINE_MODULE -> ENGINE
                Diagnostics.TRANSMISSION_MODULE -> TRANSMISSION
                Diagnostics.BRAKES_MODULE -> BRAKES
                else -> OTHER
            }

            /**
             * The system for [code] read from a computer that looks after [computer]: [TYRES] for a tyre-pressure
             * code ([isTyreCode]), else the computer's own system.
             */
            fun forCode(code: String, computer: System): System = if (isTyreCode(code)) TYRES else computer

            /**
             * A standard code about tyre pressure monitoring. Only codes in the ranges SAE J2012 controls (C0xxx,
             * U0xxx), which mean the same on every make; a maker's own tyre codes (C1xxx, C2xxx, B…) mean something
             * else on other makes, so they stay with the computer that sent them. Sources in docs/tpms-research.md.
             */
            fun isTyreCode(code: String): Boolean {
                val c = code.trim().uppercase()
                if (c in TYRE_CODES) return true
                val digits = c.drop(1)
                if (c.length != CODE_LENGTH || c[0] != 'C' || !digits.all { it in HEX_DIGITS }) return false
                return digits.toInt(HEX) in TYRE_SENSOR_RANGE
            }

            private const val HEX = 16
            private const val HEX_DIGITS = "0123456789ABCDEF"
            private const val CODE_LENGTH = 5

            /**
             * C0750–C0775: one block per wheel's sensor (C0750 left front, C0755 right front, C0760 left rear,
             * C0765 right rear on GM cars) and C0775 sensors not learned, as GM's service information gives them
             * (BCM codes); the codes between weren't found in a primary source. Read as hex, like the code itself.
             */
            private val TYRE_SENSOR_RANGE = 0x0750..0x0775

            /**
             * Single codes: C0077 low tyre pressure and C0083 tyre pressure monitor warning light (SAE J2012, Dec 2007,
             * table C1); U0127 lost communication with the tyre pressure monitor module and U0430 invalid data from it.
             */
            private val TYRE_CODES = setOf("C0077", "C0083", "U0127", "U0430")
        }
    }

    /** The computer asks for its warning light for this code (UDS status bit 7); null when not known (OBD codes). */
    val warningLightOn: Boolean? get() = status?.let { it and WARNING_INDICATOR != 0 }

    companion object {
        /** UDS status bit 7, warningIndicatorRequested (ISO 14229-1, annex D.2). */
        const val WARNING_INDICATOR = 0x80
    }
}

/** One Mode 06 test result. */
data class TestResult(
    val mid: Int,          // which monitor (e.g. 0xA2 = misfire cylinder 1)
    val tid: Int,          // which test within it
    val monitor: String,   // "Misfire cylinder 1"
    val test: String,      // "Misfires, last/current drive cycle"
    val value: Double,
    val min: Double,
    val max: Double,
    val unit: String,
    val module: String,
    /** Decimals the car's scaling gives (0.1 °C per step → 1), for [Units.of]. */
    val decimals: Int = 0,
) {
    val passed: Boolean get() = value >= min && value <= max
}

object Diagnostics {

    // ------------------------------------------------------------------ messages per module

    /** One reassembled reply from one module. */
    /**
     * One module's reply. [complete] = false: a multi-frame reply that arrived cut short or with a frame
     * missing; [data] then holds what came, in order, and shouldn't be read by byte position.
     */
    data class Message(val header: String, val data: IntArray, val complete: Boolean = true)

    /**
     * Parse a reply captured with headers ON (ATH1) into whole messages per module.
     * CAN: reassembles ISO-TP single/first/consecutive frames.
     * Legacy (J1850 / ISO 9141 / KWP): one frame per line, see [legacyMessage]. A module that needs
     * more than one frame (more than 3 codes, a VIN) sends several lines with the same header; each
     * is its own message, as each starts with the reply's mode byte.
     * @param protocol the ATDPN protocol number ("1"–"5" on an older car), which says how its frames
     *   are laid out and checked; null = unknown, then the layout is told from the first byte.
     */
    fun messages(raw: String, isCan: Boolean, is29bit: Boolean, protocol: String? = null): List<Message> {
        val lines = raw.split('\r', '\n')
            .map { it.trim().replace(" ", "").uppercase() }
            .filter { it.isNotEmpty() && it.all(ObdParser::isHex) }
        val out = mutableListOf<Message>()
        if (!isCan) {
            // an odd number of digits is a cut-off line (an 11-bit CAN header is the only odd part there is)
            for (l in lines) if (l.length % 2 == 0) legacyMessage(ObdParser.hexToBytes(l), protocol)?.let { out += it }
            return out
        }
        val hLen = if (is29bit) 8 else 3
        // in-progress multi-frame messages per header
        class Pending(val length: Int, val bytes: MutableList<Int>) {
            var next = 1 // sequence number of the next consecutive frame (1..F, then 0)
            var gap = false
        }
        val pending = mutableMapOf<String, Pending>()
        for (l in lines) {
            if (l.length <= hLen + 2) continue
            val header = l.substring(0, hLen)
            val b = ObdParser.hexToBytes(l.substring(hLen))
            if (b.isEmpty()) continue
            when (b[0] shr 4) {
                0x0 -> { // single frame
                    val len = b[0] and 0x0F
                    if (len in 1..(b.size - 1)) out += Message(header, b.copyOfRange(1, 1 + len))
                }
                0x1 -> { // first frame
                    if (b.size < 2) continue
                    val len = ((b[0] and 0x0F) shl 8) or b[1]
                    pending[header] = Pending(len, b.drop(2).toMutableList())
                }
                0x2 -> { // consecutive frame
                    val p = pending[header] ?: continue
                    if ((b[0] and 0x0F) != p.next) p.gap = true // a frame went missing: later bytes are shifted
                    p.next = (p.next + 1) % SEQUENCE_WRAP
                    p.bytes += b.drop(1)
                    if (p.bytes.size >= p.length) {
                        out += Message(header, p.bytes.take(p.length).toIntArray(), complete = !p.gap)
                        pending.remove(header)
                    }
                }
            }
        }
        // incomplete multi-frame: keep what arrived
        pending.forEach { (h, p) -> out += Message(h, p.bytes.toIntArray(), complete = false) }
        return out
    }

    /** How an older car's frames are laid out and checked, from the ATDPN protocol number. */
    private enum class LegacyLayout {
        /** SAE J1850 PWM (1) / VPW (2): 3 header bytes, data, CRC-8 check byte. */
        J1850,
        /** ISO 9141-2 (3): 3 header bytes, data, sum check byte. */
        ISO_9141,
        /** ISO 14230-4 KWP2000 (4, 5): format byte with the data length (or a 3-byte header), sum check byte. */
        KWP,
        /** Protocol not known: KWP if the first byte looks like a format byte, else either of the other two. */
        UNKNOWN;

        companion object {
            fun of(protocol: String?): LegacyLayout = when (protocol) {
                "1", "2" -> J1850
                "3" -> ISO_9141
                "4", "5" -> KWP
                else -> UNKNOWN
            }
        }
    }

    /**
     * One frame of an older (non-CAN) car, printed with headers on: header bytes, the data, then the
     * check byte, which the ELM327 shows with headers on (ELM327 datasheet, "Headers"). Null if it's
     * too short to be one. A frame whose check byte is wrong, or that is shorter or longer than its
     * length says, comes back incomplete: its bytes can't be trusted by position.
     * - SAE J1850 PWM `41 6B 10 …`, J1850 VPW and ISO 9141-2 `48 6B 10 …`: priority, target (6B, the
     *   scan tool's functional address), source (the module, 10 = engine), then data and check byte:
     *   CRC-8 on J1850 (SAE J1850), the sum of the bytes on ISO 9141-2.
     * - ISO 14230-4 (KWP2000) `86 F1 10 …`: the first byte is a format byte, its top bit set (physical
     *   addressing) and its low 6 bits the data length; target F1 (the scan tool), source the module.
     *   A length of 0 means a 4th header byte holds the length (ISO 14230-2, message header). The
     *   check byte is the sum of the bytes.
     */
    private fun legacyMessage(b: IntArray, protocol: String?): Message? {
        if (b.size < LEGACY_MIN_FRAME) return null
        val header = "%02X".format(b[2])
        val layout = LegacyLayout.of(protocol)
        // a format byte with the length needs its top bit; a KWP car can also answer with the 3-byte
        // header `48 6B xx` (the ISO 9141-2-style "CARB" header ISO 14230-4 allows), checked by sum too
        val formatByte = b[0] and KWP_FORMAT_PHYSICAL != 0
        val kwp = formatByte && (layout == LegacyLayout.KWP || layout == LegacyLayout.UNKNOWN)
        val body = b.toList().dropLast(1)
        val check = b.last()
        if (!kwp) {
            val checkOk = when (layout) {
                LegacyLayout.J1850 -> ObdParser.j1850Crc(body) == check
                LegacyLayout.ISO_9141, LegacyLayout.KWP -> ObdParser.sumCheck(body) == check
                LegacyLayout.UNKNOWN -> ObdParser.j1850Crc(body) == check || ObdParser.sumCheck(body) == check
            }
            return Message(header, b.copyOfRange(LEGACY_HEADER, b.size - 1), complete = checkOk)
        }
        var length = b[0] and KWP_LENGTH_MASK
        var start = LEGACY_HEADER
        if (length == 0) { length = b[LEGACY_HEADER]; start = LEGACY_HEADER + 1 }
        val end = start + length
        // the length must end exactly one byte (the check byte) before the line does
        val whole = length > 0 && b.size == end + 1 && ObdParser.sumCheck(body) == check
        return if (whole) Message(header, b.copyOfRange(start, end))
        else Message(header, b.copyOfRange(minOf(start, b.size - 1), b.size - 1), complete = false)
    }

    /** Friendly module name from its reply address. */
    fun moduleName(header: String, isCan: Boolean, is29bit: Boolean): String {
        if (isCan && !is29bit) return when (header) {
            "7E8" -> ENGINE_MODULE
            "7E9" -> TRANSMISSION_MODULE
            else -> "Module $header"
        }
        // 29-bit CAN: 18DAF1xx, the source address xx
        return addressName(if (isCan) header.takeLast(2) else header)
    }

    /**
     * A module by its source address (an older car's, or 29-bit CAN's last byte), using the address
     * ranges of SAE J2178-1 that J1850 cars follow and ISO 9141-2 / 14230-4 / 29-bit CAN cars use for
     * OBD too: 10–17 engine controllers, 18–1F transmission controllers, 28–2F brakes. A car with an
     * engine computer at 11 is then named right, not "Module 11".
     */
    private fun addressName(address: String): String = when (address.toIntOrNull(16)) {
        in ENGINE_ADDRESSES -> ENGINE_MODULE
        in TRANSMISSION_ADDRESSES -> TRANSMISSION_MODULE
        in BRAKE_ADDRESSES -> BRAKES_MODULE
        else -> "Module $address"
    }

    /** Fault codes inside one message that starts with [modeByte] (0x43 / 0x47 / 0x4A). */
    fun dtcsIn(m: Message, modeByte: Int, isCan: Boolean): List<String> {
        val d = m.data
        if (d.isEmpty() || d[0] != modeByte) return emptyList()
        val codes = mutableListOf<String>()
        if (isCan) {
            if (d.size < 2) return emptyList()
            val count = d[1]
            var i = 2
            while (i + 1 < d.size && codes.size < count) {
                ObdParser.decodeDtc(d[i], d[i + 1])?.let { codes += it }
                i += 2
            }
        } else {
            // no count byte: 3 codes per frame, 0000 filling the last one (SAE J1979, non-CAN Mode 03)
            var i = 1
            while (i + 1 < d.size) {
                ObdParser.decodeDtc(d[i], d[i + 1])?.let { codes += it }
                i += 2
            }
        }
        return codes
    }

    /**
     * The modules in a reply to 0100 read with headers on, each with how many PIDs it lists, by address.
     * A module that sends its answer twice (some older cars repeat) is listed once; a damaged or
     * cut-off answer isn't counted.
     * @param protocol see [messages].
     */
    fun modulesFrom(raw: String, isCan: Boolean, is29bit: Boolean, protocol: String? = null): List<Module> =
        messages(raw, isCan, is29bit, protocol)
            .filter { it.complete && it.data.size >= PID00_REPLY_BYTES && it.data[0] == MODE01_REPLY && it.data[1] == 0x00 }
            .map { m ->
                val bits = (2 until PID00_REPLY_BYTES).sumOf { Integer.bitCount(m.data[it]) }
                Module(m.header, moduleName(m.header, isCan, is29bit), bits)
            }
            .distinctBy { it.address }
            .sortedBy { it.address }

    /**
     * The codes of kind [kind] in a reply to 03 / 07 / 0A read with headers on, each tagged with the
     * module that sent it; an older car's module sending several frames gives all their codes.
     * Damaged or cut-off answers are left out: their bytes would make up codes.
     * @param protocol see [messages].
     * @return null if no module answered with [modeByte] in one piece (the reply couldn't be read this
     *   way, e.g. an adapter that doesn't show the check byte; the caller reads it with headers off).
     */
    fun dtcsFrom(raw: String, modeByte: Int, kind: Dtc.Kind, isCan: Boolean, is29bit: Boolean, protocol: String? = null): List<Dtc>? {
        val answers = messages(raw, isCan, is29bit, protocol)
            .filter { it.complete && it.data.isNotEmpty() && it.data[0] == modeByte }
        if (answers.isEmpty()) return null
        return answers.flatMap { m ->
            val module = moduleName(m.header, isCan, is29bit)
            dtcsIn(m, modeByte, isCan).map { Dtc(it, kind, module) }
        }.distinct()
    }

    // ------------------------------------------------------------------ Mode 06

    /** Decode Mode 06 (CAN format) messages: 46 then 9-byte records MID TID UASID value min max. */
    fun testResults(msgs: List<Message>, isCan: Boolean, is29bit: Boolean): List<TestResult> {
        val out = mutableListOf<TestResult>()
        for (m in msgs) {
            val d = m.data
            if (d.isEmpty() || d[0] != 0x46) continue
            val module = moduleName(m.header, isCan, is29bit)
            var i = 1
            while (i + 8 < d.size) {
                val mid = d[i]; val tid = d[i + 1]; val uas = d[i + 2]
                val (scale, unit, offset) = UAS[uas] ?: Triple(1.0, "(UASID %02X)".format(uas), 0.0)
                val signed = uas >= 0x80
                fun v(hi: Int, lo: Int): Double {
                    var raw = hi * 256 + lo
                    if (signed && raw >= 32768) raw -= 65536
                    return raw * scale + offset
                }
                // the supported-MIDs bitmask records (MID 00, 20, 40 …) are not tests
                if (mid % 0x20 != 0 || tid != 0) {
                    out += TestResult(mid, tid, midName(mid), tidName(mid, tid),
                        v(d[i + 3], d[i + 4]), v(d[i + 5], d[i + 6]), v(d[i + 7], d[i + 8]), unit, module, decimalsFor(scale))
                }
                i += 9
            }
        }
        return out
    }

    fun midName(mid: Int): String = when (mid) {
        in 0x01..0x10 -> "Oxygen sensor B${(mid - 1) / 4 + 1}S${(mid - 1) % 4 + 1}"
        0x21 -> "Catalyst bank 1"
        0x22 -> "Catalyst bank 2"
        0x23 -> "Catalyst bank 3"
        0x24 -> "Catalyst bank 4"
        in 0x31..0x34 -> "EGR system ${mid - 0x30}"
        in 0x35..0x38 -> "Variable valve timing ${mid - 0x34}"
        0x39 -> "EVAP leak (cap off / 0.150\")"
        0x3A -> "EVAP leak (0.090\")"
        0x3B -> "EVAP leak (0.040\")"
        0x3C -> "EVAP leak (0.020\")"
        0x3D -> "EVAP purge flow"
        in 0x41..0x48 -> "O2 sensor heater B${(mid - 0x41) / 4 + 1}S${(mid - 0x41) % 4 + 1}"
        in 0x61..0x64 -> "Heated catalyst bank ${mid - 0x60}"
        in 0x71..0x74 -> "Secondary air ${mid - 0x70}"
        0x81 -> "Fuel system bank 1"
        0x82 -> "Fuel system bank 2"
        0x83 -> "Fuel system bank 3"
        0x84 -> "Fuel system bank 4"
        0x85 -> "Boost pressure bank 1"
        0x86 -> "Boost pressure bank 2"
        0x90 -> "NOx adsorber bank 1"
        0x91 -> "NOx adsorber bank 2"
        0x98 -> "NOx catalyst bank 1"
        0x99 -> "NOx catalyst bank 2"
        0xA1 -> "Misfire, all cylinders"
        in 0xA2..0xAD -> "Misfire cylinder ${mid - 0xA1}"
        0xB0 -> "Particulate filter bank 1"
        0xB1 -> "Particulate filter bank 2"
        else -> "Monitor %02X".format(mid)
    }

    fun tidName(mid: Int, tid: Int): String {
        if (mid in 0xA1..0xAD) return when (tid) {
            0x0B -> "Misfires, average of last 10 drive cycles"
            0x0C -> "Misfires, last/current drive cycle"
            else -> "Test %02X".format(tid)
        }
        if (mid in 0x01..0x10) when (tid) {
            0x01 -> return "Rich-to-lean threshold voltage"
            0x02 -> return "Lean-to-rich threshold voltage"
            0x03 -> return "Low voltage for switch time"
            0x04 -> return "High voltage for switch time"
            0x05 -> return "Rich-to-lean switch time"
            0x06 -> return "Lean-to-rich switch time"
            0x07 -> return "Minimum sensor voltage"
            0x08 -> return "Maximum sensor voltage"
            0x09 -> return "Time between transitions"
            0x0A -> return "Sensor period"
        }
        return if (tid >= 0x80) "Manufacturer test %02X".format(tid) else "Test %02X".format(tid)
    }

    /**
     * Decimals for a value scaled in steps of [scale]: enough that one step shows (0.1 → 1,
     * 0.0039 → 3, 0.25 → 1, 10 → 0), not every digit of it, which would print "12.503906 mA".
     */
    internal fun decimalsFor(scale: Double): Int =
        // the small allowance keeps 0.1 and 0.01 (not exact in binary) at 1 and 2
        ceil(-log10(scale) - 1e-9).toInt().coerceIn(0, Units.MAX_DECIMALS)

    /** Unit and Scaling IDs (SAE J1979): scale, unit, offset. IDs ≥ 0x80 are signed. */
    private val UAS: Map<Int, Triple<Double, String, Double>> = mapOf(
        0x01 to Triple(1.0, "", 0.0), 0x02 to Triple(0.1, "", 0.0), 0x03 to Triple(0.01, "", 0.0),
        0x04 to Triple(0.001, "", 0.0), 0x05 to Triple(0.0000305, "", 0.0), 0x06 to Triple(0.000305, "", 0.0),
        0x07 to Triple(0.25, "rpm", 0.0), 0x08 to Triple(0.01, "km/h", 0.0), 0x09 to Triple(1.0, "km/h", 0.0),
        0x0A to Triple(0.122, "mV", 0.0), 0x0B to Triple(0.001, "V", 0.0), 0x0C to Triple(0.01, "V", 0.0),
        0x0D to Triple(0.00390625, "mA", 0.0), 0x0E to Triple(0.001, "A", 0.0), 0x0F to Triple(0.01, "A", 0.0),
        0x10 to Triple(1.0, "ms", 0.0), 0x11 to Triple(100.0, "ms", 0.0), 0x12 to Triple(1.0, "s", 0.0),
        0x13 to Triple(1.0, "mΩ", 0.0), 0x14 to Triple(1.0, "Ω", 0.0), 0x15 to Triple(1.0, "kΩ", 0.0),
        0x16 to Triple(0.1, "°C", -40.0), 0x17 to Triple(0.01, "kPa", 0.0), 0x18 to Triple(0.0117, "kPa", 0.0),
        0x19 to Triple(0.079, "kPa", 0.0), 0x1A to Triple(1.0, "kPa", 0.0), 0x1B to Triple(10.0, "kPa", 0.0),
        0x1C to Triple(0.01, "°", 0.0), 0x1D to Triple(0.5, "°", 0.0), 0x1E to Triple(0.0000305, "λ", 0.0),
        0x1F to Triple(0.05, "A/F", 0.0), 0x20 to Triple(0.0039062, "", 0.0), 0x21 to Triple(0.001, "Hz", 0.0),
        0x22 to Triple(1.0, "Hz", 0.0), 0x23 to Triple(1.0, "kHz", 0.0), 0x24 to Triple(1.0, "counts", 0.0),
        0x25 to Triple(1.0, "km", 0.0), 0x27 to Triple(0.01, "g/s", 0.0), 0x28 to Triple(1.0, "g/s", 0.0),
        0x29 to Triple(0.25, "Pa/s", 0.0), 0x2A to Triple(0.001, "kg/h", 0.0), 0x2B to Triple(1.0, "switches", 0.0),
        0x2C to Triple(0.01, "g/cyl", 0.0), 0x2D to Triple(0.01, "mg/stroke", 0.0), 0x2F to Triple(0.01, "%", 0.0),
        0x30 to Triple(0.001526, "%", 0.0), 0x31 to Triple(0.001, "L", 0.0), 0x34 to Triple(1.0, "min", 0.0),
        0x35 to Triple(10.0, "ms", 0.0), 0x36 to Triple(0.01, "g", 0.0), 0x37 to Triple(0.1, "g", 0.0),
        0x38 to Triple(1.0, "g", 0.0), 0x3D to Triple(0.01, "mA", 0.0), 0x3F to Triple(0.01, "L", 0.0),
        // signed
        0x81 to Triple(1.0, "", 0.0), 0x82 to Triple(0.1, "", 0.0), 0x83 to Triple(0.01, "", 0.0),
        0x84 to Triple(0.001, "", 0.0), 0x85 to Triple(0.0000305, "", 0.0), 0x86 to Triple(0.000305, "", 0.0),
        0x8A to Triple(0.122, "mV", 0.0), 0x8B to Triple(0.001, "V", 0.0), 0x8C to Triple(0.01, "V", 0.0),
        0x8D to Triple(0.00390625, "mA", 0.0), 0x8E to Triple(0.001, "A", 0.0), 0x90 to Triple(1.0, "ms", 0.0),
        0x96 to Triple(0.1, "°C", 0.0), 0x9C to Triple(0.01, "°", 0.0), 0x9D to Triple(0.5, "°", 0.0),
        0xA8 to Triple(1.0, "g/s", 0.0), 0xA9 to Triple(0.25, "Pa/s", 0.0), 0xAF to Triple(0.01, "%", 0.0),
        0xB0 to Triple(0.003052, "%", 0.0), 0xFC to Triple(0.01, "kPa", 0.0), 0xFD to Triple(0.001, "kPa", 0.0),
        0xFE to Triple(0.25, "Pa", 0.0),
    )

    /** Module names [moduleName] gives (also what [Dtc.System.of] recognises). */
    const val ENGINE_MODULE = "Engine (ECM)"
    const val TRANSMISSION_MODULE = "Transmission (TCM)"
    const val BRAKES_MODULE = "Brakes (ABS)"

    /** ISO-TP consecutive frames count 1..F, then 0 again. */
    private const val SEQUENCE_WRAP = 16
    /** Header bytes of an older car's frame (priority or format, target, source). */
    private const val LEGACY_HEADER = 3
    /** Header, at least one data byte and the check byte. */
    private const val LEGACY_MIN_FRAME = LEGACY_HEADER + 2
    /** ISO 14230 format byte: top bit set for physical addressing (J1850 / ISO 9141 priority bytes never have it). */
    private const val KWP_FORMAT_PHYSICAL = 0x80
    private const val KWP_LENGTH_MASK = 0x3F
    private val ENGINE_ADDRESSES = 0x10..0x17
    private val TRANSMISSION_ADDRESSES = 0x18..0x1F
    private val BRAKE_ADDRESSES = 0x28..0x2F
    private const val MODE01_REPLY = 0x41
    /** 41 00 and 4 bitmap bytes. */
    private const val PID00_REPLY_BYTES = 6
}

/**
 * The app's own judgement of misfire counts (Mode 06 monitors A2–AD).
 *
 * Cars often report the misfire "limit" as 65535 (i.e. no limit), so every count "passes".
 * This compares cylinders with each other instead. It is a rough guide, not a diagnosis:
 * a few misfires now and then are normal, especially on a cold engine.
 */
data class MisfireSummary(
    /** (cylinder number, misfire count), cylinder order */
    val cylinders: List<Pair<Int, Int>>,
    /** Which counter was used: "this drive" (TID 0C) or "average of last 10 drives" (TID 0B) */
    val source: String,
    val verdict: Verdict,
    /** The cylinder that stands out, or null (none, or all cylinders together) */
    val worstCylinder: Int?,
    /** One plain-English sentence explaining the verdict */
    val reason: String,
) {
    enum class Verdict { OK, WATCH, PROBLEM }
}

object Misfire {
    /** Below this, a cylinder's count is treated as noise. */
    private const val WATCH_COUNT = 5
    private const val PROBLEM_COUNT = 20

    fun summarize(tests: List<TestResult>): MisfireSummary? {
        val perCyl = tests.filter { it.mid in 0xA2..0xAD }
        if (perCyl.isEmpty()) return null
        // prefer this drive's count (0C); fall back to the 10-drive average (0B)
        val tid = if (perCyl.any { it.tid == 0x0C }) 0x0C else 0x0B
        val source = if (tid == 0x0C) "this drive" else "average of last 10 drives"
        val counts = perCyl.filter { it.tid == tid }
            .associate { (it.mid - 0xA1) to it.value.toInt() }
            .toSortedMap().map { it.key to it.value }
        if (counts.isEmpty()) return null

        // a real limit that was exceeded is always a problem
        perCyl.firstOrNull { it.tid == tid && it.max < 65535 && !it.passed }?.let { failed ->
            val cyl = failed.mid - 0xA1
            return MisfireSummary(counts, source, MisfireSummary.Verdict.PROBLEM, cyl,
                "Cylinder $cyl is over the misfire limit the car itself sets.")
        }

        val (worstCyl, worst) = counts.maxBy { it.second }
        val others = counts.filter { it.first != worstCyl }.map { it.second }.sorted()
        val typical = if (others.isEmpty()) 0 else others[others.size / 2] // median of the rest
        val allHigh = counts.size > 1 && counts.all { it.second >= PROBLEM_COUNT }

        return when {
            allHigh -> MisfireSummary(counts, source, MisfireSummary.Verdict.PROBLEM, null,
                "All cylinders are misfiring, which points to something they share (fuel, air or ignition supply).")
            worst >= PROBLEM_COUNT && worst >= 3 * (typical + 1) -> MisfireSummary(counts, source,
                MisfireSummary.Verdict.PROBLEM, worstCyl,
                "Cylinder $worstCyl is misfiring far more than the others ($worst vs about $typical).")
            worst >= WATCH_COUNT && worst >= 2 * (typical + 1) -> MisfireSummary(counts, source,
                MisfireSummary.Verdict.WATCH, worstCyl,
                "Cylinder $worstCyl has a few more misfires than the others ($worst vs about $typical). Worth checking again.")
            else -> MisfireSummary(counts, source, MisfireSummary.Verdict.OK, null,
                if (worst == 0) "No misfires counted." else "Misfire counts are low and even across cylinders.")
        }
    }
}
