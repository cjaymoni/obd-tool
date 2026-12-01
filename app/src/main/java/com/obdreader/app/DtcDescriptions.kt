package com.obdreader.app

/**
 * Short descriptions for common generic (SAE) trouble codes, plus a fallback
 * that describes the system from the code's number range.
 * Manufacturer-specific codes (P1xxx, P3xxx, B/C/U1xxx…) vary by brand —
 * search "<code> <your car make>" for those.
 */
object DtcDescriptions {

    private val KNOWN = mapOf(
        "P0010" to "Camshaft position actuator circuit (bank 1)",
        "P0011" to "Camshaft timing over-advanced (bank 1)",
        "P0016" to "Crankshaft/camshaft position correlation (bank 1)",
        "P0030" to "O2 sensor heater control circuit (bank 1 sensor 1)",
        "P0087" to "Fuel rail/system pressure too low",
        "P0100" to "Mass air flow (MAF) circuit malfunction",
        "P0101" to "MAF sensor range/performance",
        "P0102" to "MAF sensor circuit low",
        "P0106" to "MAP/barometric pressure sensor range/performance",
        "P0110" to "Intake air temperature sensor circuit",
        "P0113" to "Intake air temperature sensor circuit high",
        "P0115" to "Engine coolant temperature sensor circuit",
        "P0117" to "Coolant temperature sensor circuit low",
        "P0118" to "Coolant temperature sensor circuit high",
        "P0120" to "Throttle position sensor circuit",
        "P0121" to "Throttle position sensor range/performance",
        "P0125" to "Coolant temp too low for closed-loop fuel control",
        "P0128" to "Coolant thermostat (temp below regulating temperature)",
        "P0130" to "O2 sensor circuit (bank 1 sensor 1)",
        "P0131" to "O2 sensor low voltage (bank 1 sensor 1)",
        "P0133" to "O2 sensor slow response (bank 1 sensor 1)",
        "P0135" to "O2 sensor heater circuit (bank 1 sensor 1)",
        "P0141" to "O2 sensor heater circuit (bank 1 sensor 2)",
        "P0171" to "System too lean (bank 1)",
        "P0172" to "System too rich (bank 1)",
        "P0174" to "System too lean (bank 2)",
        "P0175" to "System too rich (bank 2)",
        "P0193" to "Fuel rail pressure sensor circuit high",
        "P0217" to "Engine overheat condition",
        "P0234" to "Turbo/supercharger overboost",
        "P0299" to "Turbo/supercharger underboost",
        "P0300" to "Random/multiple cylinder misfire detected",
        "P0301" to "Cylinder 1 misfire detected",
        "P0302" to "Cylinder 2 misfire detected",
        "P0303" to "Cylinder 3 misfire detected",
        "P0304" to "Cylinder 4 misfire detected",
        "P0305" to "Cylinder 5 misfire detected",
        "P0306" to "Cylinder 6 misfire detected",
        "P0325" to "Knock sensor 1 circuit (bank 1)",
        "P0335" to "Crankshaft position sensor A circuit",
        "P0340" to "Camshaft position sensor circuit (bank 1)",
        "P0351" to "Ignition coil A primary/secondary circuit",
        "P0400" to "EGR flow malfunction",
        "P0401" to "EGR flow insufficient",
        "P0402" to "EGR flow excessive",
        "P0411" to "Secondary air injection incorrect flow",
        "P0420" to "Catalyst efficiency below threshold (bank 1)",
        "P0430" to "Catalyst efficiency below threshold (bank 2)",
        "P0440" to "EVAP emission control system malfunction",
        "P0441" to "EVAP system incorrect purge flow",
        "P0442" to "EVAP system leak detected (small)",
        "P0446" to "EVAP vent control circuit",
        "P0455" to "EVAP system leak detected (large) — check fuel cap",
        "P0456" to "EVAP system leak detected (very small)",
        "P0480" to "Cooling fan 1 control circuit",
        "P0500" to "Vehicle speed sensor malfunction",
        "P0505" to "Idle air control system malfunction",
        "P0506" to "Idle speed lower than expected",
        "P0507" to "Idle speed higher than expected",
        "P0562" to "System voltage low",
        "P0563" to "System voltage high",
        "P0571" to "Brake switch A circuit",
        "P0600" to "Serial communication link malfunction",
        "P0601" to "Engine control module memory checksum error",
        "P0606" to "ECM/PCM processor fault",
        "P0700" to "Transmission control system malfunction (read TCM codes)",
        "P0705" to "Transmission range sensor circuit",
        "P0715" to "Input/turbine speed sensor circuit",
        "P0720" to "Output speed sensor circuit",
        "P0740" to "Torque converter clutch circuit",
        "P0750" to "Shift solenoid A malfunction",
        "P2096" to "Post-catalyst fuel trim too lean (bank 1)",
        "P2097" to "Post-catalyst fuel trim too rich (bank 1)",
        "P2135" to "Throttle/pedal position sensor A/B correlation",
        "P2187" to "System too lean at idle (bank 1)",
        "P2195" to "O2 sensor signal stuck lean (bank 1 sensor 1)",
        "U0100" to "Lost communication with ECM/PCM",
        "U0101" to "Lost communication with TCM",
        "U0121" to "Lost communication with ABS module",
        "U0140" to "Lost communication with body control module",
    )

    fun describe(code: String): String {
        KNOWN[code]?.let { return it }
        if (code.length != 5) return "Unknown"
        val system = when (code[0]) {
            'P' -> "Powertrain"; 'C' -> "Chassis"; 'B' -> "Body"; else -> "Network"
        }
        if (code[1] == '1' || code[1] == '3' && code[0] == 'P') {
            return "$system — manufacturer-specific code"
        }
        if (code[0] == 'P') {
            val area = when (code[2]) {
                '0', '1', '2' -> "fuel & air metering"
                '3' -> "ignition / misfire"
                '4' -> "emission controls"
                '5' -> "speed & idle control"
                '6' -> "computer / output circuits"
                '7', '8', '9' -> "transmission"
                'A', 'B', 'C' -> "hybrid propulsion"
                else -> "general"
            }
            return "Powertrain — $area"
        }
        return "$system — generic code"
    }
}
