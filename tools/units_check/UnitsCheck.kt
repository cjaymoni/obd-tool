// Checks for display units (app/src/main/java/com/obdreader/app/Units.kt).
// The project has no unit-test setup yet; run with tools/units_check/run.sh.
// Once JUnit is approved this moves to app/src/test.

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
    check("10 L is 2.20 UK gal", Units.volume(10.0, uk).text == "2.20 gal")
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
    check("EVAP stays in Pa", Units.liveUnit(evap, us) == "Pa")
    check("live unit", Units.liveUnit(speed, us) == "mph" && Units.liveUnit(speed, metric) == "km/h")
    check("speed dial range in mph", Units.liveRange(speed, us).endInclusive in 149.0..149.2)
    check("coolant range in °F", Units.liveRange(coolant, us).start == -40.0)
    check("metric changes nothing", Pids.LIVE.all { p -> Units.liveUnit(p, metric) == p.unit && Units.liveRange(p, metric) == p.min..p.max })
    check("every live unit converts to something", Pids.LIVE.all { Units.liveUnit(it, us).isNotEmpty() || it.unit.isEmpty() })

    // formatting edges
    check("no minus zero", Units.temperature(-0.2, metric).text == "0 °C")
    check("rounding", Units.distance(0.05, metric, 1).text == "0.1 km")
    check("big numbers", Units.live(Pids.LIVE.first { it.pid == 0xA6 }, 123456.0, us).text == "76712 mi")

    // presets and storage
    check("preset of its settings", Preset.of(us) == Preset.US && Preset.of(metric) == Preset.METRIC)
    check("mixed settings aren't a preset", Preset.of(us.copy(temperature = Units.Temperature.CELSIUS)) == null)
    check("stored and read back", Units.decode(Units.encode(uk)) == uk)
    check("nothing stored: metric", Units.decode(null) == metric)
    check("damaged text: metric", Units.decode("CELSIUS,MILES") == metric && Units.decode("A,B,C,D") == metric)
    check("default is metric", Units.current == metric)

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
