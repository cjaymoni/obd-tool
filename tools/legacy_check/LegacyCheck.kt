// Checks for cars on the older (non-CAN) protocols: SAE J1850 PWM / VPW, ISO 9141-2 and ISO 14230-4
// KWP2000 (ObdParser.kt, Diagnostics.kt, CodeCheck.kt, VinAutoRead.kt), and the demo car in those modes
// (DemoLink.kt). The project has no unit-test setup yet; run with tools/legacy_check/run.sh.
//
// Replies follow the layouts of SAE J1979 for non-CAN cars and the ELM327 datasheet: headers off, each
// frame is its data bytes on one line; headers on (ATH1) adds 3 header bytes and the check byte.
// The check bytes in the headers-on fixtures were worked out separately (a short Python script: the sum
// of the bytes for ISO 9141-2 / 14230-4, CRC-8/SAE-J1850 for J1850), not with the demo's own code.

import com.obdreader.app.CodeCheck
import com.obdreader.app.DemoLink
import com.obdreader.app.Diagnostics
import com.obdreader.app.Dtc
import com.obdreader.app.LegacyInfo
import com.obdreader.app.Module
import com.obdreader.app.ObdParser
import com.obdreader.app.Pids
import com.obdreader.app.Readiness
import com.obdreader.app.Session
import com.obdreader.app.VinAutoRead

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

// ---------------------------------------------------------------- fixtures

/** Mode 03 with headers off: the engine has 5 codes (2 frames, the last padded), the gearbox 1. */
private const val CODES_OFF = "43 01 33 03 01 04 20\r43 01 71 03 02 00 00\r43 07 00 00 00 00 00"
private val ENGINE_CODES = listOf("P0133", "P0301", "P0420", "P0171", "P0302")

/** The same with headers on, per protocol: two engine frames from 10, one gearbox frame from 18. */
private val CODES_ON = mapOf(
    "ISO 9141-2" to "48 6B 10 43 01 33 03 01 04 20 62\r48 6B 10 43 01 71 03 02 00 00 7D\r48 6B 18 43 07 00 00 00 00 00 15",
    "J1850 VPW" to "48 6B 10 43 01 33 03 01 04 20 F8\r48 6B 10 43 01 71 03 02 00 00 95\r48 6B 18 43 07 00 00 00 00 00 BD",
    "J1850 PWM" to "41 6B 10 43 01 33 03 01 04 20 BE\r41 6B 10 43 01 71 03 02 00 00 D3\r41 6B 18 43 07 00 00 00 00 00 FB",
    "KWP2000" to "87 F1 10 43 01 33 03 01 04 20 27\r87 F1 10 43 01 71 03 02 00 00 42\r87 F1 18 43 07 00 00 00 00 00 DA",
    "KWP2000, length byte" to "80 F1 10 07 43 01 33 03 01 04 20 27\r80 F1 10 07 43 01 71 03 02 00 00 42\r80 F1 18 07 43 07 00 00 00 00 00 DA",
)

/** The ATDPN protocol number of each fixture's protocol. */
private val PROTOCOL = mapOf("ISO 9141-2" to "3", "J1850 VPW" to "2", "J1850 PWM" to "1", "KWP2000" to "5", "KWP2000, length byte" to "4")

/** 0100 with headers on, per protocol: the engine (10) and the gearbox (18). */
private val PIDS_ON = mapOf(
    "ISO 9141-2" to "48 6B 10 41 00 BE 3E B8 11 C9\r48 6B 18 41 00 98 18 00 01 BD",
    "J1850 VPW" to "48 6B 10 41 00 BE 3E B8 11 FA\r48 6B 18 41 00 98 18 00 01 A1",
    "J1850 PWM" to "41 6B 10 41 00 BE 3E B8 11 90\r41 6B 18 41 00 98 18 00 01 CB",
    "KWP2000" to "86 F1 10 41 00 BE 3E B8 11 8D\r86 F1 18 41 00 98 18 00 01 81",
    "KWP2000, length byte" to "80 F1 10 06 41 00 BE 3E B8 11 8D\r80 F1 18 06 41 00 98 18 00 01 81",
)

/** The ELM327 datasheet's VIN example from a non-CAN car: 5 numbered lines, 3 bytes of 00 first. */
private const val VIN_5_LINES = "49 02 01 00 00 00 31\r49 02 02 44 34 47 50\r49 02 03 30 30 52 35\r49 02 04 35 42 31 32\r49 02 05 33 34 35 36"
private const val DATASHEET_VIN = "1D4GP00R55B123456"

/** One calibration ID over 4 numbered lines ("JMB*36761500", padded with 00). */
private const val CALID_4_LINES = "49 04 01 4A 4D 42 2A\r49 04 02 33 36 37 36\r49 04 03 31 35 30 30\r49 04 04 00 00 00 00"

private fun crcJ1850(bytes: List<Int>): Int {
    // written separately from the demo's: bit by bit, MSB first, poly 0x1D, init FF, inverted
    var crc = 0xFF
    for (b in bytes) for (bit in 7 downTo 0) {
        val top = (crc shr 7) and 1
        val inBit = (b shr bit) and 1
        crc = (crc shl 1) and 0xFF
        if (top xor inBit == 1) crc = crc xor 0x1D
    }
    return crc xor 0xFF
}

private fun lineBytes(line: String) = line.replace(" ", "").chunked(2).map { it.toInt(16) }

fun main() {
    parserChecks()
    diagnosticsChecks()
    vinAndInfoChecks()
    noCheckByteChecks()
    codeCheckChecks()
    demoChecks()
    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}

// ---------------------------------------------------------------- headers off

private fun parserChecks() {
    check("codes, headers off: more than 3 codes over 2 frames, 0000 padding dropped, a second module",
        ObdParser.parseDtcs(CODES_OFF, "43", isCan = false) == ENGINE_CODES + "P0700")
    check("codes, headers off: a frame of zeros is no codes", ObdParser.parseDtcs("43 00 00 00 00 00 00", "43", isCan = false).isEmpty())
    check("codes, headers off: pending codes (47) the same way",
        ObdParser.parseDtcs("47 01 71 00 00 00 00", "47", isCan = false) == listOf("P0171"))
    check("codes, headers off: a refusal (7F 0A 11) is no codes", ObdParser.parseDtcs("7F 0A 11", "4A", isCan = false).isEmpty())
    check("codes, headers off: the wake-up line before the reply is ignored",
        ObdParser.parseDtcs("BUS INIT: ...OK\r43 01 33 00 00 00 00", "43", isCan = false) == listOf("P0133"))
    check("codes, headers off, no spaces", ObdParser.parseDtcs(CODES_OFF.replace(" ", ""), "43", isCan = false) == ENGINE_CODES + "P0700")
    check("codes, headers off: B, C and U codes", ObdParser.parseDtcs("43 81 23 41 00 C1 00", "43", isCan = false) == listOf("B0123", "C0100", "U0100"))

    // supported PIDs: every module's list combined
    val sup = ObdParser.supportedPids("41 00 BE 3E B8 11\r41 00 98 18 00 01", 0x00)
    check("supported PIDs, headers off: two modules combined", sup.containsAll(listOf(0x01, 0x03, 0x0C, 0x0D, 0x20)) && 0x02 !in sup)
    check("supported PIDs: the wake-up line is ignored", ObdParser.supportedPids("BUS INIT: ...OK\r41 00 BE 3E B8 11", 0x00).size == 17)
    check("supported PIDs: the 21–40 block", ObdParser.supportedPids("41 20 80 00 00 00", 0x20) == setOf(0x21))
    check("supported PIDs: Mode 01 never drops a first byte of 01",
        ObdParser.supportedPids("41 00 01 00 00 00 00", 0x00) == setOf(0x08))
    check("Mode 09 list on an older car, with its message count 01",
        ObdParser.supportedPids("49 00 01 7C 00 00 00", 0x00, "49") == setOf(0x02, 0x03, 0x04, 0x05, 0x06))
    check("Mode 09 list on an older car, without a message count",
        ObdParser.supportedPids("49 00 7C 00 00 00", 0x00, "49") == setOf(0x02, 0x03, 0x04, 0x05, 0x06))
    check("Mode 09 list on CAN unchanged (starts with 01-ish bits)",
        ObdParser.supportedPids("49 00 15 40 00 00", 0x00, "49") == setOf(0x04, 0x06, 0x08, 0x0A))

    // live values and freeze frame look the same as on CAN
    check("live value after a wake-up line", ObdParser.mode01Data("BUS INIT: ...OK\r41 0C 1A F8", 0x0C, 2)?.toList() == listOf(0x1A, 0xF8))
    check("a wake-up line before data isn't an error", !ObdParser.isError("BUS INIT: ...OK\r41 0C 1A F8"))
    check("a failed wake-up is an error", ObdParser.isError("BUS INIT: ...ERROR"))
    check("live value with a filler second module", ObdParser.mode01Data("41 05 7B\r41 05 FF", 0x05)?.toList() == listOf(0x7B))
    val freezeDtc = ObdParser.freezeData("42 02 00 01 71", 0x02, 2)
    check("freeze frame: the code that set it", freezeDtc != null && ObdParser.decodeDtc(freezeDtc[0], freezeDtc[1]) == "P0171")
    check("freeze frame: a value", ObdParser.freezeData("42 0C 00 1A F8", 0x0C, 2)?.toList() == listOf(0x1A, 0xF8))
    check("freeze frame: its supported PIDs", ObdParser.supportedPids("42 00 00 7E 1A 80 00", 0x00, "42").containsAll(listOf(0x02, 0x0C, 0x11)))
}

// ---------------------------------------------------------------- headers on

private fun diagnosticsChecks() {
    for ((proto, raw) in CODES_ON) {
        for (protocol in listOf(PROTOCOL.getValue(proto), null)) {
            val how = if (protocol == null) "protocol unknown" else "protocol $protocol"
            val dtcs = Diagnostics.dtcsFrom(raw, 0x43, Dtc.Kind.STORED, isCan = false, is29bit = false, protocol = protocol)
            check("$proto ($how), headers on: engine codes over 2 frames",
                dtcs?.filter { it.module == "Engine (ECM)" }?.map { it.code } == ENGINE_CODES)
            check("$proto ($how), headers on: the gearbox's code, tagged with it",
                dtcs?.filter { it.module == "Transmission (TCM)" }?.map { it.code } == listOf("P0700"))
        }
    }
    for ((proto, raw) in PIDS_ON) {
        val modules = Diagnostics.modulesFrom(raw, isCan = false, is29bit = false, protocol = PROTOCOL.getValue(proto))
        check("$proto: modules found", modules == listOf(Module("10", "Engine (ECM)", 17), Module("18", "Transmission (TCM)", 6)))
    }

    // check bytes are checked by the protocol's own rule
    val isoLine = CODES_ON.getValue("ISO 9141-2").split('\r').first()
    val vpwLine = CODES_ON.getValue("J1850 VPW").split('\r').first()
    check("ISO 9141-2 frame with its sum: whole", Diagnostics.messages(isoLine, false, false, "3").single().complete)
    check("J1850 frame with its CRC: whole", Diagnostics.messages(vpwLine, false, false, "2").single().complete)
    check("J1850 CRC on an ISO 9141-2 car: damaged", !Diagnostics.messages(vpwLine, false, false, "3").single().complete)
    check("ISO sum on a J1850 car: damaged", !Diagnostics.messages(isoLine, false, false, "2").single().complete)
    val flipped = isoLine.dropLast(2) + "63" // the check byte one off
    check("a wrong check byte: damaged, and its codes aren't read",
        !Diagnostics.messages(flipped, false, false, "3").single().complete &&
            Diagnostics.dtcsFrom(flipped, 0x43, Dtc.Kind.STORED, false, false, "3") == null)
    check("a damaged frame next to a whole one: only the whole one's codes",
        Diagnostics.dtcsFrom("$flipped\r48 6B 18 43 07 00 00 00 00 00 15", 0x43, Dtc.Kind.STORED, false, false, "3")?.map { it.code } == listOf("P0700"))
    check("a damaged 0100 answer isn't a module",
        Diagnostics.modulesFrom("48 6B 10 41 00 BE 3E B8 11 C8\r48 6B 18 41 00 98 18 00 01 BD", false, false, "3").map { it.address } == listOf("18"))
    check("headers on: no module answered with codes = not understood",
        Diagnostics.dtcsFrom("48 6B 10 7F 0A 11 4B", 0x4A, Dtc.Kind.PERMANENT, isCan = false, is29bit = false) == null)
    check("headers on: a module with no codes = understood, none",
        Diagnostics.dtcsFrom("48 6B 10 43 00 00 00 00 00 00 06", 0x43, Dtc.Kind.STORED, isCan = false, is29bit = false) == emptyList<Dtc>())
    check("headers on: the wake-up line is ignored",
        Diagnostics.modulesFrom("BUS INIT: ...OK\r" + PIDS_ON.getValue("ISO 9141-2"), isCan = false, is29bit = false).size == 2)
    check("headers on: a module answering twice is listed once",
        Diagnostics.modulesFrom("48 6B 10 41 00 BE 3E B8 11 C9\r48 6B 10 41 00 BE 3E B8 11 C9", isCan = false, is29bit = false).size == 1)

    // frames that went wrong
    val cut = Diagnostics.messages("86 F1 10 41 00 BE", isCan = false, is29bit = false).single()
    check("KWP frame shorter than its length: marked incomplete, its last byte not taken as data",
        !cut.complete && cut.data.toList() == listOf(0x41, 0x00))
    check("KWP frame: data ends where the length says", Diagnostics.messages("83 F1 10 41 0D 32 04", false, false).single().let { it.complete && it.data.toList() == listOf(0x41, 0x0D, 0x32) })
    for (protocol in listOf("5", null)) {
        check("KWP codes cut short by 3 bytes: no made-up code (protocol $protocol)",
            Diagnostics.dtcsFrom("87 F1 10 43 01 33 03 27", 0x43, Dtc.Kind.STORED, false, false, protocol) == null)
        check("KWP codes one byte short: not taken as whole, no made-up P0427 (protocol $protocol)",
            Diagnostics.dtcsFrom("87 F1 10 43 01 33 03 01 04 27", 0x43, Dtc.Kind.STORED, false, false, protocol) == null)
        check("KWP codes cut short next to a whole frame: only the whole frame's codes (protocol $protocol)",
            Diagnostics.dtcsFrom("87 F1 10 43 01 33 03 27\r87 F1 18 43 07 00 00 00 00 00 DA", 0x43, Dtc.Kind.STORED, false, false, protocol)
                ?.map { it.code } == listOf("P0700"))
        check("KWP frame with a byte too many: damaged (protocol $protocol)",
            !Diagnostics.messages("83 F1 10 41 0D 32 04 00", false, false, protocol).single().complete)
    }
    check("J1850 codes cut short: no made-up code",
        Diagnostics.dtcsFrom("48 6B 10 43 01 33 03", 0x43, Dtc.Kind.STORED, false, false, "2") == null)
    check("a line with an odd number of digits is dropped", Diagnostics.messages("48 6B 10 41 0D 3", false, false).isEmpty())
    check("a line too short for a frame is dropped", Diagnostics.messages("48 6B 10 41", false, false).isEmpty())
    check("J1850 frame: the check byte isn't data", Diagnostics.messages("48 6B 10 41 0D 32 00", false, false).single().data.toList() == listOf(0x41, 0x0D, 0x32))

    // CAN output of modulesFrom / dtcsFrom, pinned (these replace code the controller had inline)
    val can11 = "7E8 06 41 00 BE 3E B8 11 00\r7E9 06 41 00 FF FF FF FF 00"
    check("CAN 11-bit modules, the gearbox sending FF filler",
        Diagnostics.modulesFrom(can11, true, false) == listOf(Module("7E8", "Engine (ECM)", 17), Module("7E9", "Transmission (TCM)", 32)))
    check("CAN 11-bit codes per module, the gearbox with none",
        Diagnostics.dtcsFrom("7E8 06 43 02 03 01 04 20 00\r7E9 02 43 00 00 00 00 00 00", 0x43, Dtc.Kind.STORED, true, false) ==
            listOf(Dtc("P0301", Dtc.Kind.STORED, "Engine (ECM)"), Dtc("P0420", Dtc.Kind.STORED, "Engine (ECM)")))
    check("CAN 11-bit codes over several frames",
        Diagnostics.dtcsFrom("7E8 10 0A 43 04 01 33 03 01\r7E8 21 04 20 01 71 00 00", 0x43, Dtc.Kind.STORED, true, false)
            ?.map { it.code } == listOf("P0133", "P0301", "P0420", "P0171"))
    val can29 = "18DAF110 06 41 00 BE 3E B8 11 00\r18DAF118 06 41 00 98 18 00 01 00"
    check("CAN 29-bit modules by source address",
        Diagnostics.modulesFrom(can29, true, true) == listOf(Module("18DAF110", "Engine (ECM)", 17), Module("18DAF118", "Transmission (TCM)", 6)))
    check("CAN 29-bit codes tagged",
        Diagnostics.dtcsFrom("18DAF110 04 47 01 01 71 00 00 00", 0x47, Dtc.Kind.PENDING, true, true) == listOf(Dtc("P0171", Dtc.Kind.PENDING, "Engine (ECM)")))
    check("CAN: 0A refused = not understood", Diagnostics.dtcsFrom("7E8 03 7F 0A 11 00 00 00 00", 0x4A, Dtc.Kind.PERMANENT, true, false) == null)
    check("CAN: 0A with none = understood, none", Diagnostics.dtcsFrom("7E8 02 4A 00 00 00 00 00 00", 0x4A, Dtc.Kind.PERMANENT, true, false) == emptyList<Dtc>())

    // module names by address range (SAE J2178-1)
    fun name(a: String) = Diagnostics.moduleName(a, isCan = false, is29bit = false)
    check("module 10 = engine", name("10") == "Engine (ECM)")
    check("module 11 = engine too (some KWP cars)", name("11") == "Engine (ECM)")
    check("module 18 and 1A = gearbox", name("18") == "Transmission (TCM)" && name("1A") == "Transmission (TCM)")
    check("module 28 = brakes", name("28") == "Brakes (ABS)")
    check("module 40 = by address", name("40") == "Module 40")
    check("29-bit CAN names by the same address ranges", Diagnostics.moduleName("18DAF110", true, true) == "Engine (ECM)" &&
        Diagnostics.moduleName("18DAF111", true, true) == "Engine (ECM)" && Diagnostics.moduleName("18DAF11A", true, true) == "Transmission (TCM)" &&
        Diagnostics.moduleName("18DAF140", true, true) == "Module 40")
    check("11-bit CAN names unchanged", Diagnostics.moduleName("7E8", true, false) == "Engine (ECM)")
}

// ---------------------------------------------------------------- Mode 09

private fun vinAndInfoChecks() {
    check("VIN: the datasheet's 5 lines", ObdParser.parseVin(VIN_5_LINES) == DATASHEET_VIN)
    check("VIN: without spaces", ObdParser.parseVin(VIN_5_LINES.replace(" ", "")) == DATASHEET_VIN)
    check("VIN: lines out of order", ObdParser.parseVin(VIN_5_LINES.split('\r').reversed().joinToString("\r")) == DATASHEET_VIN)
    val other = "49 02 01 00 00 00 32\r49 02 02 48 47 43 4D\r49 02 03 38 32 36 33\r49 02 04 33 41 30 30\r49 02 05 34 33 35 32"
    val interleaved = VIN_5_LINES.split('\r').zip(other.split('\r')).flatMap { listOf(it.first, it.second) }.joinToString("\r")
    check("VIN: two modules answering interleaved, the first one's", ObdParser.parseVin(interleaved) == DATASHEET_VIN)
    check("VIN: two modules one after the other", ObdParser.parseVin("$VIN_5_LINES\r$other") == DATASHEET_VIN)
    check("VIN, headers off: a module with 3 of 5 lines and another: not guessed",
        ObdParser.parseVin(VIN_5_LINES.split('\r').take(3).joinToString("\r") + "\r" + other) == null)
    // the reviewer's two cases: headers off, these used to give a VIN mixing both modules
    val e = VIN_5_LINES.split('\r'); val t = other.split('\r')
    val lateLine = (e.take(4) + t + e[4]).joinToString("\r")
    val lostLine = listOf(e[0], t[0], e[1], t[1], t[2], e[3], t[3], e[4], t[4]).joinToString("\r")
    check("VIN, headers off: the engine's last line after the gearbox's answer: not guessed (was 1D4GP00R55B124352)",
        ObdParser.parseVin(lateLine) == null && VinAutoRead.vinFrom(lateLine) == null)
    check("VIN, headers off: interleaved with a line lost: not guessed (was 1D4GP82635B123456)",
        ObdParser.parseVin(lostLine) == null && VinAutoRead.vinFrom(lostLine) == null)
    // the same with headers on, as the app now reads an older car's VIN
    fun iso(line: String, address: String): String {
        val b = listOf(0x48, 0x6B, address.toInt(16)) + lineBytes(line)
        return (b + (b.sum() and 0xFF)).joinToString(" ") { "%02X".format(it) }
    }
    val eOn = e.map { iso(it, "10") }; val tOn = t.map { iso(it, "18") }
    check("VIN, headers on: the engine's last line late: the engine's VIN",
        LegacyInfo.vin((eOn.take(4) + tOn + eOn[4]).joinToString("\r"), "3") == DATASHEET_VIN)
    check("VIN, headers on: interleaved, the engine's line 3 lost: the gearbox's whole VIN",
        LegacyInfo.vin(listOf(eOn[0], tOn[0], eOn[1], tOn[1], tOn[2], eOn[3], tOn[3], eOn[4], tOn[4]).joinToString("\r"), "3") == "2HGCM82633A004352")
    check("VIN, headers on: lowest address first, whatever order they answered in",
        LegacyInfo.vin((tOn + eOn).joinToString("\r"), "3") == DATASHEET_VIN)
    check("VIN, headers on: only part of one module's VIN: stays unknown", LegacyInfo.vin(eOn.take(3).joinToString("\r"), "3") == null)
    check("VIN, headers on: a damaged frame and no whole VIN: stays unknown",
        LegacyInfo.vin((eOn.take(4) + eOn[4].dropLast(2) + "00").joinToString("\r"), "3") == null)
    check("VIN, headers on: padding from every module: not reported",
        LegacyInfo.vin((1..5).joinToString("\r") { iso("49 02 0$it 00 00 00 00", "10") }, "3") == Session.VIN_NOT_REPORTED)
    check("VIN, headers on: NO DATA: stays unknown", LegacyInfo.vin("NO DATA", "3") == null)
    check("VIN, headers on: a wake-up line first", LegacyInfo.vin("BUS INIT: ...OK\r" + eOn.joinToString("\r"), "3") == DATASHEET_VIN)
    check("VIN: after a wake-up line", VinAutoRead.vinFrom("BUS INIT: ...OK\r$VIN_5_LINES") == DATASHEET_VIN)
    check("VIN: 2 of 5 lines stays unknown", VinAutoRead.vinFrom(VIN_5_LINES.split('\r').take(2).joinToString("\r")) == null)
    check("VIN: cut off by NO DATA stays unknown", VinAutoRead.vinFrom(VIN_5_LINES.split('\r').take(3).joinToString("\r") + "\rNO DATA") == null)
    check("VIN: all 00 = not reported",
        VinAutoRead.vinFrom((1..5).joinToString("\r") { "49 02 0$it 00 00 00 00" }) == Session.VIN_NOT_REPORTED)
    check("VIN: CAN reply still read", ObdParser.parseVin("014\r0:490201314847\r1:434D3832363333\r2:41303034333532") == "1HGCM82633A004352")

    check("calibration ID: 4 lines", ObdParser.parseAscii(CALID_4_LINES, 0x04, isCan = false) == listOf("JMB*36761500"))
    val second = "49 04 05 41 42 43 44\r49 04 06 45 46 47 48\r49 04 07 00 00 00 00\r49 04 08 00 00 00 00"
    check("calibration ID: two in one module (8 lines) are two",
        ObdParser.parseAscii("$CALID_4_LINES\r$second", 0x04, isCan = false) == listOf("JMB*36761500", "ABCDEFGH"))
    val gearbox = "49 04 01 54 43 4D 31\r49 04 02 32 33 00 00\r49 04 03 00 00 00 00\r49 04 04 00 00 00 00"
    val mixed = CALID_4_LINES.split('\r').zip(gearbox.split('\r')).flatMap { listOf(it.first, it.second) }.joinToString("\r")
    check("calibration ID: two modules interleaved", ObdParser.parseAscii(mixed, 0x04, isCan = false) == listOf("JMB*36761500", "TCM123"))
    check("calibration ID, headers off: a module missing lines next to another: not guessed",
        ObdParser.parseAscii(CALID_4_LINES + "\r49 04 01 54 43 4D 31\r49 04 03 00 00 00 00", 0x04, isCan = false).isEmpty())
    val gearboxLost3 = gearbox.split('\r').filterIndexed { i, _ -> i != 2 }.joinToString("\r")
    check("calibration ID, headers off: one after the other, the first missing a line: not guessed",
        ObdParser.parseAscii("$gearboxLost3\r$CALID_4_LINES", 0x04, isCan = false).isEmpty())
    check("VIN, headers off: one after the other, the first missing its 4th line: not guessed",
        ObdParser.parseVin(VIN_5_LINES.split('\r').filterIndexed { i, _ -> i != 3 }.joinToString("\r") + "\r" + other) == null)
    fun isoOn(lines: String, address: String) = lines.split('\r').joinToString("\r") { line ->
        val b = listOf(0x48, 0x6B, address.toInt(16)) + lineBytes(line)
        (b + (b.sum() and 0xFF)).joinToString(" ") { "%02X".format(it) }
    }
    check("calibration ID, headers on: two modules interleaved, one per module",
        LegacyInfo.ascii(isoOn(CALID_4_LINES, "10").split('\r').zip(isoOn(gearbox, "18").split('\r')).flatMap { listOf(it.first, it.second) }
            .joinToString("\r"), 0x04, "3") == listOf("JMB*36761500", "TCM123"))
    check("calibration ID, headers on: the gearbox missing a line, the engine's whole one only",
        LegacyInfo.ascii(isoOn(gearboxLost3, "18") + "\r" + isoOn(CALID_4_LINES, "10"), 0x04, "3") == listOf("JMB*36761500"))
    check("calibration ID: lines out of order", ObdParser.parseAscii(CALID_4_LINES.split('\r').reversed().joinToString("\r"), 0x04, false) == listOf("JMB*36761500"))
    check("calibration ID: CAN, one", ObdParser.parseAscii("013\r0:49040144454D\r1:4F2D43414C2D30\r2:31323334353600", 0x04, true) == listOf("DEMO-CAL-0123456"))
    fun item(text: String) = text.padEnd(16, '\u0000').map { "%02X".format(it.code) }.joinToString("")
    val twoCan = "490402" + item("ABCDEFGH") + item("JKLM")
    check("calibration ID: CAN, two in one message are two", ObdParser.parseAscii(twoCan, 0x04, true) == listOf("ABCDEFGH", "JKLM"))
    check("calibration ID: CAN, two short ones split by the count", ObdParser.parseAscii("490402" + "31323334353637383930", 0x04, true) == listOf("12345", "67890"))
    check("calibration ID: CAN, a count that doesn't divide: standard 16-byte items",
        ObdParser.parseAscii("490402" + item("ABCDEFGH") + item("JKLM") + "00", 0x04, true) == listOf("ABCDEFGH", "JKLM"))
    check("calibration ID: CAN, a bare 4904 doesn't crash", ObdParser.parseAscii("4904", 0x04, true).isEmpty())
    check("ECU name: 5 lines", ObdParser.parseAscii("49 0A 01 45 43 4D 00\r49 0A 02 2D 45 6E 67\r49 0A 03 69 6E 65 00\r49 0A 04 00 00 00 00\r49 0A 05 00 00 00 00",
        0x0A, false) == listOf("ECM-Engine"))
}

// ---------------------------------------------------------------- the driving-alert code check

// ---------------------------------------------------------------- adapters that don't show check bytes

/**
 * An adapter that prints frames with headers on but no check byte: [on] holds its headers-on replies,
 * [off] its headers-off ones. Records every command sent.
 */
private class NoCheckByteAdapter(val on: Map<String, String>, val off: Map<String, String>) {
    val sent = mutableListOf<String>()
    private var headers = false
    fun send(cmd: String, @Suppress("UNUSED_PARAMETER") timeoutMs: Long): String {
        sent += cmd
        return when (cmd) {
            "ATH1" -> { headers = true; "OK" }
            "ATH0" -> { headers = false; "OK" }
            else -> (if (headers) on else off)[cmd] ?: "NO DATA"
        }
    }
}

private fun noCheckByteChecks() {
    val vinOff = VIN_5_LINES
    val vinOnBare = VIN_5_LINES.split('\r').joinToString("\r") { "48 6B 10 $it" } // no check byte
    val calOnBare = CALID_4_LINES.split('\r').joinToString("\r") { "48 6B 10 $it" }
    val pidsOnBare = "48 6B 10 41 00 BE 3E B8 11\r48 6B 18 41 00 98 18 00 01"
    val logs = mutableListOf<String>()

    check("no check bytes: the headers-on VIN alone can't be read (5 lines left out)",
        LegacyInfo.vin(vinOnBare, "3") == null && LegacyInfo.moduleLines(vinOnBare, "3").damaged == 5)
    check("no check bytes: decided from 0100 with headers on", !LegacyInfo.checkBytesUsable(pidsOnBare, "3"))
    check("check bytes shown: usable", LegacyInfo.checkBytesUsable(PIDS_ON.getValue("ISO 9141-2"), "3"))
    check("no answer to 0100: nothing against check bytes", LegacyInfo.checkBytesUsable("NO DATA", "3"))
    check("one damaged frame next to a whole one: still usable",
        LegacyInfo.checkBytesUsable("48 6B 10 41 00 BE 3E B8 11 C8\r48 6B 18 41 00 98 18 00 01 BD", "3"))

    run {
        val a = NoCheckByteAdapter(on = mapOf("0902" to vinOnBare), off = mapOf("0902" to vinOff))
        check("no check bytes, known from 0100: the VIN read once, headers off",
            LegacyInfo.readVin(false, "3", checkBytesUsable = false, timeoutMs = 8_000, send = a::send) { logs += it } == DATASHEET_VIN &&
                a.sent == listOf("0902"))
    }
    run {
        val a = NoCheckByteAdapter(on = mapOf("0902" to vinOnBare), off = mapOf("0902" to vinOff))
        logs.clear()
        val vin = LegacyInfo.readVin(false, "3", checkBytesUsable = true, timeoutMs = 8_000, send = a::send) { logs += it }
        check("no check bytes, not known: headers on, then once more headers off, headers put back off",
            vin == DATASHEET_VIN && a.sent == listOf("ATH1", "0902", "ATH0", "0902"))
        check("no check bytes, not known: the log says why", logs.any { "5 line(s)" in it } && logs.any { "headers off" in it })
    }
    run {
        val restarted = mutableListOf<String>()
        val a = NoCheckByteAdapter(on = mapOf("0902" to vinOnBare), off = mapOf("0902" to vinOff))
        LegacyInfo.readVin(false, "3", true, 8_000, { c, t -> a.send(c, t).also { restarted += it } }) {}
        check("asked twice: every reply passes through the caller's send (restart checks)", restarted.count { it.contains("49 02 01") } == 2)
    }
    run {
        val a = NoCheckByteAdapter(on = mapOf("0902" to vinOnBare), off = mapOf("0902" to "49 02 01 00 00 00 31\r49 02 02 44 34 47 50"))
        check("asked again headers off, only part of the VIN: stays unknown",
            LegacyInfo.readVin(false, "3", true, 8_000, a::send) {} == null)
    }
    run {
        val a = NoCheckByteAdapter(on = mapOf("0904" to calOnBare), off = mapOf("0904" to CALID_4_LINES))
        check("no check bytes, known: calibration ID headers off",
            LegacyInfo.readText(0x04, false, "3", false, 8_000, a::send) {} == listOf("JMB*36761500") && a.sent == listOf("0904"))
        val b = NoCheckByteAdapter(on = mapOf("0904" to calOnBare), off = mapOf("0904" to CALID_4_LINES))
        check("no check bytes, not known: calibration ID asked again headers off",
            LegacyInfo.readText(0x04, false, "3", true, 8_000, b::send) {} == listOf("JMB*36761500") && b.sent == listOf("ATH1", "0904", "ATH0", "0904"))
    }
    run {
        val withCheck = VIN_5_LINES.split('\r').joinToString("\r") { line ->
            val b = listOf(0x48, 0x6B, 0x10) + lineBytes(line)
            (b + (b.sum() and 0xFF)).joinToString(" ") { "%02X".format(it) }
        }
        val a = NoCheckByteAdapter(on = mapOf("0902" to withCheck), off = mapOf("0902" to vinOff))
        check("check bytes shown: the VIN read once, headers on",
            LegacyInfo.readVin(false, "3", true, 8_000, a::send) {} == DATASHEET_VIN && a.sent == listOf("ATH1", "0902", "ATH0"))
        val c = NoCheckByteAdapter(on = emptyMap(), off = mapOf("0902" to "014\r0:490201314847\r1:434D3832363333\r2:41303034333532"))
        check("CAN: asked as it is", LegacyInfo.readVin(true, "6", true, 8_000, c::send) {} == "1HGCM82633A004352" && c.sent == listOf("0902"))
    }
    run {
        val a = NoCheckByteAdapter(on = emptyMap(), off = emptyMap())
        var threw = false
        try {
            LegacyInfo.readVin(false, "3", true, 8_000, { c, t -> if (c == "0902") throw java.io.IOException("link lost") else a.send(c, t) }) {}
        } catch (e: java.io.IOException) { threw = true }
        check("a lost link while reading: passed on, headers put back off", threw && a.sent == listOf("ATH1", "ATH0"))
    }
    // codes: headers-on codes without check bytes aren't understood, so the controller reads them headers off
    val codesOnBare = CODES_ON.getValue("ISO 9141-2").split('\r').joinToString("\r") { it.dropLast(3) }
    check("no check bytes: tagged codes not understood (the plain reader takes over)",
        Diagnostics.dtcsFrom(codesOnBare, 0x43, Dtc.Kind.STORED, false, false, "3") == null)
    check("no check bytes: the plain reader gives the codes", ObdParser.parseDtcs(CODES_OFF, "43", isCan = false) == ENGINE_CODES + "P0700")

    // M1: a KWP car answering with the 3-byte ISO-style header
    for (protocol in listOf("4", "5")) {
        check("KWP car (protocol $protocol) with a 48 6B 10 header: the module is found",
            Diagnostics.modulesFrom("48 6B 10 41 00 BE 3E B8 11 C9", false, false, protocol) == listOf(Module("10", "Engine (ECM)", 17)))
        check("KWP car (protocol $protocol) with a 48 6B 10 header: a wrong sum is damaged",
            Diagnostics.modulesFrom("48 6B 10 41 00 BE 3E B8 11 C8", false, false, protocol).isEmpty())
    }
}

private fun codeCheckChecks() {
    val replies = mapOf("0101" to "41 01 85 07 E5 04", "03" to CODES_OFF, "07" to "47 01 71 00 00 00 00\r47 00 00 00 00 00 00")
    val cc = CodeCheck()
    var r: CodeCheck.Result? = null
    for (i in 0 until 3) r = cc.step({ cmd, _ -> replies.getValue(cmd) }, isCan = false, nowMs = 1_000L + i)
    check("code check on an older car: light, stored and pending codes",
        r != null && r.milOn == true && r.stored == ENGINE_CODES + "P0700" && r.pending == listOf("P0171"))
    check("MIL and count, two modules", CodeCheck.milFrom("41 01 85 07 E5 04\r41 01 01 00 00 00") == Pair(true, 6))
}

// ---------------------------------------------------------------- the demo car

private class Clock(var ms: Long = 1_000_000L)

private fun demo(bus: DemoLink.Bus, clock: Clock, waits: MutableList<Long> = mutableListOf()) =
    DemoLink(bus, { clock.ms }, { waits += it }) {}

/** What the app reads from a car, as ObdController reads it. */
private data class Reading(
    val supported: Set<Int>,
    val modules: List<String>,
    val stored: List<String>,
    val pending: List<String>,
    val taggedStored: List<Dtc>?,
    val taggedPending: List<Dtc>?,
    val mil: Pair<Boolean, Int>?,
    val vin: String?,
    val calibration: List<String>,
    val freeze: List<Pair<Int, Double?>>,
    val live: List<Pair<Int, Double?>>,
    val readiness: Pair<Boolean, List<Readiness.Monitor>>?,
)

private fun read(l: DemoLink): Reading {
    val sup = mutableSetOf<Int>()
    var base = 0x00
    while (base <= 0xC0) {
        if (base != 0 && base !in sup) break
        sup += ObdParser.supportedPids(l.send("01%02X".format(base)), base)
        base += 0x20
    }
    l.send("ATH1")
    val reply0100 = l.send("0100")
    // as ObdController.discoverModules: the same reply decides whether check bytes can be used
    val checkBytes = l.isCan || LegacyInfo.checkBytesUsable(reply0100, l.protocol)
    val modules = Diagnostics.modulesFrom(reply0100, l.isCan, l.is29bit, l.protocol).map { "${it.name}:${it.pidCount}" }
    val taggedStored = Diagnostics.dtcsFrom(l.send("03"), 0x43, Dtc.Kind.STORED, l.isCan, l.is29bit, l.protocol)
    val taggedPending = Diagnostics.dtcsFrom(l.send("07"), 0x47, Dtc.Kind.PENDING, l.isCan, l.is29bit, l.protocol)
    l.send("ATH0")
    val sup9 = l.engineOnly { ObdParser.supportedPids(l.send("0900"), 0x00, "49") }
    // the same functions ObdController calls
    val send = { cmd: String, timeout: Long -> l.send(cmd, timeout) }
    val vin = l.engineOnly {
        if (!VinAutoRead.shouldAskVin(sup9)) null
        else LegacyInfo.readVin(l.isCan, l.protocol, checkBytes, 8_000, send) {}
    }
    val cal = l.engineOnly { LegacyInfo.readText(0x04, l.isCan, l.protocol, checkBytes, 8_000, send) {} }
    val freezeSup = ObdParser.supportedPids(l.send("020000"), 0x00, "42")
    val freeze = Pids.LIVE.filter { it.pid in freezeSup }.map { p ->
        p.pid to ObdParser.freezeData(l.send("02%02X00".format(p.pid)), p.pid, p.bytes)?.let(p::valueOf)
    }
    val live = Pids.LIVE.filter { it.pid in sup }.map { p -> p.pid to ObdParser.mode01Data(l.send("01%02X".format(p.pid)), p.pid, p.bytes)?.let(p::valueOf) }
    return Reading(
        sup, modules,
        ObdParser.parseDtcs(l.send("03"), "43", l.isCan), ObdParser.parseDtcs(l.send("07"), "47", l.isCan),
        taggedStored, taggedPending, CodeCheck.milFrom(l.send("0101")), vin, cal, freeze, live, Readiness.read(l),
    )
}

private fun demoChecks() {
    val legacy = DemoLink.Bus.entries.filter { !it.isCan }
    check("the demo offers ISO 9141-2, J1850 VPW and KWP2000", legacy.map { it.number } == listOf("3", "2", "5"))
    check("J1850 check byte: the catalogue's test value (\"123456789\" → 4B)",
        ObdParser.j1850Crc("123456789".map { it.code }) == 0x4B && crcJ1850("123456789".map { it.code }) == 0x4B)

    val canClock = Clock()
    val can = demo(DemoLink.Bus.CAN, canClock)
    val canReading = read(can)
    check("CAN demo reads as before: codes", canReading.stored == listOf("P0301", "P0420") && canReading.pending == listOf("P0171"))
    check("CAN demo reads as before: VIN and calibration ID", canReading.vin == DemoLink.VIN && canReading.calibration == listOf("DEMO-CAL-0123456"))

    for (bus in legacy) {
        val clock = Clock()
        val waits = mutableListOf<Long>()
        val l = demo(bus, clock, waits)
        check("${bus.name}: protocol ${bus.number}, not CAN", l.protocol == bus.number && !l.isCan)
        check("${bus.name}: ATDPN / ATDP", l.send("ATDPN") == "A${bus.number}" && l.send("ATDP") == "AUTO, ${bus.description}")
        val first = l.send("0100")
        check("${bus.name}: wake-up line only where the bus needs one",
            first.startsWith("BUS INIT: ...OK") == (bus.wakeUpMs > 0) && !l.send("0100").contains("BUS INIT"))

        val r = read(l)
        check("${bus.name}: same supported PIDs as CAN", r.supported == canReading.supported)
        check("${bus.name}: same modules as CAN (engine and gearbox)", r.modules == canReading.modules)
        check("${bus.name}: same stored and pending codes, headers off", r.stored == canReading.stored && r.pending == canReading.pending)
        check("${bus.name}: same codes per module, headers on", r.taggedStored == canReading.taggedStored && r.taggedPending == canReading.taggedPending)
        check("${bus.name}: same check-engine light and count", r.mil == canReading.mil)
        check("${bus.name}: same VIN", r.vin == DemoLink.VIN)
        check("${bus.name}: same calibration ID", r.calibration == canReading.calibration)
        check("${bus.name}: same freeze frame", r.freeze == canReading.freeze && r.freeze.isNotEmpty())
        check("${bus.name}: same live values", r.live == canReading.live && r.live.size > 20)
        check("${bus.name}: same readiness", r.readiness == canReading.readiness && r.readiness != null)

        // what's different on an older car
        check("${bus.name}: no permanent codes (0A)", l.send("0A") == "NO DATA")
        check("${bus.name}: no ECU name (090A)", l.send("090A") == "NO DATA")
        check("${bus.name}: no CAN Mode 06 or maker data", l.send("06A2") == "NO DATA" && l.send("2101") == "NO DATA")
        check("${bus.name}: VIN in 5 numbered lines of 4 bytes", l.send("0902").split('\r').let { lines ->
            lines.size == 5 && lines.mapIndexed { i, s -> s.replace(" ", "").startsWith("49020${i + 1}") && s.replace(" ", "").length == 14 }.all { it } })
        check("${bus.name}: VIN line count (0901) 5", l.send("0901").replace(" ", "") == "490105")
        check("${bus.name}: codes as frames of 3, no count byte, zeros from the gearbox",
            l.send("03").replace(" ", "").split('\r') == listOf("43030104200000", "43000000000000"))
        check("${bus.name}: no frame longer than 7 data bytes", listOf("0100", "0101", "03", "07", "0902", "0904", "0900", "01A6", "020200")
            .all { cmd -> l.send(cmd).split('\r').all { it.replace(" ", "").length <= 14 } })

        // headers on: the frames carry valid check bytes
        l.send("ATH1")
        val framed = l.send("03").split('\r') + l.send("0100").split('\r') + l.send("0902").split('\r')
        val checksOk = framed.all { line ->
            val b = lineBytes(line)
            val body = b.dropLast(1)
            val expected = if (bus == DemoLink.Bus.J1850_VPW) crcJ1850(body) else body.sum() and 0xFF
            b.last() == expected
        }
        check("${bus.name}: headers on, every frame's check byte is right", checksOk)
        val headerOk = framed.all { line ->
            val b = lineBytes(line)
            if (bus == DemoLink.Bus.KWP_FAST) b[0] == 0x80 + (b.size - 4) && b[1] == 0xF1 else b[0] == 0x48 && b[1] == 0x6B
        }
        check("${bus.name}: headers on, headers as the protocol has them", headerOk)
        l.send("ATS1")
        check("${bus.name}: spaces on still read", Diagnostics.modulesFrom(l.send("0100"), false, false).size == 2)
        l.send("ATH0"); l.send("ATS0")

        // the alert script: P0302 is pending 90 s in, the same as on CAN
        clock.ms += 91_000
        canClock.ms = clock.ms
        check("${bus.name}: new pending code after 90 s like CAN",
            ObdParser.parseDtcs(l.send("07"), "47", false) == ObdParser.parseDtcs(can.send("07"), "47", true) &&
                "P0302" in ObdParser.parseDtcs(l.send("07"), "47", false))
        canClock.ms = 1_000_000L
        check("${bus.name}: replies take longer than CAN's", waits.isNotEmpty() && waits.max() >= bus.replyMs + bus.extraLineMs * 4)

        // clearing
        check("${bus.name}: clearing answers 44", l.send("04").replace(" ", "") == "44")
        check("${bus.name}: after clearing, a zero frame = no stored codes", ObdParser.parseDtcs(l.send("03"), "43", false).isEmpty())
        l.send("ATZ")
        check("${bus.name}: after a reset the bus wakes up again", l.send("0100").contains("BUS INIT") == (bus.wakeUpMs > 0))
    }

    // the timing the demo claims
    val isoWaits = mutableListOf<Long>()
    val iso = demo(DemoLink.Bus.ISO_9141, Clock(), isoWaits)
    iso.send("0100")
    check("ISO 9141-2: the first request waits for the 5-baud wake-up", isoWaits.sum() >= DemoLink.Bus.ISO_9141.wakeUpMs)
    isoWaits.clear(); iso.send("0902")
    val canWaits = mutableListOf<Long>()
    demo(DemoLink.Bus.CAN, Clock(), canWaits).send("0902")
    check("ISO 9141-2: the VIN takes longer than on CAN", isoWaits.sum() > canWaits.sum())
}
