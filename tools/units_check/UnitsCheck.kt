// Checks for display units (app/src/main/java/com/obdreader/app/Units.kt).
// The project has no unit-test setup yet; run with tools/units_check/run.sh.
// Once JUnit is approved this moves to app/src/test.

import com.obdreader.app.Diagnostics
import com.obdreader.app.Pids
import com.obdreader.app.Units
import com.obdreader.app.Units.Preset
import java.util.Locale

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

fun main() {
    // a phone set to Persian would print ۰–۹ with String.format: readings must stay 0–9
    Locale.setDefault(Locale.forLanguageTag("fa"))
    val metric = Preset.METRIC.settings
    val us = Preset.US.settings
    val uk = Preset.UK.settings

    // temperatures
    check("100 °C", Units.temperature(100.0, metric).text == "100 °C")
    check("100 °C is 212 °F", Units.temperature(100.0, us).text == "212 °F")
    check("-40 is the same in both", Units.temperature(-40.0, us).text == "-40 °F")
    check("UK keeps Celsius", Units.temperature(90.0, uk).text == "90 °C")
    check("no value shows a dash", Units.temperature(null, us).text == "—" && Units.temperature(null, us).number == "—")
    check("Persian phone: plain digits", Units.temperature(119.0, us).text == "246 °F")

    // speed and distance
    check("100 km/h is 62 mph", Units.speed(100.0, us).text == "62 mph")
    check("UK uses mph", Units.speed(100.0, uk).unit == "mph")
    check("10 km is 6.2 mi", Units.distance(10.0, us).text == "6.2 mi")
    check("metric distance", Units.distance(12.345, metric, 2).text == "12.35 km")

    // pressure
    check("100 kPa", Units.pressure(100.0, metric).text == "100 kPa")
    check("100 kPa is 14.5 psi", Units.pressure(100.0, us).text == "14.5 psi")
    check("bar", Units.pressure(250.0, metric.copy(pressure = Units.Pressure.BAR)).text == "2.50 bar")

    // fuel
    check("10 L in litres", Units.volume(10.0, metric).text == "10.00 L")
    check("10 L is 2.64 US gal", Units.volume(10.0, us).text == "2.64 gal")
    check("UK buys fuel in litres", Units.volume(10.0, uk).text == "10.00 L" && Units.fuelRate(1.0, uk).unit == "L/h")
    check("a typed 12 US gal is 45.4 L", kotlin.math.abs(Units.litres(12.0, us) - 45.42494) < 0.001)
    check("a typed tank in litres stays litres", Units.litres(50.0, uk) == 50.0 &&
        kotlin.math.abs(Units.litres(10.0, metric.copy(volume = Units.Volume.UK_GALLONS)) - 45.4609) < 1e-9)
    check("10 L is 2.20 UK gal", Units.volume(10.0, metric.copy(volume = Units.Volume.UK_GALLONS)).text == "2.20 gal")
    check("volume doesn't change economy", Units.economy(8.0, uk.copy(volume = Units.Volume.US_GALLONS)).text == "35.3 mpg")
    check("fuel rate per hour", Units.fuelRate(3.785411784, us).text == "1.00 gal/h")
    check("8 L/100 km", Units.economy(8.0, metric).text == "8.0 L/100 km")
    check("8 L/100 km is 29.4 mpg (US)", Units.economy(8.0, us).text == "29.4 mpg")
    check("8 L/100 km is 35.3 mpg (UK)", Units.economy(8.0, uk).text == "35.3 mpg")
    check("8 L/100 km is 12.5 km/L", Units.economy(8.0, metric.copy(economy = Units.Economy.KM_PER_L)).text == "12.5 km/L")
    check("0 L/100 km has no mpg (not infinity)", Units.economy(0.0, us).value == null && Units.economy(0.0, us).text == "—")
    check("negative estimate has no mpg", Units.economy(-1.0, us).value == null)
    check("no fuel data", Units.economy(null, us).text == "—")
    check("0 L/100 km is still 0 in L/100 km", Units.economy(0.0, metric).text == "0.0 L/100 km")

    // live values
    val coolant = Pids.LIVE.first { it.pid == 0x05 }
    val speed = Pids.LIVE.first { it.pid == Pids.SPEED }
    val map = Pids.LIVE.first { it.pid == 0x0B }
    val rail = Pids.LIVE.first { it.pid == 0x23 }
    val rpm = Pids.LIVE.first { it.pid == Pids.RPM }
    val evap = Pids.LIVE.first { it.pid == 0x32 }
    check("live coolant in °F", Units.live(coolant, 90.0, us).text == "194 °F")
    check("live speed in mph", Units.live(speed, 50.0, us).text == "31 mph")
    check("manifold pressure gets a decimal in psi", Units.live(map, 101.0, us).text == "14.6 psi")
    check("rail pressure in the thousands of psi has none", Units.live(rail, 100000.0, us).text == "14504 psi")
    check("RPM is the same everywhere", Units.live(rpm, 2500.0, us).text == Units.live(rpm, 2500.0, metric).text)
    check("EVAP stays in Pa in metric", Units.liveUnit(evap, metric) == "Pa")
    check("EVAP in inches of water with psi", Units.live(evap, 249.08891, us).text == "1.000 inH2O")
    val torque = Pids.LIVE.first { it.pid == 0x63 }
    check("torque in lb-ft with psi", Units.live(torque, 100.0, us).text == "74 lb-ft")
    check("torque in Nm in metric", Units.live(torque, 100.0, metric).text == "100 Nm")
    val bar = metric.copy(pressure = Units.Pressure.BAR)
    check("manifold pressure in bar", Units.live(map, 101.0, bar).text == "1.01 bar")
    val railRel = Pids.LIVE.first { it.pid == 0x22 }
    check("pressure decimals follow the value's own", Units.live(railRel, 300.0, us).text == "43.51 psi")
    check("live unit", Units.liveUnit(speed, us) == "mph" && Units.liveUnit(speed, metric) == "km/h")
    check("speed dial range in mph", Units.liveRange(speed, us).endInclusive in 149.0..149.2)
    check("coolant range in °F", Units.liveRange(coolant, us).start == -40.0)
    check("metric changes nothing", Pids.LIVE.all { p -> Units.liveUnit(p, metric) == p.unit && Units.liveRange(p, metric) == p.min..p.max })
    check("every live unit converts to something", Pids.LIVE.all { Units.liveUnit(it, us).isNotEmpty() || it.unit.isEmpty() })

    // self-test results (Mode 06) and other values given with a metric unit
    check("test temperature in °F", Units.of(85.0, "°C", 1, us).text == "185.0 °F")
    check("test speed in mph", Units.of(100.0, "km/h", 2, us).text == "62.14 mph")
    check("test pressure in psi", Units.of(100.0, "kPa", 2, us).text == "14.504 psi")
    check("test fuel volume", Units.of(3.785411784, "L", 3, us).text == "1.000 gal")
    check("units the app doesn't convert stay", Units.of(12.5, "g/s", 2, us).text == "12.50 g/s" && Units.of(3.0, "", 0, us).text == "3")
    check("no test value", Units.of(null, "°C", 1, us).text == "—")
    check("test distance, small pressure, torque, fuel rate", Units.of(10.0, "km", 1, us).text == "6.2 mi" &&
        Units.of(249.08891, "Pa", 0, us).text == "1.00 inH2O" && Units.of(100.0, "Nm", 0, us).text == "74 lb-ft" &&
        Units.of(3.785411784, "L/h", 2, us).text == "1.00 gal/h")
    check("EVAP leak rate matches its pressure unit", Units.of(249.08891, "Pa/s", 0, us).text == "1.00 inH2O/s" &&
        Units.of(5.0, "Pa/s", 2, us).text != Units.of(6.0, "Pa/s", 2, us).text &&
        Units.of(10.0, "Pa/s", 2, metric).text == "10.00 Pa/s")
    check("crank angles aren't temperatures", Units.of(10.0, "°", 2, us).text == "10.00 °")
    check("negative test temperature", Units.of(-10.0, "°C", 1, us).text == "14.0 °F")
    check("decimals out of range are clamped", Units.of(1.0, "", 9, us).number == "1.000000" && Units.of(1.4, "", -1, us).number == "1")
    check("plain number", Units.number(2512.6) == "2513" && Units.number(null) == "—")
    // every scale in the UAS table: one step shows, without the noise of every digit
    val expected = mapOf(
        0.0000305 to 5, 0.000305 to 4, 0.001 to 3, 0.001526 to 3, 0.003052 to 3, 0.0039062 to 3, 0.00390625 to 3,
        0.01 to 2, 0.0117 to 2, 0.05 to 2, 0.079 to 2, 0.1 to 1, 0.122 to 1, 0.25 to 1, 0.5 to 1,
        1.0 to 0, 10.0 to 0, 100.0 to 0,
    )
    check("test decimals from the car's scaling", expected.all { (scale, d) -> Diagnostics.decimalsFor(scale) == d })
    // a Mode 06 reply: catalyst temperature (UAS 16: 0.1 °C, -40) and an EVAP leak rate (UAS 29: 0.25 Pa/s)
    val reply = Diagnostics.Message("7E8", intArrayOf(
        0x46, 0x21, 0x81, 0x16, 0x13, 0x88, 0x00, 0x00, 0xFF, 0xFF,
        0x3D, 0x81, 0x29, 0x00, 0x14, 0x00, 0x00, 0x00, 0x18))
    val tests = Diagnostics.testResults(listOf(reply), isCan = true, is29bit = false)
    check("Mode 06 results carry their decimals", tests.size == 2 && tests[0].decimals == 1 && tests[1].decimals == 1 &&
        kotlin.math.abs(tests[0].value - 460.0) < 1e-6 && tests[1].value == 5.0 && tests[1].max == 6.0)
    check("Mode 06 result in US units", Units.of(tests[0].value, tests[0].unit, tests[0].decimals, us).text == "860.0 °F")

    // formatting edges
    check("not a number shows a dash", Units.temperature(Double.NaN, us).text == "—" && Units.speed(Double.POSITIVE_INFINITY, us).number == "—")
    check("no minus zero", Units.temperature(-0.2, metric).text == "0 °C")
    check("rounding", Units.distance(0.05, metric, 1).text == "0.1 km")
    check("big numbers", Units.live(Pids.LIVE.first { it.pid == 0xA6 }, 123456.0, us).text == "76712 mi")

    // presets and storage
    check("preset of its settings", Preset.of(us) == Preset.US && Preset.of(metric) == Preset.METRIC)
    check("mixed settings aren't a preset", Preset.of(us.copy(temperature = Units.Temperature.CELSIUS)) == null)
    check("stored and read back", Units.decode(Units.encode(uk)) == uk)
    check("nothing stored: metric", Units.decode(null) == metric)
    check("damaged text: metric", Units.decode("CELSIUS,MILES") == metric && Units.decode("A,B,C,D,E") == metric)
    check("mixed settings stored and read back", Units.decode(Units.encode(uk.copy(volume = Units.Volume.UK_GALLONS))) == uk.copy(volume = Units.Volume.UK_GALLONS))
    check("an empty field: metric", Units.decode("CELSIUS,MILES,PSI,MPG_UK,") == metric)
    check("default is metric", Units.current == metric)

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
