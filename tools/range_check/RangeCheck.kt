// Checks for the fuel range rules (app/src/main/java/com/obdreader/app/FuelRange.kt).
// The project has no unit-test setup yet; run with tools/range_check/run.sh.
// Learning per car (track, use) needs a phone; it's tried in demo mode.

import com.obdreader.app.FuelRange
import com.obdreader.app.FuelRange.Use
import kotlin.math.abs

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}
private fun near(a: Double?, b: Double) = a != null && abs(a - b) < 1e-6

fun main() {
    // fuel use
    check("10 L over 100 km is 10 L/100 km", near(Use(100.0, 10.0).lPer100km, 10.0))
    check("too little driving says nothing", Use(FuelRange.MIN_KM - 0.1, 1.0).lPer100km == null)
    check("no fuel counted says nothing", Use(50.0, 0.0).lPer100km == null)
    check("driving adds up inside the window", Use(100.0, 8.0) + Use(50.0, 5.0) == Use(150.0, 13.0))
    val faded = Use(500.0, 40.0) + Use(100.0, 10.0)
    check("past the window older driving fades", faded.km == FuelRange.WINDOW_KM && near(faded.litres, 50.0 * 500 / 600))
    check("a long stretch of thirstier driving moves the figure towards it",
        (1..20).fold(Use(500.0, 30.0)) { u, _ -> u + Use(100.0, 12.0) }.lPer100km!!.let { it > 11.5 && it < 12.0 })

    // range
    check("half a 50 L tank at 10 L/100 km goes 250 km", near(FuelRange.rangeKm(50.0, 50.0, Use(100.0, 10.0)), 250.0))
    check("an empty tank goes nowhere", near(FuelRange.rangeKm(0.0, 50.0, Use(100.0, 10.0)), 0.0))
    check("a fuel level over 100 % counts as full", near(FuelRange.rangeKm(104.0, 40.0, Use(100.0, 8.0)), 500.0))
    check("no fuel level, no range", FuelRange.rangeKm(null, 50.0, Use(100.0, 10.0)) == null)
    check("a garbled fuel level, no range", FuelRange.rangeKm(Double.NaN, 50.0, Use(100.0, 10.0)) == null)
    check("no tank size, no range", FuelRange.rangeKm(50.0, null, Use(100.0, 10.0)) == null)
    check("no fuel use yet, no range", FuelRange.rangeKm(50.0, 50.0, null) == null &&
        FuelRange.rangeKm(50.0, 50.0, Use(1.0, 0.1)) == null)

    // idling
    check("idling burns fuel without distance, so the range drops",
        FuelRange.rangeKm(50.0, 50.0, Use(100.0, 10.0) + Use(0.0, 1.0))!! < FuelRange.rangeKm(50.0, 50.0, Use(100.0, 10.0))!!)
    check("a car that idles a lot gets a shorter range than one that doesn't",
        near(FuelRange.rangeKm(50.0, 50.0, Use(100.0, 8.0) + Use(0.0, 2.0)), 250.0))
    check("a few minutes' idling is saved without any driving", FuelRange.dueToSave(Use(0.0, FuelRange.SAVE_L)))
    check("a short crawl with little fuel waits", !FuelRange.dueToSave(Use(0.5, 0.05)))
    check("a kilometre of driving is saved", FuelRange.dueToSave(Use(FuelRange.SAVE_KM, 0.05)))

    // which car learns
    check("the demo car learns", FuelRange.learningKey(isDemo = true, carId = null, carIsSure = false) == FuelRange.DEMO_KEY)
    check("a car known for sure learns", FuelRange.learningKey(isDemo = false, carId = "a", carIsSure = true) == "a")
    check("a first guess by adapter learns nothing", FuelRange.learningKey(isDemo = false, carId = "a", carIsSure = false) == null)
    check("a car that isn't saved learns nothing", FuelRange.learningKey(isDemo = false, carId = null, carIsSure = true) == null)

    println(if (failures == 0) "All range checks passed." else "$failures range check(s) FAILED.")
    if (failures > 0) kotlin.system.exitProcess(1)
}
