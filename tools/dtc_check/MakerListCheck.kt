// Checks for the maker code lists (maker-codes/*.csv, shipped as MakerCodeData.kt): the files' format, that the
// app's copy matches them, and how DtcDescriptions uses them after the cited tables. Called from DtcCheck.kt.

import com.obdreader.app.DtcDescriptions
import com.obdreader.app.DtcDescriptions.Make
import com.obdreader.app.MakerCodeData
import com.obdreader.app.MakerCodeList
import java.io.File

private const val NOT_LISTED_FOR_THIS_CAR = "(this code isn't in the app's list for this car)"

/** VIN year codes from 1980, as DtcDescriptions reads them. */
private const val YEAR_CODES = "ABCDEFGHJKLMNPRSTVWXY123456789"

/** A made-up VIN for [wmi] and model [year] (1980–2039): a digit in 7th place before 2010, a letter from 2010. */
internal fun vinFor(wmi: String, year: Int): String {
    val cycle = if (year >= 2010) year - 2010 else year - 1980
    val seventh = if (year >= 2010) 'A' else '0'
    return wmi + "ZZZ" + seventh + "ZZ" + YEAR_CODES[cycle] + "0000001"
}

fun makerListChecks(check: (String, Boolean) -> Unit) {
    val d = DtcDescriptions
    filesOnDisk(check)
    loadTime(check)
    malformedRows(check)
    modelNames(check)
    precedence(d, check)
    yearsAndModels(d, check)
    newMakes(d, check)
    safetyRules(d, check)
    flagsAndSources(d, check)
    usablePerMake(d)
}

/** The CSVs in maker-codes/, read from disk. */
private fun diskFiles(): List<Pair<String, String>> {
    val dir = File(System.getenv("MAKER_CODES_DIR") ?: error("set MAKER_CODES_DIR (run.sh does)"))
    return dir.listFiles { f -> f.isFile && f.name.endsWith(".csv") }.orEmpty().sortedBy { it.name }
        .map { it.name.removeSuffix(".csv") to it.readText(Charsets.UTF_8) }
}

private fun normalised(text: String) = text.replace("\r\n", "\n").removeSuffix("\n")

/** Every row of every file is well formed (a bad row fails here; the app would skip it), and the app's copy is current. */
private fun filesOnDisk(check: (String, Boolean) -> Unit) {
    val disk = diskFiles()
    check("maker-codes has the 13 makers' lists", disk.size == 13)
    val problems = disk.flatMap { (name, text) -> MakerCodeList.parse(name, text, MakerCodeData.READ).problems }
    check("every list row is well formed (code, description, applies_to, https source)", problems.isEmpty())
    problems.take(20).forEach { println("      $it") }
    val loaded = DtcDescriptions.loadLists(disk, MakerCodeData.READ)
    check("every list file is used by a make", loaded.problems.none { it.line == 0 })
    val shipped = MakerCodeData.files().associate { (name, text) -> name to normalised(text) }
    val onDisk = disk.associate { (name, text) -> name to normalised(text) }
    check("the app's copy (MakerCodeData.kt) matches maker-codes/*.csv (else run tools/maker_codes/generate.sh)", shipped == onDisk)
    (shipped.keys + onDisk.keys).filter { shipped[it] != onDisk[it] }.forEach { println("      differs: $it") }
    check("the lists' date read is an ISO date", Regex("\\d{4}-\\d{2}-\\d{2}").matches(MakerCodeData.READ))
    check("the app loads the lists with nothing skipped", DtcDescriptions.makerLists.problems.isEmpty())
    val rows = disk.associate { (name, text) -> name to MakerCodeList.parse(name, text, MakerCodeData.READ).rows.size }
    println("      (list rows per file: $rows, ${rows.values.sum()} in all)")
    val longest = disk.flatMap { (name, text) -> MakerCodeList.parse(name, text, MakerCodeData.READ).rows }.maxOf { it.text.length }
    println("      (longest list description: $longest characters)")
}

/** The lists are read on the main thread on first use: that must stay quick. */
private fun loadTime(check: (String, Boolean) -> Unit) {
    val files = MakerCodeData.files()
    val cold = System.nanoTime().let { DtcDescriptions.loadLists(files, MakerCodeData.READ); (System.nanoTime() - it) / 1_000_000.0 }
    val warm = (1..5).minOf {
        val t = System.nanoTime(); DtcDescriptions.loadLists(MakerCodeData.files(), MakerCodeData.READ); (System.nanoTime() - t) / 1_000_000.0
    }
    println("      (reading the lists: %.1f ms first time on this JVM, %.1f ms once warmed up)".format(cold, warm))
    check("reading the lists takes under 50 ms once warmed up", warm < 50.0)
    check("reading the lists the first time takes under 500 ms even on a cold JVM", cold < 500.0)
}

private fun malformedRows(check: (String, Boolean) -> Unit) {
    val good = "P1100,Good row,,https://example.com/codes/"
    val text = listOf(MakerCodeList.HEADER, good,
        "P0420,Generic code,,https://example.com/",                 // 3: not a maker's code
        "X1234,Bad letter,,https://example.com/",                   // 4
        "P1101,,,https://example.com/",                             // 5: no description
        "P1102,Backwards years,2009-1995,https://example.com/",     // 6
        "P1103,Not a year,19x5-2000,https://example.com/",          // 7
        "P1104,Open bracket,\"1995-2000 Civic (2000\",https://example.com/", // 8
        "P1105,Plain http,,http://example.com/",                    // 9
        "P1106,Not a link,,example.com",                            // 10
        "P1107,Too few fields,https://example.com/",                // 11
        "P1108,\"Quote \"\"never\" closed,,https://example.com/",   // 12: text after a closing quote
        "P1109,Year out of range,1066,https://example.com/",        // 13
        good.replace("P1100", "P1110"),                             // 14
    ).joinToString("\n")
    val parsed = MakerCodeList.parse("test", text, "2026-01-01")
    check("malformed rows are skipped, good ones kept", parsed.rows.map { it.code } == listOf("P1100", "P1110"))
    check("each malformed row is reported with its line", parsed.problems.map { it.line } == (3..13).toList())
    parsed.problems.filter { it.reason.isBlank() }.forEach { println("      no reason: $it") }
    check("a quote left open is reported, not read to the end", MakerCodeList.parse("test",
        MakerCodeList.HEADER + "\nP1100,\"never closed,,https://example.com/\n" + good, "2026-01-01").problems.size == 1)
    check("a wrong header skips the file", MakerCodeList.parse("test", "code,text\n$good", "2026-01-01").let {
        it.rows.isEmpty() && it.problems.single().line == 1 })
    check("quoted commas and doubled quotes are read", MakerCodeList.parse("test",
        MakerCodeList.HEADER + "\nP1100,\"Sensor \"\"A\"\", bank 1\",\"1995-2000 Civic, Accord\",https://example.com/", "2026-01-01")
        .rows.single().let { it.text == "Sensor \"A\", bank 1" && it.models == listOf("civic", "accord") && it.years == 1995..2000 })
    check("Windows line ends are fine", MakerCodeList.parse("test", MakerCodeList.HEADER + "\r\n" + good + "\r\n", "2026-01-01")
        .let { it.problems.isEmpty() && it.rows.size == 1 })
    check("ligatures from scans read as plain letters", MakerCodeList.parse("test",
        MakerCodeList.HEADER + "\nP1100,Air injection insuﬃcient,,https://example.com/", "2026-01-01").rows.single().text == "Air injection insufficient")
    val loaded = DtcDescriptions.loadLists(listOf("no-such-make" to MakerCodeList.HEADER + "\n" + good), "2026-01-01")
    check("a file no make uses is reported", loaded.problems.single().file == "no-such-make" && loaded.byMake.isEmpty())
    check("a note the app can't check makes the row unusable, not malformed", MakerCodeList.parse("test",
        MakerCodeList.HEADER + "\nP1126,Thermostat stuck open,1996-2002 (not 2002 Maxima or Sentra),https://example.com/", "2026-01-01")
        .rows.single().models == emptyList<String>())
}

private fun modelNames(check: (String, Boolean) -> Unit) {
    val keys = MakerCodeList::modelKeys
    check("model key: slashes are other models", keys("Camry/Celica") == listOf("camry", "celica"))
    check("model key: body words drop out", keys("Ram Truck/Van/Wagon") == listOf("ram") && keys("Sebring Convertible/Sedan") == listOf("sebring"))
    check("model key: engine sizes and years drop out", keys("Sprinter CDI/3.0L TD/3.5L") == listOf("sprinter") &&
        keys("Town & Country 99-04") == listOf("towncountry") && keys("3.2CL") == listOf("cl"))
    check("model key: the source's misspellings are fixed", keys("Sratus Sedan") == listOf("stratus") && keys("Ran Truck/Van/Wagon") == listOf("ram"))
    check("model key: a coupe or hybrid stays its own model", keys("Stratus Coupe") == listOf("stratuscoupe") && keys("Camry Hybrid") == listOf("camryhybrid"))
    val saved = MakerCodeList::savedModelKeys
    check("saved model: case, spaces and dashes don't matter", "crv" in saved("cr v") && "crv" in saved("CR-V"))
    check("saved model: a trim after the model still matches", "silverado" in saved("Silverado 1500 LT"))
    check("saved model: a hybrid isn't the plain model", "camry" !in saved("Camry Hybrid") && "camryhybrid" in saved("Camry Hybrid"))
    check("saved model: F-150 is the F-Series, Ram's 1500 is a Ram", "fseries" in saved("F-150") && "ram" in saved("1500"))
    check("saved model: none or blank gives nothing", saved(null).isEmpty() && saved("  ").isEmpty())
}

/** Cited entries always win; a list row only fills in where no cited entry holds for the car. */
private fun precedence(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    val lists = d.makerLists.byMake
    val both = d.manufacturerEntries.flatMap { (make, t) -> t.keys.filter { lists[make]?.containsKey(it) == true }.map { make to it } }
    check("some cited codes are also in the lists (so precedence is tested)", both.size >= 20)
    val vins = mapOf(Make.TOYOTA to "JTDBR32E720123456", Make.HONDA to "1HGCM82633A004352", Make.FORD to "1FAFP34P63W123456",
        Make.GM to "1G1ZD5ST0JF000001", Make.CHRYSLER to "1C4RJFAG0SC000001", Make.HYUNDAI_KIA to "KMHDH4AE0FU000001",
        Make.VOLKSWAGEN to "3VWD17AJ0FM000001", Make.AUDI to "WAUFFAFL0CN000001")
    val lost = both.filter { (make, code) ->
        val i = d.info(code, vins.getValue(make), "Camry")
        i.fromList || i.description != d.manufacturerEntries.getValue(make).getValue(code).text
    }
    check("a cited entry beats the list wherever both have the code", lost.isEmpty())
    lost.forEach { println("      list won: $it") }
    check("Toyota P1349: the cited meaning, not the list's", d.info("P1349", "JTDBR32E720123456", "Camry").let {
        it.description == "Variable valve timing (VVT-i) system fault" && !it.fromList })
    // Chrysler's cited P1128 holds from 2014; the list's (two meanings by model) only 2003–2008
    val neon2005 = vinFor("1B3", 2005)
    check("2005 Neon P1128: the list's meaning (the cited one starts in 2014)", d.info("P1128", neon2005, "Neon").let {
        it.fromList && it.description == "Closed loop fuel control not achieved, bank 1" })
    check("2005 Durango P1128: the other model's meaning", d.describe("P1128", vinFor("1D4", 2005), "Durango") ==
        "Heated oxygen sensor (HO2S) 1, bank 1 signal error")
    check("2015 Jeep P1128: the cited meaning", d.info("P1128", "1C4RJFAG0FC000001", "Neon").let { it.known && !it.fromList })
}

private fun yearsAndModels(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    // Subaru P1086: one row, 1995-2008
    check("year-limited row holds inside its years", d.info("P1086", vinFor("JF1", 2005)).let { it.known && it.fromList })
    check("year-limited row doesn't hold after them", d.describe("P1086", vinFor("JF1", 2015)) ==
        "Subaru code for the engine or transmission $NOT_LISTED_FOR_THIS_CAR")
    check("year-limited row doesn't hold when the year can't be read", !d.info("P1086", "JF1ZZZ0ZZ00000001").known)
    check("a row with no limit holds whatever the year", d.info("P1020", "JA3ZZZ0ZZ00000001").let { it.known && it.fromList })
    // Nissan P1031: two meanings, for overlapping model lists
    val nissan2005 = vinFor("1N4", 2005)
    check("model-limited row holds for a listed model", d.describe("P1031", nissan2005, "Maxima") ==
        "Heated oxygen sensor (HO2S) 1, heater circuit fault")
    check("model-limited row holds for the other model list", d.describe("P1031", vinFor("JNR", 2005), "FX35") ==
        "Heated oxygen sensor (HO2S), bank 1, heater, voltage low")
    check("two different meanings for the car: neither is shown", d.info("P1031", nissan2005, "Altima").let {
        !it.known && it.description.endsWith(NOT_LISTED_FOR_THIS_CAR) })
    check("model-limited rows are skipped without a saved model", !d.info("P1031", nissan2005).known)
    check("model-limited rows are skipped for a model they don't list", !d.info("P1031", nissan2005, "Leaf").known)
    check("model matching ignores case and punctuation", d.info("P1031", nissan2005, "  maxima ").known)
    // GM rows carry models but no years
    check("GM model-only row holds for its model in any year", d.info("P1011", vinFor("1G1", 2007), "Malibu").let {
        it.fromList && it.description.startsWith("Intake camshaft position") })
    check("GM model-only row doesn't hold for another model", !d.info("P1011", vinFor("1G1", 2007), "Corvette").known)
    // a saved "ES" (as the picker names Lexus models) matches the list's ES300, ES330…
    check("Lexus ES matches the list's ES300", d.info("P1120", vinFor("JTH", 2004), "ES").known &&
        !d.info("P1120", vinFor("JTH", 2004)).known)
    // the Sprinter's (Mercedes diesel) page lists P1000 with years only: not for other Chryslers
    check("a Sprinter-page row isn't shown on a 2005 Dodge with no model", !d.info("P1000", vinFor("1B3", 2005)).known)
    check("a Sprinter-page row isn't shown on a 2005 Neon", !d.info("P1000", vinFor("1B3", 2005), "Neon").known)
    check("a Sprinter-page row holds for a Sprinter", d.info("P1000", vinFor("1D7", 2005), "Sprinter").known)
    check("a hybrid-page row isn't shown on a plain Civic", !d.info("P1433", vinFor("1HG", 2005), "Civic").known ||
        d.info("P1433", vinFor("1HG", 2005), "Civic").source?.documentId?.contains("hybrid") == false)
}

private fun newMakes(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    val samples = listOf(
        Triple(vinFor("WDD", 2012), "B1000", "Headlamp range adjustment: control unit supply voltage fault"),
        Triple(vinFor("JA3", 2008), "P1020", "Variable valve timing control performance problem"),
        Triple(vinFor("JF2", 2005), "P1086", "Intake manifold air control actuator position sensor, left, voltage low"),
        Triple(vinFor("JM1", 2005), "C1306", "Steering angle sensor"),
        Triple(vinFor("WBA", 2010), "P1001", "VVT control circuit fault, no signal, bank 1"),
    )
    for ((vin, code, text) in samples) {
        val i = d.info(code, vin)
        check("new make ${i.make}: $code from its list", i.description == text && i.known && i.fromList)
    }
    check("new makes' VIN prefixes", listOf("JN1" to Make.NISSAN, "JNK" to Make.NISSAN, "WDB" to Make.MERCEDES, "4JG" to Make.MERCEDES,
        "WBA" to Make.BMW, "5UX" to Make.BMW, "WMW" to Make.MINI, "JM1" to Make.MAZDA, "4F2" to Make.MAZDA,
        "JA4" to Make.MITSUBISHI, "JF1" to Make.SUBARU, "4S4" to Make.SUBARU).all { (wmi, make) -> Make.fromVin(vinFor(wmi, 2005)) == make })
    // the Mini Cooper page is Mini's, the BMW list BMW's
    check("Mini page row on a 2005 Mini", d.info("P1540", vinFor("WMW", 2005)).let { it.fromList && it.make == "Mini" })
    check("Mini page row not on a 2005 BMW", d.info("P1540", vinFor("WBA", 2005)).source?.documentId?.startsWith("/mini/") != true)
    check("BMW list row not on a Mini", !d.info("P1001", vinFor("WMW", 2005)).known)
    val audiPage = "/audi/audi-1995-2008/"
    val vwCited = d.manufacturerEntries.getValue(Make.VOLKSWAGEN).keys
    val audiPageCode = d.makerLists.byMake.getValue(Make.VOLKSWAGEN).entries
        .first { (code, rows) -> code !in vwCited && rows.size == 1 && rows[0].source.documentId == audiPage }.key
    check("VW gets the Audi page (shared VAG codes): $audiPageCode", listOf("WVW", "WAU").all { wmi ->
        d.info(audiPageCode, vinFor(wmi, 2005)).let { it.fromList && it.source?.documentId == audiPage } })
    check("VW's cited P1250 still beats the VW/Audi list", d.info("P1250", vinFor("WVW", 2005)).let { it.known && !it.fromList })
}

private fun safetyRules(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    val ford = d.makerLists.byMake.getValue(Make.FORD).keys
    val wf0 = vinFor("WF0", 2005)
    check("European Ford (WF0) gets no list meaning", ford.none { d.info(it, wf0, "Focus").known })
    val gm = d.makerLists.byMake.getValue(Make.GM).keys
    check("Daewoo-era Chevrolet (KL1, 2008) gets no list meaning", gm.none { d.info(it, vinFor("KL1", 2008), "Aveo").known })
    check("2015 Korean-built Chevrolet gets GM's list", gm.any { d.info(it, vinFor("KL1", 2015)).fromList })
    for (vin in listOf("W0L0AHL3555000001", "W0VBD8EH0LG000001", "VXKUHZKXZL4000001")) {
        check("Opel/Vauxhall ($vin) gets no GM list meaning", gm.none { d.info(it, vin, "Malibu").known })
    }
    for ((name, vin) in listOf("Skoda" to "TMBZZZ1Z0F0000001", "Seat" to "VSSZZZ5FZJR000001")) {
        check("$name gets no VW/Audi list meaning", d.makerLists.byMake.getValue(Make.VOLKSWAGEN).keys.none { d.info(it, vin).known })
    }
}

private fun flagsAndSources(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    val i = d.info("B1000", vinFor("WDD", 2012))
    check("list Info: known, maker-specific, make, fromList", i.known && i.manufacturerSpecific && i.make == "Mercedes-Benz" && i.fromList)
    check("list Info source: site, page path, link, date", i.source == DtcDescriptions.DtcSource("mercedesmedic.com", "/faultcodes/",
        "https://www.mercedesmedic.com/faultcodes/", MakerCodeData.READ))
    val all = d.makerLists.byMake.values.flatMap { it.values.flatten() }
    check("every list row's source is an https page with a site and a path", all.all {
        it.source.url.startsWith("https://") && it.source.title.isNotBlank() && it.source.documentId.startsWith("/") })
    check("cited Info isn't fromList", !d.info("P1349", "JTDBR32E720123456").fromList)
    check("fallbacks and generic codes aren't fromList", !d.info("P1999", "JTDBR32E720123456").fromList && !d.info("P0420").fromList &&
        !d.info("P1031", vinFor("1N4", 2005), "Altima").fromList)
    check("a code no table or list has keeps the plain fallback", d.describe("P1999", vinFor("WDD", 2012)) ==
        "Mercedes-Benz code for the engine or transmission (this code isn't in the app's list)")
}

/** How many of each make's list codes a car can use, for the report: model year 2005, with and without a model. */
private fun usablePerMake(d: DtcDescriptions) {
    val wmi = mapOf(Make.TOYOTA to "JTD", Make.HONDA to "1HG", Make.FORD to "1FA", Make.GM to "1G1", Make.CHRYSLER to "1B3",
        Make.HYUNDAI_KIA to "KMH", Make.NISSAN to "1N4", Make.VOLKSWAGEN to "WVW", Make.AUDI to "WAU", Make.MERCEDES to "WDB",
        Make.BMW to "WBA", Make.MINI to "WMW", Make.MAZDA to "JM1", Make.MITSUBISHI to "JA3", Make.SUBARU to "JF1")
    for ((make, codes) in d.makerLists.byMake.toSortedMap()) {
        val vin = vinFor(wmi.getValue(make), 2005)
        val rows = codes.values.sumOf { it.size }
        val noModel = codes.keys.count { d.info(it, vin).fromList }
        val modelOnly = codes.count { (_, r) -> r.all { it.models != null } }
        val conflicts = codes.count { (_, r) -> r.map { it.text.lowercase() }.distinct().size > 1 }
        println("      (${make.label}: $rows rows, ${codes.size} codes; a 2005 car with no saved model gets $noModel; " +
            "$modelOnly codes need a model; $conflicts codes have more than one meaning)")
    }
}
