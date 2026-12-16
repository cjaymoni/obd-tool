// Checks for the demo electric car (DemoLink with electric = true, #70): what it answers, the power type
// the app works out from it (PowerType.kt) and its driving alerts (Alerts.kt), read the way
// ObdController reads a car. Run with tools/ev_check/run.sh.

import com.obdreader.app.*

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

private class Clock(var ms: Long = 1_000_000L)

private fun demo(clock: Clock, electric: Boolean = true) = DemoLink(clock = { clock.ms }, pause = {}, electric = electric) {}

/** The supported Mode 01 PIDs, asked as ObdController asks: 0100, then the next block while the car lists it. */
private fun supported(l: ObdLink): Set<Int> {
    val sup = mutableSetOf<Int>()
    var base = 0x00
    while (base <= 0xC0) {
        if (base != 0 && base !in sup) break
        sup += ObdParser.supportedPids(l.send("01%02X".format(base)), base)
        base += 0x20
    }
    return sup
}

private fun value(l: ObdLink, pid: Int): Double? {
    val p = Pids.BY_ID.getValue(pid)
    return ObdParser.mode01Data(l.send("01%02X".format(pid)), pid, p.bytes)?.let(p::valueOf)
}

private fun fuelCode(l: ObdLink): Int? = ObdParser.mode01Data(l.send("0151"), 0x51, 1)?.get(0)

fun main() {
    val clock = Clock()
    val ev = demo(clock)

    // ---- what it answers
    val sup = supported(ev)
    check("electric demo: lists speed, module voltage, fuel type and the battery pack",
        listOf(Pids.SPEED, 0x42, 0x51, 0x5B).all { it in sup })
    check("electric demo: lists no RPM, coolant, oil, fuel level, load or air flow",
        listOf(Pids.RPM, 0x05, 0x5C, 0x2F, 0x04, 0x10, 0x0B).none { it in sup })
    check("electric demo: an engine value it doesn't list is NO DATA", ev.send("010C") == "NO DATA" && ev.send("0105") == "NO DATA")
    check("electric demo: fuel type is electric (08)", fuelCode(ev) == 0x08)
    val pack = value(ev, 0x5B)
    check("electric demo: battery pack between 70 and 81 %", pack != null && pack in 69.0..81.0)
    check("electric demo: speed and module voltage answer", value(ev, Pids.SPEED) != null && value(ev, 0x42) != null)
    check("electric demo: no codes (stored, pending, permanent)",
        ObdParser.parseDtcs(ev.send("03"), "43", true).isEmpty() && ObdParser.parseDtcs(ev.send("07"), "47", true).isEmpty() &&
            ObdParser.parseDtcs(ev.send("0A"), "4A", true).isEmpty())
    check("electric demo: light off, no codes counted", CodeCheck.milFrom(ev.send("0101")) == Pair(false, 0))
    val readiness = Readiness.read(ev)
    check("electric demo: readiness lists no monitors as supported",
        readiness != null && readiness.second.none { it.state != Readiness.State.NOT_SUPPORTED })
    check("electric demo: no freeze frame, Mode 06 or maker data",
        listOf("020000", "020200", "0600", "06A2", "2101", "22F190").all { ev.send(it) == "NO DATA" })
    check("electric demo: its own VIN", ObdParser.parseVin(ev.send("0902")) == DemoLink.EV_VIN)
    check("electric demo: one computer answers (no gearbox filler)", !ev.send("0100").contains('\r'))
    check("electric demo: the engine-range UDS read has no codes", run {
        ev.send("ATSH7E0"); val r = ev.send("190208"); ev.send("ATSH7DF"); r.replace(" ", "").contains("5902") && !r.contains("0301")
    })
    check("electric demo: no gearbox answers the every-computer read", run {
        ev.send("ATSH7E1"); val r = ev.send("190208"); ev.send("ATSH7DF"); r == "NO DATA"
    })
    check("electric demo: a request that isn't hex gets '?'", ev.send("01ZZ") == "?")
    check("electric demo: CAN only", try { DemoLink(bus = DemoLink.Bus.ISO_9141, electric = true) {}; false } catch (e: IllegalArgumentException) { true })
    check("electric demo: not on OBD on UDS (which counts as CAN)",
        try { DemoLink(bus = DemoLink.Bus.OBD_ON_UDS, electric = true) {}; false } catch (e: IllegalArgumentException) { true })

    // ---- the usual demo car is unchanged
    val petrol = demo(Clock(), electric = false)
    check("usual demo: still petrol (01) with RPM and coolant",
        fuelCode(petrol) == 0x01 && Pids.RPM in supported(petrol) && value(petrol, Pids.RPM) != null && value(petrol, 0x05) != null)
    check("usual demo: still the same VIN", ObdParser.parseVin(petrol.send("0902")) == DemoLink.VIN)

    // ---- the power type the app takes from it
    val power = PowerType.decide(fuelCode(ev), saved = null, reportsPackLife = 0x5B in sup)
    check("electric demo: power type electric, from the car", power.type == PowerType.ELECTRIC && power.source == PowerInfo.Source.CAR)
    check("electric demo: engine temperature, revs, misfires, readiness and fuel don't apply; the pack does",
        power.notApplicable == setOf(CarArea.ENGINE_TEMPERATURE, CarArea.ENGINE_SPEED, CarArea.MISFIRES, CarArea.EMISSIONS_READINESS, CarArea.FUEL))
    check("battery pack readable: once connected, with 5B among the live values",
        PowerType.packReadable(connected = true, activePids = sup.filter { it == 0x5B || it == Pids.SPEED }))
    check("battery pack readable: not while connecting, whatever was listed", !PowerType.packReadable(false, listOf(0x5B)))
    check("battery pack readable: not once a listed 5B that never answers is taken out of the live values",
        !PowerType.packReadable(true, listOf(Pids.SPEED, 0x42)))
    check("usual demo: power type petrol, battery pack doesn't apply",
        PowerType.decide(fuelCode(petrol), null, 0x5B in supported(petrol)).let { it.type == PowerType.PETROL && it.notApplicable == setOf(CarArea.BATTERY_PACK) })

    // ---- driving alerts over one 15-minute cycle, polled as the controller does (values every 2 s)
    val drive = Clock()
    val car = demo(drive)
    val carSup = supported(car)
    val monitor = AlertMonitor(chargesWhileDriving = { power.type.hasTractionBattery })
    val raised = mutableListOf<Pair<AlertKind, Long>>()
    val titles = mutableListOf<String>()
    val cleared = mutableListOf<Pair<AlertKind, Long>>()
    val start = drive.ms
    while (drive.ms - start <= 15 * 60_000L) {
        val now = drive.ms
        val speed = value(car, Pids.SPEED)
        val changes = mutableListOf<AlertChange>()
        // every alert-watched value the car lists, as the scheduler polls them; RPM is unknown (none)
        for (pid in listOf(AlertMonitor.PID_COOLANT, AlertMonitor.PID_OIL, AlertMonitor.PID_MODULE_VOLTAGE)) {
            if (pid !in carSup) continue
            val v = value(car, pid) ?: continue
            changes += monitor.reading(pid, v, rpm = null, nowMs = now, speedKmh = speed)
        }
        for (c in changes) when (c) {
            is AlertChange.Raised -> { raised += c.alert.kind to (now - start); titles += c.alert.title }
            is AlertChange.Cleared -> cleared += c.kind to (now - start)
        }
        drive.ms += 2_000
    }
    check("electric demo alerts: only 'not charging' is raised (no overheating without an engine)",
        raised.map { it.first }.distinct() == listOf(AlertKind.BATTERY_NOT_CHARGING))
    val raisedAt = raised.firstOrNull()?.second ?: -1
    check("electric demo alerts: 12 V not charging raised about 8 minutes in (after 2 min of driving below 12.3 V)",
        raisedAt in 470_000L..540_000L)
    check("electric demo alerts: it's the 12 V wording", titles.isNotEmpty() && titles.all { it.startsWith("12 V") })
    val clearedAt = cleared.firstOrNull { it.first == AlertKind.BATTERY_NOT_CHARGING }?.second ?: -1
    check("electric demo alerts: it ends after 2 min of driving charged again (by about 11 minutes)", clearedAt in 650_000L..720_000L)

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
