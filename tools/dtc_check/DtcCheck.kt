// Checks for fault-code descriptions (app/src/main/java/com/obdreader/app/DtcDescriptions.kt).
// The project has no unit-test setup yet; run with tools/dtc_check/run.sh.
// Once JUnit is approved this moves to app/src/test.

import com.obdreader.app.DtcDescriptions
import com.obdreader.app.ObdParser
import java.util.Locale

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

private const val TOYOTA_VIN = "JTDBR32E720123456"
private const val HONDA_VIN = "1HGCM82633A004352"
private const val UNKNOWN_MAKE_VIN = "WVWZZZ1JZXW000001"

fun main() {
    // Before anything touches the table: a phone set to Persian prints ۰–۹ for %d
    Locale.setDefault(Locale.forLanguageTag("fa"))
    val d = DtcDescriptions
    check("Persian phone: generated codes still found", d.describe("P0310") == "Cylinder 10 misfire detected")
    check("Persian phone: every key is plain ASCII", d.GENERIC.keys.all { k -> k.all { it.code < 128 } })
    check("Persian phone: adapter bytes decode to an ASCII code", ObdParser.decodeDtc(0x03, 0x01) == "P0301")
    Locale.setDefault(Locale.forLanguageTag("ar-EG"))
    check("Arabic phone: adapter bytes decode to an ASCII code", ObdParser.decodeDtc(0x43, 0x00) == "C0300")
    Locale.setDefault(Locale.US)
    val valid = Regex("P[0-3][0-9A-F]{3}|[BCU][0-3][0-9A-F]{3}")

    // generated families read as decimal, like the codes themselves
    check("misfire cylinder 10 is P0310", d.describe("P0310") == "Cylinder 10 misfire detected")
    check("misfire cylinder 12 is P0312", d.describe("P0312") == "Cylinder 12 misfire detected")
    check("no hex-numbered misfire code", !d.GENERIC.containsKey("P030A"))
    check("coil J is P0360", d.describe("P0360") == "Ignition coil J primary/secondary circuit")
    check("injector 12 is P0212", d.describe("P0212") == "Cylinder 12 injector circuit")
    check("injector 8 contribution is P0284", d.describe("P0284") == "Cylinder 8 contribution/balance")
    check("O2 bank 2 sensor 1 heater is P0155", d.describe("P0155") == "O2 sensor heater circuit (bank 2 sensor 1)")
    check("O2 bank 1 sensor 2 low is P0137", d.describe("P0137") == "O2 sensor low voltage (bank 1 sensor 2)")
    check("O2 bank 2 sensor 3 no activity is P0166", d.describe("P0166") == "O2 sensor no activity detected (bank 2 sensor 3)")
    check("coolant sensor high is P0118", d.describe("P0118") == "Coolant temperature sensor circuit high")
    check("cam sensor bank 2 intermittent is P0349", d.describe("P0349") == "Camshaft position sensor A (bank 2) circuit intermittent")
    // two families whose fifth code means something else
    check("P0524 is low oil pressure, not a sensor code", d.describe("P0524") == "Engine oil pressure too low")
    check("P0534 is refrigerant loss, not a sensor code", d.describe("P0534") == "A/C refrigerant charge loss")
    check("listed entry wins over a generated one", d.describe("P0339") == "Crankshaft position sensor A circuit intermittent")

    // the table itself
    check("table is much bigger than before (was 79)", d.GENERIC.size >= 300)
    check("listed codes replace generated ones only where meant to (P0339, P0524, P0534)",
        DtcDescriptions.overriddenFamilyCodes() == setOf("P0339", "P0524", "P0534"))
    check("every generic key is a valid generic code", d.GENERIC.keys.all { valid.matches(it) && !d.info(it).manufacturerSpecific })
    check("no empty descriptions", d.GENERIC.values.all { it.isNotBlank() } && d.manufacturerTables.values.all { t -> t.values.all { it.isNotBlank() } })
    check("every manufacturer key is a manufacturer-specific code",
        d.manufacturerTables.values.all { t -> t.keys.all { valid.matches(it) && d.info(it).manufacturerSpecific } })
    println("      (${d.GENERIC.size} generic codes, ${d.manufacturerTables.values.sumOf { it.size }} manufacturer-specific)")

    // input handling
    check("lower case and spaces are fine", d.describe(" p0420 ") == "Catalyst efficiency below threshold (bank 1)")
    check("info gives the normalised code", d.info(" p0420 ").code == "P0420" && d.info("P0420").known)
    check("empty input", d.describe("") == "Not a valid fault code")
    check("too short", d.describe("P042") == "Not a valid fault code")
    check("bad letter", d.describe("X0420") == "Not a valid fault code")
    check("bad second digit", d.describe("P4420") == "Not a valid fault code")
    check("filler code U3FFF is not described as a real fault", d.describe("U3FFF") == "Reserved code (not defined by the standard)")
    check("unicode digits are refused", d.describe("P０420") == "Not a valid fault code")

    // fallbacks: say the system, and that the code isn't in the list
    check("unknown generic P code names its system", d.describe("P0098") == "Fuel and air system fault (this code isn't in the app's list)")
    check("unknown misfire-range code", d.describe("P0399") == "Ignition or misfire fault (this code isn't in the app's list)")
    check("unknown hybrid code", d.describe("P0A80") == "Hybrid system fault (this code isn't in the app's list)")
    check("unknown network code", d.describe("U0199") == "Network fault (this code isn't in the app's list)")
    check("unknown body code", d.describe("B0001") == "Body fault (this code isn't in the app's list)")
    check("fallback is marked unknown", !d.info("P0399").known)
    check("unknown chassis code", d.describe("C0123") == "Chassis fault (this code isn't in the app's list)")
    check("P2A01 is an O2 sensor code, not hybrid", d.describe("P2A01") == "Fuel and air system fault (this code isn't in the app's list)")
    check("P0Bxx is hybrid", d.describe("P0B00").startsWith("Hybrid system"))
    check("P28xx is transmission", d.describe("P2800") == "Transmission fault (this code isn't in the app's list)")
    check("P25xx is auxiliary inputs", d.describe("P2500") == "Auxiliary inputs fault (this code isn't in the app's list)")
    check("P34xx is cylinder deactivation", d.describe("P3400") == "Cylinder deactivation fault (this code isn't in the app's list)")
    check("P3399 is the maker's, P3400 is not", d.info("P3399").manufacturerSpecific && !d.info("P3400").manufacturerSpecific)
    for (r in listOf("P3500", "P3999", "P3A00", "P3FFF", "B3000", "C3FFF", "U3000")) {
        check("$r is reserved", d.describe(r) == "Reserved code (not defined by the standard)" && !d.info(r).manufacturerSpecific)
    }

    // manufacturer-specific codes
    check("P1xxx without a VIN: depends on the make",
        d.describe("P1349") == "Code set by the car maker for the engine or transmission; its meaning depends on the make")
    check("P1349 on a Toyota", d.describe("P1349", TOYOTA_VIN) == "Variable valve timing (VVT) system (bank 1)" && d.info("P1349", TOYOTA_VIN).make == "Toyota/Lexus")
    check("the same code on a Honda isn't given Toyota's meaning",
        d.describe("P1349", HONDA_VIN) == "Honda/Acura code for the engine or transmission (this code isn't in the app's list)")
    check("P1456 on a Honda", d.describe("P1456", HONDA_VIN) == "EVAP leak (fuel tank side)")
    check("a make the app doesn't know", !d.info("P1456", UNKNOWN_MAKE_VIN).known && d.info("P1456", UNKNOWN_MAKE_VIN).make == null)
    check("a VIN that isn't 17 characters is ignored", d.info("P1349", "JTD").make == null)
    check("the placeholder VIN is ignored", d.info("P1349", "—").make == null)
    check("lower-case VIN works", d.describe("P1349", TOYOTA_VIN.lowercase()) == "Variable valve timing (VVT) system (bank 1)")
    check("P30xx is the maker's, P34xx is generic", d.info("P3000").manufacturerSpecific && !d.info("P3400").manufacturerSpecific)
    check("a maker's body code says body", d.describe("B1000") == "Code set by the car maker for the body; its meaning depends on the make")
    check("U1xxx and B2xxx are the maker's", d.info("U1000").manufacturerSpecific && d.info("B2000").manufacturerSpecific)
    check("a generic code is described the same with any VIN", d.describe("P0420", HONDA_VIN) == d.describe("P0420"))
    check("Ford P1131 says lean", d.describe("P1131", "1FAFP34P63W123456") == "Upstream O2 sensor not switching, reads lean (bank 1)")
    run {
        val all = DtcDescriptions.Make.entries.flatMap { m -> m.wmi.map { it to m } }
        check("every VIN prefix is 3 characters", all.all { it.first.length == 3 })
        check("no VIN prefix belongs to two makes", all.map { it.first }.toSet().size == all.size)
    }
    check("Canadian Chevrolet (2CN) is GM, not Chrysler", DtcDescriptions.Make.fromVin("2CNDL73F956000001") == DtcDescriptions.Make.GM)
    check("Mexican Honda (3CZ) is Honda, not Chrysler", DtcDescriptions.Make.fromVin("3CZRU6H50GM700001") == DtcDescriptions.Make.HONDA)
    check("Chrysler's P1281 isn't shown on a Mexican Honda", d.describe("P1281", "3CZRU6H50GM700001") != "Engine is cold too long")
    check("Hino truck (JHF) isn't taken for a Honda", DtcDescriptions.Make.fromVin("JHFAF04H808000001") == null)
    check("Chevrolet Tahoe (1GN) is GM", DtcDescriptions.Make.fromVin("1GNSKBKC5FR000001") == DtcDescriptions.Make.GM)
    check("older Chrysler (1B3) is detected", DtcDescriptions.Make.fromVin("1B3ES56C35D000001") == DtcDescriptions.Make.CHRYSLER)
    check("make from VIN", DtcDescriptions.Make.fromVin(HONDA_VIN) == DtcDescriptions.Make.HONDA &&
        DtcDescriptions.Make.fromVin(TOYOTA_VIN) == DtcDescriptions.Make.TOYOTA && DtcDescriptions.Make.fromVin(null) == null)

    // codes from every computer (UDS service 19)
    allComputersChecks(::check)

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
