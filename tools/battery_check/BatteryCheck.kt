// Checks for Battery Health: the 12V battery's rules and the code that runs a check (against the demo car and
// made-up voltage curves), the main-battery estimate, the battery log's cleaning and the saved results.
// Run with tools/battery_check/run.sh.

import com.obdreader.app.*
import com.obdreader.app.Battery12VCheckKind.CHARGING
import com.obdreader.app.Battery12VCheckKind.RESTING
import com.obdreader.app.Battery12VCheckKind.STARTING
import java.io.IOException
import kotlin.math.abs

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}
private fun near(a: Double?, b: Double, by: Double = 0.01) = a != null && abs(a - b) <= by

private val LEAD = Battery12VType.LEAD_ACID
private val LI = Battery12VType.LITHIUM

/** Runs a resting or charging check, one step a second, until a result or [maxS] steps. @return the result and after how many seconds. */
private fun watch(kind: Battery12VCheckKind, highVoltageCar: Boolean = false, maxS: Int = 200, rpm: (Int) -> Double?, coolant: Double? = null,
                  volts: (Int) -> Double?): Pair<Battery12VWatch.Result?, Int> {
    val w = Battery12VWatch(kind, highVoltageCar)
    for (s in 0..maxS) w.step(5_000L + s * 1_000L, volts(s), rpm(s), coolant)?.let { return it to s }
    return null to maxS
}

/**
 * Plays the voltage [curve] (ms → volts) to the starting check, one reading every [everyMs]; the engine runs from
 * [runsFrom] ms (null = never). [lostAt] readings (by time) get no answer.
 */
private fun crank(everyMs: Long, runsFrom: Long?, untilMs: Long = 20_000, lost: (Long) -> Boolean = { false }, curve: (Long) -> Double): Pair<Battery12VOutcome?, Battery12VStart> {
    val s = Battery12VStart()
    var t = 0L
    while (t < untilMs) {
        s.reading(t, if (lost(t)) null else curve(t))?.let { return it to s }
        if (s.phase == Battery12VStart.Phase.ASK_ENGINE) s.engine(runsFrom != null && t >= runsFrom)?.let { return it to s }
        t += everyMs
    }
    return null to s
}

/** Off at [rest], the starter's jolt to [jolt] for 60 ms, then [crank] V until [ms] after the start at 5 s, then charging at 14.2. */
private fun startCurve(rest: Double = 12.6, jolt: Double = 9.0, crank: Double = 10.8, ms: Long = 900): (Long) -> Double = { t ->
    when { t < 5_000 -> rest; t < 5_060 -> jolt; t < 5_000 + ms -> crank; else -> 14.2 }
}

/** A link that answers only what [answer] gives, and remembers what it was asked. */
private class ScriptLink(private val answer: (String) -> String) : ObdLink {
    val sent = mutableListOf<String>()
    override val isConnected = true
    override val isCan = true
    override val protocol = "6"
    override val elmVersion = "test"
    override fun send(cmd: String, timeoutMs: Long): String { sent += cmd; return answer(cmd) }
    override fun readVoltage(timeoutMs: Long) = AdapterChip.voltage(send("ATRV", timeoutMs))
    override fun close() = Unit
}

private class Clock(var ms: Long = 1_000_000L)

private fun adapterReplies() {
    fun v(s: String) = AdapterChip.voltage(s)
    check("voltage reply: 12.6V", v("12.6V") == AdapterVoltage(12.6))
    check("voltage reply: with a space, lower case, no unit", v("12.6 V").volts == 12.6 && v("12.6v").volts == 12.6 && v("12.6").volts == 12.6)
    check("voltage reply: refused, empty, timed out or an error gives none", listOf("?", "", "\nNO DATA", "12.\nNO DATA", "STOPPED", "OK")
        .all { v(it) == AdapterVoltage(null) })
    check("voltage reply: two answers at once give none", v("12.6V\r12.4V").volts == null)
    check("voltage reply: impossible voltages give none", v("0.0V").volts == null && v("99.9V").volts == null)
    check("voltage reply: LV RESET or the power-up banner means it restarted", v("LV RESET").restarted && v("ELM327 v1.5").restarted && v("LV RESET").volts == null)
    check("voltage reply: echo back on means it restarted too", v("ATRV\r12.6V") == AdapterVoltage(12.6, restarted = true))
    check("a link that can't measure voltage says none", object : ObdLink {
        override val isConnected = true; override val isCan = true; override val protocol = "6"; override val elmVersion = ""
        override fun send(cmd: String, timeoutMs: Long) = error("asked"); override fun close() = Unit
    }.readVoltage() == AdapterVoltage(null))
}

private fun types() {
    check("type: what the user said always wins", PowerType.entries.all { Battery12V.typeFor(LI, it, false) == LI && Battery12V.typeFor(LEAD, it, true) == LEAD })
    check("type: a petrol or diesel car counts as lead-acid", Battery12V.typeFor(null, PowerType.PETROL, false) == LEAD && Battery12V.typeFor(null, PowerType.DIESEL, false) == LEAD)
    check("type: an unknown car with engine values counts as lead-acid", Battery12V.typeFor(null, PowerType.UNKNOWN, noEngineValues = false) == LEAD)
    check("type: an electric car or hybrid is asked, never assumed", listOf(PowerType.ELECTRIC, PowerType.HYBRID, PowerType.PLUG_IN_HYBRID)
        .all { Battery12V.typeFor(null, it, false) == null })
    check("type: an unknown car without engine values is asked", Battery12V.typeFor(null, PowerType.UNKNOWN, noEngineValues = true) == null)

    check("starting check: petrol, diesel and unknown cars that report engine speed", listOf(PowerType.PETROL, PowerType.DIESEL, PowerType.UNKNOWN)
        .all { STARTING in Battery12V.kindsFor(it, reportsRpm = true) })
    check("starting check: never on an electric car or hybrid, even one that reports engine speed", listOf(PowerType.ELECTRIC, PowerType.HYBRID, PowerType.PLUG_IN_HYBRID)
        .all { STARTING !in Battery12V.kindsFor(it, reportsRpm = true) })
    check("starting check: not without engine speed", STARTING !in Battery12V.kindsFor(PowerType.PETROL, reportsRpm = false))
    check("resting and charging checks on every car", PowerType.entries.all { Battery12V.kindsFor(it, false).containsAll(listOf(RESTING, CHARGING)) })
}

private fun live() {
    fun l(v: Double?, on: Boolean, t: Battery12VType? = LEAD) = Battery12V.live(v, on, t)
    check("live: a lithium battery or an unknown type is never judged", listOf(9.0, 11.0, 12.2, 13.9, 16.0).all { v ->
        listOf(true, false).all { on -> l(v, on, LI) == Battery12VLive.NOT_JUDGED && l(v, on, null) == Battery12VLive.NOT_JUDGED } })
    check("live: no reading", l(null, true) == Battery12VLive.NONE)
    check("live: engine running", l(14.2, true) == Battery12VLive.CHARGING && l(12.6, true) == Battery12VLive.CHARGING_UNCLEAR &&
        l(12.2, true) == Battery12VLive.NOT_CHARGING && l(15.6, true) == Battery12VLive.TOO_HIGH)
    check("live: a smart alternator's 12.4–12.8 V isn't a fault", listOf(12.4, 12.6, 12.8).all { l(it, true) == Battery12VLive.CHARGING_UNCLEAR })
    check("live: engine off", l(12.6, false) == Battery12VLive.OFF_OK && l(12.4, false) == Battery12VLive.OFF_OK &&
        l(12.3, false) == Battery12VLive.OFF_LOW && l(11.9, false) == Battery12VLive.OFF_VERY_LOW)
    check("live: same limits as the driving alerts", Battery12V.NOT_CHARGING_V == AlertMonitor.LOW_V_RAISE && Battery12V.TOO_HIGH_V == AlertMonitor.HIGH_V_RAISE)
}

private fun resting() {
    fun rest(v: Double) = watch(RESTING, rpm = { 0.0 }, coolant = 25.0) { v }.first?.outcome
    check("resting: 12.4 V and more is good", rest(12.4) == Battery12VOutcome.REST_GOOD && rest(12.9) == Battery12VOutcome.REST_GOOD)
    check("resting: 12.0 to 12.4 V is getting weak", rest(12.39) == Battery12VOutcome.REST_LOW && rest(12.0) == Battery12VOutcome.REST_LOW)
    check("resting: under 12.0 V needs a test", rest(11.99) == Battery12VOutcome.REST_VERY_LOW && rest(10.5) == Battery12VOutcome.REST_VERY_LOW)
    check("resting: 13.2 V isn't a resting voltage", rest(13.2) == Battery12VOutcome.REST_ON_CHARGE)
    val odd = watch(RESTING, rpm = { 0.0 }) { s -> if (s == 2) 9.0 else 12.6 }
    check("resting: one odd reading doesn't decide (median of 5)", odd.first == Battery12VWatch.Result(Battery12VOutcome.REST_GOOD, 12.6) && odd.second == 4)
    check("resting: not with the engine running", watch(RESTING, rpm = { 800.0 }) { 12.6 }.first?.outcome == Battery12VOutcome.REST_ENGINE_ON)
    check("resting: not with a warm engine", watch(RESTING, rpm = { 0.0 }, coolant = 75.0) { 12.6 }.first?.outcome == Battery12VOutcome.REST_ENGINE_WARM)
    check("resting: a hot day isn't a warm engine", watch(RESTING, rpm = { 0.0 }, coolant = 45.0) { 12.6 }.first?.outcome == Battery12VOutcome.REST_GOOD)
    check("resting: works on a car with no engine values", watch(RESTING, true, rpm = { null }) { 12.6 }.first?.outcome == Battery12VOutcome.REST_GOOD)
    check("resting: no voltage from the adapter", watch(RESTING, rpm = { 0.0 }) { null }.first?.outcome == Battery12VOutcome.NO_VOLTAGE)
}

private fun charging() {
    val good = watch(CHARGING, rpm = { 800.0 }) { 14.2 }
    check("charging: 13.2 to 15.5 V is good, in a few seconds", good.first == Battery12VWatch.Result(Battery12VOutcome.CHARGE_GOOD, 14.2) && good.second == 4)
    val settles = watch(CHARGING, rpm = { 800.0 }) { s -> if (s < 30) 12.6 else 14.0 }
    check("charging: a late start of charging still counts", settles.first?.outcome == Battery12VOutcome.CHARGE_GOOD && settles.second < 40)
    val smart = watch(CHARGING, rpm = { 800.0 }) { 12.6 }
    check("charging: a smart alternator resting at 12.6 V is 'couldn't check', not a fault", smart.first?.outcome == Battery12VOutcome.CHARGE_UNCLEAR &&
        smart.first?.outcome?.verdict == BatteryVerdict.NOT_CHECKED && smart.second == 120)
    val flat = watch(CHARGING, rpm = { 800.0 }) { 12.0 }
    check("charging: under 12.3 V for 2 minutes needs a test", flat.first == Battery12VWatch.Result(Battery12VOutcome.CHARGE_NOT, 12.0) && flat.second == 120)
    check("charging: under 12.3 V but not all the time is unclear", watch(CHARGING, rpm = { 800.0 }) { s -> if (s % 20 == 0) 12.7 else 12.1 }
        .first?.outcome == Battery12VOutcome.CHARGE_UNCLEAR)
    val high = watch(CHARGING, rpm = { 800.0 }) { 15.8 }
    check("charging: over 15.5 V for 30 s needs a test", high.first?.outcome == Battery12VOutcome.CHARGE_TOO_HIGH && high.second == 30)
    check("charging: a short peak over 15.5 V doesn't", watch(CHARGING, rpm = { 800.0 }) { s -> if (s < 20) 15.6 else 14.4 }.first?.outcome == Battery12VOutcome.CHARGE_GOOD)
    check("charging: needs the engine running", watch(CHARGING, rpm = { 0.0 }) { 12.5 }.first?.outcome == Battery12VOutcome.CHARGE_ENGINE_OFF)
    check("charging: the engine stopping ends it", watch(CHARGING, rpm = { s -> if (s < 50) 800.0 else 0.0 }) { 12.6 }.let {
        it.first?.outcome == Battery12VOutcome.CHARGE_ENGINE_OFF && it.second == 50 })
    check("charging: an electric car at 14 V is good", watch(CHARGING, true, rpm = { null }) { 14.0 }.first?.outcome == Battery12VOutcome.CHARGE_GOOD)
    check("charging: a hybrid with its engine off at 14 V is good", watch(CHARGING, true, rpm = { 0.0 }) { 14.0 }.first?.outcome == Battery12VOutcome.CHARGE_GOOD)
    check("charging: an electric car at 12 V isn't called a fault (it may not be switched to ready)",
        watch(CHARGING, true, rpm = { null }) { 12.0 }.first?.outcome == Battery12VOutcome.CHARGE_CAR_OFF)
    check("charging: no voltage", watch(CHARGING, rpm = { 800.0 }) { null }.first?.outcome == Battery12VOutcome.NO_VOLTAGE)
}

private fun starting() {
    val (o, s) = crank(80, runsFrom = 5_900, curve = startCurve())
    check("starting: a healthy start is good, judged by the voltage held (10.8), not the first jolt (9.0)", o == Battery12VOutcome.START_GOOD && near(s.held(), 10.8))
    check("starting: the jolt is still reported as the lowest reading when one caught it",
        crank(20, 5_900, curve = startCurve()).let { (o2, s2) -> o2 != null && near(s2.lowest, 9.0) })
    check("starting: the jolt never decides, however fast the adapter reads", (5L..290L step 3).all { every ->
        crank(every, 5_900, curve = startCurve(ms = 1_200)).let { (o3, s3) -> o3 == Battery12VOutcome.START_GOOD && near(s3.held(), 10.8) } })
    check("starting: a weak battery is found at any of those speeds too", (5L..290L step 3).all { every ->
        crank(every, 5_900, curve = startCurve(crank = 9.3, ms = 1_200)).first == Battery12VOutcome.START_LOW })
    // the voltage is as it was when asked, the time when the reply came: one reply stuck in the phone for a moment
    check("starting: the jolt doesn't decide either when a reply comes late", (20L..100L step 5).all { every -> (100L..250L step 25).all { late ->
        val st = Battery12VStart(); var t = 0L; var o4: Battery12VOutcome? = null; var stuck = false
        while (o4 == null && t < 20_000) {
            val v = startCurve(ms = 1_200)(t)
            if (!stuck && t in 5_000L..5_059L && t + every >= 5_060) { stuck = true; t += late }
            o4 = st.reading(t, v)
            if (o4 == null && st.phase == Battery12VStart.Phase.ASK_ENGINE) o4 = st.engine(t >= 5_900)
            t += every
        }
        o4 == Battery12VOutcome.START_GOOD || o4 == Battery12VOutcome.START_TOO_SLOW // never a weak battery
    } })
    check("starting: 9.6 to 10 V is getting weak", crank(80, 5_900, curve = startCurve(crank = 9.8)).first == Battery12VOutcome.START_WEAK &&
        crank(80, 5_900, curve = startCurve(crank = 9.6)).first == Battery12VOutcome.START_WEAK)
    check("starting: under 9.6 V needs a test", crank(80, 5_900, curve = startCurve(crank = 9.4)).first == Battery12VOutcome.START_LOW)
    check("starting: exactly 10 V is good", crank(80, 5_900, curve = startCurve(crank = 10.0)).first == Battery12VOutcome.START_GOOD)

    val slow = crank(400, 5_900, curve = startCurve())
    check("starting: a slow adapter is told before the engine is started", slow.first == Battery12VOutcome.START_TOO_SLOW && slow.second.before == null)
    check("starting: 'couldn't measure' is what a slow adapter says", Battery12VOutcome.START_TOO_SLOW.text.startsWith("Couldn't measure") &&
        Battery12VOutcome.START_TOO_SLOW.verdict == BatteryVerdict.NOT_CHECKED)
    check("starting: too few readings of a very short start isn't judged", crank(250, 5_400, curve = startCurve(ms = 400)).first == Battery12VOutcome.START_TOO_SLOW)
    check("starting: readings lost in the middle of the start isn't judged",
        crank(80, 5_900, lost = { it in 5_200..5_700 }, curve = startCurve()).first == Battery12VOutcome.START_TOO_SLOW)
    check("starting: a drop missed altogether isn't judged", crank(80, 5_900, lost = { it in 5_000..5_950 }, curve = startCurve()).first == Battery12VOutcome.START_TOO_SLOW)

    val glow = crank(80, runsFrom = 9_900) { t -> when { t < 5_000 -> 12.6; t < 8_000 -> 11.4; t < 9_000 -> 12.5; t < 9_900 -> 10.6; else -> 14.2 } }
    check("starting: a diesel's glow plugs aren't taken for the start", glow.first == Battery12VOutcome.START_GOOD && near(glow.second.held(), 10.6))
    val lights = crank(80, runsFrom = 5_900) { t -> if (t in 2_000..5_000) 12.1 else startCurve()(t) }
    check("starting: headlights aren't taken for the start", lights.first == Battery12VOutcome.START_GOOD)
    val fails = crank(80, runsFrom = null) { t -> if (t in 5_000..9_000) 8.6 else 12.0 }
    check("starting: a battery too weak to start the engine is an answer", fails.first == Battery12VOutcome.START_LOW)
    val letGo = crank(80, runsFrom = 8_000) { t -> when { t < 5_000 -> 12.6; t < 5_500 -> 10.9; t < 7_000 -> 12.5; t < 8_000 -> 10.7; else -> 14.1 } }
    check("starting: a key let go too soon, then a real start", letGo.first == Battery12VOutcome.START_GOOD && near(letGo.second.held(), 10.7))
    check("starting: nothing happens, no answer", crank(80, null) { 12.6 }.first == null)
    val smart = crank(80, 5_900) { t -> if (t < 5_900) startCurve()(t) else 12.4 }
    check("starting: also when the alternator doesn't charge straight away", smart.first == Battery12VOutcome.START_GOOD)
}

/** Runs a check over [link] on a fake clock; resting and charging steps come a second apart. */
private fun run(link: ObdLink, kind: Battery12VCheckKind, clock: Clock, highVoltageCar: Boolean = false, supported: Set<Int> = setOf(Pids.RPM, 0x05),
                log: MutableList<String> = mutableListOf(), steps: MutableList<Battery12VProgress.Step> = mutableListOf(), stopped: () -> Boolean = { false }): Battery12VRunner.Result? {
    val r = Battery12VRunner(link, kind, highVoltageCar, supported, { clock.ms }, { clock.ms += it }, { log += it }, stopped) { if (steps.lastOrNull() != it.step) steps += it.step }
    if (kind == STARTING) return r.start()
    repeat(200) { r.step()?.let { return it }; clock.ms += Battery12VWatch.STEP_MS }
    return null
}

private fun runner() {
    fun demo(clock: Clock, electric: Boolean = false, sent: MutableList<String> = mutableListOf()) =
        DemoLink(clock = { clock.ms }, pause = { clock.ms += it }, electric = electric) { if (it.startsWith("> ")) sent += it.drop(2) }

    val sent = mutableListOf<String>(); val log = mutableListOf<String>(); val steps = mutableListOf<Battery12VProgress.Step>()
    val c1 = Clock(); val petrol = demo(c1, sent = sent)
    petrol.play(DemoLink.BatteryScene.START)
    val start = run(petrol, STARTING, c1, log = log, steps = steps)
    check("demo car: the starting check catches its start", start?.outcome == Battery12VOutcome.START_GOOD && start.volts!! in 10.5..11.1)
    check("demo car: the screen goes from get ready to start the engine to starting", steps == listOf(Battery12VProgress.Step.GET_READY,
        Battery12VProgress.Step.START_ENGINE, Battery12VProgress.Step.STARTING))
    check("the starting check asks the car for nothing but the engine speed", sent.toSet() == setOf("ATRV", "010C"))
    val firstDrop = sent.indexOfFirst { it == "ATRV" }; val rpmAsks = sent.mapIndexedNotNull { i, s -> i.takeIf { s == "010C" } }
    check("the starting check asks the car nothing between the first voltage and the engine running", rpmAsks.first() < firstDrop && rpmAsks.drop(1).let { asks -> asks.zipWithNext().all { (a, b) -> b == a + 1 } })
    check("the log has the readings and the result", log.any { "CRANKING" in it } && log.last().contains("result: Good (START_GOOD)"))

    val c2 = Clock()
    check("demo car: the starting check won't run with the engine on", run(demo(c2), STARTING, c2)?.outcome == Battery12VOutcome.START_ALREADY_RUNNING)
    val c3 = Clock(); val rested = demo(c3).also { it.play(DemoLink.BatteryScene.RESTED) }
    check("demo car: the resting check", run(rested, RESTING, c3).let { it?.outcome == Battery12VOutcome.REST_GOOD && near(it.volts, 12.6) })
    rested.play(null)
    check("demo car: back to its usual drive afterwards", run(rested, RESTING, c3)?.outcome == Battery12VOutcome.REST_ENGINE_ON)
    val c4 = Clock()
    check("demo car: the charging check", run(demo(c4), CHARGING, c4)?.outcome == Battery12VOutcome.CHARGE_GOOD)
    val c5 = Clock(); val late = demo(c5); c5.ms += 365_000
    check("demo car: the charging check during its not-charging script", run(late, CHARGING, c5)?.outcome == Battery12VOutcome.CHARGE_NOT)
    val c6 = Clock(); val evSent = mutableListOf<String>()
    check("demo electric car: the charging check, asking the car nothing", run(demo(c6, electric = true, sent = evSent), CHARGING, c6, true, supported = setOf(Pids.SPEED, 0x42))
        ?.outcome == Battery12VOutcome.CHARGE_GOOD && evSent.toSet() == setOf("ATRV"))

    val c7 = Clock()
    val dead = ScriptLink { c7.ms += 60; if (it == "ATRV") "?" else "410C0000" }
    check("an adapter that can't measure the voltage", run(dead, STARTING, c7)?.outcome == Battery12VOutcome.NO_VOLTAGE)
    val c8 = Clock(); val restarts = ScriptLink { c8.ms += 60; when { it != "ATRV" -> "410C0000"; c8.ms < 1_002_000 -> "12.6V"; c8.ms < 1_002_300 -> "8.9V"; else -> "ATRV\r12.1V" } }
    check("an adapter that restarts during the start ends the check with an error, not a verdict",
        try { run(restarts, STARTING, c8); false } catch (e: AdapterRestartedException) { true })
    val c9 = Clock(); val gone = ScriptLink { if (it == "ATRV") throw IOException("gone") else "410C0000" }
    check("a lost adapter ends it with its error", try { run(gone, STARTING, c9); false } catch (e: IOException) { e !is AdapterRestartedException })
    val c10 = Clock(); var n = 0
    check("stopping it gives no result", run(ScriptLink { c10.ms += 60; if (it == "ATRV") "12.6V" else "410C0000" }, STARTING, c10, stopped = { ++n > 30 }) == null)
    val c11 = Clock()
    check("no start within the time: not seen", run(ScriptLink { c11.ms += 60; if (it == "ATRV") "12.6V" else "410C0000" }, STARTING, c11)?.outcome == Battery12VOutcome.START_NOT_SEEN)
}

private fun words() {
    check("no 12V result ever shows a percentage", Battery12VOutcome.entries.none { "%" in it.text || "percent" in it.text } && BatteryVerdict.entries.none { "%" in it.label })
    check("the four results are the agreed ones", BatteryVerdict.entries.map { it.label } == listOf("Good", "Getting weak", "Get it tested", "Couldn't check"))
}

private fun alerts() {
    fun feed(m: AlertMonitor, v: Double, from: Long, to: Long) = (from..to step 10_000).flatMap { m.voltage(v, 1500.0, it) }
    var lead = false
    val m = AlertMonitor(leadAcidLimitsApply = { lead })
    check("alerts: a lithium 12V battery raises none, low or high", feed(m, 11.5, 0, 300_000).isEmpty() && feed(m, 16.0, 310_000, 600_000).isEmpty())
    lead = true
    check("alerts: a lead-acid one still does", feed(m, 11.5, 610_000, 740_000).any { it is AlertChange.Raised })
    lead = false
    check("alerts: saying it's lithium mid-drive ends the alert", feed(m, 11.5, 750_000, 750_000) == listOf(AlertChange.Cleared(AlertKind.BATTERY_NOT_CHARGING)) && m.alerts.isEmpty())
}

private fun estimate() {
    val car = ChargeInput(60.0, 20.0, 80.0, 32.4, EnergyMeter.CAR, null)
    // 32.4 / 0.60 / 60 × 100 = 90; the percentages could each be half a point off: 32.4/0.61 and 32.4/0.59
    check("estimate: the formula, with only the rounding on the car's own figure", ChargeEstimate.range(car) == HealthRange(88, 92))
    val ac = car.copy(addedKwh = 36.0, meter = EnergyMeter.CHARGER, chargeType = ChargeType.AC)
    // low: 36 × 0.872 / 0.61 / 60 = 85.77; high: 36 × 0.949 / 0.59 / 60 = 96.51
    check("estimate: charging losses widen the range", ChargeEstimate.range(ac) == HealthRange(85, 97))
    // low: 36 × 0.758 / 0.61 / 60 = 74.56; high: 36 × 0.873 / 0.59 / 60 = 88.78
    check("estimate: a household socket loses more", ChargeEstimate.range(ac.copy(chargeType = ChargeType.SOCKET, meter = EnergyMeter.METER)) == HealthRange(74, 89))
    // low: 36 × 0.85 / 0.61 / 60 = 83.61; high: 36 × 0.99 / 0.59 / 60 = 100.68
    check("estimate: a fast charger", ChargeEstimate.range(ac.copy(chargeType = ChargeType.DC)) == HealthRange(83, 101))
    check("estimate: always a range, never one number", listOf(50.0, 60.0, 80.0, 100.0).all { added -> (20..120 step 10).all { size ->
        EnergyMeter.entries.all { m -> ChargeType.entries.all { t -> ChargeEstimate.range(ChargeInput(size.toDouble(), 0.0, added, size * added / 100, m, t)).let { it.low < it.high } } } } })
    fun bad(i: ChargeInput) = ChargeEstimate.problem(i) != null
    check("estimate: good input has no problem", listOf(car, ac).none(::bad))
    check("estimate: exactly 50 points is enough, 49 isn't", !bad(ac.copy(startPercent = 30.0, addedKwh = 30.0)) && bad(ac.copy(startPercent = 31.0, addedKwh = 30.0)))
    check("estimate: refuses ends that make no sense", bad(ac.copy(startPercent = 80.0, endPercent = 20.0)) && bad(ac.copy(startPercent = -1.0)) &&
        bad(ac.copy(endPercent = 101.0)) && bad(ac.copy(startPercent = 80.0)))
    check("estimate: refuses energy and sizes that can't be", bad(ac.copy(addedKwh = 0.0)) && bad(ac.copy(addedKwh = -5.0)) && bad(ac.copy(originalKwh = 0.0)) &&
        bad(ac.copy(originalKwh = 5_000.0)) && bad(ac.copy(addedKwh = Double.NaN)) && bad(ac.copy(originalKwh = Double.POSITIVE_INFINITY)))
    check("estimate: refuses figures that don't fit together", bad(ac.copy(addedKwh = 70.0)) && bad(ac.copy(addedKwh = 5.0)))
    check("estimate: needs how it was charged, except for the car's own figure", bad(ac.copy(chargeType = null)) && !bad(car.copy(chargeType = null)))
    check("estimate: a home meter can't have seen a fast charge", bad(ac.copy(meter = EnergyMeter.METER, chargeType = ChargeType.DC)))
    check("estimate: the losses used are named", "5–13 %" in ChargeEstimate.explanation(ac) && "ADAC" in ChargeEstimate.explanation(ac) && "ADAC" !in ChargeEstimate.explanation(car))
    check("estimate: says it's no proof for buying or selling", "isn't proof" in ChargeEstimate.DISCLAIMER && "buying or selling" in ChargeEstimate.DISCLAIMER)
    check("sources: the two labels", BatterySource.CAR.label == "Read from your car" && BatterySource.ESTIMATE.label == "Estimate")
}

private fun log() {
    val vin = "1HGCM82633A004352"; val hex = vin.map { "%02X".format(it.code) }
    fun c(s: String, vararg secrets: String) = BatteryLogCleaner.clean(s, secrets.toList())
    check("log: the VIN goes, as text", vin !in c("car $vin here", vin) && c("car $vin here", vin) == "car [VIN removed] here")
    check("log: the VIN goes even when the app doesn't know it yet", c("car $vin here") == "car [VIN removed] here")
    check("log: the VIN goes as hex, with and without spaces", hex.joinToString("") !in c("< 490201" + hex.joinToString(""), vin) && hex.joinToString(" ") !in c(hex.joinToString(" "), vin))
    check("log: Bluetooth addresses go", c("to 00:1D:A5:68:98:8B now") == "to [address removed] now" && "00:1D" !in c("ble:00:1D:A5:68:98:8B", "ble:00:1D:A5:68:98:8B"))
    check("log: Wi-Fi addresses go, with their port", c("at 192.168.0.10:35000") == "at [address removed]")
    check("log: readings stay", listOf("5120 ms: CRANKING: 10.6 V", "0 ms: 12.61 V, 0.0 rpm, coolant 25.0 °C", "adapter ELM327 v1.5 (clone)", "> 7E7 220005 < 62000548").all { c(it, vin) == it })
    BatteryLog.clear()
    repeat(1_200) { BatteryLog.add("line $it $vin") }
    check("log: cleaned as it's added, and only the newest 1000 lines stay", BatteryLog.text().lines().let { it.size == 1_000 && it.last() == "line 1199 [VIN removed]" })
    BatteryLog.clear()
}

private fun saved() {
    val now = 1_800_000_000_000L
    val a = Car("a", "Mum's car", "1HGCM82633A004352", "Honda", "Accord", 2003, null, 5, battery12V = Battery12VType.LITHIUM)
    val b = Car("b", "Van", null, null, null, null, null, 4)
    val good = Battery12VCheck(now - 5_000, now - 5_000, false, RESTING, Battery12VOutcome.REST_GOOD, 12.6, null, "a")
    val start = Battery12VCheck(now - 4_000, now - 4_000, false, STARTING, Battery12VOutcome.START_WEAK, 9.8, 9.1, "b")
    val est = CapacityEstimate(now - 3_000, now - 3_000, false, ChargeInput(60.0, 20.0, 80.0, 36.0, EnergyMeter.CHARGER, ChargeType.AC), "a")
    val h = HistoryData(emptyList(), emptyList(), listOf(a, b), listOf(good, start), listOf(est))
    val text = HistoryBackup.encode(h)
    HistoryBackup.Source.entries.forEach { src ->
        check("saved: everything reads back ($src)", HistoryBackup.decode(text, now, src) == HistoryBackup.Decoded(h, 0))
    }
    check("saved: still format version 2, so an older app can read the rest", "\"version\":2" in text && HistoryBackup.VERSION == 2)
    val old = HistoryBackup.decode("""{"format":"obd-reader-history","version":2,"checks":[],"clears":[],"cars":[{"id":"a","name":"Mum"}]}""", now).history
    check("saved: a file from before battery results reads with none", old.battery12V.isEmpty() && old.estimates.isEmpty() && old.cars.single().battery12V == null)
    fun one(entry: String, key: String = "battery12v", src: HistoryBackup.Source = HistoryBackup.Source.IMPORT) =
        HistoryBackup.decode("""{"format":"obd-reader-history","version":2,"checks":[],"$key":[$entry]}""", now, src)
    check("saved: a result this version doesn't know is left out, not fatal", one("""{"id":1,"time":1,"kind":"RESTING","outcome":"SOMETHING_NEW"}""").let { it.skipped == 1 && it.history.battery12V.isEmpty() })
    check("saved: an import from the future is left out", one("""{"id":1,"time":${now + 200_000_000},"kind":"RESTING","outcome":"REST_GOOD"}""").skipped == 1)
    check("saved: an impossible voltage is dropped", one("""{"id":1,"time":1,"kind":"RESTING","outcome":"REST_GOOD","volts":900}""").history.battery12V.single().volts == null)
    check("saved: an estimate that couldn't have been accepted is left out",
        one("""{"id":1,"time":1,"originalKwh":60,"start":70,"end":80,"addedKwh":6,"meter":"CAR"}""", "estimates").let { it.skipped == 1 && it.history.estimates.isEmpty() })
    check("saved: a result under a car that isn't in the file has none", one("""{"id":1,"time":1,"kind":"RESTING","outcome":"REST_GOOD","car":"zz"}""").history.battery12V.single().carId == null)

    val merged = HistoryBackup.merge(h, h)
    check("import: nothing twice", merged.history == h && merged.batteryAdded == 0)
    val phone = HistoryData(emptyList(), emptyList(), listOf(Car("mine", "Accord", a.vin, null, null, null, null, 9)))
    val moved = HistoryBackup.merge(phone, h)
    check("import: results follow their car to this phone's copy of it", moved.batteryAdded == 3 && moved.history.battery12V.first { it.id == good.id }.carId == "mine" &&
        moved.history.estimates.single().carId == "mine")
    check("import: the summary counts them", "Added 3 battery results." in ImportResult(0, 0, 0, 0, batteryAdded = 3).summary())
    check("import: only the newest are kept", HistoryBackup.merge(HistoryData(emptyList(), emptyList()), HistoryData(emptyList(), emptyList(), emptyList(),
        (1L..10L).map { good.copy(id = it, timeMs = it, carId = null) }), max = 4).history.battery12V.map { it.id } == listOf(7L, 8L, 9L, 10L))

    val gone = HistoryRules.withoutCar(h, "a", deleteChecks = true)
    check("deleting a car with its checks deletes its battery results", gone.battery12V == listOf(start) && gone.estimates.isEmpty())
    val kept = HistoryRules.withoutCar(h, "a", deleteChecks = false)
    check("deleting only the car keeps them, under none", kept.battery12V.first { it.id == good.id }.carId == null && kept.estimates.single().carId == null)
    val overturned = HistoryRules.movedSince(h, now - 4_500, "b", "a")
    check("a wrong first guess of the car takes this drive's results along", overturned.battery12V.map { it.carId } == listOf("a", "a"))
    val unsaved = h.copy(battery12V = listOf(good.copy(carId = null), good.copy(id = 9, timeMs = 9, carId = null)), estimates = emptyList())
    check("saving the connected car takes this drive's results, not older ones", HistoryRules.withCar(unsaved, b, now - 10_000).battery12V.map { it.carId } == listOf("b", null))
}

fun main() {
    adapterReplies(); types(); live(); resting(); charging(); starting(); runner(); words(); alerts(); estimate(); log(); saved()
    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
