package com.obdreader.app

import java.util.Locale
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Anything that can answer ELM327 commands: the real adapter or the demo simulator. */
interface ObdLink {
    val isConnected: Boolean
    val isCan: Boolean
    val protocol: String
    val elmVersion: String
    /** What chip the adapter turned out to be (OBDLink/STN, ELM327 or clone); null for the demo car. */
    val adapterInfo: AdapterInfo? get() = null
    fun send(cmd: String, timeoutMs: Long = 4000): String
    /** Put echo/spaces/headers back to what the app's parser expects (after a laptop used the bridge). */
    fun restoreFormat() {}
    /** True when [restoreFormat] had to stop part-way: nothing may be read until the link is replaced (see FormatGuard). */
    val formatRestorePending: Boolean get() = false
    /** True for 29-bit CAN (protocols 7 and 9): longer headers. */
    val is29bit: Boolean get() = protocol == "7" || protocol == "9"
    /**
     * Run [block] with requests sent to the engine computer only and only its replies accepted.
     * Used for long multi-part replies (VIN, Mode 06): when several modules answer such a
     * request at once, cheap clone adapters can overflow and reboot.
     */
    fun <T> engineOnly(block: () -> T): T = block()
    fun close()
}

/**
 * Simulated car, so the app (and the Wi-Fi bridge) can be tried without an adapter.
 * It answers with the same raw text a real ELM327 would — including echo, spaces and
 * CAN headers when a laptop program turns them on — so normal OBD software works with it.
 */
class DemoLink(private val log: (String) -> Unit) : ObdLink {

    private var open = true
    private var cleared = false
    private val t0 = System.currentTimeMillis()

    // ELM327 output settings (the app runs with all three off)
    private var echo = false
    private var spaces = false
    private var headers = false
    /** set by ATCRA 7E8 (engine-only replies), cleared by ATAR */
    private var onlyEngine = false
    /** where requests go (ATSH): 7DF = every computer, 7E0 = engine, 7E1 = gearbox */
    private var requestTo = BROADCAST

    override val isConnected get() = open
    override val isCan = true
    override val protocol = "6"
    override val elmVersion = "ELM327 v1.5 (demo)"

    private val supported = setOf(
        0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x13, 0x14, 0x15,
        0x1C, 0x1F, 0x20, 0x21, 0x2F, 0x30, 0x31, 0x33, 0x3C, 0x40, 0x42, 0x46, 0x4E, 0x51, 0x5C,
        0x60, 0x80, 0xA0, 0xA6
    )
    private val freezeSupported = setOf(0x02, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0F, 0x11)
    private val mode9Supported = setOf(0x02, 0x04, 0x0A)
    /** PIDs where a second module answers with FF filler, like the user's real car */
    private val fillerPids = setOf("010C", "0104", "0105")

    override fun send(cmd: String, timeoutMs: Long): String {
        Thread.sleep(30) // feel like a real adapter
        val c = cmd.uppercase().replace(" ", "")
        log("> $cmd")
        var reply = if (c.startsWith("AT")) atCommand(c) else obdCommand(c)
        if (echo) reply = cmd + "\r" + reply
        log("< ${reply.replace("\r", " | ")}")
        return reply
    }

    override fun restoreFormat() { echo = false; spaces = false; headers = false; onlyEngine = false; requestTo = BROADCAST }

    // demo supports the same engine-only addressing as the real adapter
    override fun <T> engineOnly(block: () -> T): T {
        send("ATSH7E0"); send("ATCRA7E8")
        try { return block() } finally { send("ATAR"); send("ATSH7DF") }
    }

    // ------------------------------------------------------------------ AT commands

    private fun atCommand(c: String): String {
        val t = (System.currentTimeMillis() - t0) / 1000.0
        return when {
            c == "ATZ" || c == "ATWS" -> { echo = true; spaces = true; headers = false; "ELM327 v1.5" }
            c == "ATD" -> { spaces = true; headers = false; "OK" }
            c == "ATI" -> "ELM327 v1.5"
            c == "AT@1" -> "OBDII to RS232 Interpreter"
            c == "ATRV" -> "%.1fV".format(Locale.US, batteryAt(t))
            c == "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
            c == "ATDPN" -> "A6"
            c.startsWith("ATE") -> { echo = c.endsWith("1"); "OK" }
            c.startsWith("ATS") && c.length == 4 && c[3] in "01" -> { spaces = c.endsWith("1"); "OK" }
            c.startsWith("ATH") -> { headers = c.endsWith("1"); "OK" }
            c.startsWith("ATCRA") -> { onlyEngine = c.length > 5; "OK" }
            c.startsWith("ATSH") && c.length == 7 -> { requestTo = c.substring(4); "OK" }
            c == "ATAR" -> { onlyEngine = false; "OK" }
            else -> "OK"
        }
    }

    // ------------------------------------------------------------------ OBD requests

    private fun obdCommand(c: String): String {
        // some programs append a response count, e.g. "010C1"
        val req = if (c.length == 5 && c.startsWith("01")) c.substring(0, 4) else c
        if (req.startsWith("02") && req.length == 6) return freeze(req)
        if (req.startsWith("06")) return mode06(req)
        if (req.startsWith("21") || req.startsWith("22")) return maker(req)
        val data = obdData(req) ?: return "NO DATA"
        val reply = format(data)
        if (onlyEngine) return reply
        // a second module (transmission, 7E9) also answers some requests, like the real car does:
        // with "not available" filler for live values, its own small PID list, and no codes
        val second = when {
            req in fillerPids -> data.substring(0, 4) + "FF".repeat(data.length / 2 - 2)
            req == "0100" -> "4100" + "98180001"
            req == "03" || req == "07" || req == "0A" -> "4" + req.last() + "00"
            else -> null
        }
        return if (second != null) reply + "\r" + format(second, "7E9") else reply
    }

    /**
     * Manufacturer-specific reads (Mode 21 / 22), Hyundai/Kia style, so the probe can be tried: the
     * engine answers local ids 01 and 02 and refuses the rest, and doesn't do Mode 22; the gearbox
     * answers 2101 (fluid temperature in byte 5, °C + 40; gear lever in byte 8) and 22F190, and
     * refuses the rest. Nothing answers a broadcast.
     */
    private fun maker(req: String): String {
        val t = (System.currentTimeMillis() - t0) / 1000.0
        val service = req.substring(0, 2)
        fun refuse(nrc: String, head: String) = format("7F${service}$nrc", head)
        return when (requestTo) {
            "7E0" -> when {
                service == "22" -> refuse("11", "7E8")
                req == "2101" -> format("6101" + "FFFFFFFF" + hex1((coolantAt(t) + 40).roundToInt()) + "00".repeat(9) +
                    hex2((780 + 900 * (0.5 + 0.5 * sin(t / 4.0))).roundToInt()) + "0000", "7E8")
                req == "2102" -> format("6102" + "1A2B3C", "7E8")
                else -> refuse("12", "7E8")
            }
            "7E1" -> when (req) {
                "2101" -> format("6101" + "00000000" + hex1((min(85.0, 25 + t * 0.6) + 40).roundToInt()) + "0000" +
                    hex1(if (sin(t / 4.0) > -0.6) 0x0D else 0x00) + "00000000", "7E9")
                "22F190" -> format("62F190" + ascii("1HGCM82633A004352"), "7E9")
                else -> refuse("31", "7E9")
            }
            else -> "NO DATA"
        }
    }

    /** Mode 06: on-board test results (engine only). */
    private fun mode06(req: String): String {
        val mid = req.substring(2).toIntOrNull(16) ?: return "?"
        val supported = setOf(0x01, 0x02, 0x20, 0x21, 0x40, 0x41, 0x60, 0x80, 0xA0, 0xA1, 0xA2, 0xA3, 0xA4, 0xA5)
        if (mid % 0x20 == 0) return format("46%02X".format(mid) + mask(mid, supported))
        fun rec(tid: Int, uas: Int, v: Int, mn: Int, mx: Int) = "%02X%02X%02X%04X%04X%04X".format(mid, tid, uas, v, mn, mx)
        val body = when (mid) {
            0x01 -> rec(0x01, 0x0B, 450, 0, 0xFFFF) + rec(0x02, 0x0B, 450, 0, 0xFFFF) +
                rec(0x05, 0x10, 72, 0, 160) + rec(0x06, 0x10, 64, 0, 160)
            0x02 -> rec(0x07, 0x0B, 120, 0, 400) + rec(0x08, 0x0B, 820, 600, 0xFFFF)
            0x21 -> rec(0x81, 0x24, if (cleared) 40 else 214, 0, 200) // catalyst over the limit: fails (P0420)
            0x41 -> rec(0x81, 0x14, 9, 2, 20)
            0xA1 -> rec(0x0B, 0x24, if (cleared) 0 else 12, 0, 65535) + rec(0x0C, 0x24, if (cleared) 0 else 31, 0, 65535)
            in 0xA2..0xA5 -> {
                val cyl1 = mid == 0xA2 && !cleared
                rec(0x0B, 0x24, if (cyl1) 12 else 0, 0, 65535) + rec(0x0C, 0x24, if (cyl1) 31 else 0, 0, 65535)
            }
            else -> return "NO DATA"
        }
        return format("46$body")
    }

    /** Mode 02: freeze frame 0, a fixed snapshot taken when P0171 was set. */
    private fun freeze(req: String): String {
        if (cleared) return "NO DATA"
        val pid = req.substring(2, 4).toInt(16)
        return when (pid) {
            0x00 -> format("420000" + mask(0x00, freezeSupported))
            0x02 -> format("4202000171")
            in freezeSupported -> obdData("01%02X".format(pid), 9.0)?.let { format("42%02X00".format(pid) + it.substring(4)) } ?: "NO DATA"
            else -> "NO DATA"
        }
    }

    /** The response message bytes (as hex, no spaces), or null for NO DATA. */
    private fun obdData(cmd: String, fixedT: Double? = null): String? {
        val t = fixedT ?: ((System.currentTimeMillis() - t0) / 1000.0)
        // a car pulling away, cruising and slowing in a loop
        val drive = 0.5 + 0.5 * sin(t / 4.0)
        val rpm = 780 + 3600 * drive + 120 * sin(t * 1.7)
        val speed = max(0.0, 110 * drive - 8)
        val throttle = 12 + 60 * max(0.0, sin(t / 4.0 + 0.6))
        val coolant = coolantAt(t)

        return when (cmd) {
            "0100" -> "4100" + mask(0x00)
            "0120" -> "4120" + mask(0x20)
            "0140" -> "4140" + mask(0x40)
            "0160" -> "4160" + mask(0x60)
            "0180" -> "4180" + mask(0x80)
            "01A0" -> "41A0" + mask(0xA0)
            "0101" -> if (cleared) "41010007E565" else "41018207E504"
            "0103" -> "41030200"
            "0113" -> "411303"
            "011C" -> "411C06"
            "0151" -> "415101"
            "0114" -> "4114" + hex1((90 + 80 * sin(t * 3)).roundToInt()) + hex1((100 + 2.5 * sin(t)).times(1.28).roundToInt())
            "0115" -> "4115" + hex1(140) + "FF"
            "0121" -> "41210000"
            "0130" -> "413012"
            "0131" -> "413104D8"
            "0133" -> "413364"
            "013C" -> "413C" + hex2(((min(450.0, 120 + t * 8) + 40) * 10).roundToInt())
            "0142" -> "4142" + hex2((batteryAt(t) * 1000).roundToInt())
            "014E" -> "414E" + hex2(1830)
            "01A6" -> "41A6" + "%08X".format(1_234_567)
            "010C" -> "410C" + hex2((rpm * 4).roundToInt())
            "010D" -> "410D" + hex1(speed.roundToInt())
            "0105" -> "4105" + hex1((coolant + 40).roundToInt())
            "0104" -> "4104" + hex1((20 + 55 * drive).times(2.55).roundToInt())
            "0111" -> "4111" + hex1(throttle.times(2.55).roundToInt())
            "010F" -> "410F" + hex1(34 + 40)
            "010B" -> "410B" + hex1((32 + 60 * drive).roundToInt())
            "0110" -> "4110" + hex2(((3 + 40 * drive) * 100).roundToInt())
            "010E" -> "410E" + hex1(((14 + 10 * sin(t / 2)) + 64).times(2).roundToInt())
            "0106" -> "4106" + hex1(((2.5 * sin(t * 0.9)) + 100).times(1.28).roundToInt())
            "0107" -> "4107" + hex1((3.1 + 100).times(1.28).roundToInt())
            "012F" -> "412F" + hex1(158)
            "0146" -> "4146" + hex1(31 + 40)
            "015C" -> "415C" + hex1((min(98.0, 35 + t * 1.2) + 40).roundToInt())
            "011F" -> "411F" + hex2((600 + t).roundToInt())
            "03" -> if (cleared) "4300" else "430203010420"
            "07" -> pendingCodes(t)
            "0A" -> "4A00"
            "04" -> { cleared = true; "44" }
            "0900" -> "4900" + mask(0x00, mode9Supported)
            "0902" -> "490201" + ascii("1HGCM82633A004352")
            "0904" -> "490401" + ascii("DEMO-CAL-0123456")
            "090A" -> "490A01" + ascii("ECM\u0000-EngineControl".padEnd(20, '\u0000'))
            else -> null
        }
    }

    /**
     * Print one CAN message the way an ELM327 does.
     * Headers off: plain bytes, or "len / 0: / 1: …" for multi-frame.
     * Headers on: ISO-TP frames from ECU 7E8.
     */
    private fun format(dataHex: String, head: String = "7E8"): String {
        val bytes = dataHex.chunked(2)
        val sep = if (spaces) " " else ""
        fun join(b: List<String>) = b.joinToString(sep)

        if (!headers) {
            if (bytes.size <= 7) return join(bytes)
            val lines = mutableListOf("%03X".format(bytes.size))
            lines += "0:$sep" + join(bytes.take(6))
            bytes.drop(6).chunked(7).forEachIndexed { i, chunk ->
                lines += "%X:".format((i + 1) % 16) + sep + join(chunk)
            }
            return lines.joinToString("\r")
        }

        if (bytes.size <= 7) {
            return head + sep + join(listOf("%02X".format(bytes.size)) + bytes + List(7 - bytes.size) { "00" })
        }
        val lines = mutableListOf(
            head + sep + join(listOf("10", "%02X".format(bytes.size)) + bytes.take(6))
        )
        bytes.drop(6).chunked(7).forEachIndexed { i, chunk ->
            val padded = chunk + List(7 - chunk.size) { "00" }
            lines += head + sep + join(listOf("%02X".format(0x20 + (i + 1) % 16)) + padded)
        }
        return lines.joinToString("\r")
    }

    // ------------------------------------------------------------------ alert script
    // So driving alerts can be tried without a car, every 15 minutes the demo car overheats briefly
    // and then runs for a while without charging; a new pending code appears after 90 seconds.

    private fun cycleS(t: Double) = t % ALERT_CYCLE_S

    private fun coolantAt(t: Double): Double {
        val warm = min(92.0, 38 + t * 1.5)
        val c = cycleS(t)
        if (c !in OVERHEAT_S) return warm
        // a 60 s spike peaking at 120 °C: over the 115 °C alert limit for about 23 s
        val length = OVERHEAT_S.endInclusive - OVERHEAT_S.start
        return warm + 28 * sin(PI * (c - OVERHEAT_S.start) / length)
    }

    private fun batteryAt(t: Double): Double =
        (if (cycleS(t) in NOT_CHARGING_S) 11.9 else 14.1) + 0.1 * sin(t)

    /** P0171 until cleared; P0302 shows up 90 s in (again straight after a clear, like a fault that's back). */
    private fun pendingCodes(t: Double): String {
        val codes = listOfNotNull("0171".takeIf { !cleared }, "0302".takeIf { t >= NEW_CODE_AFTER_S })
        return "47" + "%02X".format(codes.size) + codes.joinToString("")
    }

    private fun ascii(text: String) = text.map { "%02X".format(it.code) }.joinToString("")

    private fun mask(base: Int, set: Set<Int> = supported): String {
        val b = IntArray(4)
        for (p in set) {
            val idx = p - base - 1
            if (idx in 0..31) b[idx / 8] = b[idx / 8] or (0x80 shr (idx % 8))
        }
        return b.joinToString("") { "%02X".format(it) }
    }

    private fun hex1(v: Int) = "%02X".format(v.coerceIn(0, 255))
    private fun hex2(v: Int) = "%04X".format(v.coerceIn(0, 65535))

    override fun close() { open = false }

    private companion object {
        const val BROADCAST = "7DF"
        const val ALERT_CYCLE_S = 900.0
        val OVERHEAT_S = 150.0..210.0
        val NOT_CHARGING_S = 360.0..540.0 // 3 min: the alert needs 2 min below 12.3 V
        const val NEW_CODE_AFTER_S = 90.0
    }
}
