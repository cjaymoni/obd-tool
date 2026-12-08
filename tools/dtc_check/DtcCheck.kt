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
private const val UNKNOWN_MAKE_VIN = "TMBZZZ1Z0F0000001" // Skoda: a European-only make, no table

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
    check("P1349 on a Toyota", d.describe("P1349", TOYOTA_VIN) == "Variable valve timing (VVT-i) system fault" && d.info("P1349", TOYOTA_VIN).make == "Toyota/Lexus")
    check("the same code on a Honda isn't given Toyota's meaning",
        d.describe("P1349", HONDA_VIN) == "Honda/Acura code for the engine or transmission (this code isn't in the app's list)")
    check("P1456 on a Honda", d.describe("P1456", HONDA_VIN) == "EVAP leak (fuel tank side)")
    check("a make the app doesn't know", !d.info("P1456", UNKNOWN_MAKE_VIN).known && d.info("P1456", UNKNOWN_MAKE_VIN).make == null)
    check("a VIN that isn't 17 characters is ignored", d.info("P1349", "JTD").make == null)
    check("the placeholder VIN is ignored", d.info("P1349", "—").make == null)
    check("lower-case VIN works", d.describe("P1349", TOYOTA_VIN.lowercase()) == "Variable valve timing (VVT-i) system fault")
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
    check("Chrysler's P1607 isn't shown on a Mexican Honda", d.info("P1607", "3CZRU6H50GM700001").let { !it.known && it.make == "Honda/Acura" })
    check("Hino truck (JHF) isn't taken for a Honda", DtcDescriptions.Make.fromVin("JHFAF04H808000001") == null)
    check("Chevrolet Tahoe (1GN) is GM", DtcDescriptions.Make.fromVin("1GNSKBKC5FR000001") == DtcDescriptions.Make.GM)
    check("older Chrysler (1B3) is detected", DtcDescriptions.Make.fromVin("1B3ES56C35D000001") == DtcDescriptions.Make.CHRYSLER)
    check("make from VIN", DtcDescriptions.Make.fromVin(HONDA_VIN) == DtcDescriptions.Make.HONDA &&
        DtcDescriptions.Make.fromVin(TOYOTA_VIN) == DtcDescriptions.Make.TOYOTA && DtcDescriptions.Make.fromVin(null) == null)
    makerSources(d)
    eachMakeLooksUp(d)
    europeanAndRemoved(d)

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}

/** Hosts a maker source may come from: NHTSA's bulletin files, Ford's and GM's own public documents. */
private val SOURCE_HOSTS = listOf("https://static.nhtsa.gov/", "https://www.fordservicecontent.com/",
    "https://www.fordtechservice.dealerconnection.com/", "https://gsi.ext.gm.com/")

/** Every maker entry carries a usable source, and info() passes it on. */
private fun makerSources(d: DtcDescriptions) {
    val entries = d.manufacturerEntries.flatMap { (make, t) -> t.map { (code, e) -> Triple(make, code, e) } }
    val missing = entries.filter { (_, _, e) ->
        e.source.title.isBlank() || e.source.documentId.isBlank() || e.source.read.isBlank() || e.source.url.isBlank()
    }
    check("every maker entry has a source (title, document id, URL, date read)", missing.isEmpty())
    if (missing.isNotEmpty()) println("      missing: ${missing.joinToString { "${it.first} ${it.second}" }}")
    val offSite = entries.filter { (_, _, e) -> SOURCE_HOSTS.none { e.source.url.startsWith(it) } }
    check("every maker source is a maker or NHTSA document, not a lookup site", offSite.isEmpty())
    if (offSite.isNotEmpty()) println("      off-site: ${offSite.joinToString { "${it.first} ${it.second} ${it.third.source.url}" }}")
    check("every date read is an ISO date", entries.all { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it.third.source.read) })
    check("maker descriptions are one short line", entries.all { it.third.text.length <= 100 && '\n' !in it.third.text })
    check("info() gives the source of a maker code", entries.all { (make, code, e) ->
        d.info(code, VIN_OF.getValue(make)).source == e.source
    })
    check("generic codes and fallbacks have no source",
        d.info("P0420", TOYOTA_VIN).source == null && d.info("P1999", TOYOTA_VIN).source == null && d.info("P1349").source == null)
    val perMake = d.manufacturerTables.mapValues { it.value.size }
    println("      (maker codes per make: $perMake)")
}

/** A VIN for each make with a table, for looking its codes up. */
private val VIN_OF = mapOf(
    DtcDescriptions.Make.TOYOTA to TOYOTA_VIN,
    DtcDescriptions.Make.HONDA to HONDA_VIN,
    DtcDescriptions.Make.FORD to "1FAFP34P63W123456",
    DtcDescriptions.Make.GM to "1G1ZD5ST0JF000001",
    DtcDescriptions.Make.CHRYSLER to "1C4RJFAG0FC000001",
    DtcDescriptions.Make.HYUNDAI_KIA to "KMHDH4AE0FU000001",
    DtcDescriptions.Make.VOLKSWAGEN to "3VWD17AJ0FM000001",
    DtcDescriptions.Make.AUDI to "WAUFFAFL0CN000001",
)

private fun eachMakeLooksUp(d: DtcDescriptions) {
    check("every make with a table has a test VIN", d.manufacturerEntries.keys.all { VIN_OF[it] != null })
    check("test VINs give their own make", VIN_OF.all { (make, vin) -> DtcDescriptions.Make.fromVin(vin) == make })
    val lookups = listOf(
        Triple(DtcDescriptions.Make.TOYOTA, "P1604", "Engine hard to start (startability fault)"),
        Triple(DtcDescriptions.Make.HONDA, "P1457", "EVAP leak (canister side)"),
        Triple(DtcDescriptions.Make.FORD, "P1450", "Unable to bleed up fuel tank vacuum (too much vacuum in the EVAP system)"),
        Triple(DtcDescriptions.Make.GM, "P1101", "Intake air flow system performance"),
        Triple(DtcDescriptions.Make.CHRYSLER, "P1607", "Engine computer internal shutdown timer check failed"),
        Triple(DtcDescriptions.Make.HYUNDAI_KIA, "P1326", "Knock sensor detection system (KSDS): possible engine bearing wear, limp-home mode"),
        Triple(DtcDescriptions.Make.VOLKSWAGEN, "P1250", "Fuel level too low (clears after refuelling and a drive of about 10 miles)"),
        Triple(DtcDescriptions.Make.AUDI, "P310B", "Low-pressure fuel system: fuel pressure out of range"),
    )
    for ((make, code, text) in lookups) {
        val i = d.info(code, VIN_OF.getValue(make))
        check("$code on ${make.label}", i.description == text && i.known && i.manufacturerSpecific && i.make == make.label)
    }
    // one code, three meanings: each make keeps its own
    check("P1381 means different things on a Ford, a Honda and a GM car", setOf(
        d.describe("P1381", VIN_OF.getValue(DtcDescriptions.Make.FORD)),
        d.describe("P1381", HONDA_VIN),
        d.describe("P1381", VIN_OF.getValue(DtcDescriptions.Make.GM))).size == 3)
    check("a code from one make's table isn't used for another make",
        !d.info("P1250", VIN_OF.getValue(DtcDescriptions.Make.AUDI)).known && !d.info("P310B", VIN_OF.getValue(DtcDescriptions.Make.VOLKSWAGEN)).known)
}

private fun europeanAndRemoved(d: DtcDescriptions) {
    // GM's codes must never be applied to Opel/Vauxhall
    for ((name, vin) in listOf("Opel (W0L)" to "W0L0AHL3555000001", "Vauxhall (W0V)" to "W0VBD8EH0LG000001",
            "Opel under Stellantis (VXK)" to "VXKUHZKXZL4000001")) {
        val i = d.info("P1101", vin)
        check("GM's P1101 isn't given to an $name", i.make == null && !i.known && DtcDescriptions.Make.fromVin(vin) == null)
    }
    // European-only makes keep the fallback
    for ((name, vin) in listOf("Skoda" to "TMBZZZ1Z0F0000001", "Seat" to "VSSZZZ5FZJR000001",
            "Peugeot" to "VF3LCYHZPHS000001", "Citroën" to "VF7SAHMZ6KW000001", "Renault" to "VF1RFB00X56000001")) {
        check("$name falls back", d.describe("P1250", vin) ==
            "Code set by the car maker for the engine or transmission; its meaning depends on the make")
    }
    // old entries no maker document confirmed were removed: they now fall back for their make
    for ((code, vin) in listOf("P1656" to TOYOTA_VIN, "P1009" to HONDA_VIN, "P1259" to HONDA_VIN, "P1399" to HONDA_VIN,
            "P1130" to VIN_OF.getValue(DtcDescriptions.Make.FORD), "P1150" to VIN_OF.getValue(DtcDescriptions.Make.FORD),
            "P1281" to VIN_OF.getValue(DtcDescriptions.Make.CHRYSLER), "P1684" to VIN_OF.getValue(DtcDescriptions.Make.CHRYSLER))) {
        check("unconfirmed $code was removed", !d.info(code, vin).known && d.info(code, vin).make != null)
    }
}
