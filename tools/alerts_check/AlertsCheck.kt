// Checks for the driving alert rules (app/src/main/java/com/obdreader/app/Alerts.kt).
// The project has no unit-test setup yet; run with tools/alerts_check/run.sh.
// Once JUnit is approved this moves to app/src/test.

import com.obdreader.app.*

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}
private fun List<AlertChange>.raised() = filterIsInstance<AlertChange.Raised>().map { it.alert.kind }
private fun List<AlertChange>.cleared() = filterIsInstance<AlertChange.Cleared>().map { it.kind }

fun main() {
    // ---- Debounce
    run {
        val d = Debounce(5_000)
        check("debounce: not active before hold", !d.update(true, false, 0) && !d.update(true, false, 4_999) && !d.isActive)
        check("debounce: active at hold", d.update(true, false, 5_000) && d.isActive)
        check("debounce: between thresholds keeps state", !d.update(false, false, 20_000) && d.isActive)
        check("debounce: clear needs hold too", !d.update(false, true, 21_000) && !d.update(false, true, 25_999) && d.isActive)
        check("debounce: clears at hold", d.update(false, true, 26_000) && !d.isActive)
    }
    run {
        val d = Debounce(5_000)
        d.update(true, false, 0)
        d.update(false, false, 3_000) // condition broke: timer restarts
        check("debounce: broken condition restarts timer", !d.update(true, false, 6_000) && !d.update(true, false, 10_999))
        check("debounce: then raises after a full hold", d.update(true, false, 11_000))
    }
    run {
        val d = Debounce(5_000, staleMs = 20_000)
        d.update(true, false, 0)
        check("debounce: a long gap restarts the timer", !d.update(true, false, 60_000) && !d.isActive)
        check("debounce: raises after hold following the gap", d.update(true, false, 65_000))
    }

    // ---- Coolant
    run {
        // the rules stay in °C; only the message follows the driver's units
        val m = AlertMonitor(temperatureText = { "${(it * 9 / 5 + 32).toInt()} °F" })
        m.reading(0x05, 117.0, 800.0, 0)
        m.reading(0x05, 117.0, 800.0, 5_000)
        check("coolant: message uses the given units, thresholds don't move", "242 °F" in m.alerts.single().message)
    }
    run {
        val m = AlertMonitor()
        check("coolant: 114 (map-thermostat range) never raises", m.reading(0x05, 114.0, 800.0, 0).isEmpty() && m.reading(0x05, 114.0, 800.0, 10_000).isEmpty())
        m.reading(0x05, 116.0, 800.0, 20_000)
        check("coolant: not before 5 s", m.reading(0x05, 117.0, 800.0, 24_000).isEmpty())
        val up = m.reading(0x05, 117.0, 800.0, 25_000)
        check("coolant: raises after 5 s at 115+", up.raised() == listOf(AlertKind.COOLANT_HOT))
        check("coolant: alert is critical and says the temperature", m.alerts.single().critical && "117 °C" in m.alerts.single().message)
        check("coolant: 112 (hysteresis band) keeps it", m.reading(0x05, 112.0, 800.0, 26_000).isEmpty() && m.reading(0x05, 112.0, 800.0, 40_000).isEmpty() && m.alerts.size == 1)
        m.reading(0x05, 100.0, 800.0, 41_000)
        val down = m.reading(0x05, 100.0, 800.0, 46_000)
        check("coolant: clears below 110 after 5 s", down.cleared() == listOf(AlertKind.COOLANT_HOT) && m.alerts.isEmpty())
    }
    run {
        val m = AlertMonitor()
        m.reading(0x05, 120.0, 800.0, 0); m.reading(0x05, 120.0, 800.0, 5_000)
        check("coolant: reading lost ends the alert", m.readingLost(0x05).cleared() == listOf(AlertKind.COOLANT_HOT) && m.alerts.isEmpty())
        m.reading(0x05, 120.0, 800.0, 6_000)
        check("coolant: after a lost reading it needs a full hold again", m.reading(0x05, 120.0, 800.0, 10_000).isEmpty() &&
            m.reading(0x05, 120.0, 800.0, 11_000).raised() == listOf(AlertKind.COOLANT_HOT))
        check("voltage reading lost changes nothing", m.readingLost(0x42).isEmpty())
    }

    // ---- Oil and unrelated PIDs
    run {
        val m = AlertMonitor()
        m.reading(0x5C, 131.0, null, 0)
        check("oil: raises at 130+ after 5 s", m.reading(0x5C, 131.0, null, 5_000).raised() == listOf(AlertKind.OIL_HOT))
        check("other PIDs are ignored", m.reading(0x0C, 9000.0, null, 6_000).isEmpty())
    }

    // ---- Battery (readings every 10 s, as the controller guarantees at most 4 s between them)
    fun feed(m: AlertMonitor, v: Double, rpm: Double?, from: Long, to: Long): List<AlertChange> {
        val out = mutableListOf<AlertChange>()
        var t = from
        while (t <= to) { out += m.voltage(v, rpm, t); t += 10_000 }
        return out
    }
    run {
        val m = AlertMonitor()
        check("battery: engine off, low volts is not 'not charging'", feed(m, 11.8, 0.0, 0, 300_000).isEmpty() && feed(m, 11.8, null, 310_000, 600_000).isEmpty())
    }
    run {
        val m = AlertMonitor()
        check("battery: smart-charging 12.5 V never raises", feed(m, 12.5, 2000.0, 0, 600_000).isEmpty())
    }
    run {
        val m = AlertMonitor()
        check("battery: not before 2 min running below 12.3", feed(m, 12.0, 800.0, 0, 110_000).isEmpty())
        val up = feed(m, 12.0, 800.0, 120_000, 120_000)
        check("battery: not charging after 2 min", up.raised() == listOf(AlertKind.BATTERY_NOT_CHARGING) && !m.alerts.single().critical)
        check("battery: 12.5 (band) keeps it", feed(m, 12.5, 800.0, 130_000, 300_000).isEmpty())
        check("battery: engine stopped (stop-start) neither ends nor re-raises it", feed(m, 12.0, 0.0, 310_000, 600_000).isEmpty() && m.alerts.size == 1)
        val down = feed(m, 13.8, 800.0, 610_000, 730_000)
        check("battery: charging again for 2 min ends it", down.cleared() == listOf(AlertKind.BATTERY_NOT_CHARGING) && m.alerts.isEmpty())
    }
    run {
        val m = AlertMonitor()
        feed(m, 12.0, 800.0, 0, 70_000)          // 70 s running, not charging
        feed(m, 12.0, 0.0, 80_000, 120_000)      // 40 s stop-start stop
        check("battery: a stop doesn't count towards the 2 min", feed(m, 12.0, 800.0, 130_000, 170_000).isEmpty())
        val up = feed(m, 12.0, 800.0, 180_000, 200_000)
        check("battery: running time before and after a stop adds up to the 2 min", up.raised() == listOf(AlertKind.BATTERY_NOT_CHARGING))
    }
    run {
        val m = AlertMonitor()
        feed(m, 12.2, 800.0, 0, 0)                // one dip while coasting to a stop
        feed(m, 12.0, 0.0, 10_000, 110_000)       // long stop at a light
        check("battery: a long stop plus one dip after restarting doesn't fake 2 min", feed(m, 12.2, 800.0, 120_000, 120_000).isEmpty() && m.alerts.isEmpty())
    }
    run {
        val m = AlertMonitor()
        check("battery: regen 15.3 V never raises", feed(m, 15.3, 2000.0, 0, 300_000).isEmpty())
        check("battery: overcharging only after 30 s above 15.5", feed(m, 15.8, 2000.0, 310_000, 330_000).isEmpty() &&
            feed(m, 15.8, 2000.0, 340_000, 340_000).raised() == listOf(AlertKind.BATTERY_OVERCHARGING))
        check("battery: overcharging ends below 15.0 after 30 s", feed(m, 14.2, 2000.0, 350_000, 380_000).cleared() == listOf(AlertKind.BATTERY_OVERCHARGING))
    }

    // ---- Battery on cars with a high-voltage battery (#70): no RPM on an electric car, the engine often
    // off on a hybrid; the 12 V battery is charged whenever the car is on, so driving counts too
    fun feedDriving(m: AlertMonitor, v: Double, rpm: Double?, speed: Double?, from: Long, to: Long): List<AlertChange> {
        val out = mutableListOf<AlertChange>()
        var t = from
        while (t <= to) { out += m.voltage(v, rpm, t, speed); t += 10_000 }
        return out
    }
    run {
        val m = AlertMonitor(chargesWhileDriving = { true })
        check("electric: parked (no RPM, not moving), low volts is not 'not charging'",
            feedDriving(m, 11.8, null, 0.0, 0, 300_000).isEmpty() && feedDriving(m, 11.8, null, null, 310_000, 600_000).isEmpty())
    }
    run {
        val m = AlertMonitor(chargesWhileDriving = { true })
        check("electric: not before 2 min driving below 12.3", feedDriving(m, 12.0, null, 50.0, 0, 110_000).isEmpty())
        val up = feedDriving(m, 12.0, null, 50.0, 120_000, 120_000)
        check("electric: not charging after 2 min driving", up.raised() == listOf(AlertKind.BATTERY_NOT_CHARGING))
        check("electric: the message is about the 12 V battery, not an alternator",
            m.alerts.single().title.startsWith("12 V") && "alternator" !in m.alerts.single().message)
        check("electric: a stop neither ends nor re-raises it", feedDriving(m, 12.0, null, 0.0, 130_000, 400_000).isEmpty() && m.alerts.size == 1)
        check("electric: charging again for 2 min while driving ends it",
            feedDriving(m, 13.9, null, 40.0, 410_000, 530_000).cleared() == listOf(AlertKind.BATTERY_NOT_CHARGING))
    }
    run {
        val m = AlertMonitor(chargesWhileDriving = { true })
        check("electric: creeping at walking pace isn't driving", feedDriving(m, 12.0, null, 4.0, 0, 300_000).isEmpty())
        check("electric: 12.6 V (smart 12 V charging) never raises", feedDriving(m, 12.6, null, 60.0, 310_000, 900_000).isEmpty())
    }
    run {
        val m = AlertMonitor(chargesWhileDriving = { true })
        feedDriving(m, 12.0, 1500.0, 0.0, 0, 60_000)   // hybrid: engine running, parked
        val up = feedDriving(m, 12.0, 0.0, 30.0, 70_000, 120_000) // engine off, driving on the battery
        check("hybrid: engine time and battery-driving time add up to the 2 min", up.raised() == listOf(AlertKind.BATTERY_NOT_CHARGING))
    }
    run {
        val m = AlertMonitor() // petrol: unchanged by speed
        check("petrol: moving with the engine off (coasting) still isn't judged", feedDriving(m, 12.0, 0.0, 60.0, 0, 300_000).isEmpty())
    }
    run {
        var electric = false
        val m = AlertMonitor(chargesWhileDriving = { electric })
        feedDriving(m, 12.0, null, 50.0, 0, 60_000)
        electric = true // the fuel type was read: it's electric
        check("electric: the power type is asked at each reading", feedDriving(m, 12.0, null, 50.0, 70_000, 190_000).raised() ==
            listOf(AlertKind.BATTERY_NOT_CHARGING))
    }
    run {
        val m = AlertMonitor(chargesWhileDriving = { true })
        check("electric: overcharging is judged as before", feedDriving(m, 15.8, null, 0.0, 0, 30_000).raised() ==
            listOf(AlertKind.BATTERY_OVERCHARGING))
        check("electric: a module voltage reading passes the speed on", m.reading(0x42, 12.0, null, 40_000, 50.0).isEmpty() &&
            m.readingLost(0x05).isEmpty())
    }

    // ---- Codes
    run {
        val m = AlertMonitor { if (it == "P0302") "Cylinder 2 misfire detected" else "" }
        check("codes: first check only learns (no alert)", m.codes(true, listOf("P0301"), listOf("P0171"), 0).isEmpty())
        check("codes: same codes again, nothing", m.codes(true, listOf("P0301"), listOf("P0171"), 20_000).isEmpty())
        val pend = m.codes(true, listOf("P0301"), listOf("P0171", "P0302"), 40_000)
        check("codes: new pending code raises a warning", pend.raised() == listOf(AlertKind.NEW_CODE) && !m.alerts.single().critical)
        check("codes: message names and describes the code", m.alerts.single().message == "P0302: Cylinder 2 misfire detected")
        check("codes: title for a pending code", m.alerts.single().title == "New pending fault code")
        check("codes: a known code doesn't re-alert", m.codes(true, listOf("P0301"), listOf("P0171", "P0302"), 60_000).isEmpty())
        check("codes: a code that comes and goes alerts once", m.codes(true, listOf("P0301"), emptyList(), 80_000).isEmpty() &&
            m.codes(true, listOf("P0301"), listOf("P0302"), 100_000).isEmpty())
        val stored = m.codes(true, listOf("P0301", "P0420"), emptyList(), 120_000)
        check("codes: new stored code is critical", stored.raised() == listOf(AlertKind.NEW_CODE) && m.alerts.single().critical)
        check("codes: unknown description falls back to the bare code", m.alerts.single().message == "P0420")
    }
    run {
        val m = AlertMonitor()
        m.codes(false, emptyList(), emptyList(), 0)
        val on = m.codes(true, listOf("P0300"), emptyList(), 20_000)
        check("codes: light turning on raises CHECK_ENGINE (not also NEW_CODE)", on.raised() == listOf(AlertKind.CHECK_ENGINE) && m.alerts.size == 1)
        val off = m.codes(false, emptyList(), emptyList(), 40_000)
        check("codes: light going off ends CHECK_ENGINE", off.cleared() == listOf(AlertKind.CHECK_ENGINE))
    }
    run {
        val m = AlertMonitor()
        m.codes(null, emptyList(), emptyList(), 0)
        check("codes: unknown light then on is not 'came on'", m.codes(true, emptyList(), emptyList(), 20_000).isEmpty())
    }
    run {
        val m = AlertMonitor()
        m.codes(false, emptyList(), emptyList(), 0)
        m.codesRead(true, listOf("P0171"))
        check("codes: a code read by a full scan doesn't alert later", m.codes(true, emptyList(), listOf("P0171"), 20_000).isEmpty())
    }
    run {
        val m = AlertMonitor()
        m.codes(true, listOf("P0301"), emptyList(), 0)
        m.codes(true, listOf("P0301", "P0420"), emptyList(), 20_000)
        val cleared = m.codesCleared(false)
        check("codes: clearing ends code alerts", cleared.cleared() == listOf(AlertKind.NEW_CODE) && m.alerts.isEmpty())
        val back = m.codes(false, emptyList(), listOf("P0301"), 40_000)
        check("codes: a code back after clearing alerts again", back.raised() == listOf(AlertKind.NEW_CODE))
        check("codes: light on again after clear is 'came on'", m.codes(true, listOf("P0301"), emptyList(), 60_000).raised() == listOf(AlertKind.CHECK_ENGINE))
    }
    run {
        val m = AlertMonitor()
        m.codes(false, emptyList(), emptyList(), 0)
        m.codes(false, emptyList(), listOf("P0171", "P0302"), 20_000)
        check("codes: several new codes get a plural title", m.alerts.single().title == "New fault codes")
    }

    // ---- Dismiss
    run {
        val m = AlertMonitor()
        m.reading(0x05, 118.0, 800.0, 0); m.reading(0x05, 118.0, 800.0, 5_000)
        check("dismiss: removes the alert", m.dismiss(AlertKind.COOLANT_HOT) is AlertChange.Cleared && m.alerts.isEmpty())
        check("dismiss: not again while still hot", m.reading(0x05, 118.0, 800.0, 6_000).isEmpty() && m.reading(0x05, 118.0, 800.0, 30_000).isEmpty())
        check("dismiss: cooling down reports nothing (already gone)", m.reading(0x05, 95.0, 800.0, 31_000).isEmpty() && m.reading(0x05, 95.0, 800.0, 36_000).isEmpty())
        m.reading(0x05, 118.0, 800.0, 40_000)
        check("dismiss: comes back if it overheats again", m.reading(0x05, 118.0, 800.0, 45_000).raised() == listOf(AlertKind.COOLANT_HOT))
        check("dismiss: nothing active returns null", m.dismiss(AlertKind.OIL_HOT) == null)
    }

    // ---- Ordering
    run {
        val m = AlertMonitor()
        m.reading(0x05, 118.0, 800.0, 0); m.reading(0x05, 118.0, 800.0, 5_000)
        m.reading(0x5C, 135.0, 800.0, 10_000); m.reading(0x5C, 135.0, 800.0, 15_000)
        check("alerts: newest first", m.alerts.map { it.kind } == listOf(AlertKind.OIL_HOT, AlertKind.COOLANT_HOT))
    }

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
