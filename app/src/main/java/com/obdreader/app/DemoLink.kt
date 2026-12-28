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
    /**
     * The voltage at the car's diagnostic socket (its 12V battery), measured by the adapter itself: nothing is
     * asked of the car, so it also works while the engine is being started. Each kind of adapter has its own
     * way to do this; one that can't gives no voltage.
     */
    fun readVoltage(timeoutMs: Long = 4000): AdapterVoltage = AdapterVoltage(null)
    /** Put echo/spaces/headers back to what the app's parser expects (after a laptop used the bridge). */
    fun restoreFormat() {}
    /** True when [restoreFormat] had to stop part-way: nothing may be read until the link is replaced (see FormatGuard). */
    val formatRestorePending: Boolean get() = false
    /** True for 29-bit CAN (protocols 7 and 9): longer headers. */
    val is29bit: Boolean get() = protocol == "7" || protocol == "9"
    /**
     * True for a car that uses OBD on UDS (SAE J1979-2) instead of the classic modes; the app then talks to it
     * through [ObdOnUds.Link]. False for every other car.
     */
    val usesObdOnUds: Boolean get() = false
    /**
     * Run [block] with requests sent to the engine computer only and only its replies accepted.
     * Used for long multi-part replies (VIN, Mode 06): when several modules answer such a
     * request at once, cheap clone adapters can overflow and reboot.
     */
    fun <T> engineOnly(block: () -> T): T = block()
    /**
     * Run [block] with requests sent to one 11-bit CAN computer ([target], see [AdapterChip.canTarget]) and only
     * its replies accepted, then back to every computer. [block] gets true when the adapter confirmed the
     * switch; false means requests would not reach that computer, so it shouldn't send any. The default (and
     * any link not on 11-bit CAN) switches nothing and passes false.
     */
    fun <T> toComputer(target: AdapterChip.CanTarget, block: (addressed: Boolean) -> T): T = block(false)
    fun close()
}

/**
 * One voltage reading by the adapter: [volts], null = none (it can't measure, or gave no clear answer).
 * [restarted]: the adapter shows signs of having lost power and restarted, so its settings are gone and what it
 * reads from the car can't be trusted until the app reconnects.
 */
data class AdapterVoltage(val volts: Double?, val restarted: Boolean = false)

/**
 * Simulated car, so the app (and the Wi-Fi bridge) can be tried without an adapter.
 * It answers with the same raw text a real ELM327 would — including echo, spaces and
 * headers when a laptop program turns them on — so normal OBD software works with it.
 *
 * It's the same car on every [Bus] (same codes, VIN, calibration ID and readings); only the way the
 * answers are framed and how fast they come differ. On an older bus it also has no ECU name, no
 * permanent codes, no Mode 06 in the CAN layout and no manufacturer data, like a pre-2008 car.
 *
 * [electric] makes it an electric car instead (#70), on classic OBD over CAN: fuel type electric (PID 51 = 08), and of the
 * Mode 01 values only what a car with no engine has: speed, the battery pack (5B), control module voltage
 * (the 12 V battery, which follows the same not-charging script), ambient temperature, distances, run time
 * and odometer. No RPM, coolant or fuel; readiness lists no monitors; no codes, freeze frame, Mode 06 or
 * manufacturer data; no second computer answering Mode 01. Its own VIN ([EV_VIN]), calibration ID and
 * computer name. In the every-computer read (UDS) the engine range answers with no codes, no gearbox
 * answers, and the ABS and airbag answer as on the usual demo car (the app asks a demo car at
 * [AllComputers.DEMO_MAKE]'s addresses whatever its VIN). The battery pack runs down from 80 % to 70 % over
 * each 15-minute alert cycle.
 *
 * @param bus how the car talks: CAN (default) or an older protocol.
 * @param clock milliseconds, for the drive loop and alert script (checks pass a fixed one).
 * @param pause waits as long as a real car would take to answer (checks pass one that doesn't wait).
 * @param electric the electric car (classic OBD on CAN only).
 * @throws IllegalArgumentException for [electric] on any bus but [Bus.CAN] (older buses and OBD on UDS).
 */
class DemoLink(
    val bus: Bus = Bus.CAN,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    val electric: Boolean = false,
    private val log: (String) -> Unit,
) : ObdLink {

    init {
        require(!electric || bus == Bus.CAN) { "The demo electric car talks classic OBD on CAN only" }
    }

    /**
     * The protocols the demo car can use: ATDPN number, ATDP text (ELM327 datasheet, protocol list),
     * and its timing. Older buses run at 10.4 kbaud and a module waits 25–50 ms before answering
     * (ISO 9141-2 P2), so a reply takes about 100 ms and each extra line of a multi-line reply more.
     * ISO 9141-2 starts with a 5-baud wake-up of about 2–3 s on the first request; KWP fast init with
     * a short wake-up pattern (ISO 14230-2): the ELM327 prints "BUS INIT: ...OK" for both.
     */
    enum class Bus(
        val number: String,
        val description: String,
        val label: String,
        val isCan: Boolean,
        val replyMs: Long,
        val extraLineMs: Long,
        val wakeUpMs: Long,
        /** The car answers OBD on UDS (SAE J1979-2) only, not the classic modes (see [obdOnUdsCommand]). */
        val obdOnUds: Boolean = false,
    ) {
        CAN("6", "ISO 15765-4 (CAN 11/500)", "CAN (2008 and newer)", true, 30, 0, 0),
        ISO_9141("3", "ISO 9141-2", "ISO 9141-2 (most older European and Asian cars)", false, 120, 50, 2_600),
        J1850_VPW("2", "SAE J1850 VPW", "SAE J1850 VPW (older GM and Chrysler)", false, 60, 15, 0),
        KWP_FAST("5", "ISO 14230-4 (KWP FAST)", "ISO 14230-4 KWP2000 (fast init)", false, 100, 40, 350),
        OBD_ON_UDS("6", "ISO 15765-4 (CAN 11/500)", "OBD on UDS (SAE J1979-2, 2023 and newer)", true, 30, 0, 0, obdOnUds = true),
    }

    /** The computers that answer: their CAN reply header and their older-bus source address (SAE J2178-1). */
    private enum class Ecu(val canHeader: String, val legacyAddress: Int) {
        ENGINE("7E8", 0x10),
        GEARBOX("7E9", 0x18),
        /** CAN only (UDS): the older-bus address (SAE J2178-1's brakes range) is never used. */
        ABS("7B8", 0x28),
        /** CAN only (UDS): the older-bus address is never used. */
        AIRBAG("788", 0x58),
    }

    private var open = true
    private var cleared = false
    private val t0 = clock()
    /** How many times the airbag computer was asked for its codes: it's busy the first time. */
    private var airbagAsked = 0
    /** An older bus has been woken up (5-baud or fast init) since the adapter was reset. */
    private var busAwake = false

    // ELM327 output settings (the app runs with all three off)
    private var echo = false
    private var spaces = false
    private var headers = false
    /** set by ATCRA 7E8 (engine-only replies), cleared by ATAR */
    private var onlyEngine = false
    /** where requests go (ATSH): 7DF = every computer, 7E0 = engine, 7E1 = gearbox */
    private var requestTo = BROADCAST

    override val isConnected get() = open
    override val isCan get() = bus.isCan
    override val usesObdOnUds get() = bus.obdOnUds
    override val protocol get() = bus.number
    override val elmVersion = "ELM327 v1.5 (demo)"

    private val supported = setOf(
        0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x13, 0x14, 0x15,
        0x1C, 0x1F, 0x20, 0x21, 0x2F, 0x30, 0x31, 0x33, 0x3C, 0x40, 0x42, 0x46, 0x4E, 0x51, 0x5C,
        0x60, 0x80, 0xA0, 0xA6
    )
    /** The electric car's Mode 01 PIDs (with the 20/40/… bits that say the next block exists). */
    private val electricSupported = setOf(
        0x01, 0x0D, 0x1C, 0x1F, 0x20, 0x21, 0x31, 0x33, 0x40, 0x42, 0x46, 0x4E, 0x51, 0x5B,
        0x60, 0x80, 0xA0, 0xA6
    )
    private val freezeSupported = setOf(0x02, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0F, 0x11)
    /**
     * Mode 09 on CAN: VIN, calibration ID, ECU name. An older car has no ECU name (added for CAN cars)
     * but lists the message counts (01 VIN, 03 calibration ID), which exist on older buses only.
     */
    private val mode9Supported = if (bus.isCan) setOf(0x02, 0x04, 0x0A) else setOf(0x01, 0x02, 0x03, 0x04)
    /** PIDs where a second module answers with FF filler, like the user's real car */
    private val fillerPids = setOf("010C", "0104", "0105")

    /** What the car acts out for a 12V battery check: its engine otherwise always runs. */
    enum class BatteryScene {
        /** Parked for hours: engine off and cold, the 12V battery at rest. Ends after [REST_SCENE_MS]. */
        RESTED,
        /** Engine off, then started after [START_AFTER_MS]: the voltage drops while the starter turns, then the engine runs as usual. */
        START,
    }

    @Volatile private var scene: BatteryScene? = null
    @Volatile private var sceneT0 = 0L

    /** Act out [s] from now (null = back to the usual drive). */
    fun play(s: BatteryScene?) { sceneT0 = clock(); scene = s }

    /** The scene's engine speed and 12V voltage right now, or null when none is playing. */
    private fun sceneNow(): Pair<Double, Double>? {
        val ms = clock() - sceneT0
        return when (scene) {
            BatteryScene.RESTED -> (0.0 to 12.6).takeIf { ms < REST_SCENE_MS }
            BatteryScene.START -> when (ms - START_AFTER_MS) {
                in Long.MIN_VALUE until 0 -> 0.0 to 12.5
                in 0 until STARTER_JOLT_MS -> 0.0 to 9.3
                in STARTER_JOLT_MS until STARTER_MS -> 250.0 to 10.8 + 0.2 * sin(ms / 60.0)
                else -> null
            }
            null -> null
        }
    }

    override fun readVoltage(timeoutMs: Long): AdapterVoltage = AdapterChip.voltage(send(AdapterChip.READ_VOLTAGE, timeoutMs))

    override fun send(cmd: String, timeoutMs: Long): String {
        val c = cmd.uppercase().replace(" ", "")
        log("> $cmd")
        var reply = if (c.startsWith("AT")) { pause(AT_REPLY_MS); atCommand(c) } else obdCommandTimed(c)
        if (echo) reply = cmd + "\r" + reply
        log("< ${reply.replace("\r", " | ")}")
        return reply
    }

    /** An OBD request, taking as long as the bus would; an older bus wakes up on the first one. */
    private fun obdCommandTimed(c: String): String {
        val reply = obdCommand(c)
        val lines = reply.count { it == '\r' } + 1
        pause(bus.replyMs + bus.extraLineMs * (lines - 1))
        if (bus.wakeUpMs == 0L || busAwake) return reply
        busAwake = true
        pause(bus.wakeUpMs)
        return "BUS INIT: ...OK\r$reply"
    }

    override fun restoreFormat() { echo = false; spaces = false; headers = false; onlyEngine = false; requestTo = BROADCAST }

    // demo supports the same engine-only addressing as the real adapter (CAN only, like Elm327Link)
    override fun <T> engineOnly(block: () -> T): T {
        if (!bus.isCan) return block()
        send("ATSH7E0"); send("ATCRA7E8")
        try { return block() } finally { send("ATAR"); send("ATSH7DF") }
    }

    override fun <T> toComputer(target: AdapterChip.CanTarget, block: (addressed: Boolean) -> T): T {
        if (!bus.isCan) return block(false)
        send(target.header); send(target.filter)
        try { return block(true) } finally { send("ATAR"); send(target.broadcast) }
    }

    // ------------------------------------------------------------------ AT commands

    private fun atCommand(c: String): String {
        val t = (clock() - t0) / 1000.0
        return when {
            c == "ATZ" || c == "ATWS" -> { echo = true; spaces = true; headers = false; busAwake = false; "ELM327 v1.5" }
            c == "ATD" -> { spaces = true; headers = false; "OK" }
            c == "ATI" -> "ELM327 v1.5"
            c == "AT@1" -> "OBDII to RS232 Interpreter"
            c == "ATRV" -> "%.1fV".format(Locale.US, batteryAt(t))
            c == "ATDP" -> "AUTO, ${bus.description}"
            c == "ATDPN" -> "A${bus.number}"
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
        if (bus.obdOnUds) return obdOnUdsCommand(c)
        // some programs append a response count, e.g. "010C1"
        val req = if (c.length == 5 && c.startsWith("01")) c.substring(0, 4) else c
        if (electric) electricData(req)?.let { return it }
        if (req.startsWith("02") && req.length == 6) return freeze(req)
        // an older car's Mode 06 has another layout (test IDs) the app doesn't read, and it has no
        // manufacturer data the probe could map (the app asks neither of an older car)
        if (req.startsWith("06")) return if (bus.isCan) mode06(req) else NO_DATA
        if (req.startsWith("21") || req.startsWith("22")) return if (bus.isCan) maker(req) else NO_DATA
        // UDS read-codes requests reach one computer at its own address, which only a CAN car has
        if (req.startsWith(UDS_READ_CODES)) return if (bus.isCan) udsCodes() else NO_DATA
        val data = obdData(req) ?: return NO_DATA
        val reply = format(data)
        if (onlyEngine || electric) return reply
        // a second module (transmission, 7E9) also answers some requests, like the real car does:
        // with "not available" filler for live values, its own small PID list, and no codes
        val second = when {
            req in fillerPids -> data.substring(0, 4) + "FF".repeat(data.length / 2 - 2)
            req == "0100" -> "4100" + "98180001"
            req == "03" || req == "07" || req == "0A" -> "4" + req.last() + "00"
            else -> null
        }
        return if (second != null) reply + "\r" + format(second, Ecu.GEARBOX) else reply
    }

    /**
     * Manufacturer-specific reads (Mode 21 / 22), Hyundai/Kia style, so the probe can be tried: the
     * engine answers local ids 01 and 02 and refuses the rest, and doesn't do Mode 22; the gearbox
     * answers 2101 (fluid temperature in byte 5, °C + 40; gear lever in byte 8) and 22F190, and
     * refuses the rest. Nothing answers a broadcast.
     */
    private fun maker(req: String): String {
        val t = (clock() - t0) / 1000.0
        val service = req.substring(0, 2)
        fun refuse(nrc: String, ecu: Ecu) = format("7F${service}$nrc", ecu)
        return when (requestTo) {
            "7E0" -> when {
                service == "22" -> refuse("11", Ecu.ENGINE)
                req == "2101" -> format("6101" + "FFFFFFFF" + hex1((coolantAt(t) + 40).roundToInt()) + "00".repeat(9) +
                    hex2((780 + 900 * (0.5 + 0.5 * sin(t / 4.0))).roundToInt()) + "0000", Ecu.ENGINE)
                req == "2102" -> format("6102" + "1A2B3C", Ecu.ENGINE)
                else -> refuse("12", Ecu.ENGINE)
            }
            "7E1" -> when (req) {
                "2101" -> format("6101" + "00000000" + hex1((min(85.0, 25 + t * 0.6) + 40).roundToInt()) + "0000" +
                    hex1(if (sin(t / 4.0) > -0.6) 0x0D else 0x00) + "00000000", Ecu.GEARBOX)
                "22F190" -> format("62F190" + ascii(VIN), Ecu.GEARBOX)
                else -> refuse("31", Ecu.GEARBOX)
            }
            else -> NO_DATA
        }
    }

    /**
     * UDS service 19 (read codes), answered at Toyota-style addresses ([AllComputers.DEMO_MAKE]):
     * - engine (7E0 → 7E8): the same codes as Mode 03 / 07, each with its status byte;
     * - gearbox (7E1 → 7E9): refuses, "service not supported" (7F 19 11), like a gearbox that only speaks OBD;
     * - ABS (7B0 → 7B8): stored C0035 (warning light on) and U0100, pending C0040 and C0077 (low tyre pressure,
     *   so the tyres show up); a code clear (Mode 04) doesn't touch them, as on a real car;
     * - airbag (780 → 788): "busy, the answer follows" (7F 19 78) the first time it's asked, no codes after;
     * - instruments (7C0) and everything else: no answer.
     * Nothing answers a broadcast.
     */
    private fun udsCodes(): String {
        val t = (clock() - t0) / 1000.0
        fun record(code: String, failureType: Int, status: Int) = code + hex1(failureType) + hex1(status)
        fun answer(records: List<String>) = UDS_CODES_REPLY + hex1(UDS_STATUS_AVAILABILITY) + records.joinToString("")
        val refusal = "7F" + UDS_READ_CODES.take(2)
        return when (requestTo) {
            "7E0" -> if (electric) format(answer(emptyList())) else format(answer(listOfNotNull(
                record("0301", 0, UDS_STORED).takeIf { !cleared },
                record("0420", 0, UDS_STORED).takeIf { !cleared },
                record("0171", 0, UDS_PENDING).takeIf { !cleared },
                record("0302", 0, UDS_PENDING).takeIf { t >= NEW_CODE_AFTER_S },
            )))
            "7E1" -> if (electric) NO_DATA else format(refusal + UDS_NOT_SUPPORTED, Ecu.GEARBOX)
            // C0035, C0040 and C0077 are 40 35 / 40 40 / 40 77 (01 in the top two bits is C), U0100 is C1 00
            "7B0" -> format(answer(listOf(record("4035", 0x1C, UDS_STORED or UDS_WARNING), record("4040", 0x29, UDS_PENDING),
                record("C100", 0x87, UDS_STORED), record("4077", 0, UDS_PENDING))), Ecu.ABS)
            "780" -> {
                airbagAsked++
                if (airbagAsked == 1) format(refusal + UDS_RESPONSE_PENDING, Ecu.AIRBAG) else format(answer(emptyList()), Ecu.AIRBAG)
            }
            else -> NO_DATA
        }
    }

    /**
     * The car on OBD on UDS ([Bus.OBD_ON_UDS], SAE J1979-2; layouts in [ObdOnUds]): the same car, codes, VIN and alert
     * script, through UDS only. Classic requests (01, 03, 09…) get no answer, as on such a car.
     * - 22 F4xx: the Mode 01 PID xx data under DID F4xx; the gearbox answers alongside, as in the classic modes;
     * - 22 F8xx: Mode 09 InfoType xx, text items without the item count byte (whether J1979-2 keeps it isn't
     *   confirmed; the app reads both);
     * - 19 42 33 <status mask> <severity mask>: the codes whose status matches the mask, 5-byte records with
     *   severity class 1 and failure type 00; the gearbox answers with none;
     * - 19 55 33: no permanent codes (the engine and the gearbox answer, empty);
     * - 14 FF FF 33: clears, like Mode 04;
     * - other 21 / 22 and 19 02 requests as on the classic CAN car (manufacturer data, every computer's codes).
     */
    private fun obdOnUdsCommand(req: String): String {
        val t = (clock() - t0) / 1000.0
        fun withGearbox(engine: String, gearbox: String?): String =
            if (onlyEngine || gearbox == null) format(engine) else format(engine) + "\r" + format(gearbox, Ecu.GEARBOX)
        return when {
            req.startsWith(UDS_CURRENT_DATA) && req.length == UDS_DID_REQUEST_LENGTH -> {
                val classic = "01" + req.substring(4)
                val data = obdData(classic) ?: return NO_DATA
                val second = when {
                    classic in fillerPids -> data.substring(2, 4) + "FF".repeat(data.length / 2 - 2)
                    classic == "0100" -> "00" + "98180001"
                    else -> null
                }
                withGearbox(UDS_CURRENT_DATA_REPLY + data.substring(2), second?.let { UDS_CURRENT_DATA_REPLY + it })
            }
            req.startsWith(UDS_VEHICLE_INFO) && req.length == UDS_DID_REQUEST_LENGTH -> {
                val id = req.substring(4).toInt(16)
                val data = obdData("09%02X".format(id)) ?: return NO_DATA
                // the CAN layout's item count byte comes after "49 id" in the text items
                val payload = if (id in NUMBERED_INFO) data.substring(6) else data.substring(4)
                format(UDS_VEHICLE_INFO_REPLY + "%02X".format(id) + payload)
            }
            req.startsWith(UDS_EMISSION_CODES) && req.length == UDS_EMISSION_CODES.length + 4 -> {
                val mask = req.substring(UDS_EMISSION_CODES.length, UDS_EMISSION_CODES.length + 2).toInt(16)
                fun record(code: String, status: Int) = hex1(UDS_SEVERITY_CLASS_1) + code + "00" + hex1(status)
                val records = listOfNotNull(
                    ("0301" to (UDS_STORED or UDS_WARNING)).takeIf { !cleared },
                    ("0420" to (UDS_STORED or UDS_WARNING)).takeIf { !cleared },
                    ("0171" to UDS_PENDING).takeIf { !cleared },
                    ("0302" to UDS_PENDING).takeIf { t >= NEW_CODE_AFTER_S },
                ).filter { (_, status) -> status and mask != 0 }.joinToString("") { (code, status) -> record(code, status) }
                val head = UDS_EMISSION_CODES_REPLY + hex1(UDS_STATUS_AVAILABILITY) + hex1(UDS_SEVERITY_CLASS_1) + UDS_J2012_FORMAT
                withGearbox(head + records, head)
            }
            req == UDS_PERMANENT_CODES -> {
                val empty = UDS_PERMANENT_CODES_REPLY + hex1(UDS_STATUS_AVAILABILITY) + UDS_J2012_FORMAT
                withGearbox(empty, empty)
            }
            req == UDS_CLEAR_EMISSIONS -> { cleared = true; format(UDS_CLEARED) }
            req.startsWith("21") || req.startsWith("22") -> maker(req)
            req.startsWith(UDS_READ_CODES) -> udsCodes()
            else -> NO_DATA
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
            else -> return NO_DATA
        }
        return format("46$body")
    }

    /**
     * The electric car's own answers, or null to answer as the usual car does (bitmaps from [electricSupported],
     * Mode 09 and UDS). An engine value it doesn't have is NO DATA, like a real car asked for a PID it doesn't list.
     */
    private fun electricData(req: String): String? {
        val t = (clock() - t0) / 1000.0
        val mode01Pid = if (req.length == 4 && req.startsWith("01")) req.substring(2).toIntOrNull(16) else null
        return when {
            req.length == 4 && req.startsWith("01") && mode01Pid == null -> "?" // not hex: an ELM327 says "?"
            mode01Pid != null && mode01Pid % 0x20 == 0 -> format("41" + req.substring(2) + mask(mode01Pid, electricSupported))
            req == "0101" -> format("4101" + "00000000") // light off, no codes, no monitors (no engine)
            req == "0151" -> format("4151" + hex1(FUEL_ELECTRIC))
            req == "015B" -> format("415B" + hex1((packAt(t) * 2.55).roundToInt()))
            req == "03" -> format("4300")
            req == "07" -> format("4700")
            req == "0A" -> format("4A00")
            req == "04" -> { cleared = true; format("44") }
            req == "0902" -> format("490201" + ascii(EV_VIN))
            req == "0904" -> format("490401" + ascii("DEMO-EV-CAL-0001"))
            req == "090A" -> format("490A01" + ascii("VCU\u0000-VehicleControl".padEnd(20, '\u0000')))
            req.startsWith("02") || req.startsWith("06") || req.startsWith("21") || req.startsWith("22") -> NO_DATA
            mode01Pid != null && mode01Pid !in electricSupported -> NO_DATA
            else -> null
        }
    }

    /** The electric car's battery pack (%): down from 80 to 70 over each alert cycle, with a little regeneration. */
    private fun packAt(t: Double): Double = 80 - 10 * cycleS(t) / ALERT_CYCLE_S + 0.4 * sin(t / 4.0)

    /** Mode 02: freeze frame 0, a fixed snapshot taken when P0171 was set. */
    private fun freeze(req: String): String {
        if (cleared) return NO_DATA
        val pid = req.substring(2, 4).toInt(16)
        return when (pid) {
            0x00 -> format("420000" + mask(0x00, freezeSupported))
            0x02 -> format("4202000171")
            in freezeSupported -> obdData("01%02X".format(pid), 9.0)?.let { format("42%02X00".format(pid) + it.substring(4)) } ?: NO_DATA
            else -> NO_DATA
        }
    }

    /** The response message bytes (as hex, no spaces), or null for NO DATA. */
    private fun obdData(cmd: String, fixedT: Double? = null): String? {
        val t = fixedT ?: ((clock() - t0) / 1000.0)
        // a car pulling away, cruising and slowing in a loop
        val drive = 0.5 + 0.5 * sin(t / 4.0)
        val scene = if (fixedT == null) sceneNow() else null
        val rpm = scene?.first ?: (780 + 3600 * drive + 120 * sin(t * 1.7))
        val speed = if (scene != null) 0.0 else max(0.0, 110 * drive - 8)
        val throttle = 12 + 60 * max(0.0, sin(t / 4.0 + 0.6))
        val coolant = if (scene != null) 31.0 else coolantAt(t)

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
            "0A" -> if (bus.isCan) "4A00" else null // permanent codes came with CAN cars
            "04" -> { cleared = true; "44" }
            "0900" -> "4900" + mask(0x00, mode9Supported)
            // older bus only: how many lines the VIN (5) and the calibration ID (4) take
            "0901" -> if (bus.isCan) null else "490105"
            "0903" -> if (bus.isCan) null else "490304"
            "0902" -> "490201" + ascii(VIN)
            "0904" -> "490401" + ascii("DEMO-CAL-0123456")
            "090A" -> if (bus.isCan) "490A01" + ascii("ECM\u0000-EngineControl".padEnd(20, '\u0000')) else null
            else -> null
        }
    }

    /** Print one message from [ecu] the way an ELM327 does on this bus. [dataHex] is in the CAN layout. */
    private fun format(dataHex: String, ecu: Ecu = Ecu.ENGINE): String =
        if (bus.isCan) canFormat(dataHex, ecu.canHeader) else legacyFormat(dataHex, ecu.legacyAddress)

    /**
     * An older bus: the message as its frames (see [legacyFrames]), one line each. Headers on adds the
     * 3 header bytes and the check byte, as the ELM327 shows them: J1850 VPW and ISO 9141-2
     * `48 6B <module>`, KWP2000 `8<length> F1 <module>`; the check byte is a CRC on J1850 and the sum
     * of the bytes on ISO 9141-2 and 14230-4.
     */
    private fun legacyFormat(dataHex: String, address: Int): String {
        val sep = if (spaces) " " else ""
        return legacyFrames(hexBytes(dataHex)).joinToString("\r") { frame ->
            val line = if (!headers) frame else {
                val header = when (bus) {
                    Bus.KWP_FAST -> listOf(KWP_PHYSICAL or frame.size, KWP_TESTER, address)
                    else -> listOf(LEGACY_PRIORITY, LEGACY_TESTER, address)
                }
                val bytes = header + frame
                bytes + if (bus == Bus.J1850_VPW) ObdParser.j1850Crc(bytes) else ObdParser.sumCheck(bytes)
            }
            line.joinToString(sep) { "%02X".format(it) }
        }
    }

    /**
     * A message in the CAN layout as an older car sends it (SAE J1979 non-CAN layouts), at most 7
     * data bytes per frame:
     * - codes (43 / 47 / 4A): no count byte, 3 codes per frame, the last filled with 0000; no codes
     *   is one frame of zeros;
     * - Mode 09 PID 00: a message count (01) before the bitmap;
     * - Mode 09 VIN, calibration ID, ECU name: 4 bytes per frame numbered from 01 (49 02 01 …,
     *   49 02 02 …), the VIN led by 3 bytes of 00 to fill 5 frames (ELM327 datasheet example);
     * - anything else: one frame, as it is.
     */
    private fun legacyFrames(message: List<Int>): List<List<Int>> {
        val mode = message[0]
        if (mode in CODE_REPLIES) {
            val codes = message.drop(2) // 2: mode and the CAN count byte
            val padded = codes + List((LEGACY_CODE_BYTES - codes.size % LEGACY_CODE_BYTES) % LEGACY_CODE_BYTES) { 0 }
            return padded.ifEmpty { List(LEGACY_CODE_BYTES) { 0 } }.chunked(LEGACY_CODE_BYTES).map { listOf(mode) + it }
        }
        if (mode != MODE09_REPLY || message.size < 2) return listOf(message)
        val pid = message[1]
        if (pid == 0x00) return listOf(listOf(mode, pid, 1) + message.drop(2))
        if (pid !in NUMBERED_INFO) return listOf(message)
        val payload = message.drop(3) // 3: mode, PID and the CAN count byte
        val lead = List((LEGACY_INFO_BYTES - payload.size % LEGACY_INFO_BYTES) % LEGACY_INFO_BYTES) { 0 }
        return (lead + payload).chunked(LEGACY_INFO_BYTES).mapIndexed { i, part -> listOf(mode, pid, i + 1) + part }
    }

    /** Print one CAN message the way an ELM327 does: headers off, plain bytes or "len / 0: / 1: …"; on, ISO-TP frames from [head]. */
    private fun canFormat(dataHex: String, head: String): String {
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

    private fun batteryAt(t: Double): Double = sceneNow()?.second ?:
        (if (cycleS(t) in NOT_CHARGING_S) 11.9 else 14.1) + 0.1 * sin(t)

    /** P0171 until cleared; P0302 shows up 90 s in (again straight after a clear, like a fault that's back). */
    private fun pendingCodes(t: Double): String {
        val codes = listOfNotNull("0171".takeIf { !cleared }, "0302".takeIf { t >= NEW_CODE_AFTER_S })
        return "47" + "%02X".format(codes.size) + codes.joinToString("")
    }

    private fun hexBytes(hex: String): List<Int> = hex.chunked(2).map { it.toInt(16) }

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

    internal companion object {
        private const val BROADCAST = "7DF"
        private const val NO_DATA = "NO DATA"
        private const val AT_REPLY_MS = 30L
        /** [BatteryScene.RESTED] lasts this long; [BatteryScene.START] cranks from [START_AFTER_MS] for [STARTER_MS]. */
        const val REST_SCENE_MS = 30_000L
        const val START_AFTER_MS = 6_000L
        const val STARTER_MS = 1_200L
        private const val STARTER_JOLT_MS = 60L
        /** The demo car's VIN (a well-known example VIN). */
        const val VIN = "1HGCM82633A004352"
        /** The electric demo car's VIN: made up, Hyundai-style (KM8), with a valid check digit. */
        const val EV_VIN = "KM8K23AG3LU012345"
        /** PID 51 fuel type: electric (SAE J1979). */
        private const val FUEL_ELECTRIC = 0x08
        // older buses' headers (ELM327 datasheet; SAE J1850, ISO 9141-2, ISO 14230-4)
        private const val LEGACY_PRIORITY = 0x48
        private const val LEGACY_TESTER = 0x6B
        private const val KWP_PHYSICAL = 0x80
        private const val KWP_TESTER = 0xF1
        private val CODE_REPLIES = setOf(0x43, 0x47, 0x4A)
        private const val MODE09_REPLY = 0x49
        /** Mode 09 answers an older car sends as numbered frames: VIN, calibration ID, ECU name. */
        private val NUMBERED_INFO = setOf(0x02, 0x04, 0x0A)
        private const val LEGACY_CODE_BYTES = 6
        private const val LEGACY_INFO_BYTES = 4

        private const val ALERT_CYCLE_S = 900.0
        private val OVERHEAT_S = 150.0..210.0
        private val NOT_CHARGING_S = 360.0..540.0 // 3 min: the alert needs 2 min below 12.3 V
        /** When the new pending code P0302 shows up, in seconds after connecting. */
        const val NEW_CODE_AFTER_S = 90.0
        /** UDS read DTC information, report by status mask (the mask byte follows). */
        private const val UDS_READ_CODES = "1902"
        private const val UDS_CODES_REPLY = "5902"
        private const val UDS_NOT_SUPPORTED = "11"
        private const val UDS_RESPONSE_PENDING = "78"
        /** Status bits the demo computers support: test failed, this cycle, pending, confirmed, warning light. */
        private const val UDS_STATUS_AVAILABILITY = 0x8F
        /** ISO 14229-1 status: test failed + confirmed. */
        private const val UDS_STORED = 0x09
        /** ISO 14229-1 status: test failed this operation cycle + pending. */
        private const val UDS_PENDING = 0x06
        private const val UDS_WARNING = 0x80
        // OBD on UDS (SAE J1979-2; see ObdOnUds)
        private const val UDS_CURRENT_DATA = "22F4"
        private const val UDS_CURRENT_DATA_REPLY = "62F4"
        private const val UDS_VEHICLE_INFO = "22F8"
        private const val UDS_VEHICLE_INFO_REPLY = "62F8"
        private const val UDS_DID_REQUEST_LENGTH = 6
        /** Report WWH-OBD DTCs by mask record, emissions group 33; the status and severity masks follow. */
        private const val UDS_EMISSION_CODES = "194233"
        private const val UDS_EMISSION_CODES_REPLY = "594233"
        private const val UDS_PERMANENT_CODES = "195533"
        private const val UDS_PERMANENT_CODES_REPLY = "595533"
        private const val UDS_CLEAR_EMISSIONS = "14FFFF33"
        private const val UDS_CLEARED = "54"
        private const val UDS_SEVERITY_CLASS_1 = 0x02
        /** SAE J2012-DA DTC format 04 (3-byte DTCs). */
        private const val UDS_J2012_FORMAT = "04"
    }
}
