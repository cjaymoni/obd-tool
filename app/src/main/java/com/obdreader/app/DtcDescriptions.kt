package com.obdreader.app

/**
 * Plain-English descriptions of fault codes (DTCs).
 *
 * Generic (SAE J2012) codes mean the same on every car, so most are listed here; many come in
 * regular families (one per cylinder, per sensor, per bank) and are generated. Codes set by the car
 * maker (P1xxx, P30xx–P33xx, B/C/U 1xxx and 2xxx) mean different things per brand: they're only
 * described when the make is known from the VIN, and only for a few well-documented ones.
 * Anything else gets a fallback that says which system it belongs to and that it isn't in the list.
 *
 * Pure (no Android). Safe to call from any thread.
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
    )

    private val CODE = Regex("[PCBU][0-3][0-9A-F]{3}")

    /**
     * The description to show for [code] (case and spaces are ignored).
     * @param vin the car's VIN, if known: needed to describe manufacturer-specific codes. Pass the VIN
     * of the car the code came from (for saved checks, the record's own VIN), not the current car's.
     */
    fun describe(code: String, vin: String? = null): String = info(code, vin).description

    /** Like [describe], plus whether the code was found and whether it's manufacturer-specific. */
    fun info(code: String, vin: String? = null): Info {
        val c = code.filterNot { it.isWhitespace() }.uppercase()
        if (!CODE.matches(c)) return Info(c, "Not a valid fault code", known = false, manufacturerSpecific = false, make = null)
        if (isReserved(c)) return Info(c, "Reserved code (not defined by the standard)", known = false, manufacturerSpecific = false, make = null)
        if (!isManufacturerSpecific(c)) {
            GENERIC[c]?.let { return Info(c, it, known = true, manufacturerSpecific = false, make = null) }
            return Info(c, "${area(c)} fault (this code isn't in the app's list)", known = false, manufacturerSpecific = false, make = null)
        }
        val make = Make.fromVin(vin)
        val text = make?.let { MANUFACTURER[it]?.get(c) }
        return when {
            text != null -> Info(c, text, known = true, manufacturerSpecific = true, make = make.label)
            make != null -> Info(c, "${make.label} code for the ${makerArea(c)} (this code isn't in the app's list)",
                known = false, manufacturerSpecific = true, make = make.label)
            else -> Info(c, "Code set by the car maker for the ${makerArea(c)}; its meaning depends on the make",
                known = false, manufacturerSpecific = true, make = null)
        }
    }

    /** P1xxx, P30xx–P33xx and B/C/U 1xxx–2xxx are defined by each maker; the rest by SAE (J2012). */
    private fun isManufacturerSpecific(c: String): Boolean = when (c[0]) {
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
        "U0001" to "High-speed CAN communication bus",
        "U0073" to "Control module communication bus off",
        "U0100" to "Lost communication with engine computer (ECM/PCM)",
        "U0101" to "Lost communication with transmission computer (TCM)",
        "U0121" to "Lost communication with ABS module",
        "U0122" to "Lost communication with vehicle dynamics (stability) module",
        "U0126" to "Lost communication with steering angle sensor module",
        "U0131" to "Lost communication with power steering module",
        "U0140" to "Lost communication with body control module",
        "U0151" to "Lost communication with airbag (restraints) module",
        "U0155" to "Lost communication with instrument cluster",
        "U0164" to "Lost communication with HVAC (climate) module",
        "U0401" to "Invalid data received from engine computer (ECM/PCM)",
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
        GM("GM (Chevrolet, GMC, Buick, Cadillac)", "1G1", "1G4", "1G6", "1GB", "1GC", "1GD", "1GK", "1GN", "1GT", "1GY",
            "2G1", "2G4", "2GK", "2GT", "2CN", "3G1", "3GC", "3GK", "3GN", "3GT", "KL1", "KL4", "KL7", "KL8"),
        CHRYSLER("Chrysler/Dodge/Jeep/Ram", "1C3", "1C4", "1C6", "1C8", "2A4", "2A8", "2C3", "2C4", "3C4", "3C6", "3C7",
            "1B3", "1B4", "1B7", "1D4", "1D7", "1J4", "1J8", "2B3", "2D4", "3D7"),
        HYUNDAI_KIA("Hyundai/Kia", "KMH", "KM8", "5NP", "5NM", "KNA", "KND", "5XY", "3KP", "U5Y", "TMA", "MAL");

        companion object {
            /** The make from the VIN's first characters (its world manufacturer code), or null. */
            fun fromVin(vin: String?): Make? {
                val v = vin?.trim()?.uppercase()?.takeIf { it.length == 17 } ?: return null
                return entries.firstOrNull { make -> v.take(3) in make.wmi }
            }
        }
    }

    /** Only well-documented codes; a wrong description is worse than none. */
    private val MANUFACTURER: Map<Make, Map<String, String>> = mapOf(
        Make.TOYOTA to mapOf(
            "P1135" to "Air/fuel sensor heater circuit (bank 1 sensor 1)",
            "P1155" to "Air/fuel sensor heater circuit (bank 2 sensor 1)",
            "P1349" to "Variable valve timing (VVT) system (bank 1)",
            "P1604" to "Hard start (startability malfunction)",
            "P1656" to "Oil control valve (VVT) circuit (bank 1)",
        ),
        Make.HONDA to mapOf(
            "P1009" to "Variable valve timing control (VTC) advance malfunction",
            "P1259" to "VTEC system malfunction",
            "P1399" to "Random cylinder misfire detected",
            "P1456" to "EVAP leak (fuel tank side)",
            "P1457" to "EVAP leak (canister side)",
        ),
        Make.FORD to mapOf(
            "P1000" to "OBD self-tests not finished yet (normal after clearing codes or a battery disconnect)",
            "P1130" to "Upstream O2 sensor not switching, fuel adapted to its limit (bank 1)",
            "P1131" to "Upstream O2 sensor not switching, reads lean (bank 1)",
            "P1132" to "Upstream O2 sensor not switching, reads rich (bank 1)",
            "P1150" to "Upstream O2 sensor not switching, fuel adapted to its limit (bank 2)",
            "P1151" to "Upstream O2 sensor not switching, reads lean (bank 2)",
            "P1152" to "Upstream O2 sensor not switching, reads rich (bank 2)",
            "P1450" to "Unable to bleed up fuel tank vacuum",
        ),
        Make.GM to mapOf(
            "P1133" to "O2 sensor insufficient switching (bank 1 sensor 1)",
            "P1134" to "O2 sensor transition time ratio (bank 1 sensor 1)",
        ),
        Make.CHRYSLER to mapOf(
            "P1281" to "Engine is cold too long",
            "P1684" to "Battery was disconnected within the last 50 starts",
        ),
        Make.HYUNDAI_KIA to mapOf(
            "P1326" to "Knock sensor detection system: possible engine bearing wear",
        ),
    )

    /** Listed codes that replace a generated family entry, for the checks (a typo would show up here). */
    internal fun overriddenFamilyCodes(): Set<String> = generated().keys.intersect(LISTED.map { it.first }.toSet())

    /** Manufacturer tables, for the checks. */
    internal val manufacturerTables get() = MANUFACTURER
}
