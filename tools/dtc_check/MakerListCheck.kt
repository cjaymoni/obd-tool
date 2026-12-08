// Checks for the maker code lists (maker-codes/<maker>.csv, packaged in the app as Java resources): the files'
// format, that the app reads them all, and how DtcDescriptions uses them after the cited tables. Called from
// DtcCheck.kt; run.sh puts the repo root on the classpath so the app's resource lookup finds the CSVs.

import com.obdreader.app.DtcDescriptions
import com.obdreader.app.DtcDescriptions.Make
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
    filesAndResources(d, check)
    loadTime(d)
    malformedRows(check)
    modelNames(check)
    precedence(d, check)
    yearsAndModels(d, check)
    pagesAndBrands(d, check)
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

private fun allRows(d: DtcDescriptions) = d.makerLists.byMake.values.flatMap { it.values.flatten() }.distinct()

/** Every row of every file is well formed (a bad row fails here; the app would skip it), and the app reads every file. */
private fun filesAndResources(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    val disk = diskFiles()
    check("maker-codes has the 13 makers' lists, and the app reads exactly those", disk.map { it.first }.toSet() == d.listFileNames)
    val problems = disk.flatMap { (name, text) -> MakerCodeList.parse(name, text, d.LISTS_READ).problems }
    check("every list row is well formed and every page it needs is known", problems.isEmpty())
    problems.take(20).forEach { println("      $it") }
    check("the app reads every list from its resources with nothing skipped", d.makerLists.problems.isEmpty() &&
        d.makerLists.byMake.isNotEmpty())
    d.makerLists.problems.take(5).forEach { println("      $it") }
    val committed = System.getenv("MAKER_CODES_COMMIT_DATE").orEmpty()
    if (committed.isEmpty()) println("      (not in git: the lists' date read isn't compared with their last commit)")
    check("the lists' date read is an ISO date no older than the CSVs' last commit ($committed)",
        Regex("\\d{4}-\\d{2}-\\d{2}").matches(d.LISTS_READ) && d.LISTS_READ >= committed)
    val rows = disk.associate { (name, text) -> name to MakerCodeList.parse(name, text, d.LISTS_READ).rows.size }
    println("      (list rows per file: $rows, ${rows.values.sum()} in all)")
}

/** The lists are read once, in the background at start-up: printed for the record, not checked (machines differ). */
private fun loadTime(d: DtcDescriptions) {
    val files = diskFiles()
    fun once() = System.nanoTime().let { d.loadLists(files, d.LISTS_READ); (System.nanoTime() - it) / 1_000_000.0 }
    val cold = once()
    val warm = (1..10).minOf { once() }
    println("      (reading the lists: %.1f ms the first time on this JVM, %.1f ms warmed up)".format(cold, warm))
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
        "P1111,Unknown model page,1998-2000,https://www.troublecodes.net/honda/new-model-page-1998-2000/", // 14
        good.replace("P1100", "P1110"),                             // 15
    ).joinToString("\n")
    val parsed = MakerCodeList.parse("test", text, "2026-01-01")
    check("malformed rows are skipped, good ones kept", parsed.rows.map { it.code } == listOf("P1100", "P1110"))
    check("each malformed row is reported with its line", parsed.problems.map { it.line } == (3..14).toList())
    check("a year-only row from a model page the app doesn't know is a problem, not a row for every car",
        parsed.problems.single { it.line == 14 }.reason.contains("PAGE_MODELS"))
    check("a quote left open is reported, not read to the end", MakerCodeList.parse("test",
        MakerCodeList.HEADER + "\nP1100,\"never closed,,https://example.com/\n" + good, "2026-01-01").problems.size == 1)
    check("a wrong header skips the file", MakerCodeList.parse("test", "code,text\n$good", "2026-01-01").let {
        it.rows.isEmpty() && it.problems.single().line == 1 })
    check("quoted commas and doubled quotes are read", MakerCodeList.parse("test",
        MakerCodeList.HEADER + "\nP1100,\"Sensor \"\"A\"\", bank 1\",\"1995-2000 Civic, Accord\",https://example.com/", "2026-01-01")
        .rows.single().let { it.text == "Sensor \"A\", bank 1" && it.models == listOf("civic", "accord") && it.years == 1995..2000 })
    check("models-only applies_to starting with digits is read", MakerCodeList.parse("test",
        MakerCodeList.HEADER + "\nP1100,Good,\"300M, Cirrus\",https://example.com/", "2026-01-01").rows.single().models == listOf("300m", "cirrus"))
    check("Windows line ends are fine", MakerCodeList.parse("test", MakerCodeList.HEADER + "\r\n" + good + "\r\n", "2026-01-01")
        .let { it.problems.isEmpty() && it.rows.size == 1 })
    check("ligatures from scans read as plain letters", MakerCodeList.parse("test",
        MakerCodeList.HEADER + "\nP1100,Air injection insuﬃcient,,https://example.com/", "2026-01-01").rows.single().text == "Air injection insufficient")
    val unused = DtcDescriptions.loadLists(listOf("no-such-make" to MakerCodeList.HEADER + "\n" + good), "2026-01-01")
    check("a file no make uses is reported", unused.problems.single().file == "no-such-make" && unused.byMake.isEmpty())
    val missing = DtcDescriptions.loadLists(listOf("gm" to null), "2026-01-01")
    check("a list missing from the app is reported", missing.problems.single().let { it.file == "gm" && it.line == 0 })
    check("a note the app can't check makes the row unusable, not malformed", MakerCodeList.parse("test",
        MakerCodeList.HEADER + "\nP1126,Thermostat stuck open,1996-2002 (not 2002 Maxima or Sentra),https://example.com/", "2026-01-01")
        .rows.single().models == emptyList<String>())
}

private fun modelNames(check: (String, Boolean) -> Unit) {
    val keys = MakerCodeList::modelKeys
    check("list model: slashes are other models", keys("Camry/Celica") == listOf("camry", "celica"))
    check("list model: body words drop out", keys("Ram Truck/Van/Wagon") == listOf("ram") && keys("Sebring Convertible/Sedan") == listOf("sebring"))
    check("list model: engine sizes and years drop out", keys("Sprinter CDI/3.0L TD/3.5L") == listOf("sprinter") &&
        keys("Town & Country 99-04") == listOf("towncountry") && keys("3.2CL") == listOf("cl"))
    check("list model: the source's misspellings are fixed", keys("Sratus Sedan") == listOf("stratus") && keys("Ran Truck/Van/Wagon") == listOf("ram"))
    check("list model: a coupe, hybrid or diesel stays its own model", keys("Stratus Coupe") == listOf("stratuscoupe") &&
        keys("Camry Hybrid") == listOf("camryhybrid") && keys("Ram Truck Turbo Diesel") == listOf("ramdiesel"))
    val saved = MakerCodeList::savedModelKeys
    check("saved model: case, spaces and dashes don't matter", saved("cr v") == setOf("crv") && saved("CR-V") == setOf("crv"))
    check("saved model: only the whole name, no shorter start", saved("Silverado 1500 LT") == setOf("silverado1500lt") &&
        saved("Civic EX") == setOf("civicex"))
    for ((name, not) in listOf("Ram ProMaster" to "ram", "Mustang Mach-E" to "mustang", "Transit Connect" to "transit",
            "Camry Solara" to "camry", "Montero Sport" to "montero", "Camry Hybrid" to "camry", "Explorer Sport Trac" to "explorer",
            "F-150 Lightning" to "fseries", "Ram Van" to "ram")) {
        check("saved model: \"$name\" isn't taken for $not", not !in saved(name))
    }
    check("saved model aliases: F-150/F-250 are the F-Series, 1500/Ram 2500 a Ram pickup, Grand Caravan a Caravan",
        "fseries" in saved("F-150") && "fseries" in saved("F-250 Super Duty") && "ram" in saved("1500") && "ram" in saved("Ram 2500") &&
            "caravan" in saved("Grand Caravan") && "silverado" in saved("Silverado 1500"))
    check("saved model: none or blank gives nothing", saved(null).isEmpty() && saved("  ").isEmpty())
}

/** Cited entries always win; a list row only fills in where no cited entry holds for the car. */
private fun precedence(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    val lists = d.makerLists.byMake
    val both = d.manufacturerEntries.flatMap { (make, t) -> t.keys.filter { lists[make]?.containsKey(it) == true }.map { make to it } }
    println("      (cited codes that the lists also have: ${both.size})")
    check("some cited codes are also in the lists (so precedence is tested)", both.size >= 20)
    val vins = mapOf(Make.TOYOTA to "JTDBR32E720123456", Make.HONDA to "1HGCM82633A004352", Make.FORD to "1FAFP34P63W123456",
        Make.GM to "1G1ZD5ST0JF000001", Make.CHRYSLER to "1C4RJFAG0SC000001", Make.HYUNDAI_KIA to "KMHDH4AE0FU000001",
        Make.VOLKSWAGEN to "3VWD17AJ0FM000001", Make.AUDI to "WAUFFAFL0CN000001")
    val models = listOf(null, "Camry", "Civic", "Malibu", "Grand Cherokee", "Neon", "Focus")
    // a VIN from a year the cited entry holds for (its first year when it has years)
    fun vinHeld(make: Make, entry: DtcDescriptions.MakerCode): String {
        val vin = vins.getValue(make)
        return entry.validFrom?.let { vinFor(vin.take(3), it) } ?: vin
    }
    val lost = both.flatMap { (make, code) -> models.map { Triple(make, code, it) } }.filter { (make, code, model) ->
        val entry = d.manufacturerEntries.getValue(make).getValue(code)
        val i = d.info(code, vinHeld(make, entry), model)
        i.fromList || i.description != entry.text
    }
    check("a cited entry beats the list wherever both have the code and the cited one holds", lost.isEmpty())
    lost.take(10).forEach { println("      list won: $it") }
    check("Toyota P1349: the cited meaning, not the list's", d.info("P1349", "JTDBR32E720123456", "Camry").let {
        it.description == d.manufacturerEntries.getValue(Make.TOYOTA).getValue("P1349").text && !it.fromList })
    // Chrysler's cited P1128 holds from 2014; the list's (two meanings by model) only 2003–2008
    check("2005 Neon P1128: the list's meaning (the cited one starts in 2014)", d.info("P1128", vinFor("1B3", 2005), "Neon").let {
        it.fromList && it.description == "Closed loop fuel control not achieved, bank 1" })
    check("2005 Durango P1128: the other model's meaning", d.describe("P1128", vinFor("1D4", 2005), "Durango") ==
        "Heated oxygen sensor (HO2S) 1, bank 1 signal error")
    check("2015 Jeep P1128: the cited meaning", d.info("P1128", "1C4RJFAG0FC000001", "Neon").let { it.known && !it.fromList })
    // validUntil works like validFrom: past a cited entry's last year the list fills in, if its own rows hold
    val fordP1406 = d.manufacturerEntries.getValue(Make.FORD).getValue("P1406")
    check("Ford P1406 is cited for 2004 only (so validUntil is tested)", fordP1406.validFrom == 2004 && fordP1406.validUntil == 2004)
    check("2004 Explorer P1406: the cited meaning", d.info("P1406", vinFor("1FM", 2004), "Explorer").let {
        !it.fromList && it.description == fordP1406.text })
    check("2005 Explorer P1406: the list's meaning (the cited one ends in 2004)", d.info("P1406", vinFor("1FM", 2005), "Explorer").let {
        it.fromList && it.description == "Exhaust gas recirculation (EGR) system, downstream hose off or blocked" })
    check("2005 Ford P1406 with no model: the fallback (the list rows need a model)",
        d.info("P1406", vinFor("1FM", 2005)).let { !it.known && it.description.endsWith(NOT_LISTED_FOR_THIS_CAR) })
    check("2008 Focus P1336: the list's meaning (cited only 2020–2023)", d.info("P1336", vinFor("1FA", 2008), "Focus").let {
        it.fromList && it.description.startsWith("Camshaft position (CMP) sensor/crankshaft") })
    check("2021 Ford P1336: the cited meaning (the list's rows end in 2009)", d.info("P1336", vinFor("1FA", 2021), "Focus").let {
        !it.fromList && it.known })
    // P1235 is cited for 2004–2023 (in both Ford summaries); the list's Explorer row covers 1994–2009
    val fordP1235 = d.manufacturerEntries.getValue(Make.FORD).getValue("P1235")
    check("Ford P1235 is cited for 2004–2023", fordP1235.validFrom == 2004 && fordP1235.validUntil == 2023)
    for (y in listOf(2004, 2009, 2015, 2023)) check("$y Explorer P1235: the cited meaning", d.info("P1235", vinFor("1FM", y), "Explorer").let {
        !it.fromList && it.description == fordP1235.text })
    check("2003 Explorer P1235: the list's meaning (before the cited years)", d.info("P1235", vinFor("1FM", 2003), "Explorer").let {
        it.fromList && it.description == "Fuel pump control, signal fault" })
    check("2024 Explorer P1235: the fallback (after the cited years, and the list's rows end in 2009)",
        d.info("P1235", vinFor("1FM", 2024), "Explorer").let { !it.known && it.description.endsWith(NOT_LISTED_FOR_THIS_CAR) })
    check("2005 Tahoe P1258: the list's meaning (GM's cited one is 2004 only)", d.info("P1258", vinFor("1GN", 2005), "Tahoe").let {
        it.fromList && it.description == "Engine overheating" })
    check("2004 Tahoe P1258: the cited meaning", d.info("P1258", vinFor("1GN", 2004), "Tahoe").let { !it.fromList && it.known })
    check("a cited code outside its years with no list row for the car: the fallback, not the cited text",
        d.info("P1128", vinFor("1B3", 2005)).let { !it.known && it.description.endsWith(NOT_LISTED_FOR_THIS_CAR) })
}

private fun yearsAndModels(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    // Subaru P1086: one row, 1995-2008, from the whole line-up page
    check("year-limited row holds inside its years", d.info("P1086", vinFor("JF1", 2005)).let { it.known && it.fromList })
    check("year-limited row doesn't hold after them", d.describe("P1086", vinFor("JF1", 2015)) ==
        "Subaru code for the engine or transmission $NOT_LISTED_FOR_THIS_CAR")
    check("year-limited row doesn't hold when the year can't be read", !d.info("P1086", "JF1ZZZ0ZZ00000001").known)
    check("a row with no limit (another site's list) holds whatever the year", d.info("P1020", "JA3ZZZ0ZZ00000001").let {
        it.known && it.fromList && it.source?.title == "blog.myairbags.com" })
    check("a troublecodes.net list row doesn't hold when the year can't be read", !d.info("P1021", "JA3ZZZ0ZZ00000001").known &&
        d.info("P1021", vinFor("JA3", 2005)).fromList)
    // Nissan P1031: two meanings, for overlapping model lists
    val nissan2005 = vinFor("1N4", 2005)
    check("model-limited row holds for a listed model", d.describe("P1031", nissan2005, "Maxima") ==
        "Heated oxygen sensor (HO2S) 1, heater circuit fault")
    check("two different meanings for the car: neither is shown", d.info("P1031", nissan2005, "Altima").let {
        !it.known && it.description.endsWith(NOT_LISTED_FOR_THIS_CAR) })
    check("model-limited rows are skipped without a saved model", !d.info("P1031", nissan2005).known)
    check("model-limited rows are skipped for a model they don't list", !d.info("P1031", nissan2005, "Leaf").known)
    check("model matching ignores case and spaces", d.info("P1031", nissan2005, "  MAXIMA ").known)
    // rows with models but no years hold for their page's years only (GM pages name none: up to 2009)
    check("every troublecodes.net row has years (its page's era)", allRows(d).none { it.source.title == "troublecodes.net" && it.years == null })
    check("only other sites' rows hold whatever the year", allRows(d).filter { it.years == null }.map { it.source.title }.toSet() ==
        setOf("mercedesmedic.com", "blog.myairbags.com", "gerritspeek.nl"))
    check("GM model-only row holds for its model in its page's years", d.info("P1011", vinFor("1G1", 2007), "Malibu").let {
        it.fromList && it.description.startsWith("Intake camshaft position") })
    check("GM model-only row doesn't hold for a 2023 Malibu", !d.info("P1011", vinFor("1G1", 2023), "Malibu").fromList)
    val tahoe2023 = d.makerLists.byMake.getValue(Make.GM).keys.count { d.info(it, vinFor("1GN", 2023), "Tahoe").fromList }
    val tahoe2005 = d.makerLists.byMake.getValue(Make.GM).keys.count { d.info(it, vinFor("1GN", 2005), "Tahoe").fromList }
    println("      (GM list meanings for a Tahoe: 2005 $tahoe2005, 2023 $tahoe2023)")
    check("a 2023 Tahoe gets no list meaning (GM's pages and lists stop at 2009)", tahoe2023 == 0 && tahoe2005 > 0)
    check("a 2023 Grand Cherokee gets no list meaning", d.makerLists.byMake.getValue(Make.CHRYSLER).keys.none {
        d.info(it, vinFor("1C4", 2023), "Grand Cherokee").fromList })
    // a saved "ES" (as the picker names Lexus models) matches the list's ES300, ES330…; "ES 300h" doesn't
    check("Lexus ES matches the list's ES300", d.info("P1120", vinFor("JTH", 2004), "ES").known &&
        !d.info("P1120", vinFor("JTH", 2004)).known)
    check("Lexus ES 300h doesn't match the ES300 rows", !d.info("P1120", vinFor("JTH", 2004), "ES 300h").known)
}

/** Model pages, Cummins diesel pages, and brands that share a make but not their pages. */
private fun pagesAndBrands(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    val modelPage = Regex("https://www\\.troublecodes\\.net/[^/]+/[^/]+/")
    val brandWide = setOf("/audi/audi-1995-2008/",
        "/mazda/626mx-6-b2300b2500b4000-cx-7cx-9-mazda356-millenia-2-32-5l-mpv-2-53-0l-mx-5-miata-protege-5-rx-8-tribute-1995-2009/",
        "/subaru/b9-tribeca-3-03-5l-baja-forester-impreza-legacyoutback-1995-2008/",
        "/mini/cooper-1-6l-cooper-convertible-1-6l-cooper-s-1-6l-cooper-s-convertible-1-6l-2002-2008/")
    val unlimited = allRows(d).filter { it.models == null && modelPage.matches(it.source.url) }.map { it.source.documentId }.toSet()
    check("no row from a model page lacks a model limit (except whole line-up pages)", unlimited.all { it in brandWide })
    unlimited.filter { it !in brandWide }.forEach { println("      unlimited: $it") }

    // Cummins diesel Ram pages: a saved model never names the engine
    val chrysler = d.makerLists.byMake.getValue(Make.CHRYSLER)
    val dieselUsed = chrysler.keys.flatMap { code ->
        listOf("Ram 1500", "Ram", "1500", "Ram 2500", "Ram 3500", "Dakota").flatMap { m -> (1996..2008).map { y -> Triple(code, m, y) } }
    }.filter { (code, m, y) -> d.info(code, vinFor("1D7", y), m).source?.documentId?.contains("turbo-diesel") == true }
    check("no Ram gets a Cummins diesel page's meaning", dieselUsed.isEmpty())
    dieselUsed.take(5).forEach { println("      diesel meaning: $it") }
    check("2005 Ram 1500 doesn't get P1451 (diesel particulate filter)", !d.info("P1451", vinFor("1D7", 2005), "Ram 1500").fromList)
    check("Ram ProMaster gets nothing from the Ram truck rows", chrysler.all { (code, rows) ->
        val i = d.info(code, vinFor("1D7", 2005), "Ram ProMaster")
        !i.fromList || rows.none { r -> r.text == i.description && r.models?.contains("ram") == true } })

    // other models' pages and sister brands
    data class Case(val wmi: String, val year: Int, val model: String?, val page: String)
    for (c in listOf(Case("1HG", 2000, null, "/acura/"), Case("1HG", 2000, "Civic", "/acura/"), Case("1HG", 2000, "Civic", "/acura/nsx"),
            Case("JTD", 2004, "Corolla", "/lexus/"), Case("JTD", 1996, "Corolla", "/toyota/land-cruiser"),
            Case("1N4", 2005, "Altima", "/infiniti/"), Case("KMH", 2000, "Elantra", "/kia/"), Case("KNA", 2000, "Sephia", "/hyundai/"),
            Case("1FA", 2005, "Focus", "/ford/e-series"), Case("JH4", 2000, "NSX", "/honda/"))) {
        val make = Make.fromVin(vinFor(c.wmi, c.year))!!
        val keys = MakerCodeList.savedModelKeys(c.model)
        // a row whose CSV names the car's model may link any page it was seen on; anything else from that page is wrong
        val hits = d.makerLists.byMake.getValue(make).filter { (code, rows) ->
            val i = d.info(code, vinFor(c.wmi, c.year), c.model)
            i.source?.documentId?.startsWith(c.page) == true &&
                rows.none { r -> r.source == i.source && r.text == i.description && r.brand == null && r.models.orEmpty().any { it in keys } }
        }.keys
        check("${c.year} ${c.model ?: "(no model)"} (${c.wmi}) gets nothing from ${c.page} pages the CSV doesn't name its model for", hits.isEmpty())
        if (hits.isNotEmpty()) println("      e.g. ${hits.take(3)}")
    }
    check("a 2000 NSX (JH4) gets the NSX page", d.makerLists.byMake.getValue(Make.HONDA).keys.any {
        d.info(it, vinFor("JH4", 2000), "NSX").source?.documentId?.startsWith("/acura/nsx") == true })
    check("a 2000 Civic gets the Civic pages", d.makerLists.byMake.getValue(Make.HONDA).keys.any {
        d.info(it, vinFor("1HG", 2000), "Civic").source?.documentId?.startsWith("/honda/accord-2-32") == true })
    // older Lexus prefixes (JT8: LS400, ES300, SC; JT6: RX300, LX470) are Lexus, Scion's (JTK, JTL) Toyota
    val lexusSources = d.makerLists.byMake.getValue(Make.TOYOTA).keys.mapNotNull {
        d.info(it, vinFor("JT8", 1999), "LS400").takeIf { i -> i.fromList }?.source?.documentId }
    println("      (1999 JT8 LS400: ${lexusSources.size} list meanings, from ${lexusSources.toSortedSet()})")
    check("a 1999 JT8 LS400 gets the Lexus pages' meanings", lexusSources.any { it.startsWith("/lexus") })
    check("a 1999 JT8 LS400 gets none from /toyotacodes/", lexusSources.none { it.startsWith("/toyotacodes/") })
    check("JT6 is Lexus, JTK and JTL Toyota", "JT6" in d.splitBrands.getValue("lexus") && "JT8" in d.splitBrands.getValue("lexus") &&
        listOf("JTK", "JTL").all { it in d.splitBrands.getValue("toyota") && it !in d.splitBrands.getValue("lexus") })
    check("split brands' VIN prefixes are their make's", d.splitBrands.all { (_, wmis) -> wmis.all { Make.fromVin(vinFor(it, 2005)) != null } } &&
        d.splitBrands.getValue("acura").none { it in d.splitBrands.getValue("honda") })
}

private fun newMakes(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    val samples = listOf(
        Triple(vinFor("WDD", 2012), "B1000", "Headlamp range adjustment: control unit supply voltage fault"),
        Triple(vinFor("JA3", 2008), "P1020", "Variable valve timing control performance problem"),
        Triple(vinFor("JF2", 2005), "P1086", "Intake manifold air control actuator position sensor, left, voltage low"),
        Triple(vinFor("JM1", 2005), "C1306", "Steering angle sensor"),
        Triple(vinFor("5UX", 2005), "P1001", "VVT control circuit fault, no signal, bank 1"),
    )
    for ((vin, code, text) in samples) {
        val i = d.info(code, vin)
        check("new make ${i.make}: $code from its list", i.description == text && i.known && i.fromList)
    }
    check("new makes' VIN prefixes", listOf("JN1" to Make.NISSAN, "JNK" to Make.NISSAN, "WDB" to Make.MERCEDES, "4JG" to Make.MERCEDES,
        "WBA" to Make.BMW, "5UX" to Make.BMW, "WMW" to Make.MINI, "JM1" to Make.MAZDA, "4F2" to Make.MAZDA,
        "JA4" to Make.MITSUBISHI, "JF1" to Make.SUBARU, "4S4" to Make.SUBARU).all { (wmi, make) -> Make.fromVin(vinFor(wmi, 2005)) == make })
    // European VINs: the 10th character needn't be the year, so rows limited by year don't hold
    check("a European Mini (WMW) gets no year-limited Mini page row", !d.info("P1540", vinFor("WMW", 2005)).known)
    check("a US-built X5 (5UX) gets the BMW page for its model and years", d.info("P1500", vinFor("5UX", 2001), "X5").let {
        !it.known || it.source?.documentId?.startsWith("/bmw/") == true })
    check("a European BMW gets no troublecodes.net row (they're all limited to years)", !d.info("P1001", vinFor("WBA", 2005)).known)
    check("a European Mercedes still gets its list (mercedesmedic.com rows have no year limit)", d.info("B1000", vinFor("WDD", 2005)).fromList)
    check("BMW list row not on a Mini", !d.info("P1001", vinFor("WMW", 2005)).known)
    val vwCited = d.manufacturerEntries.getValue(Make.VOLKSWAGEN).keys
    val audiPageCode = d.makerLists.byMake.getValue(Make.VOLKSWAGEN).entries
        .first { (code, rows) -> code !in vwCited && rows.size == 1 && rows[0].source.documentId == "/audi/audi-1995-2008/" }.key
    check("a US-built VW gets the Audi page (shared VAG codes): $audiPageCode", d.info(audiPageCode, vinFor("3VW", 2005)).fromList)
    check("a European VW or Audi doesn't without a saved year (its VIN year isn't trusted)", !d.info(audiPageCode, vinFor("WVW", 2005)).known &&
        !d.info(audiPageCode, vinFor("WAU", 2005)).known)
    check("VW's cited P1250 still beats the VW/Audi list", d.info("P1250", vinFor("WVW", 2005)).let { it.known && !it.fromList })
    savedYear(d, audiPageCode, check)
}

/** The saved model year stands in for a VIN year that can't be trusted or read, never for one that can. */
private fun savedYear(d: DtcDescriptions, audiPageCode: String, check: (String, Boolean) -> Unit) {
    val usMeaning = d.describe(audiPageCode, vinFor("3VW", 2005))
    // the VIN's 10th character says 2015 here: it's ignored for a European VIN, the saved year used instead
    val audi = vinFor("WAU", 2015)
    check("a 2005 Audi with saved year 2005 gets the VW/Audi list", d.info(audiPageCode, audi, year = 2005).let {
        it.fromList && it.description == usMeaning })
    check("the same Audi with no saved year gets nothing", !d.info(audiPageCode, audi).known)
    check("the same Audi with a saved year past the page's era gets nothing", !d.info(audiPageCode, audi, year = 2015).known)
    check("a European VW with saved year 2005 gets it too", d.info(audiPageCode, vinFor("WVW", 2015), year = 2005).fromList)
    val audiCount = d.makerLists.byMake.getValue(Make.AUDI).keys.count { d.info(it, audi, year = 2005).fromList }
    check("a 2005 Audi with its saved year gets most of the list ($audiCount)", audiCount > 600)
    val miniCount = d.makerLists.byMake.getValue(Make.MINI).keys.count { d.info(it, vinFor("WMW", 2015), year = 2005).fromList }
    check("a 2005 Mini with its saved year gets the Mini page ($miniCount)", miniCount > 0)
    // a trusted VIN year wins over a wrongly typed one
    check("a 2005 US-built VW typed as 2015 still gets the list", d.info(audiPageCode, vinFor("3VW", 2005), year = 2015).fromList)
    check("a 2015 US-built VW typed as 2005 still gets nothing", !d.info(audiPageCode, vinFor("3VW", 2015), year = 2005).known)
    check("2007 Malibu typed as 2023: the VIN's year holds", d.info("P1011", vinFor("1G1", 2007), "Malibu", 2023).fromList)
    // a VIN whose year can't be read (10th character 0) uses the saved year for the list, not for cited entries
    val noYear = "1B3ZZZ0ZZ00000001"
    check("Chrysler VIN with no readable year + saved 2005 Neon: the list's P1128", d.info("P1128", noYear, "Neon", 2005).let {
        it.fromList && it.description == "Closed loop fuel control not achieved, bank 1" })
    check("the same VIN with no saved year: the fallback", !d.info("P1128", noYear, "Neon").known)
    check("a saved year doesn't make a cited entry hold (the cited tables go by the VIN)",
        d.info("P1128", noYear, "Neon", 2015).let { !it.known })
}

private fun safetyRules(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    val ford = d.makerLists.byMake.getValue(Make.FORD).keys
    check("European Ford (WF0) gets no list meaning", ford.none { d.info(it, vinFor("WF0", 2005), "Focus").known })
    val gm = d.makerLists.byMake.getValue(Make.GM).keys
    check("Daewoo-era Chevrolet (KL1, 2008) gets no list meaning", gm.none { d.info(it, vinFor("KL1", 2008), "Aveo").known })
    check("2015 Korean-built Chevrolet gets no GM list row either (past the lists' 2009 era)", gm.none { d.info(it, vinFor("KL1", 2015)).fromList })
    check("a 2005 US-built Chevrolet does get GM's list", gm.any { d.info(it, vinFor("1G1", 2005)).fromList })
    for (vin in listOf("W0L0AHL3555000001", "W0VBD8EH0LG000001", "VXKUHZKXZL4000001")) {
        check("Opel/Vauxhall ($vin) gets no GM list meaning", gm.none { d.info(it, vin, "Malibu").known })
    }
    for ((name, vin) in listOf("Skoda" to "TMBZZZ1Z0F0000001", "Seat" to "VSSZZZ5FZJR000001")) {
        check("$name gets no VW/Audi list meaning", d.makerLists.byMake.getValue(Make.VOLKSWAGEN).keys.none { d.info(it, vin).known })
    }
    val hk = d.makerLists.byMake.getValue(Make.HYUNDAI_KIA).keys
    for (wmi in listOf("TMA", "MAL", "U5Y")) {
        check("Hyundai/Kia built outside North America ($wmi) gets no list meaning", hk.none { d.info(it, vinFor(wmi, 2005), "Elantra").known })
    }
    // Toyotas from Thailand, Indonesia, South Africa and Turkey, Fords from Turkey: other markets' cars
    val toyota = d.makerLists.byMake.getValue(Make.TOYOTA).keys
    check("a 1999 MR0 Hilux gets nothing", toyota.none { d.info(it, vinFor("MR0", 1999), "Hilux", 1999).known })
    for (wmi in listOf("MR0", "MHF", "AHT", "NMT")) {
        check("Toyota built outside North America ($wmi): named Toyota/Lexus, no table or list meaning",
            Make.fromVin(vinFor(wmi, 2005)) == Make.TOYOTA &&
                (toyota + d.manufacturerEntries.getValue(Make.TOYOTA).keys).none { d.info(it, vinFor(wmi, 2005), "Corolla", 2005).known })
    }
    check("Turkish-built Ford (NM0): named Ford, no table or list meaning", Make.fromVin(vinFor("NM0", 2005)) == Make.FORD &&
        (ford + d.manufacturerEntries.getValue(Make.FORD).keys).none { d.info(it, vinFor("NM0", 2005), "Transit Connect", 2005).known })
    check("a US-market Hyundai still gets the list", hk.any { d.info(it, vinFor("KMH", 2005)).fromList })
}

private fun flagsAndSources(d: DtcDescriptions, check: (String, Boolean) -> Unit) {
    val i = d.info("B1000", vinFor("WDD", 2012))
    check("list Info: known, maker-specific, make, fromList", i.known && i.manufacturerSpecific && i.make == "Mercedes-Benz" && i.fromList)
    check("list Info source: site, page path, link, date", i.source == DtcDescriptions.DtcSource("mercedesmedic.com", "/faultcodes/",
        "https://www.mercedesmedic.com/faultcodes/", d.LISTS_READ))
    check("every list row's source is an https page with a site and a path", allRows(d).all {
        it.source.url.startsWith("https://") && it.source.title.isNotBlank() && it.source.documentId.startsWith("/") })
    check("cited Info isn't fromList", !d.info("P1349", "JTDBR32E720123456").fromList)
    check("fallbacks and generic codes aren't fromList", !d.info("P1999", "JTDBR32E720123456").fromList && !d.info("P0420").fromList &&
        !d.info("P1031", vinFor("1N4", 2005), "Altima").fromList)
    check("a code no table or list has keeps the plain fallback", d.describe("P1999", vinFor("WDD", 2012)) ==
        "Mercedes-Benz code for the engine or transmission (this code isn't in the app's list)")
}

/** How many of each make's list codes a car can use, for the report: model year 2005, without a saved model. */
private fun usablePerMake(d: DtcDescriptions) {
    val wmi = mapOf(Make.TOYOTA to "JTD", Make.HONDA to "1HG", Make.FORD to "1FA", Make.GM to "1G1", Make.CHRYSLER to "1B3",
        Make.HYUNDAI_KIA to "KMH", Make.NISSAN to "1N4", Make.VOLKSWAGEN to "3VW", Make.AUDI to "WAU", Make.MERCEDES to "WDB",
        Make.BMW to "WBA", Make.MINI to "WMW", Make.MAZDA to "JM1", Make.MITSUBISHI to "JA3", Make.SUBARU to "JF1")
    for ((make, codes) in d.makerLists.byMake.toSortedMap()) {
        val vin = vinFor(wmi.getValue(make), 2005)
        val rows = codes.values.sumOf { it.size }
        val noModel = codes.keys.count { d.info(it, vin).fromList }
        val savedYear = codes.keys.count { d.info(it, vin, year = 2005).fromList }
        val modelOnly = codes.count { (_, r) -> r.all { it.models != null } }
        val never = codes.values.flatten().count { it.models?.isEmpty() == true }
        println("      (${make.label}: $rows rows, ${codes.size} codes; a 2005 ${wmi[make]} car with no saved model gets $noModel, " +
            "$savedYear with its year saved; $modelOnly codes need a model; $never rows never used)")
    }
}
