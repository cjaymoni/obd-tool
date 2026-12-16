// Checks for cars on OBD on UDS (SAE J1979-2, ObdOnUds.kt): telling them apart from classic cars, reading
// 62 F4xx / 62 F8xx answers (multi-frame, two computers answering) and 59 42 / 59 55 code records, the
// classic requests turned into UDS ones and back, and the demo car's OBD-on-UDS mode end to end next to the
// classic CAN demo. The project has no unit-test setup yet; run with tools/uds_check/run.sh.
//
// The fixtures are written by hand from the layouts in ObdOnUds.kt's comment (ISO 15765-2 frames as an ELM327
// prints them: headers off "len / 0: / 1: …", headers on "7E8 10 len …" then "7E8 21 …"), not with the
// demo's or the app's own formatting code.

import com.obdreader.app.CodeCheck
import com.obdreader.app.DemoLink
import com.obdreader.app.Diagnostics
import com.obdreader.app.Dtc
import com.obdreader.app.LegacyInfo
import com.obdreader.app.ObdLink
import com.obdreader.app.ObdOnUds
import com.obdreader.app.ObdParser
import com.obdreader.app.Pids
import com.obdreader.app.Readiness

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

// ---------------------------------------------------------------- fixtures

/** The demo's VIN as ASCII hex: 1HGCM82633A004352. */
private const val VIN = "1HGCM82633A004352"

/** 22 F802 headers off: 62 F8 02 + 17 VIN bytes = 20 bytes (0x014) over three frames, no item count byte. */
private const val VIN_OFF = "014\r0:62F802314847\r1:434D3832363333\r2:41303034333532"

/** The same with the item count byte (01) Mode 09 has on CAN: 21 bytes. */
private const val VIN_OFF_COUNTED = "015\r0:62F80201314847\r1:434D3832363333\r2:41303034333532"

/**
 * 19 42 33 08 02 headers on, the engine and the gearbox answering at once with their frames interleaved:
 * engine (7E8) 59 42 33 FF 02 04 + P0301 failure type 00 status 89 + P0420 failure type 11 status 08 = 16 bytes;
 * gearbox (7E9) 59 42 33 FF 02 04 + P0700 failure type 00 status 08 = 11 bytes. Padding AA after the last bytes.
 */
private const val CONFIRMED_ON = "7E8 10 10 59 42 33 FF 02 04\r" +
    "7E9 10 0B 59 42 33 FF 02 04\r" +
    "7E8 21 02 03 01 00 89 02 04\r" +
    "7E9 21 02 07 00 00 08 AA AA\r" +
    "7E8 22 20 11 08 AA AA AA AA"

/** 19 42 33 04 02 headers on: "busy" first, then P0171 failure type 1C pending (status 06), single frame. */
private const val PENDING_ON = "7E8 03 7F 19 78\r7E8 0B 59 42 33 FF 02 04 02 01 71 1C 06"

/** 19 55 33 headers on: one permanent code, P0420 failure type 00 (59 55 33 FF 04 + 4-byte record = 9 bytes). */
private const val PERMANENT_ON = "7E8 10 09 59 55 33 FF 04 04\r7E8 21 20 00 08 AA AA AA AA"

/** A heavy truck's DTC format (02, SAE J1939-73): not P-codes. */
private const val J1939_FORMAT = "7E8 0B 59 42 33 FF 02 02 02 01 71 1C 08"

/** A frame missing: the gearbox's consecutive frame never came. */
private const val CUT_OFF = "7E9 10 0B 59 42 33 FF 02 04"

/** 22 F400 from two computers, headers on: engine BE 1F A8 13, gearbox 98 18 00 01. */
private const val SUPPORT_ON = "7E8 07 62 F4 00 BE 1F A8 13\r7E9 07 62 F4 00 98 18 00 01"

/** 22 F400 from the same two computers, headers off. */
private const val SUPPORT_OFF = "62F400BE1FA813\r62F40098180001"

/**
 * A fake car: what it answers to each request with headers off ([replies]) and on ([repliesOn], else the same),
 * anything else NO DATA; and what it was sent.
 */
private class FakeCar(
    private val replies: Map<String, String>,
    private val repliesOn: Map<String, String> = replies,
    override val protocol: String = "6",
) : ObdLink {
    val sent = mutableListOf<String>()
    var restored = false
    private var headers = false
    override val isConnected = true
    override val isCan = true
    override val elmVersion = "ELM327 v1.5"
    override val usesObdOnUds = true
    override fun send(cmd: String, timeoutMs: Long): String {
        sent += cmd
        if (cmd == "ATH1" || cmd == "ATH0") { headers = cmd == "ATH1"; return "OK" }
        return (if (headers) repliesOn else replies)[cmd] ?: "NO DATA"
    }
    override fun restoreFormat() { restored = true; headers = false }
    override fun close() {}
}

fun main() {
    detectionChecks()
    recordChecks()
    translationChecks()
    emissionCodeChecks()
    demoChecks()
    classicUnchangedChecks()
    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}

// ---------------------------------------------------------------- detection

/** [detect] against a car that answers 22 F400 only on [udsProtocol] ("0" = the protocol the search found). */
private fun detect(reply0100: String, udsProtocol: String?): Pair<Boolean, List<String>> {
    val sent = mutableListOf<String>()
    var selected = "0"
    val found = ObdOnUds.detect(reply0100, { cmd, _ ->
        sent += cmd
        when {
            cmd.startsWith("ATSP") -> { selected = cmd.removePrefix("ATSP"); "OK" }
            cmd == ObdOnUds.SUPPORT_REQUEST && selected == udsProtocol -> "62F400BE1FA813"
            cmd == ObdOnUds.SUPPORT_REQUEST -> if (selected == "0") "NO DATA" else "CAN ERROR"
            else -> "NO DATA"
        }
    }, {})
    return found to sent
}

private fun detectionChecks() {
    check("detect: a classic answer to 0100 sends nothing more", detect("4100BE1FA813", "0") == (false to emptyList<String>()))
    check("detect: a classic answer among others (two computers, SEARCHING...) sends nothing more",
        detect("SEARCHING...\r41 00 BE 1F A8 13\r41 00 98 18 00 01", "0") == (false to emptyList<String>()))
    check("detect: 0100 refused on a found protocol, 22 F400 answered there", detect("7F0111", "0") == (true to listOf("22F400")))
    check("detect: 0100 refused and 22 F400 unanswered: not OBD on UDS, nothing switched",
        detect("7F0111", null) == (false to listOf("22F400")))
    check("detect: no protocol found, the car answers on 11-bit 500 kbit/s (tried first)",
        detect("SEARCHING...\rUNABLE TO CONNECT", "6") == (true to listOf("ATSP6", "22F400")))
    check("detect: on 29-bit 250 kbit/s, every ISO 15765-4 protocol tried in turn",
        detect("SEARCHING...\rUNABLE TO CONNECT", "9") ==
            (true to listOf("ATSP6", "22F400", "ATSP7", "22F400", "ATSP8", "22F400", "ATSP9", "22F400")))
    val (none, sentNone) = detect("NO DATA", null)
    check("detect: nothing answers anywhere: back on automatic search", !none && sentNone.last() == "ATSP0" && sentNone.size == 9)
    check("detect: an answer too short for a bitmap isn't one", !ObdOnUds.answersUds("62F400BE") && ObdOnUds.answersUds("62 F4 00 BE 1F A8 13"))
    check("detect: a refusal of 22 F400 isn't one", !ObdOnUds.answersUds("7F2211") && !ObdOnUds.answersUds("NO DATA"))
}

// ---------------------------------------------------------------- code records

private fun bytes(hex: String) = ObdParser.hexToBytes(hex)

private fun recordChecks() {
    val r = ObdOnUds.codeRecords(bytes("594233FF0204" + "0203010089" + "0204201108"))
    check("19 42: two 5-byte records, severity skipped, DTC and failure type kept",
        r == listOf(ObdOnUds.CodeRecord(0x03, 0x01, 0x00, 0x89), ObdOnUds.CodeRecord(0x04, 0x20, 0x11, 0x08)))
    check("19 42: the base code", r?.map { it.code } == listOf("P0301", "P0420"))
    check("19 42: no codes is an empty list", ObdOnUds.codeRecords(bytes("594233FF0204")) == emptyList<ObdOnUds.CodeRecord>())
    check("19 42: a length that isn't whole records is unreadable", ObdOnUds.codeRecords(bytes("594233FF02040203010089AA")) == null)
    check("19 42: J1939 format (02) isn't read as P-codes", ObdOnUds.codeRecords(bytes("594233FF0202" + "0201711C08")) == null)
    check("19 42: another functional group isn't the emissions one", ObdOnUds.codeRecords(bytes("5942D0FF0204" + "0201711C08")) == null)
    check("19 55: 4-byte records", ObdOnUds.codeRecords(bytes("595533FF04" + "04200008")) == listOf(ObdOnUds.CodeRecord(0x04, 0x20, 0, 0x08)))
    check("19 02 (every computer's read) isn't an emissions answer", ObdOnUds.codeRecords(bytes("59028F4035001C09")) == null)
    check("00 00 is padding, no code", ObdOnUds.CodeRecord(0, 0, 0, 0x08).code == null)
    check("B, C and U codes decode as usual", listOf(ObdOnUds.CodeRecord(0x81, 0x23, 0, 8), ObdOnUds.CodeRecord(0x40, 0x35, 0x1C, 8),
        ObdOnUds.CodeRecord(0xC1, 0x00, 0x87, 8)).map { it.code } == listOf("B0123", "C0035", "U0100"))
}

// ---------------------------------------------------------------- the translating link

private fun translationChecks() {
    val car = FakeCar(mapOf(
        "22F40C" to "62F40C1AF8\r62F40CFFFF",
        "22F405" to "7F2231",
        "22F401" to "62F40182 07 E5 04".replace(" ", ""),
        "22F800" to "62F80050400000",
        "22F802" to VIN_OFF,
        "22F804" to "62F804" + "DEMO-CAL-0123456".map { "%02X".format(it.code) }.joinToString(""),
        "22F80A" to "62F80A" + "ECM\u0000-EngineControl".padEnd(20, '\u0000').map { "%02X".format(it.code) }.joinToString(""),
        "1942330802" to "594233FF0204" + "0203010089" + "0204201108",
        "1942330402" to "7F1978\r594233FF0204" + "0201711C06",
        "195533" to "595533FF04",
        "14FFFF33" to "54",
        "22F40D" to "BUFFER FULL",
        "22F410" to "62F41001\rLV RESET",
        "ATRV" to "12.6V",
        "1902FF" to "59028F",
    ))
    val l = ObdOnUds.Link(car) {}
    check("link: says it's OBD on UDS", l.usesObdOnUds && ObdOnUds.linkFor(car) {} is ObdOnUds.Link)
    check("link: not wrapped twice", ObdOnUds.linkFor(l) {} === l)

    val rpm = l.send("010C")
    check("010C goes out as 22 F40C", car.sent.last() == "22F40C")
    check("62 F40C comes back as 41 0C, the gearbox's FF filler as well", rpm == "410C1AF8\r410CFFFF")
    check("the engine's reading wins over the filler, same scaling as Mode 01",
        ObdParser.mode01Data(rpm, 0x0C, 2)?.let { Pids.BY_ID.getValue(0x0C).valueOf(it) } == 0x1AF8 / 4.0)
    check("an ELM327 response-count suffix (010C1) is the same request", l.send("010C1") == rpm && car.sent.last() == "22F40C")
    check("a refusal comes back as the classic refusal", l.send("0105") == "7F0131" && ObdParser.mode01Data("7F0131", 0x05) == null)
    check("no answer is NO DATA", l.send("0111") == "NO DATA")
    check("an adapter error passes as it came", l.send("010D") == "BUFFER FULL")
    check("the adapter's notices are kept after the answer (a restart is still seen)", l.send("0110") == "411001\rLV RESET")
    val rebooted = ObdOnUds.Link(FakeCar(mapOf("22F802" to "4D383236\rELM327 v1.5"))) {}.send("0902")
    check("a restart banner after a stray fragment is kept with NO DATA", rebooted.startsWith("NO DATA") && rebooted.contains("ELM327 v1.5"))
    check("F401: light and code count as from 0101", CodeCheck.milFrom(l.send("0101")) == Pair(true, 2))
    check("F401: readiness as from 0101", Readiness.read(l)?.first == false && Readiness.read(l)?.second?.isNotEmpty() == true)

    check("0900 bitmap: InfoTypes 02, 04, 0A", ObdParser.supportedPids(l.send("0900"), 0x00, "49") == setOf(0x02, 0x04, 0x0A))
    val vin = l.send("0902")
    check("VIN, multi-frame, no item count: read like Mode 09", ObdParser.parseVin(vin) == VIN && vin.startsWith("490201"))
    val counted = ObdOnUds.Link(FakeCar(mapOf("22F802" to VIN_OFF_COUNTED))) {}.send("0902")
    check("VIN with the item count byte: not counted twice", ObdParser.parseVin(counted) == VIN && counted.startsWith("490201"))
    check("VIN through the app's own reader (LegacyInfo, CAN)",
        LegacyInfo.readVin(true, "6", true, 8_000, { c, t -> l.send(c, t) }) {} == VIN)
    check("calibration ID", ObdParser.parseAscii(l.send("0904"), 0x04, true) == listOf("DEMO-CAL-0123456"))
    check("ECU name", ObdParser.parseAscii(l.send("090A"), 0x0A, true) == listOf("ECM-EngineControl"))

    check("03 goes out as 19 42 33 08 02", l.send("03").let { car.sent.last() == "1942330802" })
    check("03: stored codes in the Mode 03 layout", ObdParser.parseDtcs(l.send("03"), "43", true) == listOf("P0301", "P0420"))
    check("07: pending codes, after a busy answer", ObdParser.parseDtcs(l.send("07"), "47", true) == listOf("P0171") &&
        car.sent.last() == "1942330402")
    check("0A: no permanent codes", l.send("0A") == "4A00" && car.sent.last() == "195533")
    check("04 goes out as 14 FF FF 33 and comes back as 44", l.send("04") == "44" && car.sent.last() == "14FFFF33")
    val refusedClear = ObdOnUds.Link(FakeCar(mapOf("14FFFF33" to "7F1422"))) {}.send("04")
    check("a refused clear (engine running) is the classic refusal", refusedClear == "7F0422" &&
        ObdParser.cleanLines(refusedClear).none { it.startsWith("44") })

    val before = car.sent.size
    check("freeze frame and Mode 06 aren't sent", l.send("020000") == "NO DATA" && l.send("0600") == "NO DATA" && car.sent.size == before)
    check("several PIDs at once aren't sent", l.send("010C0D") == "NO DATA" && car.sent.size == before)
    check("AT commands pass as they are", l.send("ATRV") == "12.6V" && car.sent.last() == "ATRV")
    check("UDS requests pass as they are (every computer's codes)", l.send("1902FF") == "59028F" && car.sent.last() == "1902FF")
    check("Mode 21 / other 22 pass as they are", l.send("2101") == "NO DATA" && car.sent.last() == "2101")

    // headers on: frames rebuilt after each header
    val onCar = FakeCar(mapOf("22F400" to SUPPORT_OFF), mapOf("22F400" to SUPPORT_ON, "1942330802" to CONFIRMED_ON, "22F802" to
        "7E8 10 14 62 F8 02 31 48 47\r7E8 21 43 4D 38 32 36 33 33\r7E8 22 41 30 30 34 33 35 32"))
    val on = ObdOnUds.Link(onCar) {}
    on.send("ATH1")
    val modules = Diagnostics.modulesFrom(on.send("0100"), true, false)
    check("headers on: two computers' 0100 answers, as module discovery reads them",
        modules.map { it.address } == listOf("7E8", "7E9") && modules[1].pidCount == 6)
    check("headers on: interleaved multi-frame code answers, tagged per computer",
        Diagnostics.dtcsFrom(on.send("03"), 0x43, Dtc.Kind.STORED, true, false)?.map { it.code to it.module } ==
            listOf("P0301" to "Engine (ECM)", "P0420" to "Engine (ECM)", "P0700" to "Transmission (TCM)"))
    check("headers on: a multi-frame VIN rebuilt as ISO-TP frames", Diagnostics.messages(on.send("0902"), true, false)
        .singleOrNull()?.let { it.complete && it.data.size == 20 && it.data[0] == 0x49 } == true)
    on.send("ATH0")
    check("headers off again", on.send("0100").lines().first() == "4100BE1FA813")
    on.send("ATH1")
    on.restoreFormat()
    check("restoreFormat: headers off, and the car's own restore runs", on.send("0100").startsWith("4100") && onCar.restored)

    // a laptop on the bridge turning echo and spaces on
    on.send("ATE1"); on.send("ATS1")
    check("echo and spaces followed for a laptop", on.send("0100") == "0100\r41 00 BE 1F A8 13\r41 00 98 18 00 01")
    on.send("ATZ")
    check("after ATZ: echo and spaces on, headers off (ELM327 defaults)", on.send("0100").startsWith("0100\r41 00"))
}

// ---------------------------------------------------------------- codes with their failure types

private fun emissionCodeChecks() {
    val stored = ObdOnUds.codesFrom(CONFIRMED_ON, Dtc.Kind.STORED, false).orEmpty()
    check("stored codes from two computers answering at once, interleaved frames",
        stored.map { it.code } == listOf("P0301", "P0420", "P0700"))
    check("each keeps its failure type and status", stored.map { it.failureType to it.status } == listOf(0 to 0x89, 0x11 to 0x08, 0 to 0x08))
    check("each tagged with its computer and address", stored.map { it.module to it.address } ==
        listOf("Engine (ECM)" to "7E8", "Engine (ECM)" to "7E8", "Transmission (TCM)" to "7E9"))
    check("the warning light bit reads as with every computer's codes", stored.map { it.warningLightOn } == listOf(true, false, false))
    check("still the emissions scan (source OBD), the system from the computer",
        stored.all { it.source == Dtc.Source.OBD } && stored.last().system == Dtc.System.TRANSMISSION)
    val pending = ObdOnUds.codesFrom(PENDING_ON, Dtc.Kind.PENDING, false).orEmpty()
    check("pending code after a busy answer, failure type 1C", pending.map { Triple(it.code, it.kind, it.failureType) } ==
        listOf(Triple("P0171", Dtc.Kind.PENDING, 0x1C)))
    check("a record without the asked status bit isn't taken", ObdOnUds.codesFrom(PENDING_ON.replace(" 1C 06", " 1C 08"),
        Dtc.Kind.PENDING, false) == emptyList<Dtc>())
    check("permanent code", ObdOnUds.codesFrom(PERMANENT_ON, Dtc.Kind.PERMANENT, false)?.map { it.code to it.kind } ==
        listOf("P0420" to Dtc.Kind.PERMANENT))
    val logged = mutableListOf<String>()
    check("J1939 format: unreadable, not \"no codes\", and logged with its bytes",
        ObdOnUds.codesFrom(J1939_FORMAT, Dtc.Kind.STORED, false) { logged += it } == null &&
            logged.singleOrNull()?.contains("7E8") == true && logged.single().contains("594233FF0202"))
    check("a cut-off answer: unreadable, not \"no codes\"", ObdOnUds.codesFrom(CUT_OFF, Dtc.Kind.STORED, false) == null)
    check("one computer unreadable, another read: the readable codes are kept",
        ObdOnUds.codesFrom(J1939_FORMAT.replace("7E8", "7E9") + "\r" + PENDING_ON.substringAfter("\r").replace(" 1C 06", " 1C 08"),
            Dtc.Kind.STORED, false)?.map { it.code } == listOf("P0171"))
    check("a refusal or no answer is no codes, not unreadable", ObdOnUds.codesFrom("7E8 03 7F 19 11", Dtc.Kind.PERMANENT, false) ==
        emptyList<Dtc>() && ObdOnUds.codesFrom("NO DATA", Dtc.Kind.STORED, false) == emptyList<Dtc>())
    val unreadable = try {
        ObdOnUds.readEmissionCodes({ cmd, _ -> if (cmd == "1942330802") J1939_FORMAT else "NO DATA" }, false); null
    } catch (e: ObdOnUds.Unreadable) { e }
    check("readEmissionCodes: an unreadable answer fails the scan instead of a false all-clear", unreadable != null)
    check("29-bit CAN: the computer named from its address", ObdOnUds.codesFrom("18DAF110 0B 59 42 33 FF 02 04 02 01 71 1C 08",
        Dtc.Kind.STORED, true)?.map { it.code to it.module } == listOf("P0171" to "Engine (ECM)"))

    val asked = mutableListOf<String>()
    val all = ObdOnUds.readEmissionCodes({ cmd, _ ->
        asked += cmd
        mapOf("1942330802" to CONFIRMED_ON, "1942330402" to PENDING_ON, "195533" to PERMANENT_ON)[cmd] ?: "NO DATA"
    }, false)
    check("readEmissionCodes: confirmed, pending, permanent requests", asked == listOf("1942330802", "1942330402", "195533"))
    check("readEmissionCodes: every kind", all.groupBy { it.kind }.mapValues { (_, v) -> v.map { it.code } } ==
        mapOf(Dtc.Kind.STORED to listOf("P0301", "P0420", "P0700"), Dtc.Kind.PENDING to listOf("P0171"), Dtc.Kind.PERMANENT to listOf("P0420")))
}

// ---------------------------------------------------------------- the demo car

private class Clock(var ms: Long = 1_000_000L)

private fun demo(bus: DemoLink.Bus, clock: Clock) = DemoLink(bus, { clock.ms }, {}) {}

/** What the app reads from a car, the way ObdController reads it (freeze frame aside). */
private data class Reading(
    val supported: Set<Int>,
    val modules: List<String>,
    val stored: List<String>,
    val pending: List<String>,
    val permanent: List<String>,
    val tagged: List<Dtc>?,
    val mil: Pair<Boolean, Int>?,
    val vin: String?,
    val calibration: List<String>,
    val ecuName: List<String>,
    val live: List<Pair<Int, Double?>>,
    val readiness: Pair<Boolean, List<Readiness.Monitor>>?,
)

private fun read(l: ObdLink): Reading {
    val sup = mutableSetOf<Int>()
    var base = 0x00
    while (base <= 0xC0) {
        if (base != 0 && base !in sup) break
        sup += ObdParser.supportedPids(l.send("01%02X".format(base)), base)
        base += 0x20
    }
    l.send("ATH1")
    val modules = Diagnostics.modulesFrom(l.send("0100"), l.isCan, l.is29bit, l.protocol).map { "${it.name}:${it.pidCount}" }
    val tagged = Diagnostics.dtcsFrom(l.send("03"), 0x43, Dtc.Kind.STORED, l.isCan, l.is29bit, l.protocol)
    l.send("ATH0")
    val send = { cmd: String, timeout: Long -> l.send(cmd, timeout) }
    return Reading(
        sup, modules,
        ObdParser.parseDtcs(l.send("03"), "43", true), ObdParser.parseDtcs(l.send("07"), "47", true),
        ObdParser.parseDtcs(l.send("0A"), "4A", true), tagged, CodeCheck.milFrom(l.send("0101")),
        l.engineOnly { LegacyInfo.readVin(true, l.protocol, true, 8_000, send) {} },
        l.engineOnly { LegacyInfo.readText(0x04, true, l.protocol, true, 8_000, send) {} },
        l.engineOnly { LegacyInfo.readText(0x0A, true, l.protocol, true, 8_000, send) {} },
        Pids.LIVE.filter { it.pid in sup }.map { p -> p.pid to ObdParser.mode01Data(l.send("01%02X".format(p.pid)), p.pid, p.bytes)?.let(p::valueOf) },
        Readiness.read(l),
    )
}

private fun demoChecks() {
    val bus = DemoLink.Bus.OBD_ON_UDS
    check("demo: an OBD on UDS bus on 11-bit CAN, apart from the older-protocol list",
        bus.isCan && bus.number == "6" && bus.obdOnUds && DemoLink.Bus.entries.filter { !it.isCan }.none { it.obdOnUds })
    val udsClock = Clock()
    val raw = demo(bus, udsClock)
    check("demo: says it uses OBD on UDS", raw.usesObdOnUds && !demo(DemoLink.Bus.CAN, Clock()).usesObdOnUds)
    check("demo: classic requests get no answer", listOf("0100", "010C", "03", "07", "0902", "0101").all { raw.send(it) == "NO DATA" })
    check("demo: found by the same detection as a real adapter", ObdOnUds.detect(raw.send("0100"), { c, t -> raw.send(c, t) }, {}))

    val l = ObdOnUds.linkFor(raw) {}
    val canClock = Clock()
    val can = demo(DemoLink.Bus.CAN, canClock)
    val u = read(l)
    val c = read(can)
    check("demo end to end: same supported PIDs as the CAN demo", u.supported == c.supported && u.supported.size > 20)
    check("demo end to end: same modules (engine and gearbox)", u.modules == c.modules && u.modules.size == 2)
    check("demo end to end: same live readings, filler skipped", u.live == c.live && u.live.all { it.second != null })
    check("demo end to end: same codes", u.stored == listOf("P0301", "P0420") && u.pending == listOf("P0171") &&
        u.stored == c.stored && u.pending == c.pending && u.permanent == c.permanent)
    check("demo end to end: same codes per module", u.tagged == c.tagged)
    check("demo end to end: same light, readiness, VIN, calibration ID and ECU name",
        u.mil == c.mil && u.readiness == c.readiness && u.vin == DemoLink.VIN && u.vin == c.vin &&
            u.calibration == c.calibration && u.ecuName == c.ecuName && u.ecuName == listOf("ECM-EngineControl"))

    l.send("ATH1")
    val codes = ObdOnUds.readEmissionCodes({ cmd, t -> l.send(cmd, t) }, l.is29bit)
    l.send("ATH0")
    check("demo: codes with failure types and status", codes.map { Triple(it.code, it.kind, it.failureType) } ==
        listOf(Triple("P0301", Dtc.Kind.STORED, 0), Triple("P0420", Dtc.Kind.STORED, 0), Triple("P0171", Dtc.Kind.PENDING, 0)) &&
        codes.take(2).all { it.warningLightOn == true })

    // the alert script: P0302 pending 90 s in, the same as the classic demo
    udsClock.ms += (DemoLink.NEW_CODE_AFTER_S * 1000).toLong()
    canClock.ms += (DemoLink.NEW_CODE_AFTER_S * 1000).toLong()
    check("demo: the new pending code arrives on time, as on the CAN demo",
        ObdParser.parseDtcs(l.send("07"), "47", true) == listOf("P0171", "P0302") &&
            ObdParser.parseDtcs(can.send("07"), "47", true) == listOf("P0171", "P0302"))
    val cc = CodeCheck()
    var result: CodeCheck.Result? = null
    for (i in 0 until 3) result = cc.step({ cmd, t -> l.send(cmd, t) }, isCan = true, nowMs = 1_000L + i)
    check("demo: the driving-alert code check reads it unchanged", result?.milOn == true && result.pending.contains("P0302") &&
        result.stored == listOf("P0301", "P0420"))

    check("demo: clear (04 → 14 FF FF 33)", l.send("04") == "44")
    check("demo: cleared like the CAN demo (P0302 comes back straight away)",
        ObdParser.parseDtcs(l.send("03"), "43", true).isEmpty() && ObdParser.parseDtcs(l.send("07"), "47", true) == listOf("P0302") &&
            CodeCheck.milFrom(l.send("0101"))?.first == false)
    check("demo: every computer's codes still answered at their own addresses (ABS)", raw.toComputer(
        com.obdreader.app.AdapterChip.CanTarget("ATSH7B0", "ATCRA7B8", "ATSH7DF")) { raw.send("1902FF") }.contains("5902"))
}

// ---------------------------------------------------------------- classic cars untouched

private fun classicUnchangedChecks() {
    val can = demo(DemoLink.Bus.CAN, Clock())
    check("classic: the CAN demo isn't wrapped", ObdOnUds.linkFor(can) {} === can)
    val sent = mutableListOf<String>()
    check("classic: detection asks nothing of a car that answers 0100",
        !ObdOnUds.detect(can.send("0100"), { cmd, _ -> sent += cmd; "OK" }, {}) && sent.isEmpty())
    for (b in DemoLink.Bus.entries.filter { !it.isCan }) {
        val l = demo(b, Clock())
        check("classic: the ${b.name} demo isn't wrapped and answers 0100 as before",
            ObdOnUds.linkFor(l) {} === l && ObdOnUds.answersClassic(l.send("0100")))
    }
}
