package com.obdreader.app

import java.time.Year

/**
 * Plain-English descriptions of fault codes (DTCs).
 *
 * Generic (SAE J2012) codes mean the same on every car, so most are listed here; many come in
 * regular families (one per cylinder, per sensor, per bank) and are generated. Codes set by the car
 * maker (P1xxx, P30xx–P33xx, B/C/U 1xxx and 2xxx) mean different things per brand: they're only
 * described when the make is known from the VIN, from a maker document or the maker code lists.
 * Anything else gets a fallback that says which system it belongs to and that it isn't in the list.
 *
 * Maker codes come in two tiers. First the cited tables below ([MANUFACTURER]); then, only when no cited
 * entry holds for the code on the car, the maker code lists ([MakerCodeList], from the repo's maker-codes
 * CSVs), whose meanings come mostly from code-lookup websites: the owner chose to use them, and their
 * descriptions are marked [Info.fromList] so screens can show them more quietly.
 *
 * Rule for the cited tables: every description is written in the app's own short, plain words from
 * a free public maker document (Ford's OBD System Operation Summaries, GM's public OBD-II diagnostic
 * parameter tables) or a maker's service bulletin as filed with NHTSA, and every entry records that
 * document as its [DtcSource]. The code's meaning is taken as fact; the wording is never copied. Never
 * take a cited table's descriptions from code-lookup websites (those belong in the lists), copies of
 * manuals on document-sharing sites, unlicensed or GPL code lists, or paid service portals. Keep each table to codes that turn up in real bulletins,
 * not whole ranges, and leave a code out when its meaning differs between the brand's models.
 * European-only makes (Opel/Vauxhall, Skoda, Seat, Peugeot/Citroën, Renault) have no table or list and get
 * the fallback; GM's table never applies to Opel/Vauxhall, whose VINs aren't GM's here. Some cited entries hold
 * only for the model years (VIN position 10) their source covers: Chrysler's from their bulletin's first year,
 * the Ford and GM summary documents' for those documents' years (Ford codes in both its 2004 and 2020–2023
 * summaries with the same meaning for 2004–2023), Kia P1326 for its bulletin's; outside those
 * years the list may fill in. European-built Fords and older Korean-built Chevrolets keep their make's name but
 * not its table or list. A list row limited to model years or models holds only when the car's model year
 * (from the VIN, or the saved year where the VIN's can't be trusted or read) or saved model says so; when the rows
 * that hold disagree, none is shown.
 *
 * Pure (no Android). Safe to call from any thread. The lists are read once: in the background at start-up
 * ([preloadLists]), or else on first use; rows that break the format are skipped and logged.
 */
object DtcDescriptions {

    /** What the app knows about one code. */
    data class Info(
        /** The code as normalised (upper case, no spaces). */
        val code: String,
        /** One plain line: the description, or a fallback naming the system. */
        val description: String,
        /** True if the description is specific to this code (from the list), false for a fallback. */
        val known: Boolean,
        /** True for a code whose meaning is set by the car maker, not by the standard. */
        val manufacturerSpecific: Boolean,
        /** The make the description applies to (only for a known manufacturer-specific code). */
        val make: String?,
        /**
         * Where the description comes from (only for a known manufacturer-specific code): the maker document, or
         * for a [fromList] description the lookup site's page.
         */
        val source: DtcSource? = null,
        /**
         * True when the description comes from the maker code lists (mostly code-lookup websites) rather than a
         * cited maker document: less certain, so worth showing more quietly. Always false when [known] is false.
         */
        val fromList: Boolean = false,
    )

    /**
     * A maker document a manufacturer-specific description was written from, or for a list description the
     * lookup page it came from.
     * @property title what the document is, e.g. "Toyota service bulletin T-SB-0058-13 Rev, 11 Dec 2014"; for a
     *   list row the site's name, e.g. "troublecodes.net"
     * @property documentId how to find it: a bulletin number with its NHTSA ID, or the document's own name; for a
     *   list row the page's path, e.g. "/fordcodes/"
     * @property url where it can be read (for older bulletins NHTSA only publishes the summary, in its
     *   manufacturer-communications data file, under the NHTSA ID)
     * @property read when its link and the code meanings taken from it were last checked (ISO date); for a list
     *   row, when the lists were last changed
     * @property linkIsDocument false when [url] is NHTSA's zipped data file rather than the document itself:
     *   show [documentId] as text to look up instead of linking the file
     */
    data class DtcSource(
        val title: String,
        val documentId: String,
        val url: String,
        val read: String,
        val linkIsDocument: Boolean = true,
    )

    private val CODE = Regex("[PCBU][0-3][0-9A-F]{3}")

    /** End of every fallback for a code the app has no description of. */
    private const val NOT_LISTED = "this code isn't in the app's list"

    /**
     * The description to show for [code] (case and spaces are ignored).
     * @param vin the car's VIN, if known: needed to describe manufacturer-specific codes. Pass the VIN
     * of the car the code came from (for saved checks, the record's own VIN), not the current car's.
     * @param model the saved model of that same car (`Car.model`), if any: some list meanings hold only for
     * certain models, and without it those are skipped.
     * @param year the saved model year of that same car (`Car.year`), if any: list meanings limited to model years
     * use it when the VIN's own year can't be read or can't be trusted (a car built in Europe, VIN starting S to Z).
     * A VIN year that can be trusted always wins over it; the cited tables go by the VIN alone.
     */
    fun describe(code: String, vin: String? = null, model: String? = null, year: Int? = null): String =
        info(code, vin, model, year).description

    /** Like [describe], plus whether the code was found, whether it's manufacturer-specific, and where it's from. */
    fun info(code: String, vin: String? = null, model: String? = null, year: Int? = null): Info {
        val c = code.filterNot { it.isWhitespace() }.uppercase()
        if (!CODE.matches(c)) return Info(c, "Not a valid fault code", known = false, manufacturerSpecific = false, make = null)
        if (isReserved(c)) return Info(c, "Reserved code (not defined by the standard)", known = false, manufacturerSpecific = false, make = null)
        if (!isManufacturerSpecific(c)) {
            GENERIC[c]?.let { return Info(c, it, known = true, manufacturerSpecific = false, make = null) }
            return Info(c, "${area(c)} fault ($NOT_LISTED)", known = false, manufacturerSpecific = false, make = null)
        }
        val make = Make.fromVin(vin)
        if (make == null || vin == null) {
            return Info(c, "Code set by the car maker for the ${makerArea(c)}; its meaning depends on the make",
                known = false, manufacturerSpecific = true, make = null)
        }
        val listed = MANUFACTURER[make]?.get(c)
        val vinYear = modelYear(vin)
        val tableCovers = tableCoversCar(vin, vinYear)
        val entry = listed?.takeIf { tableCovers && holdsFor(it, vinYear) }
        if (entry != null) {
            return Info(c, entry.text, known = true, manufacturerSpecific = true, make = make.label, source = entry.source)
        }
        // second tier: the lists, only where no cited entry holds for this car (one outside its own years doesn't)
        val listRows = lists.byMake[make]?.get(c).orEmpty()
        val wmi = vin.trim().uppercase().take(3)
        val brandRows = listRows.filter { brandHas(it.brand, wmi) }
        val row = if (tableCovers) MakerCodeList.meaning(brandRows, listYear(vin, vinYear, year), model) else null
        if (row != null) {
            return Info(c, row.text, known = true, manufacturerSpecific = true, make = make.label, source = row.source,
                fromList = true)
        }
        // When the make's table and list are off for this car (its VIN prefix or model year), or have this code only
        // for other model years or models, or disagree on it, the code may well be known for the make's other cars:
        // say it's this car's gap.
        val notListed = if (tableCovers && listed == null && listRows.isEmpty()) NOT_LISTED else "$NOT_LISTED for this car"
        return Info(c, "${make.label} code for the ${makerArea(c)} ($notListed)",
            known = false, manufacturerSpecific = true, make = make.label)
    }

    /** P1xxx, P30xx–P33xx and B/C/U 1xxx–2xxx are defined by each maker; the rest by SAE (J2012). */
    internal fun isManufacturerSpecific(c: String): Boolean = when (c[0]) {
        'P' -> c[1] == '1' || (c[1] == '3' && c[2] in '0'..'3')
        else -> c[1] == '1' || c[1] == '2'
    }

    /** Ranges the standard keeps for later: P35xx–P3Fxx and B/C/U 3xxx (U3FFF is what FF filler decodes to). */
    private fun isReserved(c: String): Boolean = c[1] == '3' && (c[0] != 'P' || c[2] !in '0'..'4')

    /** For a maker's code only the letter is standard: its other digits mean what the maker chose. */
    private fun makerArea(c: String): String = when (c[0]) {
        'B' -> "body"; 'C' -> "chassis"; 'U' -> "network"; else -> "engine or transmission"
    }

    /** The system a generic code belongs to, from its letter and (for P codes) its third character. */
    private fun area(c: String): String = when (c[0]) {
        'B' -> "Body"
        'C' -> "Chassis"
        'U' -> "Network"
        else -> when (c[1]) {
            '0' -> when (c[2]) {
                '0', '1', '2' -> "Fuel and air system"
                '3' -> "Ignition or misfire"
                '4' -> "Emission controls"
                '5' -> "Speed and idle control"
                '6' -> "Control module"
                '7', '8', '9' -> "Transmission"
                else -> "Hybrid system" // P0A–P0F
            }
            '2' -> when (c[2]) {
                '0', '1', '2', '9', 'A' -> "Fuel and air system" // P2A: O2 sensors
                '3' -> "Ignition"
                '4' -> "Emission controls"
                '5' -> "Auxiliary inputs"
                '6' -> "Control module"
                '7', '8' -> "Transmission"
                else -> "Engine"
            }
            else -> "Cylinder deactivation" // P34xx (the rest of P3 is the maker's or reserved)
        }
    }

    // ------------------------------------------------------------------ generic codes

    /** Every generic code the app describes. Built once; listed entries win over generated ones. */
    internal val GENERIC: Map<String, String> by lazy { generated() + LISTED.toMap() }

    /**
     * A P0 code from its number, read as decimal like the codes themselves (310 → P0310). Not
     * String.format: that uses the phone's digits, which aren't 0–9 in Persian or Arabic.
     */
    private fun p(n: Int) = "P" + n.toString().padStart(4, '0')
    private val CYLINDERS = 1..12

    /** "Circuit / range / low / high / intermittent", the usual five codes for one sensor. */
    private fun MutableMap<String, String>.sensor(first: Int, name: String) {
        put(p(first), "$name circuit")
        put(p(first + 1), "$name range/performance")
        put(p(first + 2), "$name circuit low")
        put(p(first + 3), "$name circuit high")
        put(p(first + 4), "$name circuit intermittent")
    }

    private fun generated(): Map<String, String> = buildMap {
        for (n in CYLINDERS) {
            put(p(300 + n), "Cylinder $n misfire detected")
            put(p(200 + n), "Cylinder $n injector circuit")
            put(p(350 + n), "Ignition coil ${'A' + n - 1} primary/secondary circuit")
        }
        // P0261 onwards: injector circuit low, high, contribution/balance for cylinders 1–8
        for (n in 1..8) {
            val first = 261 + 3 * (n - 1)
            put(p(first), "Cylinder $n injector circuit low")
            put(p(first + 1), "Cylinder $n injector circuit high")
            put(p(first + 2), "Cylinder $n contribution/balance")
        }
        // O2 sensors: each bank/sensor has six codes in a row
        val o2 = listOf(130 to "bank 1 sensor 1", 136 to "bank 1 sensor 2", 142 to "bank 1 sensor 3",
            150 to "bank 2 sensor 1", 156 to "bank 2 sensor 2", 162 to "bank 2 sensor 3")
        for ((first, where) in o2) {
            put(p(first), "O2 sensor circuit ($where)")
            put(p(first + 1), "O2 sensor low voltage ($where)")
            put(p(first + 2), "O2 sensor high voltage ($where)")
            put(p(first + 3), "O2 sensor slow response ($where)")
            put(p(first + 4), "O2 sensor no activity detected ($where)")
            put(p(first + 5), "O2 sensor heater circuit ($where)")
        }
        sensor(70, "Outside air temperature sensor")
        sensor(100, "Mass air flow (MAF) sensor")
        sensor(105, "Manifold pressure (MAP) / barometric sensor")
        sensor(110, "Intake air temperature sensor")
        sensor(115, "Coolant temperature sensor")
        sensor(120, "Throttle/pedal position sensor A")
        sensor(180, "Fuel temperature sensor A")
        sensor(190, "Fuel rail pressure sensor")
        sensor(195, "Engine oil temperature sensor")
        sensor(220, "Throttle/pedal position sensor B")
        sensor(335, "Crankshaft position sensor A")
        sensor(340, "Camshaft position sensor A (bank 1)")
        sensor(345, "Camshaft position sensor A (bank 2)")
        sensor(450, "EVAP pressure sensor")
        sensor(520, "Engine oil pressure sensor/switch")
        sensor(530, "A/C refrigerant pressure sensor")
        sensor(710, "Transmission fluid temperature sensor A")
    }

    /** Single generic codes, in number order. */
    private val LISTED = listOf(
        "P0010" to "Camshaft position actuator A circuit (bank 1)",
        "P0011" to "Camshaft A timing over-advanced or system performance (bank 1)",
        "P0012" to "Camshaft A timing over-retarded (bank 1)",
        "P0013" to "Camshaft position actuator B circuit (bank 1)",
        "P0014" to "Camshaft B timing over-advanced or system performance (bank 1)",
        "P0015" to "Camshaft B timing over-retarded (bank 1)",
        "P0016" to "Crankshaft/camshaft A position correlation (bank 1)",
        "P0017" to "Crankshaft/camshaft B position correlation (bank 1)",
        "P0018" to "Crankshaft/camshaft A position correlation (bank 2)",
        "P0019" to "Crankshaft/camshaft B position correlation (bank 2)",
        "P0020" to "Camshaft position actuator A circuit (bank 2)",
        "P0021" to "Camshaft A timing over-advanced or system performance (bank 2)",
        "P0022" to "Camshaft A timing over-retarded (bank 2)",
        "P0030" to "O2 sensor heater control circuit (bank 1 sensor 1)",
        "P0036" to "O2 sensor heater control circuit (bank 1 sensor 2)",
        "P0050" to "O2 sensor heater control circuit (bank 2 sensor 1)",
        "P0056" to "O2 sensor heater control circuit (bank 2 sensor 2)",
        "P0068" to "Manifold pressure / air flow and throttle position don't agree",
        "P0069" to "Manifold pressure and barometric pressure don't agree",
        "P0087" to "Fuel rail/system pressure too low",
        "P0088" to "Fuel rail/system pressure too high",
        "P0089" to "Fuel pressure regulator 1 performance",
        "P0090" to "Fuel pressure regulator 1 control circuit",
        "P0125" to "Coolant temp too low for closed-loop fuel control",
        "P0126" to "Coolant temp too low for stable operation",
        "P0128" to "Coolant thermostat (temp below regulating temperature)",
        "P0170" to "Fuel trim malfunction (bank 1)",
        "P0171" to "System too lean (bank 1)",
        "P0172" to "System too rich (bank 1)",
        "P0173" to "Fuel trim malfunction (bank 2)",
        "P0174" to "System too lean (bank 2)",
        "P0175" to "System too rich (bank 2)",
        "P0217" to "Engine overheat condition",
        "P0218" to "Transmission fluid overheat condition",
        "P0219" to "Engine overspeed condition",
        "P0230" to "Fuel pump primary circuit",
        "P0234" to "Turbo/supercharger overboost",
        "P0236" to "Turbo boost sensor A range/performance",
        "P0237" to "Turbo boost sensor A circuit low",
        "P0238" to "Turbo boost sensor A circuit high",
        "P0299" to "Turbo/supercharger underboost",
        "P0300" to "Random/multiple cylinder misfire detected",
        "P0313" to "Misfire detected with low fuel",
        "P0316" to "Misfire detected on startup (first 1000 revolutions)",
        "P0325" to "Knock sensor 1 circuit (bank 1 or single sensor)",
        "P0326" to "Knock sensor 1 range/performance (bank 1 or single sensor)",
        "P0327" to "Knock sensor 1 circuit low (bank 1 or single sensor)",
        "P0328" to "Knock sensor 1 circuit high (bank 1 or single sensor)",
        "P0330" to "Knock sensor 2 circuit (bank 2)",
        "P0332" to "Knock sensor 2 circuit low (bank 2)",
        "P0333" to "Knock sensor 2 circuit high (bank 2)",
        "P0339" to "Crankshaft position sensor A circuit intermittent",
        "P0380" to "Glow plug/heater circuit A",
        "P0400" to "EGR flow malfunction",
        "P0401" to "EGR flow insufficient",
        "P0402" to "EGR flow excessive",
        "P0403" to "EGR control circuit",
        "P0404" to "EGR control circuit range/performance",
        "P0405" to "EGR sensor A circuit low",
        "P0406" to "EGR sensor A circuit high",
        "P0410" to "Secondary air injection system",
        "P0411" to "Secondary air injection incorrect flow",
        "P0420" to "Catalyst efficiency below threshold (bank 1)",
        "P0421" to "Warm-up catalyst efficiency below threshold (bank 1)",
        "P0430" to "Catalyst efficiency below threshold (bank 2)",
        "P0431" to "Warm-up catalyst efficiency below threshold (bank 2)",
        "P0440" to "EVAP emission control system malfunction",
        "P0441" to "EVAP system incorrect purge flow",
        "P0442" to "EVAP system leak detected (small)",
        "P0443" to "EVAP purge control valve circuit",
        "P0446" to "EVAP vent control circuit",
        "P0449" to "EVAP vent valve/solenoid circuit",
        "P0455" to "EVAP system leak detected (large) — check fuel cap",
        "P0456" to "EVAP system leak detected (very small)",
        "P0457" to "EVAP system leak detected (fuel cap loose or off)",
        "P0480" to "Cooling fan 1 control circuit",
        "P0481" to "Cooling fan 2 control circuit",
        "P0496" to "EVAP system high purge flow",
        "P0500" to "Vehicle speed sensor A",
        "P0501" to "Vehicle speed sensor A range/performance",
        "P0502" to "Vehicle speed sensor A circuit low",
        "P0505" to "Idle air control system malfunction",
        "P0506" to "Idle speed lower than expected",
        "P0507" to "Idle speed higher than expected",
        "P0560" to "System voltage malfunction",
        "P0562" to "System voltage low",
        "P0563" to "System voltage high",
        "P0524" to "Engine oil pressure too low",
        "P0534" to "A/C refrigerant charge loss",
        "P0571" to "Brake switch A circuit",
        "P0600" to "Serial communication link malfunction",
        "P0601" to "Control module memory checksum error",
        "P0602" to "Control module programming error",
        "P0603" to "Control module keep-alive memory error",
        "P0604" to "Control module RAM error",
        "P0605" to "Control module ROM error",
        "P0606" to "Control module processor fault",
        "P0607" to "Control module performance",
        "P0620" to "Generator (alternator) control circuit",
        "P0627" to "Fuel pump A control circuit open",
        "P0641" to "Sensor reference voltage A circuit open",
        "P0650" to "Check-engine light (MIL) control circuit",
        "P0700" to "Transmission control system malfunction (read the transmission computer's codes)",
        "P0705" to "Transmission range sensor circuit (PRNDL input)",
        "P0706" to "Transmission range sensor range/performance",
        "P0715" to "Input/turbine speed sensor A circuit",
        "P0716" to "Input/turbine speed sensor A range/performance",
        "P0717" to "Input/turbine speed sensor A no signal",
        "P0720" to "Output speed sensor circuit",
        "P0721" to "Output speed sensor range/performance",
        "P0722" to "Output speed sensor no signal",
        "P0730" to "Incorrect gear ratio",
        "P0731" to "Gear 1 incorrect ratio",
        "P0732" to "Gear 2 incorrect ratio",
        "P0733" to "Gear 3 incorrect ratio",
        "P0734" to "Gear 4 incorrect ratio",
        "P0735" to "Gear 5 incorrect ratio",
        "P0740" to "Torque converter clutch circuit",
        "P0741" to "Torque converter clutch performance or stuck off",
        "P0750" to "Shift solenoid A",
        "P0755" to "Shift solenoid B",
        "P0760" to "Shift solenoid C",
        "P0765" to "Shift solenoid D",
        "P2002" to "Diesel particulate filter efficiency below threshold (bank 1)",
        "P2096" to "Post-catalyst fuel trim too lean (bank 1)",
        "P2097" to "Post-catalyst fuel trim too rich (bank 1)",
        "P2098" to "Post-catalyst fuel trim too lean (bank 2)",
        "P2099" to "Post-catalyst fuel trim too rich (bank 2)",
        "P2101" to "Throttle actuator control motor circuit range/performance",
        "P2119" to "Throttle actuator control throttle body range/performance",
        "P2135" to "Throttle/pedal position sensor A/B voltage correlation",
        "P2138" to "Throttle/pedal position sensor D/E voltage correlation",
        "P2181" to "Cooling system performance",
        "P2187" to "System too lean at idle (bank 1)",
        "P2188" to "System too rich at idle (bank 1)",
        "P2189" to "System too lean at idle (bank 2)",
        "P2190" to "System too rich at idle (bank 2)",
        "P2195" to "O2 sensor signal stuck lean (bank 1 sensor 1)",
        "P2196" to "O2 sensor signal stuck rich (bank 1 sensor 1)",
        "P2197" to "O2 sensor signal stuck lean (bank 2 sensor 1)",
        "P2198" to "O2 sensor signal stuck rich (bank 2 sensor 1)",
        "P2270" to "O2 sensor signal stuck lean (bank 1 sensor 2)",
        "P2271" to "O2 sensor signal stuck rich (bank 1 sensor 2)",
        "P2272" to "O2 sensor signal stuck lean (bank 2 sensor 2)",
        "P2273" to "O2 sensor signal stuck rich (bank 2 sensor 2)",
        "P2279" to "Intake air system leak",
        "P2463" to "Diesel particulate filter soot accumulation",
        "P2A00" to "O2 sensor circuit range/performance (bank 1 sensor 1)",
        "P2A03" to "O2 sensor circuit range/performance (bank 2 sensor 1)",
        // tyre pressure monitoring (Dtc.System.TYRES; sources in docs/tpms-research.md): C0077 and C0083 from SAE J2012
        // (Dec 2007), the sensor block from GM's service information (the wheel order is GM's)
        "C0077" to "Low tyre pressure",
        "C0083" to "Tyre pressure warning light fault",
        "C0750" to "Tyre pressure sensor fault (left front on GM cars)",
        "C0755" to "Tyre pressure sensor fault (right front on GM cars)",
        "C0760" to "Tyre pressure sensor fault (left rear on GM cars)",
        "C0765" to "Tyre pressure sensor fault (right rear on GM cars)",
        "C0775" to "Tyre pressure sensors not learned to their wheels",
        "U0001" to "High-speed CAN communication bus",
        "U0073" to "Control module communication bus off",
        "U0100" to "Lost communication with engine computer (ECM/PCM)",
        "U0101" to "Lost communication with transmission computer (TCM)",
        "U0121" to "Lost communication with ABS module",
        "U0122" to "Lost communication with vehicle dynamics (stability) module",
        "U0126" to "Lost communication with steering angle sensor module",
        "U0127" to "Lost communication with tyre pressure monitor module",
        "U0131" to "Lost communication with power steering module",
        "U0140" to "Lost communication with body control module",
        "U0151" to "Lost communication with airbag (restraints) module",
        "U0155" to "Lost communication with instrument cluster",
        "U0164" to "Lost communication with HVAC (climate) module",
        "U0401" to "Invalid data received from engine computer (ECM/PCM)",
        "U0430" to "Invalid data received from tyre pressure monitor module",
    )

    // ------------------------------------------------------------------ manufacturer-specific codes

    /** Car makes the app can tell from a VIN, for manufacturer-specific codes. */
    enum class Make(val label: String, vararg val wmi: String) {
        // Full three-character codes only: two-character prefixes like "2C" or "JH" also match other
        // makers' plants (a Canadian Chevrolet, a Mexican Honda, Hino trucks).
        TOYOTA("Toyota/Lexus", "JTD", "JTE", "JTH", "JTJ", "JTK", "JTL", "JTM", "JTN", "JT2", "JT3", "JT4", "JT6", "JT8",
            "4T1", "4T3", "5TD", "5TF", "5TB", "5TE", "5YF", "3TM", "58A", "2T1", "2T2", "2T3", "SB1", "VNK", "NMT", "MR0", "MHF", "AHT"),
        HONDA("Honda/Acura", "JHM", "JHL", "JH4", "1HG", "2HG", "2HK", "2HN", "3HG", "3CZ", "5FN", "5J6", "5J8", "7FA", "19X", "19U",
            "SHH", "SHS"),
        FORD("Ford/Lincoln", "1FA", "1FB", "1FC", "1FD", "1FM", "1FT", "1LN", "1ZV", "2FA", "2FM", "2FT", "3FA", "3FM", "3FT", "3LN", "5LM", "NM0",
            "WF0"),
        // Opel/Vauxhall (W0L, W0V, VXK…) are deliberately not here: their codes aren't GM's.
        GM("GM (Chevrolet, GMC, Buick, Cadillac)", "1G1", "1G4", "1G6", "1GB", "1GC", "1GD", "1GK", "1GN", "1GT", "1GY",
            "2G1", "2G4", "2GK", "2GT", "2CN", "3G1", "3GC", "3GK", "3GN", "3GT", "KL1", "KL4", "KL7", "KL8"),
        CHRYSLER("Chrysler/Dodge/Jeep/Ram", "1C3", "1C4", "1C6", "1C8", "2A4", "2A8", "2C3", "2C4", "3C4", "3C6", "3C7",
            "1B3", "1B4", "1B7", "1D4", "1D7", "1J4", "1J8", "2B3", "2D4", "3D7"),
        HYUNDAI_KIA("Hyundai/Kia", "KMH", "KM8", "5NP", "5NM", "KNA", "KND", "5XY", "3KP", "U5Y", "TMA", "MAL"),
        VOLKSWAGEN("Volkswagen", "WVW", "WVG", "1VW", "3VW", "3VV"),
        AUDI("Audi", "WAU", "WA1", "WUA"),
        // Makes with a list only, at the Japanese and North American plants whose cars the lists' pages cover
        // (European-plant Nissans, SJN and VSK, aren't here).
        NISSAN("Nissan/Infiniti", "JN1", "JN8", "1N4", "1N6", "5N1", "3N1", "JNK", "JNR", "5N3"),
        MERCEDES("Mercedes-Benz", "WDB", "WDC", "WDD", "4JG", "55S", "W1K", "W1N"),
        // BMW and Mini share a list file but not its pages: the Mini Cooper page (2002–2008, a Chrysler-built
        // engine) is Mini's only; the BMW page and list are BMW's only
        BMW("BMW", "WBA", "WBS", "WBX", "WBY", "4US", "5UX", "5YM"),
        MINI("Mini", "WMW", "WMZ"),
        MAZDA("Mazda", "JM1", "JM3", "1YV", "4F2", "4F4", "3MZ"),
        MITSUBISHI("Mitsubishi", "JA3", "JA4", "4A3", "4A4", "ML3"),
        SUBARU("Subaru", "JF1", "JF2", "4S3", "4S4");

        companion object {
            /** The make from the VIN's first characters (its world manufacturer code), or null. */
            fun fromVin(vin: String?): Make? {
                val v = vin?.trim()?.uppercase()?.takeIf { it.length == 17 } ?: return null
                return entries.firstOrNull { make -> v.take(3) in make.wmi }
            }
        }
    }

    /** One maker's description and the document it was written from. */
    internal class MakerCode(val text: String, val source: DtcSource, val validFrom: Int?, val validUntil: Int?)

    /**
     * Whether the make's code table covers the car with [vin] (model [year], null = unreadable): some VIN
     * prefixes keep the make's name but not its codes, or only from a model year on.
     */
    private fun tableCoversCar(vin: String, year: Int?): Boolean {
        val tableFrom = TABLE_FROM_YEAR[vin.trim().uppercase().take(3)] ?: return true
        return year != null && year >= tableFrom
    }

    /**
     * Whether [entry] holds for a car of model [year] (null = unreadable): an entry with a [MakerCode.validFrom]
     * or [MakerCode.validUntil] only holds for those model years, so a car whose year can't be read gets none
     * of them. Limited: every Chrysler entry (numbers reused on older cars), the Ford and GM summary documents
     * (the model years each covers) and Kia P1326. Other bulletin codes from Toyota, Honda, Ford, Hyundai and
     * VW/Audi aren't limited by year yet.
     */
    private fun holdsFor(entry: MakerCode, year: Int?): Boolean {
        if (entry.validFrom == null && entry.validUntil == null) return true
        if (year == null) return false
        return year >= (entry.validFrom ?: Int.MIN_VALUE) && year <= (entry.validUntil ?: Int.MAX_VALUE)
    }

    /** "Never" for [TABLE_FROM_YEAR]: no model year reaches it. */
    private const val NEVER = Int.MAX_VALUE

    /**
     * VIN prefixes that keep their make's name (for the make shown and suggested) but use its code table
     * only from a model year on, or never.
     */
    private val TABLE_FROM_YEAR: Map<String, Int> = mapOf(
        // Ford of Europe: its engines and computers aren't the ones Ford's North American documents cover
        "WF0" to NEVER,
        // GM Korea: Daewoo-era Chevrolets (Aveo, Optra, Epica…) used their own computers; GM's own OBD
        // pages list them apart. From 2012 the Korean-built Chevrolets (Sonic, Spark, Trax) use GM's.
        "KL1" to 2012, "KL4" to 2012, "KL7" to 2012, "KL8" to 2012,
        // Hyundai and Kia built for Europe (Czechia, Slovakia) and India: not the North American cars the
        // bulletins and lists cover
        "TMA" to NEVER, "MAL" to NEVER, "U5Y" to NEVER,
        // Toyotas built in Thailand (MR0), Indonesia (MHF), South Africa (AHT) and Turkey (NMT), and Fords built in
        // Turkey (NM0): other markets' cars, not the North American ones the bulletins and lists cover
        "MR0" to NEVER, "MHF" to NEVER, "AHT" to NEVER, "NMT" to NEVER, "NM0" to NEVER,
    )

    /**
     * The model year from the VIN's 10th character, or null if it isn't a year code. The letters repeat
     * every 30 years; as North American VINs do, a letter in the 7th place means the later cycle (2010 on).
     * Cars built elsewhere needn't follow that rule, so a later-cycle year past next year ([currentYear] + 1,
     * the newest model year on sale) is taken as the earlier cycle instead.
     */
    internal fun modelYear(vin: String, currentYear: Int = Year.now().value): Int? {
        val v = vin.trim().uppercase()
        if (v.length != 17) return null
        val index = YEAR_CODES.indexOf(v[9]).takeIf { it >= 0 } ?: return null
        val year = 1980 + index // A = 1980 … Y = 2000, 1 = 2001 … 9 = 2009
        val laterCycle = year + 30
        return if (v[6].isLetter() && laterCycle <= currentYear + 1) laterCycle else year
    }

    /** VIN year codes in order from 1980 (I, O, Q, U, Z and 0 aren't used). */
    private const val YEAR_CODES = "ABCDEFGHJKLMNPRSTVWXY123456789"

    private const val NHTSA_PDF = "https://static.nhtsa.gov/odi/tsbs/"
    private const val NHTSA_FILE = "https://static.nhtsa.gov/odi/ffdd/tsbs/TSBS_RECEIVED_"

    /**
     * A maker's service bulletin as filed with NHTSA. [number] is null for a bulletin with no number of its own.
     * [url] is the PDF, or NHTSA's zipped data file holding its summary (then the link isn't the document).
     * [checked] is when its link and code meanings were last checked (ISO date).
     */
    private fun bulletin(maker: String, number: String?, date: String, nhtsaId: String, url: String, checked: String) =
        DtcSource(
            title = if (number == null) "$maker service bulletin, $date (unnumbered)" else "$maker service bulletin $number, $date",
            documentId = if (number == null) "NHTSA $nhtsaId" else "$number (NHTSA $nhtsaId)",
            url = url,
            read = checked,
            linkIsDocument = !url.endsWith(".zip"),
        )

    private val FORD_2004 = DtcSource("Ford 2004 MY OBD System Operation Summary for Gasoline Engines, revised 20 Jun 2003",
        "OBDSM404", "https://www.fordtechservice.dealerconnection.com/vdirs/diagnostics/pdf/OBDSM404.pdf", "2026-12-08")
    private val FORD_2020 = DtcSource("Ford 2020–2023 MY OBD System Operation Summary for Gasoline Engines, revised 26 Jan 2023",
        "OBD-Operations-Summary-Gasoline-2020-2023",
        "https://www.fordservicecontent.com/Ford_Content/catalog/motorcraft/OBD-Operations-Summary-Gasoline-2020-2023.pdf",
        "2026-12-08")
    private val GM_2004 = DtcSource("GM 2004 engine diagnostic parameters (3.1L, 3.4L, 3.5L, 3.8L)", "2004file4",
        "https://gsi.ext.gm.com/gmspo/mode6/pdf/2004/2004file4.pdf", "2026-12-08")
    private val GM_2012_G04 = DtcSource("GM 2012 engine diagnostic parameters, group 04", "12OBDG04 Engine Diagnostics",
        "https://gsi.ext.gm.com/gmspo/mode6/pdf/2012/12OBDG04%20Engine%20Diagnostics.pdf", "2026-12-08")
    private val GM_2012_G05A = DtcSource("GM 2012 engine diagnostic parameters, group 05A", "12OBDG05A Engine Diagnostics",
        "https://gsi.ext.gm.com/gmspo/mode6/pdf/2012/12OBDG05A%20Engine%20Diagnostics.pdf", "2026-12-08")

    /**
     * Codes listed twice for one make, as "source title: code". Collected rather than thrown so a slip can't
     * crash the app (the first entry is kept); the dtc_check tool fails while this isn't empty.
     */
    private val duplicates = mutableListOf<String>()

    /**
     * Adds [codes] under [source]. With [validFrom] / [validUntil] they only apply to cars of those model years
     * (inclusive): a code number can mean something else on the make's older or newer cars.
     */
    private fun MutableMap<String, MakerCode>.from(
        source: DtcSource,
        vararg codes: Pair<String, String>,
        validFrom: Int? = null,
        validUntil: Int? = null,
    ) {
        for ((code, text) in codes) {
            if (code in this) duplicates += "${source.title}: $code" else put(code, MakerCode(text, source, validFrom, validUntil))
        }
    }

    /** Only codes a maker document confirms; a wrong description is worse than none. See the rule at the top. */
    private val MANUFACTURER: Map<Make, Map<String, MakerCode>> = mapOf(
        Make.TOYOTA to buildMap {
            from(bulletin("Toyota", "00903", "19 May 2003", "10001995", "${NHTSA_FILE}2000-2004.zip", "2026-12-08"),
                "P1349" to "Variable valve timing (VVT-i) system fault")
            from(bulletin("Toyota", "T-SB-0058-13 Rev", "11 Dec 2014", "10132332", "${NHTSA_PDF}2014/MC-10132332-9999.pdf", "2026-12-08"),
                "P1604" to "Engine hard to start (startability fault)",
                "P1605" to "Rough idle")
            from(bulletin("Lexus", "LSB-0116-09", "Sep 2009", "10033804", "${NHTSA_FILE}2005-2009.zip", "2026-12-08"),
                "P1423" to "Large leak in the fuel tank system")
            from(bulletin("Toyota", "T-SB-0050-20", "28 May 2020", "10176696", "${NHTSA_PDF}2020/MC-10176696-9999.pdf", "2026-12-08"),
                "P107B" to "Second fuel rail pressure sensor reading implausible")
            from(bulletin("Toyota", "T-SB-0098-19", "5 Aug 2019", "10164873", "${NHTSA_PDF}2019/MC-10164873-9999.pdf", "2026-12-08"),
                "P10A0" to "Valvematic (variable intake valve lift) angle doesn't match: seen by its sensor",
                "P1055" to "Valvematic (variable intake valve lift) angle doesn't match: seen by the engine computer")
            from(bulletin("Toyota", "T-SB-0230-12 Rev", "17 Oct 2013", "10132097", "${NHTSA_PDF}2013/MC-10132097-9999.pdf", "2026-12-08"),
                "P1440" to "Electrical fault in the secondary air system's control valve (bank 1)",
                "P1443" to "Electrical fault in the secondary air system's control valve (bank 2)",
                "P1441" to "Second air-injection valve won't close (bank 1)",
                "P1444" to "Second air-injection valve won't close (bank 2)",
                "P1442" to "Second air-injection valve won't open (bank 1)",
                "P1445" to "Second air-injection valve won't open (bank 2)")
            from(bulletin("Toyota", "T-SB-0041-15", "Jun 2015", "10111144", "${NHTSA_PDF}2015/MC-10111144-9999.pdf", "2026-12-08"),
                "P3190" to "Hybrid: engine power low",
                "P3191" to "Hybrid: engine doesn't start")
            from(bulletin("Toyota", "T-TT-0303-14", "20 Aug 2014", "10109589", "${NHTSA_PDF}2014/MC-10109589-9999.pdf", "2026-12-08"),
                "P3000" to "Hybrid battery control system fault")
        },
        Make.HONDA to buildMap {
            from(bulletin("Acura", "B99-040", "Dec 2015", "10099960", "${NHTSA_PDF}2015/SB-10099960-9340.pdf", "2026-12-08"),
                "P1456" to "EVAP leak (fuel tank side)",
                "P1457" to "EVAP leak (canister side)")
            from(bulletin("Acura", "01007", "Feb 2001", "618752", "${NHTSA_FILE}2000-2004.zip", "2026-12-08"),
                "P1486" to "Thermostat not controlling engine temperature properly")
            from(bulletin("Acura", "040103", "Apr 2003", "10002789", "${NHTSA_FILE}2000-2004.zip", "2026-12-08"),
                "P1163" to "Front air/fuel ratio sensor responds slowly",
                "P1122" to "Throttle sensor reading above what the engine computer expects")
            from(bulletin("Acura", "05039", "Nov 2005", "10017990", "${NHTSA_FILE}2005-2009.zip", "2026-12-08"),
                "P1077" to "Intake manifold runner (tuning) control fault at low engine speed")
            from(bulletin("Honda", "010902", "Sep 2002", "638114", "${NHTSA_FILE}2000-2004.zip", "2026-12-08"),
                "P1298" to "Electrical load detector (ELD) circuit voltage high")
            from(bulletin("Honda", null, "Feb 2014", "10139609", "${NHTSA_PDF}2014/MC-10139609-9999.pdf", "2026-12-08"),
                "P1441" to "EVAP flow while purge is off")
            from(bulletin("Honda", "16-026", "4 Mar 2016", "10076466", "${NHTSA_PDF}2016/SB-10076466-5448.pdf", "2026-12-08"),
                "P154A" to "Battery sensor has failed inside")
            from(bulletin("Acura", null, "Apr 2014", "10120780", "${NHTSA_PDF}2014/MC-10120780-9999.pdf", "2026-12-08"),
                "P16E3" to "Engine computer can't talk to the battery sensor (LIN link)")
            from(bulletin("Honda", "A18-079", "Jul 2018", "10143164", "${NHTSA_PDF}2018/MC-10143164-9999.pdf", "2026-12-08"),
                "P100C" to "Electric cam-timing (VTC) motor: speed signal wiring fault")
            from(bulletin("Honda", "030022", "Aug 2003", "10003047", "${NHTSA_FILE}2000-2004.zip", "2026-12-08"),
                "P1706" to "Gear selector position switch: broken connection")
            from(bulletin("Honda", null, "Jun 2014", "10129307", "${NHTSA_PDF}2014/MC-10129307-9999.pdf", "2026-12-08"),
                "P1705" to "Gear selector position switch: short circuit")
            from(bulletin("Honda", "A15-048", "Aug 2015", "10107128", "${NHTSA_PDF}2015/SB-10107128-9340.pdf", "2026-12-08"),
                "P16F7" to "Starter cut-off relay remains switched on")
            from(bulletin("Honda", "010101", "Jan 2001", "617880", "${NHTSA_FILE}2000-2004.zip", "2026-12-08"),
                "P1381" to "Cylinder position (CYP) sensor signal drops out")
            from(bulletin("Honda", "603", "Jun 2003", "10003200", "${NHTSA_FILE}2000-2004.zip", "2026-12-08"),
                "P1361" to "Top dead centre (TDC) sensor fault")
            from(bulletin("Honda", "16-053", "3 Aug 2016", "10084781", "${NHTSA_PDF}2016/SB-10084781-2280.pdf", "2026-12-08"),
                "P1890" to "CVT (automatic gearbox) speed control fault")
        },
        Make.FORD to buildMap {
            from(bulletin("Ford", "17582", "Feb 2004", "10008141", "${NHTSA_FILE}2000-2004.zip", "2026-12-08"),
                "P1000" to "OBD self-tests not finished yet (normal for a while after codes are cleared)")
            // Codes in both Ford summaries with the same meaning (checked against each: 2004 OBDSM404 and the
            // 2020–2023 summary) hold for 2004–2023; the source shown is the 2004 one, whose wording they follow.
            from(FORD_2004,
                "P1450" to "Too much vacuum in the EVAP system (purge valve may be stuck open)",
                "P1289" to "Cylinder head temperature sensor circuit high",
                "P1290" to "Cylinder head temperature sensor circuit low",
                "P1299" to "Engine overheating: fail-safe cooling mode active",
                "P1233" to "Fuel pump driver module offline",
                "P1235" to "Fuel pump module isn't getting a valid signal from the engine computer",
                "P1237" to "Fuel pump wiring fault on the pump side of the driver module",
                validFrom = 2004, validUntil = 2023)
            // The rest of the 2004 summary: it covers 2004 model-year cars only and these codes aren't in the
            // 2020–2023 summary, so they hold for 2004 alone.
            from(FORD_2004,
                "P1131" to "Upstream O2 sensor not switching, reads lean (bank 1)",
                "P1132" to "Upstream O2 sensor not switching, reads rich (bank 1)",
                "P1151" to "Upstream O2 sensor not switching, reads lean (bank 2)",
                "P1152" to "Upstream O2 sensor not switching, reads rich (bank 2)",
                "P1451" to "Electrical fault in the EVAP canister vent valve",
                "P1400" to "EGR pressure (DPFE) sensor circuit low",
                "P1401" to "EGR pressure (DPFE) sensor circuit high",
                "P1405" to "EGR pressure (DPFE) sensor: upstream hose disconnected or blocked",
                "P1406" to "EGR pressure (DPFE) sensor: downstream hose disconnected or blocked",
                "P1409" to "Electrical fault (open or short) in the EGR vacuum regulator circuit",
                "P1309" to "Ignition timing chip (AICE) communication fault",
                "P1380" to "Electrical fault in the camshaft timing control (bank 1)",
                "P1381" to "Camshaft timing over-advanced (bank 1)",
                "P1383" to "Camshaft timing over-retarded (bank 1)",
                "P1385" to "Electrical fault in the camshaft timing control (bank 2)",
                "P1386" to "Camshaft timing over-advanced (bank 2)",
                "P1388" to "Camshaft timing over-retarded (bank 2)",
                "P1351" to "Ignition diagnostic monitor (IDM) circuit",
                "P1633" to "Engine computer keep-alive memory power lost",
                "P1639" to "Vehicle identification data in the engine computer missing or corrupted",
                validFrom = 2004, validUntil = 2004)
            // The summary's own range: 2020–2023 model years.
            from(FORD_2020,
                "P1336" to "Crankshaft/camshaft sensors not in step (noisy crankshaft sensor)",
                "P1090" to "Fuel rail pressure sensor reading stuck",
                "P100F" to "Wastegate control pressure and barometric pressure don't agree",
                "P1012" to "Turbo wastegate pressure sensor reads too low (electrical)",
                "P1013" to "Turbo wastegate pressure sensor reads too high (electrical)",
                "P1015" to "Turbo wastegate control pressure too low",
                "P144A" to "EVAP purge line blocked",
                "P144C" to "EVAP purge check valve performance",
                "P139A" to "EGR pressure sensor hoses swapped",
                "P130D" to "Severe engine knock: engine power limited",
                "P1674" to "Engine computer software corrupted", validFrom = 2020, validUntil = 2023)
        },
        Make.GM to buildMap {
            // 2004file4 covers 2004 model-year cars with the 3.1L, 3.4L, 3.5L and 3.8L V6s only.
            from(GM_2004,
                "P1125" to "Several accelerator pedal sensor faults: limp-home mode",
                "P1134" to "O2 sensor slow to switch rich/lean (bank 1 sensor 1)",
                "P1153" to "O2 sensor not switching enough (bank 2 sensor 1)",
                "P1154" to "O2 sensor slow to switch rich/lean (bank 2 sensor 1)",
                "P1258" to "Coolant too hot: engine running in protection mode",
                "P1380" to "Misfire seen while rough-road data from the ABS was unavailable",
                "P1381" to "Misfire check: rough-road signal from the ABS module lost",
                "P1404" to "EGR valve not closing fully",
                "P1518" to "Communication fault between engine computer and throttle control module",
                validFrom = 2004, validUntil = 2004)
            // GM's 2012 documents: from the 2012 model year on (later years' documents not yet checked for
            // reused numbers). These are the only GM entries a Korean-built KL car (2012 on) can get.
            from(GM_2012_G05A,
                "P1101" to "Measured intake air flow doesn't match what the engine expects",
                "P1133" to "O2 sensor not switching enough (bank 1 sensor 1)",
                "P1516" to "Throttle not where commanded (throttle actuator position)",
                "P1682" to "Ignition voltage supplies don't agree",
                "P16F3" to "Engine computer internal processor check failed", validFrom = 2012)
            from(GM_2012_G04,
                "P1174" to "Some cylinders running richer or leaner than others (bank 1)",
                "P1175" to "Some cylinders running richer or leaner than others (bank 2)", validFrom = 2012)
        },
        Make.CHRYSLER to buildMap {
            from(bulletin("FCA", "18-103-16 Rev. B", "17 Nov 2016", "10121873", "${NHTSA_PDF}2016/MC-10121873-9999.pdf", "2026-12-08"),
                "P1004" to "Intake short runner valve not working as commanded", validFrom = 2013)
            from(bulletin("FCA", "18-009-16 Rev. B", "4 Aug 2016", "10084053", "${NHTSA_PDF}2016/SB-10084053-0699.pdf", "2026-12-08"),
                "P1066" to "Cylinder 1 MultiAir valve-lift solenoid shuts off at the wrong time",
                "P1068" to "Cylinder 2 MultiAir valve-lift solenoid shuts off at the wrong time",
                "P106A" to "Cylinder 3 MultiAir valve-lift solenoid shuts off at the wrong time",
                "P106C" to "Cylinder 4 MultiAir valve-lift solenoid shuts off at the wrong time",
                "P1185" to "Engine computer finds its pressure sensors disagree", validFrom = 2016)
            from(bulletin("FCA", "18-009-15 Rev. E", "1 Sep 2015", "10148653", "${NHTSA_PDF}2015/MC-10148653-9999.pdf", "2026-12-08"),
                "P1128" to "Closed-loop fuel control not reached (bank 1)", validFrom = 2014)
            from(bulletin("FCA", "18-039-24", "2 May 2024", "11001126", "${NHTSA_PDF}2024/MC-11001126-0001.pdf", "2026-12-08"),
                "P1129" to "Closed-loop fuel control not reached (bank 2)", validFrom = 2023)
            from(bulletin("FCA", "18-055-19 Rev. A", "19 Nov 2019", "10169244", "${NHTSA_PDF}2019/MC-10169244-9999.pdf", "2026-12-08"),
                "P1206" to "Fuel pump module can't reach the pump (open circuit)", validFrom = 2020)
            from(bulletin("FCA", "18-040-17 Rev. A", "24 Jun 2017", "10138930", "${NHTSA_PDF}2017/MC-10138930-9999.pdf", "2026-12-08"),
                "P1404" to "EGR valve not closing properly", validFrom = 2017)
            from(bulletin("Chrysler", "18-005-13", "23 Jan 2013", "10189382", "${NHTSA_PDF}2013/MC-10189382-9999.pdf", "2026-12-08"),
                "P1451" to "Diesel particulate filter not working as it should", validFrom = 2010)
            from(bulletin("FCA", "18-037-16", "23 Apr 2016", "10076305", "${NHTSA_PDF}2016/SB-10076305-3639.pdf", "2026-12-08"),
                "P1477" to "Intake diverter valve: its position sensor's wire is touching ground", validFrom = 2015)
            from(bulletin("FCA", "18-052-19 Rev. A", "22 Oct 2019", "10168471", "${NHTSA_PDF}2019/MC-10168471-9999.pdf", "2026-12-08"),
                "P1507" to "Crankcase ventilation filter blocked", validFrom = 2019)
            from(bulletin("FCA", "18-086-17", "21 Sep 2017", "10121808", "${NHTSA_PDF}2017/MC-10121808-9999.pdf", "2026-12-08"),
                "P1524" to "Engine oil pressure wrong, so the camshaft timing control is switched off", validFrom = 2017)
            from(bulletin("Chrysler", "18-025-08", "13 Jun 2008", "10025362", "${NHTSA_FILE}2005-2009.zip", "2026-12-08"),
                "P1607" to "Engine computer internal shutdown timer check failed", validFrom = 2008)
            from(bulletin("FCA", "21-026-19 Rev. A", "5 Dec 2019", "10170380", "${NHTSA_PDF}2019/MC-10170380-9999.pdf", "2026-12-08"),
                "P1614" to "A control module reset itself and recovered", validFrom = 2019)
            from(bulletin("FCA", "08-013-21", "16 Jan 2021", "10187119", "${NHTSA_PDF}2021/MC-10187119-9999.pdf", "2026-12-08"),
                "P1625" to "Fault in the gearbox parking lock system", validFrom = 2019)
            from(bulletin("Stellantis", "08-261-24", "28 Dec 2024", "11012241", "${NHTSA_PDF}2025/MC-11012241-0001.pdf", "2026-12-08"),
                "P1626" to "Parking lock motor stuck", validFrom = 2024)
            from(bulletin("FCA", "21-018-17 Rev. A", "29 Jun 2017", "10138937", "${NHTSA_PDF}2017/MC-10138937-9999.pdf", "2026-12-08"),
                "P1720" to "Transmission output speed and wheel speed don't agree", validFrom = 2015)
            from(bulletin("FCA", "18-091-16", "26 Jul 2016", "10136532", "${NHTSA_PDF}2016/MC-10136532-9999.pdf", "2026-12-08"),
                "P1775" to "Transmission solenoid switch valve stuck in the torque converter clutch position", validFrom = 2013)
            from(bulletin("DaimlerChrysler", "2100804", "16 Oct 2004", "10008383", "${NHTSA_FILE}2000-2004.zip", "2026-12-08"),
                "P1776" to "Transmission solenoid switch valve stuck in the low/reverse position", validFrom = 2003)
            from(bulletin("FCA", "18-045-16", "16 Apr 2016", "10076306", "${NHTSA_PDF}2016/SB-10076306-3639.pdf", "2026-12-08"),
                "P1217" to "Switchable exhaust valve 1 not moving as commanded",
                "P121B" to "Switchable exhaust valve 2 not moving as commanded", validFrom = 2015)
            from(bulletin("FCA", "18-093-16", "30 Jul 2016", "10084060", "${NHTSA_PDF}2016/SB-10084060-0699.pdf", "2026-12-08"),
                "P1239" to "Engine oil not warming up enough", validFrom = 2014)
            from(bulletin("FCA", "18-084-16", "15 Jul 2016", "10121676", "${NHTSA_PDF}2016/MC-10121676-9999.pdf", "2026-12-08"),
                "P1621" to "Voltage feeding the O2 sensors too low",
                "P1622" to "Voltage feeding the O2 sensors too high", validFrom = 2013)
            from(bulletin("Chrysler", "25-004-12", "18 Dec 2012", "10128943", "${NHTSA_PDF}2012/MC-10128943-9999.pdf", "2026-12-08"),
                "P113C" to "Problem with the O2 sensors' power supply", validFrom = 2010)
            from(bulletin("FCA", "18-066-14", "26 Nov 2014", "10139867", "${NHTSA_PDF}2014/MC-10139867-9999.pdf", "2026-12-08"),
                "P113D" to "Front O2 sensor (bank 1) reacting slowly", validFrom = 2014)
            from(bulletin("FCA", "18-098-16", "2 Sep 2016", "10121721", "${NHTSA_PDF}2016/MC-10121721-9999.pdf", "2026-12-08"),
                "P1115" to "Engine computer finds its temperature sensors disagree", validFrom = 2015)
            from(bulletin("Stellantis", "1804222REVC", "19 Oct 2022", "10227750", "${NHTSA_PDF}2022/MC-10227750-9999.pdf", "2026-12-08"),
                "P152F" to "Bonnet (hood) switches 1 and 2 don't agree", validFrom = 2021)
            from(bulletin("FCA", "18-035-19 Rev. A", "16 May 2019", "10162559", "${NHTSA_PDF}2019/MC-10162559-9999.pdf", "2026-12-08"),
                "P141B" to "Starter's first control circuit not working as expected",
                "P141C" to "Starter's second control circuit not working as expected", validFrom = 2019)
        },
        Make.HYUNDAI_KIA to buildMap {
            from(bulletin("Kia", "PI1802 (Rev 1)", "Jul 2018", "10144240", "${NHTSA_PDF}2018/MC-10144240-9999.pdf", "2026-12-08"),
                "P1326" to "Knock sensor detection system (KSDS): possible engine bearing wear, limp-home mode",
                // PI1802 covers 2014–2015 Optima, Sportage and Sorento (2.4L GDI, 2.0L turbo)
                validFrom = 2014, validUntil = 2015)
            from(bulletin("Hyundai", "22-01-043H", "5 May 2022", "10213718", "${NHTSA_PDF}2022/MC-10213718-0001.pdf", "2026-12-08"),
                "P1327" to "Engine noise detection: possible cylinder wall damage (check-engine light flashes)")
        },
        Make.VOLKSWAGEN to buildMap {
            from(bulletin("Volkswagen", "TT 20-13-01", "10 Oct 2014", "10121536", "${NHTSA_PDF}2014/MC-10121536-9999.pdf", "2026-12-08"),
                "P1250" to "Fuel tank nearly empty (clears after refuelling and a drive of at least 10 miles)")
            from(bulletin("Volkswagen", "TT 24-13-03", "23 May 2014", "10124417", "${NHTSA_PDF}2014/MC-10124417-9999.pdf", "2026-12-08"),
                "P130A" to "Cylinder switched off after heavy misfiring")
        },
        Make.AUDI to buildMap {
            from(bulletin("Audi", "TSB-24-10-02", "Jan 2010", "10034344", "${NHTSA_FILE}2010-2014.zip", "2026-12-08"),
                "P310B" to "Low-pressure fuel system: fuel pressure out of range")
        },
    )

    // ------------------------------------------------------------------ maker code lists (second tier)

    /**
     * The model year a list row is checked against: the VIN's, unless it can't be read or the car was built in
     * Europe (VIN starting S to Z, whose 10th character needn't be a year); then the year the user saved for the
     * car, if any (with none, rows limited by year don't hold; rows with no limit still do).
     */
    private fun listYear(vin: String, vinYear: Int?, savedYear: Int?): Int? {
        val isVinYearTrusted = vinYear != null && vin.trim().uppercase()[0] !in 'S'..'Z'
        return if (isVinYearTrusted) vinYear else savedYear
    }

    private val ACURA = setOf("JH4", "19U", "5J8", "2HN")
    // JT8 (LS400, ES300, SC in the 1990s and early 2000s) and JT6 (RX300, LX470) are older Lexus prefixes;
    // JTK and JTL (Scion) stay Toyota
    private val LEXUS = setOf("JTH", "JTJ", "JT8", "JT6", "2T2", "58A")
    private val INFINITI = setOf("JNK", "JNR", "5N3")
    private val KIA = setOf("KNA", "KND", "5XY", "3KP", "U5Y")

    /**
     * Brands that share a make but not their list pages, by the VIN prefixes each builds under: a page in the
     * "acura" folder holds for Acuras only, one in "honda" for Hondas only. Folders not here (GM's, Chrysler's,
     * Ford's and Lincoln's, VW's and Audi's) hold for the whole make.
     */
    private val BRAND_WMIS: Map<String, Set<String>> by lazy {
        mapOf(
            "acura" to ACURA, "honda" to Make.HONDA.wmi.toSet() - ACURA,
            "lexus" to LEXUS, "toyota" to Make.TOYOTA.wmi.toSet() - LEXUS,
            "infiniti" to INFINITI, "nissan" to Make.NISSAN.wmi.toSet() - INFINITI,
            "kia" to KIA, "hyundai" to Make.HYUNDAI_KIA.wmi.toSet() - KIA,
        )
    }

    /** Whether a row from [brand]'s pages may describe a code on a car with VIN prefix [wmi]. */
    private fun brandHas(brand: String?, wmi: String): Boolean = brand == null || BRAND_WMIS[brand]?.contains(wmi) ?: true

    /** The brand folders whose pages are kept to their own VIN prefixes, for the checks. */
    internal val splitBrands: Map<String, Set<String>> get() = BRAND_WMIS

    /** Every source page of a list file. */
    private val ALL_PAGES: (String) -> Boolean = { true }
    private const val MINI_PAGES = "/mini/"

    /**
     * Each list file (maker-codes/<name>.csv), the makes that use it and which of its pages (by URL path) each
     * takes. VW and Audi share one list, as its README says the group's P1 codes are the same; it isn't used for
     * Skoda or Seat, which none of its pages cover and which, like European Fords, keep the fallback.
     */
    private val LIST_FILES: Map<String, List<Pair<Make, (String) -> Boolean>>> = mapOf(
        "toyota-lexus" to listOf(Make.TOYOTA to ALL_PAGES),
        "honda-acura" to listOf(Make.HONDA to ALL_PAGES),
        "ford-lincoln" to listOf(Make.FORD to ALL_PAGES),
        "gm" to listOf(Make.GM to ALL_PAGES),
        "chrysler-dodge-jeep-ram" to listOf(Make.CHRYSLER to ALL_PAGES),
        "hyundai-kia" to listOf(Make.HYUNDAI_KIA to ALL_PAGES),
        "nissan-infiniti" to listOf(Make.NISSAN to ALL_PAGES),
        "vw-audi" to listOf(Make.VOLKSWAGEN to ALL_PAGES, Make.AUDI to ALL_PAGES),
        "mercedes-benz" to listOf(Make.MERCEDES to ALL_PAGES),
        "bmw-mini" to listOf(Make.BMW to { path -> !path.startsWith(MINI_PAGES) }, Make.MINI to { path -> path.startsWith(MINI_PAGES) }),
        "mazda" to listOf(Make.MAZDA to ALL_PAGES),
        "mitsubishi" to listOf(Make.MITSUBISHI to ALL_PAGES),
        "subaru" to listOf(Make.SUBARU to ALL_PAGES),
    )

    /** The lists by make and code (rows in file order), and the rows skipped. */
    internal class Lists(val byMake: Map<Make, Map<String, List<MakerCodeList.Row>>>, val problems: List<MakerCodeList.Problem>)

    /**
     * When the lists were last changed (the CSVs' last commit): every list source's date read. tools/dtc_check
     * fails when the CSVs have a later commit.
     */
    internal const val LISTS_READ = "2026-12-08"

    /** Where the CSVs are packaged, as Java resources (app/build.gradle.kts copies the maker-codes CSVs there). */
    private const val LIST_RESOURCES = "/maker-codes/"

    /** Read once, on first use; skipped rows and missing files are logged (on a phone, to logcat as System.err). */
    private val lists: Lists by lazy {
        loadLists(LIST_FILES.keys.map { it to readListResource(it) }, LISTS_READ).also { l ->
            l.problems.forEach { System.err.println("DtcDescriptions: skipped $it") }
        }
    }

    /** One list file's text from the app's resources; null when it isn't packaged. */
    private fun readListResource(name: String): String? =
        DtcDescriptions::class.java.getResourceAsStream("$LIST_RESOURCES$name.csv")?.use { it.readBytes().toString(Charsets.UTF_8) }

    /**
     * Builds [Lists] from list files (name without .csv → text, null = missing). A missing file, or one no make
     * uses, is a problem, not an error.
     */
    internal fun loadLists(files: List<Pair<String, String?>>, read: String): Lists {
        val byMake = HashMap<Make, HashMap<String, MutableList<MakerCodeList.Row>>>()
        val problems = mutableListOf<MakerCodeList.Problem>()
        for ((name, text) in files) {
            val makes = LIST_FILES[name]
            if (makes == null) {
                problems += MakerCodeList.Problem(name, 0, "no make uses this file (add it to LIST_FILES)")
                continue
            }
            if (text == null) {
                problems += MakerCodeList.Problem(name, 0, "isn't packaged in the app (see app/build.gradle.kts)")
                continue
            }
            val parsed = MakerCodeList.parse(name, text, read)
            problems += parsed.problems
            for (row in parsed.rows) for ((make, takesPage) in makes) {
                if (takesPage(row.source.documentId)) byMake.getOrPut(make) { HashMap() }.getOrPut(row.code) { mutableListOf() } += row
            }
        }
        return Lists(byMake, problems)
    }

    /**
     * Reads the lists now rather than at the first maker code described (on a phone that first read can take a
     * noticeable fraction of a second). Call it off the main thread; a [describe] meanwhile waits for it.
     */
    fun preloadLists() {
        lists
    }

    /** The lists the app uses, for the checks. */
    internal val makerLists: Lists get() = lists

    /** The list files the app reads (names without .csv), for the checks. */
    internal val listFileNames: Set<String> get() = LIST_FILES.keys

    /** Listed codes that replace a generated family entry, for the checks (a typo would show up here). */
    internal fun overriddenFamilyCodes(): Set<String> = generated().keys.intersect(LISTED.map { it.first }.toSet())

    /** Manufacturer tables (code → description), for the checks. */
    internal val manufacturerTables: Map<Make, Map<String, String>>
        get() = MANUFACTURER.mapValues { (_, t) -> t.mapValues { it.value.text } }

    /** Manufacturer tables with each entry's source, for the checks. */
    internal val manufacturerEntries: Map<Make, Map<String, MakerCode>> get() = MANUFACTURER

    /** Codes listed twice for one make (the first is kept), for the checks: should be empty. */
    internal val duplicateMakerCodes: List<String> get() = duplicates.toList()
}
