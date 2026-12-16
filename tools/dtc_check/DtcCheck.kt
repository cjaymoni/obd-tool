// Checks for fault-code descriptions (app/src/main/java/com/obdreader/app/DtcDescriptions.kt).
// The project has no unit-test setup yet; run with tools/dtc_check/run.sh.
// Once JUnit is approved this moves to app/src/test.

import com.obdreader.app.Dtc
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
    // tyre codes (Dtc.System.TYRES): described, generic, and every described tyre code is one the system takes
    check("tyre codes described", d.describe("C0077") == "Low tyre pressure" &&
        d.describe("U0127") == "Lost communication with tyre pressure monitor module" &&
        d.describe("C0750") == "Tyre pressure sensor fault (left front on GM cars)")
    check("tyre codes are generic, not a maker's", listOf("C0077", "C0083", "C0750", "C0775", "U0127", "U0430").all {
        d.info(it).known && !d.info(it).manufacturerSpecific
    })
    check("every described tyre code goes under tyres", d.GENERIC.filter { it.value.contains("tyre", ignoreCase = true) }.keys.all(Dtc.System::isTyreCode))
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
    check("Ford P1131 says lean (a 2004 Ford)", d.describe("P1131", "1FAFP34P64W123456") == "Upstream O2 sensor not switching, reads lean (bank 1)")
    run {
        val all = DtcDescriptions.Make.entries.flatMap { m -> m.wmi.map { it to m } }
        check("every VIN prefix is 3 characters", all.all { it.first.length == 3 })
        check("no VIN prefix belongs to two makes", all.map { it.first }.toSet().size == all.size)
    }
    check("Canadian Chevrolet (2CN) is GM, not Chrysler", DtcDescriptions.Make.fromVin("2CNDL73F956000001") == DtcDescriptions.Make.GM)
    check("Mexican Honda (3CZ) is Honda, not Chrysler", DtcDescriptions.Make.fromVin("3CZRU6H50GM700001") == DtcDescriptions.Make.HONDA)
    check("Chrysler's P1607 isn't shown on a Mexican Honda", d.info("P1607", "3CZRU6H50GM700001").let {
        !it.isCited() && it.make == "Honda/Acura" &&
            it.description != d.manufacturerTables.getValue(DtcDescriptions.Make.CHRYSLER).getValue("P1607") })
    check("Hino truck (JHF) isn't taken for a Honda", DtcDescriptions.Make.fromVin("JHFAF04H808000001") == null)
    check("Chevrolet Tahoe (1GN) is GM", DtcDescriptions.Make.fromVin("1GNSKBKC5FR000001") == DtcDescriptions.Make.GM)
    check("older Chrysler (1B3) is detected", DtcDescriptions.Make.fromVin("1B3ES56C35D000001") == DtcDescriptions.Make.CHRYSLER)
    check("make from VIN", DtcDescriptions.Make.fromVin(HONDA_VIN) == DtcDescriptions.Make.HONDA &&
        DtcDescriptions.Make.fromVin(TOYOTA_VIN) == DtcDescriptions.Make.TOYOTA && DtcDescriptions.Make.fromVin(null) == null)
    makerSources(d)
    eachMakeLooksUp(d)
    europeanAndRemoved(d)
    modelYears(d)
    summaryYears(d)
    ownWording(d)

    // the maker code lists (second tier)
    makerListChecks(::check)

    // codes from every computer (UDS service 19)
    allComputersChecks(::check)

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}

/** A description from a cited maker document (not a fallback, not a list row). */
internal fun DtcDescriptions.Info.isCited() = known && manufacturerSpecific && !fromList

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
    check("no code is listed twice for one make", d.duplicateMakerCodes.isEmpty())
    if (d.duplicateMakerCodes.isNotEmpty()) println("      twice: ${d.duplicateMakerCodes}")
    check("info() gives the source of a maker code", entries.all { (make, code, e) ->
        d.info(code, vinFor(make, e)).source == e.source
    })
    check("a source's link is the document unless it's NHTSA's zipped data file",
        entries.all { (_, _, e) -> e.source.linkIsDocument == !e.source.url.endsWith(".zip") })
    check("a zipped data file is never marked as the document", entries.any { !it.third.source.linkIsDocument })
    val unnumbered = entries.map { it.third.source }.filter { it.title.endsWith("(unnumbered)") }
    check("unnumbered bulletins say so, and are found by their NHTSA ID",
        unnumbered.size == 3 && unnumbered.all { it.documentId.startsWith("NHTSA ") && "unnumbered," !in it.title })
    check("a plain DtcSource still links its document (additive field)", DtcDescriptions.DtcSource("t", "i", "u", "2026-01-01").linkIsDocument)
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
    DtcDescriptions.Make.CHRYSLER to "1C4RJFAG0SC000001", // a 2025: every Chrysler entry applies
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
        Triple(DtcDescriptions.Make.FORD, "P1450", "Too much vacuum in the EVAP system (purge valve may be stuck open)"),
        Triple(DtcDescriptions.Make.GM, "P1101", "Measured intake air flow doesn't match what the engine expects"),
        Triple(DtcDescriptions.Make.CHRYSLER, "P1607", "Engine computer internal shutdown timer check failed"),
        Triple(DtcDescriptions.Make.HYUNDAI_KIA, "P1326", "Knock sensor detection system (KSDS): possible engine bearing wear, limp-home mode"),
        Triple(DtcDescriptions.Make.VOLKSWAGEN, "P1250", "Fuel tank nearly empty (clears after refuelling and a drive of at least 10 miles)"),
        Triple(DtcDescriptions.Make.AUDI, "P310B", "Low-pressure fuel system: fuel pressure out of range"),
    )
    for ((make, code, text) in lookups) {
        val i = d.info(code, vinFor(d, make, code))
        check("$code on ${make.label}", i.description == text && i.known && i.manufacturerSpecific && i.make == make.label)
    }
    // one code, three meanings: each make keeps its own
    val p1381 = listOf(
        d.info("P1381", vinFor(d, DtcDescriptions.Make.FORD, "P1381")),
        d.info("P1381", HONDA_VIN),
        d.info("P1381", vinFor(d, DtcDescriptions.Make.GM, "P1381")))
    check("P1381 means different things on a Ford, a Honda and a GM car", p1381.all { it.known } && p1381.map { it.description }.toSet().size == 3)
    check("a code from one make's table isn't used for another make",
        d.info("P1250", VIN_OF.getValue(DtcDescriptions.Make.AUDI)).let {
            !it.isCited() && it.description != d.manufacturerTables.getValue(DtcDescriptions.Make.VOLKSWAGEN).getValue("P1250") } &&
            d.info("P310B", VIN_OF.getValue(DtcDescriptions.Make.VOLKSWAGEN)).let {
                !it.isCited() && it.description != d.manufacturerTables.getValue(DtcDescriptions.Make.AUDI).getValue("P310B") })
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
            "P1281" to VIN_OF.getValue(DtcDescriptions.Make.CHRYSLER), "P1684" to VIN_OF.getValue(DtcDescriptions.Make.CHRYSLER),
            // diesel-only codes whose numbers meant other things on older Chryslers
            "P1288" to VIN_OF.getValue(DtcDescriptions.Make.CHRYSLER), "P1289" to VIN_OF.getValue(DtcDescriptions.Make.CHRYSLER),
            "P1296" to VIN_OF.getValue(DtcDescriptions.Make.CHRYSLER), "P1297" to VIN_OF.getValue(DtcDescriptions.Make.CHRYSLER))) {
        check("unconfirmed $code isn't in the cited table", !d.info(code, vin).isCited() && d.info(code, vin).make != null)
    }
}

/** Model years from the VIN, and the codes that only hold from a model year or only for some VIN prefixes. */
private fun modelYears(d: DtcDescriptions) {
    check("model year: 1996 (T, digit in 7th place)", d.modelYear("1J4FJ68S4TL000001") == 1996)
    check("model year: 2005 (5)", d.modelYear("1B3ES56C35D000001") == 2005)
    check("model year: 2015 (F, letter in 7th place)", d.modelYear("1C4RJFAG0FC000001") == 2015)
    check("model year: 2025 (S, letter in 7th place)", d.modelYear("1C4RJFAG0SC000001") == 2025)
    check("model year: unknown for a code that isn't a year (0, U, Z)",
        listOf("1C4RJFAG00C000001", "1C4RJFAG0UC000001", "1C4RJFAG0ZC000001").all { d.modelYear(it) == null })
    check("model year: unknown for a short VIN", d.modelYear("1C4RJ") == null)
    // a later-cycle year past next year can't be real: the car was built where position 7 isn't the cycle mark
    check("model year: letter in 7th place but 2037 is in the future, so 2007", d.modelYear("KL1TD5A687B000001", 2026) == 2007)
    check("model year: next year's models are already on sale (2027 in 2026)", d.modelYear("1C4RJFAG0VC000001", 2026) == 2027)
    check("model year: 2028 in 2026 is taken as 1998", d.modelYear("1C4RJFAG0WC000001", 2026) == 1998)

    val chrysler = d.manufacturerEntries.getValue(DtcDescriptions.Make.CHRYSLER)
    check("every Chrysler entry is limited to a model year (their numbers were reused)", chrysler.values.all { it.validFrom != null })
    val years = d.manufacturerEntries.flatMap { (make, t) ->
        t.mapNotNull { (code, e) -> if (e.validFrom == null && e.validUntil == null) null else "${make.name} $code" to (e.validFrom to e.validUntil) }
    }.toMap()
    check("every model-year limit matches the years its source covers (pinned)", years == MODEL_YEARS)
    (years.keys + MODEL_YEARS.keys).filter { years[it] != MODEL_YEARS[it] }
        .forEach { println("      $it: table ${years[it]}, pinned ${MODEL_YEARS[it]}") }
    for ((name, vin) in listOf("1996 Jeep (1J4)" to "1J4FJ68S4TL000001", "1990s Dodge (1B3)" to "1B3ES56C3VD000001",
            "Chrysler with no readable year" to "1C4RJFAG00C000001")) {
        val shown = chrysler.keys.filter { d.info(it, vin).isCited() }
        check("$name: no Chrysler entry from a modern bulletin applies", shown.isEmpty())
        if (shown.isNotEmpty()) println("      shown: $shown")
        check("$name: still named Chrysler/Dodge/Jeep/Ram", d.info("P1607", vin).make == "Chrysler/Dodge/Jeep/Ram")
    }
    check("P1626 (2024 on) not on a 2019 Jeep, shown on a 2025",
        !d.info("P1626", "1C4RJFAG0KC000001").isCited() && d.info("P1626", "1C4RJFAG0SC000001").isCited())
    check("P1607 (2008 on) on a 2015 Jeep", d.info("P1607", "1C4RJFAG0FC000001").known)

    // European Fords keep their name but not Ford's North American codes
    val europeanFord = "WF0XXXGCDX8000001"
    check("WF0 Ford is still named Ford", DtcDescriptions.Make.fromVin(europeanFord) == DtcDescriptions.Make.FORD &&
        d.info("P1000", europeanFord).make == "Ford/Lincoln")
    check("WF0 Ford gets no Ford table entry", d.manufacturerTables.getValue(DtcDescriptions.Make.FORD).keys.none { d.info(it, europeanFord).known })
    check("a US Ford still gets P1000", d.info("P1000", VIN_OF.getValue(DtcDescriptions.Make.FORD)).known)

    // Korean-built Chevrolets: GM's table only from 2012
    val gm = d.manufacturerTables.getValue(DtcDescriptions.Make.GM).keys
    val daewooEra = "KL1TD56698B000001" // 2008
    val newKorean = "KL1JC5SB0FB000001" // 2015
    check("Daewoo-era Chevrolet (KL1, 2008) gets no GM table entry", gm.none { d.info(it, daewooEra).known } &&
        d.info("P1101", daewooEra).make == DtcDescriptions.Make.GM.label)
    check("2015 Korean-built Chevrolet (KL1) gets GM's 2012 entries", d.info("P1101", newKorean).known && d.info("P1174", newKorean).known)
    check("KL1 with no readable year falls back", !d.info("P1101", "KL1JC5SB00B000001").known)
    check("Korean-built 2007 Chevrolet with a letter in 7th place (not read as 2037) gets no GM entry",
        !d.info("P1101", "KL1TD5A687B000001").known)

    // a car the table is off for, or a code held only for other years, is "not in the list for this car"
    val forThisCar = "(this code isn't in the app's list for this car)"
    check("WF0 Ford fallback says 'for this car'", d.describe("P1000", europeanFord) == "Ford/Lincoln code for the engine or transmission $forThisCar")
    check("WF0 Ford, code in no table: still 'for this car'", d.describe("P1999", europeanFord).endsWith(forThisCar))
    check("2008 KL1 fallback says 'for this car'", d.describe("P1101", daewooEra).endsWith(forThisCar))
    check("Chrysler code held from a later year says 'for this car'", d.describe("P1626", "1C4RJFAG0KC000001").endsWith(forThisCar))
    check("a code in no table on a covered car keeps the plain fallback",
        d.describe("P1999", VIN_OF.getValue(DtcDescriptions.Make.FORD)) == "Ford/Lincoln code for the engine or transmission (this code isn't in the app's list)")
}

/**
 * The first model year each year-limited entry holds from: the earliest model year in the cited bulletin.
 * Pinned here so a table edit can't move one by accident; change both together, from the bulletin.
 */
private val FIRST_MODEL_YEAR: Map<String, Int> = mapOf(
    "CHRYSLER P1004" to 2013, // 18-103-16
    "CHRYSLER P1066" to 2016, "CHRYSLER P1068" to 2016, "CHRYSLER P106A" to 2016, "CHRYSLER P106C" to 2016,
    "CHRYSLER P1185" to 2016, // 18-009-16
    "CHRYSLER P1128" to 2014, // 18-009-15
    "CHRYSLER P1129" to 2023, // 18-039-24
    "CHRYSLER P1206" to 2020, "CHRYSLER P1404" to 2017, "CHRYSLER P1451" to 2010,
    "CHRYSLER P1477" to 2015, "CHRYSLER P1507" to 2019, "CHRYSLER P1524" to 2017, "CHRYSLER P1607" to 2008,
    "CHRYSLER P1614" to 2019, "CHRYSLER P1625" to 2019, "CHRYSLER P1626" to 2024, "CHRYSLER P1720" to 2015,
    "CHRYSLER P1775" to 2013, "CHRYSLER P1776" to 2003, "CHRYSLER P1217" to 2015, "CHRYSLER P121B" to 2015,
    "CHRYSLER P1239" to 2014, "CHRYSLER P1621" to 2013, "CHRYSLER P1622" to 2013, "CHRYSLER P113C" to 2010,
    "CHRYSLER P113D" to 2014, "CHRYSLER P1115" to 2015, "CHRYSLER P152F" to 2021, // 1804222REVC
    "CHRYSLER P141B" to 2019, "CHRYSLER P141C" to 2019,
)

/** "MAKE CODE" → (first, last) model year for each of [codes]. */
private fun years(make: String, first: Int?, last: Int?, vararg codes: String) = codes.map { "$make $it" to (first to last) }

/**
 * Every year-limited entry's model years (first, last; null = open), pinned like [FIRST_MODEL_YEAR]: the
 * Chrysler bulletins' first years, and the years each summary document or bulletin covers.
 */
private val MODEL_YEARS: Map<String, Pair<Int?, Int?>> = FIRST_MODEL_YEAR.mapValues { it.value to null } + listOf(
    // Ford OBDSM404 codes the 2020–2023 summary gives the same meaning: bridged, 2004–2023
    years("FORD", 2004, 2023, "P1450", "P1289", "P1290", "P1299", "P1233", "P1235", "P1237"),
    // the rest of Ford OBDSM404: 2004 model year only
    years("FORD", 2004, 2004, "P1131", "P1132", "P1151", "P1152", "P1451", "P1400", "P1401", "P1405", "P1406",
        "P1409", "P1309", "P1380", "P1381", "P1383", "P1385", "P1386", "P1388", "P1351", "P1633", "P1639"),
    // Ford 2020–2023 summary
    years("FORD", 2020, 2023, "P1336", "P1090", "P100F", "P1012", "P1013", "P1015", "P144A", "P144C", "P139A", "P130D", "P1674"),
    // GM 2004file4: 2004 V6s only
    years("GM", 2004, 2004, "P1125", "P1134", "P1153", "P1154", "P1258", "P1380", "P1381", "P1404", "P1518"),
    // GM 2012 documents: from 2012
    years("GM", 2012, null, "P1101", "P1133", "P1516", "P1682", "P16F3", "P1174", "P1175"),
    // Kia PI1802: 2014–2015 models
    years("HYUNDAI_KIA", 2014, 2015, "P1326"),
).flatten().toMap()

/** [vin] changed to model [year]: its year code in place 10, and in place 7 a letter from 2010 on, a digit before. */
private fun withYear(vin: String, year: Int): String {
    val code = "ABCDEFGHJKLMNPRSTVWXY123456789"[(year - 1980) % 30]
    return vin.substring(0, 6) + (if (year >= 2010) 'A' else '0') + vin.substring(7, 9) + code + vin.substring(10)
}

/** A VIN of [make] of a model year [entry] holds for. */
private fun vinFor(make: DtcDescriptions.Make, entry: DtcDescriptions.MakerCode): String {
    val year = entry.validFrom ?: entry.validUntil ?: return VIN_OF.getValue(make)
    return withYear(VIN_OF.getValue(make), year)
}

/** A VIN of [make] that [code]'s entry holds for. */
private fun vinFor(d: DtcDescriptions, make: DtcDescriptions.Make, code: String): String =
    vinFor(make, d.manufacturerEntries.getValue(make).getValue(code))

/** Ford's, GM's and Kia's model-year limits, and which GM entries a Korean-built car gets. */
private fun summaryYears(d: DtcDescriptions) {
    val ford = VIN_OF.getValue(DtcDescriptions.Make.FORD)
    check("withYear makes the year asked for", listOf(1996, 2004, 2012, 2023).all { d.modelYear(withYear(ford, it), 2026) == it })
    check("Ford P1131 (2004 summary) on a 2004 Ford", d.info("P1131", withYear(ford, 2004)).known)
    check("Ford P1131 (2004 summary) not on a 2003, 2005 or 2022 Ford",
        listOf(2003, 2005, 2022).none { d.info("P1131", withYear(ford, it)).known })
    check("Ford P1336 (2020–2023 summary) on a 2020 and a 2023 Ford, not a 2019 or 2024",
        listOf(2020, 2023).all { d.info("P1336", withYear(ford, it)).known } &&
            listOf(2019, 2024).none { d.info("P1336", withYear(ford, it)).known })
    check("a 2010 Ford gets bridged P1450 and P1299 but not 2004-only P1131",
        d.info("P1450", withYear(ford, 2010)).known && d.info("P1299", withYear(ford, 2010)).known &&
            !d.info("P1131", withYear(ford, 2010)).known)
    check("bridged P1235 on a 2004 and a 2023 Ford, not a 2003 or 2024",
        listOf(2004, 2023).all { d.info("P1235", withYear(ford, it)).known } &&
            listOf(2003, 2024).none { d.info("P1235", withYear(ford, it)).known })
    check("a bridged code shows the 2004 summary as its source",
        d.info("P1450", withYear(ford, 2015)).source?.documentId == "OBDSM404")
    check("a US Ford of any year still gets P1000 (bulletin, not limited)",
        listOf(1999, 2004, 2015).all { d.info("P1000", withYear(ford, it)).known })
    val gm = VIN_OF.getValue(DtcDescriptions.Make.GM)
    check("GM P1125 (2004 V6 document) on a 2004 GM car, not a 2018", d.info("P1125", withYear(gm, 2004)).known && !d.info("P1125", gm).known)
    check("GM P1101 (2012 documents) on a 2018 GM car, not a 2004", d.info("P1101", gm).known && !d.info("P1101", withYear(gm, 2004)).known)
    val kia = VIN_OF.getValue(DtcDescriptions.Make.HYUNDAI_KIA)
    check("Kia P1326 on a 2014 and 2015, not a 2013 or 2016",
        listOf(2014, 2015).all { d.info("P1326", withYear(kia, it)).known } &&
            listOf(2013, 2016).none { d.info("P1326", withYear(kia, it)).known })

    // Korean-built Chevrolets (2012 on) get only the 2012 GM documents' entries, never the 2004 V6 ones
    val gmEntries = d.manufacturerEntries.getValue(DtcDescriptions.Make.GM)
    val korean2015 = "KL1JC5SB0FB000001"
    val shown = gmEntries.keys.filter { d.info(it, korean2015).known }.toSet()
    val from2012 = gmEntries.filterValues { it.source.documentId.startsWith("12OBDG") }.keys
    check("2015 KL car gets every 2012-document GM entry and nothing else", shown == from2012)
    check("2015 KL car doesn't get P1125", !d.info("P1125", korean2015).known)
}

/**
 * The maker's own titles for the codes, as the source documents word them. Kept here in the checks only,
 * never in the app, to make sure the app's descriptions are its own words and not the source's.
 */
private val SOURCE_TITLES: Map<String, String> = mapOf(
    "TOYOTA P1604" to "Startability Malfunction", "TOYOTA P1605" to "Rough Idling",
    "TOYOTA P107B" to "Fuel Rail Pressure Sensor \"B\" Circuit Range/Performance",
    "TOYOTA P10A0" to "Valvematic Angle Difference [CSS]", "TOYOTA P1055" to "Valvematic Angle Difference [ECU]",
    "TOYOTA P1440" to "Secondary Air Injection System Control Valve Circuit Bank 1",
    "TOYOTA P1443" to "Secondary Air Injection System Control Valve Circuit Bank 2",
    "TOYOTA P1441" to "Secondary Air Injection System Switching Valve No. 2 Bank 1 Stuck Open",
    "TOYOTA P1444" to "Secondary Air Injection System Switching Valve No. 2 Bank 2 Stuck Open",
    "TOYOTA P1442" to "Secondary Air Injection System Switching Valve No. 2 Bank 1 Stuck Close",
    "TOYOTA P1445" to "Secondary Air Injection System Switching Valve No. 2 Bank 2 Stuck Close",
    "TOYOTA P3190" to "Poor Engine Power", "TOYOTA P3191" to "Engine Does Not Start",
    "TOYOTA P3000" to "HV Battery Control System Malfunction", "TOYOTA P1423" to "Fuel Tank Gross Leak",
    "TOYOTA P1349" to "Variable Valve Timing (VVTi) Malfunction",
    "HONDA P1456" to "EVAP Control System Leakage (Fuel Tank System)",
    "HONDA P1457" to "EVAP Control System Leakage (EVAP Canister System)",
    "HONDA P1486" to "Thermostat Range / Performance Problem", "HONDA P1163" to "Air Fuel Ratio Sensor Slow Response",
    "HONDA P1122" to "Throttle Position Sensor Higher Than Expected",
    "HONDA P1077" to "Intake Manifold Runner Control (IMRC) / Intake Manifold Tuning (IMT) System Malfunction (Low RPM)",
    "HONDA P1298" to "ELD Circuit High Voltage", "HONDA P1441" to "EVAP System Flow During Non-Purge",
    "HONDA P154A" to "Battery Sensor Internal Failure", "HONDA P16E3" to "PGM-FI Battery Sensor LIN Communication Error",
    "HONDA P100C" to "Electric VTC Motor Speed Signal Circuit Malfunction", "HONDA P1706" to "Transmission Range Switch Open",
    "HONDA P1705" to "Short in Transmission Range Circuit", "HONDA P16F7" to "Starter Inhibitor Relay Stuck On",
    "HONDA P1381" to "Cylinder Position Sensor Intermittent Interruption", "HONDA P1361" to "TDC Sensor",
    "HONDA P1890" to "CVT Speed Control System",
    "FORD P1000" to "OBD Systems Readiness Test Not Complete",
    "FORD P1131" to "Lack of switching, sensor indicates lean, Bank 1", "FORD P1132" to "Lack of switching, sensor indicates rich, Bank 1",
    "FORD P1151" to "Lack of switching, sensor indicates lean, Bank 2", "FORD P1152" to "Lack of switching, sensor indicates rich, Bank 2",
    "FORD P1450" to "Unable to Bleed Up Fuel Tank Vacuum", "FORD P1451" to "Canister Vent Solenoid Circuit",
    "FORD P1400" to "DPFE Circuit Low", "FORD P1401" to "DPFE Circuit High", "FORD P1405" to "Upstream Hose Off or Plugged",
    "FORD P1406" to "Downstream Hose Off or Plugged", "FORD P1409" to "EVR circuit open or shorted",
    "FORD P1309" to "AICE chip communication failure", "FORD P1289" to "CHT high input", "FORD P1290" to "CHT low input",
    "FORD P1299" to "Fail-safe cooling activated", "FORD P1233" to "FPDM disabled or offline",
    "FORD P1235" to "Fuel pump control out of range", "FORD P1237" to "Fuel pump secondary circuit",
    "FORD P1380" to "Camshaft Position Actuator Circuit (Bank 1)", "FORD P1381" to "Cam Position Actuator Over Advanced (Bank 1)",
    "FORD P1383" to "Cam Position Actuator Over Retarded (Bank 1)", "FORD P1385" to "Camshaft Position Actuator Circuit (Bank 2)",
    "FORD P1386" to "Cam Position Actuator Over Advanced (Bank 2)", "FORD P1388" to "Cam Position Actuator Over Retarded (Bank 2)",
    "FORD P1351" to "IDM circuit malfunctioning", "FORD P1633" to "Loss of Keep Alive Memory (KAM) power",
    "FORD P1639" to "VID block not programmed or corrupted", "FORD P1336" to "Noisy crank sensor, no cam/crank synchronization",
    "FORD P1090" to "FRP stuck in range", "FORD P100F" to "Wastegate Control Pressure/BARO Correlation",
    "FORD P1012" to "Wastegate Control Pressure Sensor Circuit Low", "FORD P1013" to "Wastegate Control Pressure Sensor Circuit High",
    "FORD P1015" to "Wastegate Control Pressure Lower Than Expected", "FORD P144A" to "EVAP System Purge Vapor Line Restricted/Blocked",
    "FORD P144C" to "Evaporative Emission System Purge Check Valve Performance", "FORD P139A" to "EGR Sensor \"C\" Hoses Reversed",
    "FORD P130D" to "Engine Knock / Combustion Performance - Forced Limited Power",
    "FORD P1674" to "Internal control module software corrupted",
    "GM P1125" to "Accelerator Pedal Position (APP) System", "GM P1133" to "O2S Insufficient Switching Bank 1 Sensor 1",
    "GM P1134" to "O2S Transition Time Ratio Bank 1 Sensor 1", "GM P1153" to "O2S Insufficient Switching Bank 2 Sensor 1",
    "GM P1154" to "O2S Transition Time Ratio Bank 2 Sensor 1",
    "GM P1258" to "Engine Coolant Overtemperature - Protection Mode Active",
    "GM P1380" to "Misfire Detected - Rough Road Data Not Available",
    "GM P1381" to "ABS System Rough Road Detection Communication Fault",
    "GM P1404" to "Exhaust Gas Recirculation (EGR) Closed Position Performance",
    "GM P1518" to "Throttle Actuator Control (TAC) Module Serial Data Circuit", 
    // 12OBDG05A gives no title, only a component name and a monitor description (both checked)
    "GM P1101" to "Inlet Airflow System Performance (naturally aspirated)",
    "GM P1516" to "Throttle Actuator Control (TAC) Module Throttle Actuator Position Performance",
    "GM P1682" to "Ignition Voltage Correlation", "GM P16F3" to "Internal Control Module Redundant Memory Performance",
    "GM P1174" to "Air Fuel Imbalance Bank 1", "GM P1175" to "Air Fuel Imbalance Bank 2",
    "CHRYSLER P1004" to "Short Runner Valve Control Performance",
    "CHRYSLER P1066" to "Cylinder 1 Oil Supply Solenoid Valve Switch Off Time Out Of Range",
    "CHRYSLER P1068" to "Cylinder 2 Oil Supply Solenoid Valve Switch Off Time Out Of Range",
    "CHRYSLER P106A" to "Cylinder 3 Oil Supply Solenoid Valve Switch Off Time Out Of Range",
    "CHRYSLER P106C" to "Cylinder 4 Oil Supply Solenoid Valve Switch Off Time Out Of Range",
    "CHRYSLER P1185" to "General Pressure Sensor Correlation", "CHRYSLER P1128" to "Closed Loop Fueling Not Achieved - Bank 1 Upstream",
    "CHRYSLER P1129" to "Closed Loop Fueling Not Achieved - Bank 2 Upstream",
    "CHRYSLER P1206" to "Fuel Pump Control Module Open Circuit To Fuel Pump", "CHRYSLER P1404" to "EGR Close Position Performance",
    "CHRYSLER P1451" to "Diesel Particulate Filter System Performance",
    "CHRYSLER P1477" to "Intake Air Diverter Valve Position Sensor Circuit Shorted To Ground",
    "CHRYSLER P1507" to "Crankcase Filter Restriction", "CHRYSLER P1524" to "Oil Pressure Out Of Range - Camshaft Advance/Retard Disabled",
    "CHRYSLER P1607" to "PCM Internal Shutdown Timer Rationality", "CHRYSLER P1614" to "ECU Reset-Recovery Occurred",
    "CHRYSLER P1625" to "Park Pawl System Failure", "CHRYSLER P1626" to "Park Pawl Motor Stuck",
    "CHRYSLER P1720" to "Output Speed Sensor-Wheel Speed Rationality",
    "CHRYSLER P1775" to "Solenoid Switch Valve Latched In TCC Position", "CHRYSLER P1776" to "Solenoid Switch Valve Latched In LR Position",
    "CHRYSLER P1217" to "Active Exhaust Valve 1 Performance", "CHRYSLER P121B" to "Active Exhaust Valve 2 Performance",
    "CHRYSLER P1239" to "Engine Oil Temperature Too Low", "CHRYSLER P1621" to "O2 Sensor Reference Voltage Circuit Low",
    "CHRYSLER P1622" to "O2 Sensor Reference Voltage Circuit High", "CHRYSLER P113C" to "O2 Sensor Power Supply Circuit Performance",
    "CHRYSLER P113D" to "O2 Sensor 1/1 Slow Response", "CHRYSLER P1115" to "General Temperature Rationality",
    "CHRYSLER P152F" to "Engine Hood Switch 2 / Engine Hood Switch 1 Correlation",
    "CHRYSLER P141B" to "Starter Control 1 Circuit Performance", "CHRYSLER P141C" to "Starter Control 2 Circuit Performance",
    "VOLKSWAGEN P1250" to "Fuel Level Too Low", "VOLKSWAGEN P130A" to "Hide Cylinder",
    "AUDI P310B" to "Low Pressure Fuel System Regulation, Fuel Pressure Outside Tolerance",
)

/** More of the source's own text for an entry, where its title alone isn't what the document says of the code. */
private val SOURCE_TEXT: Map<String, String> = mapOf(
    "GM P1101" to "Determines if there are multiple air induction problems affecting airflow and/or manifold pressure.",
    "GM P16F3" to "Detect Processor Calculation faults due to RAM corruptions, ALU failures and ROM failures",
)

/** The words of [s] in order, lower case, punctuation dropped. */
private fun wordList(s: String): List<String> = s.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

private fun words(s: String): Set<String> = wordList(s).toSet()

/** Share of words two phrases have in common (Jaccard): 1.0 = the same words. */
private fun overlap(a: String, b: String): Double {
    val x = words(a); val y = words(b)
    return if (x.isEmpty() && y.isEmpty()) 1.0 else (x intersect y).size.toDouble() / (x union y).size
}

/**
 * The most words in a row that [description] and [source] share (case and punctuation ignored). Catches a
 * long stretch of the source's wording inside a longer description, which [overlap] scores low.
 */
private fun longestSharedRun(description: String, source: String): Int {
    val d = wordList(description); val s = wordList(source)
    var best = 0
    for (i in d.indices) for (j in s.indices) {
        var n = 0
        while (i + n < d.size && j + n < s.size && d[i + n] == s[j + n]) n++
        best = maxOf(best, n)
    }
    return best
}

/** True if [description] holds [source] word for word, as one phrase (case and punctuation ignored). */
private fun containsPhrase(description: String, source: String): Boolean {
    val s = wordList(source)
    return s.isNotEmpty() && " ${wordList(description).joinToString(" ")} ".contains(" ${s.joinToString(" ")} ")
}

/** Why [description] counts as copied from [source], or null when it's the app's own wording. */
private fun copyReason(key: String, description: String, source: String): String? {
    val o = overlap(description, source)
    if (o >= COPY_OVERLAP) return "word overlap %.2f".format(o)
    val run = longestSharedRun(description, source)
    if (run >= COPY_RUN) return "$run words in a row from the source"
    if (key !in EXPANDS_SOURCE && containsPhrase(description, source)) return "contains the source's whole title"
    return null
}

/** The app's descriptions are its own wording: none reuses (nearly) the same words as its source's title. */
private fun ownWording(d: DtcDescriptions) {
    val copied = d.manufacturerTables.flatMap { (make, t) ->
        t.flatMap { (code, text) ->
            val key = "${make.name} $code"
            listOfNotNull(SOURCE_TITLES[key], SOURCE_TEXT[key])
                .mapNotNull { source -> copyReason(key, text, source)?.let { "$key: \"$text\" ~ \"$source\" ($it)" } }
        }
    }
    check("the copy check catches a title with words added", copyReason("TEST", "Fuel level too low (refuel)", "Fuel Level Too Low") != null)
    check("the copy check catches most of a title reused", copyReason("TEST", "Unable to bleed fuel tank vacuum (EVAP)", "Unable to Bleed Up Fuel Tank Vacuum") != null)
    check("the copy check passes the app's own wording", copyReason("TEST", "Fuel tank nearly empty", "Fuel Level Too Low") == null)
    check("the copy check catches a long run of the source inside a longer description", copyReason("TEST",
        "Oil pressure out of range: so the camshaft timing control is switched off for now while driving",
        "Oil Pressure Out Of Range - Camshaft Advance/Retard Disabled") != null)
    val entries = d.manufacturerTables.flatMap { (make, t) -> t.map { (code, text) -> "${make.name} $code" to text } }.toMap()
    check("every whole-title exception is an entry in the maker tables", EXPANDS_SOURCE.keys.all { it in entries })
    check("every whole-title exception is still needed", EXPANDS_SOURCE.keys.all { key ->
        val text = entries[key]
        val title = SOURCE_TITLES[key]
        text != null && title != null && containsPhrase(text, title)
    })
    check("no maker description copies its source's title", copied.isEmpty())
    copied.forEach { println("      $it") }
    val untitled = d.manufacturerTables.flatMap { (make, t) -> t.keys.map { "${make.name} $it" } }
        .filter { it !in SOURCE_TITLES && it !in NO_TITLE }
    check("every maker entry's source title is on file for the wording check", untitled.isEmpty())
    if (untitled.isNotEmpty()) println("      no title: $untitled")
}

/** Word overlap at or above which a description counts as copied. */
private const val COPY_OVERLAP = 0.6

/**
 * Words in a row shared with the source at or above which a description counts as copied. Shorter runs are
 * part names ("fuel rail pressure sensor") that any faithful description has to use.
 */
private const val COPY_RUN = 5

/**
 * Entries that hold a short source title whole only because they spell out what its abbreviation means (the
 * abbreviation is the part's name, so it stays); each with the reason. Skips only the whole-title check.
 */
private val EXPANDS_SOURCE: Map<String, String> = mapOf(
    "HONDA P1361" to "title is just 'TDC Sensor'; the entry spells out TDC (top dead centre)",
)

/** Entries whose source describes the code in a sentence rather than giving it a title. */
private val NO_TITLE = setOf("HYUNDAI_KIA P1326", "HYUNDAI_KIA P1327")
