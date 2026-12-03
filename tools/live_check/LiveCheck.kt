// Checks for live-data polling order (app/src/main/java/com/obdreader/app/PollScheduler.kt).
// The project has no unit-test setup yet; run with tools/live_check/run.sh.
// Once JUnit is approved this moves to app/src/test.

import com.obdreader.app.*

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

private const val COOLANT = 0x05
private const val THROTTLE = 0x11

/** Run the scheduler for [seconds] with every request taking [requestMs]; returns the times each PID was asked. */
private fun simulate(pids: List<Int>, requestMs: Long, seconds: Int): Map<Int, List<Long>> {
    val s = PollScheduler.forLiveData(setOf(COOLANT, 0x5C, 0x42))
    s.setPids(pids)
    val asked = HashMap<Int, MutableList<Long>>()
    var now = 1_000_000L
    val end = now + seconds * 1000L
    while (now < end) {
        val pid = s.next(now) ?: break
        s.asked(pid, now)
        asked.getOrPut(pid) { mutableListOf() } += now
        now += requestMs
    }
    return asked
}

private fun maxGap(times: List<Long>?): Long = times.orEmpty().zipWithNext { a, b -> b - a }.maxOrNull() ?: Long.MAX_VALUE

fun main() {
    // a car with lots of values: RPM, speed, coolant (alert), throttle, 12 ordinary, 12 slow
    val ordinary = (0x60..0x6B).toList()
    val slow = listOf(0x0F, 0x1F, 0x21, 0x2F, 0x30, 0x31, 0x33, 0x3C, 0x3D, 0x46, 0x4D, 0x4E)
    val many = listOf(Pids.RPM, Pids.SPEED, COOLANT, THROTTLE) + ordinary + slow

    // A due value can wait for the reply in progress and for the other due strict values (RPM, speed,
    // coolant): up to 3 replies late. On a fast adapter that's the whole delay.
    for (replyMs in listOf(60L, 120L)) {
        val a = simulate(many, replyMs, 120)
        val label = "$replyMs ms replies, ${many.size} values"
        check("$label: RPM at least every ${PollScheduler.RPM_MS} ms plus 3 replies", maxGap(a[Pids.RPM]) <= PollScheduler.RPM_MS + 3 * replyMs)
        check("$label: speed at least every ${PollScheduler.SPEED_MS} ms plus 3 replies", maxGap(a[Pids.SPEED]) <= PollScheduler.SPEED_MS + 3 * replyMs)
    }
    for (replyMs in listOf(60L, 120L, 200L, 300L)) {
        val a = simulate(many, replyMs, 120)
        val label = "$replyMs ms replies, ${many.size} values"
        // on a slow adapter RPM is always running late, so an alert value waits a few replies behind it
        check("$label: coolant (alerts) at least every ${PollScheduler.ALERT_MS} ms plus 6 replies", maxGap(a[COOLANT]) <= PollScheduler.ALERT_MS + 6 * replyMs)
        check("$label: every value is read", many.all { (a[it]?.size ?: 0) >= 2 })
        check("$label: RPM at least every 3 replies (it shares 2 of every 3 with speed and alerts)",
            maxGap(a[Pids.RPM]) <= maxOf(PollScheduler.RPM_MS, 3 * replyMs) + 3 * replyMs)
        check("$label: values other than RPM, speed and coolant get at least a third", 
            a.filterKeys { it != Pids.RPM && it != Pids.SPEED && it != COOLANT }.values.sumOf { it.size } * 3 >= a.values.sumOf { it.size } - 3)
        check("$label: throttle refreshes more often than an ordinary value",
            a[THROTTLE]!!.size > a[ordinary[0]]!!.size)
        check("$label: an ordinary value more often than a slow one", a[ordinary[0]]!!.size > a[slow[0]]!!.size)
    }
    run {
        val a = simulate(many, 120, 60)
        println("      (120 ms replies: RPM ${a[Pids.RPM]!!.size}/min, throttle ${a[THROTTLE]!!.size}, ordinary ${a[ordinary[0]]!!.size}, slow ${a[slow[0]]!!.size})")
    }
    run {
        // few values: everything gets read often, RPM still on time
        val a = simulate(listOf(Pids.RPM, Pids.SPEED, COOLANT, THROTTLE), 100, 30)
        println("      (4 values, 100 ms replies: RPM every ${maxGap(a[Pids.RPM])} ms at most)")
        check("few values: RPM on time", maxGap(a[Pids.RPM]) <= maxOf(PollScheduler.RPM_MS, 300) + 300)
        check("few values: spare requests go to the others", (a[THROTTLE]?.size ?: 0) > 30 * 1000 / PollScheduler.RESPONSIVE_MS)
    }
    run {
        val s = PollScheduler.forLiveData(emptySet())
        check("no values: nothing to ask", s.next(0) == null)
        s.setPids(listOf(Pids.RPM, THROTTLE))
        check("never asked comes first, in display order", s.next(0) == Pids.RPM)
        s.asked(Pids.RPM, 0)
        check("then the next never-asked one", s.next(10) == THROTTLE)
        s.asked(THROTTLE, 10)
        check("RPM due again after its interval", s.next(PollScheduler.RPM_MS) == Pids.RPM)
        s.setPids(listOf(THROTTLE))
        check("a removed value is never asked again", s.next(10_000) == THROTTLE)
        s.setPids(listOf(Pids.RPM, Pids.RPM, THROTTLE))
        check("duplicates are ignored, and a re-added value counts as never asked", s.next(10_001) == Pids.RPM)
    }
    run {
        val lines = mutableListOf<String>()
        val t = LiveTiming { lines += it }
        t.request(Pids.RPM, 1_000, 1_100); t.request(THROTTLE, 1_100, 1_300); t.request(Pids.RPM, 1_300, 1_350)
        t.logIfDue(6_000)
        check("timing: nothing logged before 10 s", lines.isEmpty())
        t.logIfDue(11_000)
        check("timing: summary line", lines.singleOrNull() == "Live timing: 0.3 values/s, reply 116 ms on average (slowest 200 ms), RPM every 300 ms")
        val t2 = LiveTiming { lines += it }
        t2.request(Pids.RPM, 1_000, 1_100); t2.request(Pids.RPM, 10_900, 10_950)
        t2.logIfDue(11_000)
        t2.request(Pids.RPM, 11_200, 11_250)
        t2.logIfDue(21_000)
        check("timing: RPM gap carries over the window boundary", lines.last().endsWith("RPM every 300 ms"))
    }

    run {
        // all three alert values (coolant, oil, module voltage) come due together every 3.5 s:
        // RPM must not wait behind all of them
        val withAlerts = listOf(Pids.RPM, Pids.SPEED, COOLANT, 0x5C, 0x42) + (0x60..0x70).toList()
        for (replyMs in listOf(120L, 200L, 300L)) {
            val a = simulate(withAlerts, replyMs, 300)
            check("$replyMs ms replies, 3 alert values: RPM at most 3 replies apart once due",
                maxGap(a[Pids.RPM]) <= maxOf(PollScheduler.RPM_MS, 3 * replyMs) + replyMs)
            check("$replyMs ms replies, 3 alert values: each alert value within ${PollScheduler.ALERT_MS} ms plus 12 replies",
                listOf(COOLANT, 0x5C, 0x42).all { maxGap(a[it]) <= PollScheduler.ALERT_MS + 12 * replyMs })
        }
    }
    run {
        // only strict values: no one to make room for, RPM still most frequent
        val a = simulate(listOf(Pids.RPM, Pids.SPEED, COOLANT), 100, 30)
        check("only strict values: RPM on time", maxGap(a[Pids.RPM]) <= PollScheduler.RPM_MS + 200)
        check("only strict values: all read", listOf(Pids.RPM, Pids.SPEED, COOLANT).all { (a[it]?.size ?: 0) >= 5 })
    }
    run {
        val lines = mutableListOf<String>()
        val t = LiveTiming { lines += it }
        t.request(Pids.RPM, 1_000, 1_100); t.request(Pids.RPM, 1_400, 1_500)
        t.request(Pids.RPM, 300_000, 300_100) // live data was off in between
        t.logIfDue(300_200)
        check("timing: a pause doesn't count as an RPM gap", lines.last().endsWith("RPM every 400 ms"))
    }
    run {
        val m = MissTracker(3, 20_000)
        check("misses: not hidden after 3 quick misses", !m.missed(0x10, 0) && !m.missed(0x10, 700) && !m.missed(0x10, 1_400))
        check("misses: hidden once 3+ misses span 20 s", m.missed(0x10, 20_000))
        m.answered(0x10)
        check("misses: an answer starts over", !m.missed(0x10, 30_000) && !m.missed(0x10, 31_000) && !m.missed(0x10, 49_999))
        check("misses: and then hides again", m.missed(0x10, 50_001))
        check("misses: values are counted separately", !m.missed(0x5E, 100_000))
        val slow = MissTracker(3, 20_000)
        check("misses: long gaps still need 3 misses", !slow.missed(0x11, 0) && !slow.missed(0x11, 30_000) && slow.missed(0x11, 60_000))
    }
    run {
        // the code check, with a fake car: light on, P0300 stored, P0302 pending, and a filler module
        val replies = mapOf("0101" to "41 01 81 07 65 00", "03" to "43 03 00 00 00 00 00\r43 FF FF 00 00 00 00", "07" to "47 03 02 00 00 00 00")
        val sent = mutableListOf<String>()
        val send = { cmd: String, _: Long -> sent += cmd; replies.getValue(cmd) }
        var staleCount = 0
        val c = CodeCheck(periodMs = 20_000, maxAgeMs = 15_000, onStale = { staleCount++ })
        check("code check: due on a new connection", c.isDue(1_000))
        val r1 = c.step(send, false, 1_000); val r2 = c.step(send, false, 1_100); val r = c.step(send, false, 1_200)
        check("code check: three requests, one per step", sent == listOf("0101", "03", "07") && r1 == null && r2 == null)
        check("code check: light, stored and pending read", r == CodeCheck.Result(true, listOf("P0300"), listOf("P0302"), 1_000))
        check("code check: FF filler isn't a code", r?.stored?.contains(CodeCheck.FILLER_CODE) == false)
        check("code check: not due again until the period is up", !c.isDue(20_999) && c.isDue(21_000))

        // a clear between the steps: the light reading from before it must not be used
        var lightOn = true
        val send2 = { cmd: String, _: Long -> if (cmd == "0101") (if (lightOn) "41 01 81 00 00 00" else "41 01 00 00 00 00") else if (cmd == "03") "43 00 00 00 00 00 00" else "47 00 00 00 00 00 00" }
        c.step(send2, false, 21_000) // light on
        lightOn = false; c.cancel()   // the user cleared the codes
        check("code check: cancelled means not running", !c.isRunning)
        check("code check: after a cancel the next one waits for its period", !c.isDue(21_500))
        val restarted = listOf(c.step(send2, false, 41_000), c.step(send2, false, 41_100), c.step(send2, false, 41_200))
        check("code check: a fresh check after a cancel reads the light again", restarted.last()?.milOn == false)

        // a check left half-done for too long (live data paused) starts over
        c.reset()
        lightOn = true; c.step(send2, false, 100_000)
        lightOn = false
        val stale = listOf(c.step(send2, false, 116_000), c.step(send2, false, 116_100), c.step(send2, false, 116_200))
        check("code check: a stale check starts over", stale.last()?.milOn == false && stale.last()?.startedMs == 116_000L)
        check("code check: starting over is reported", staleCount == 1)

        // a slow car: each step 8 s after the last (6 s reply + a 2 s live value), 16 s in all: still finishes
        c.reset()
        val slowCar = listOf(c.step(send2, false, 300_000), c.step(send2, false, 308_000), c.step(send2, false, 316_000))
        check("code check: slow but steady steps still finish", slowCar.last()?.startedMs == 300_000L && staleCount == 1)

        // a failing request cancels the check
        c.reset()
        c.step(send2, false, 200_000)
        val failed = try { c.step({ _, _ -> throw java.io.IOException("socket closed") }, false, 200_100); false } catch (e: java.io.IOException) { true }
        check("code check: an error is passed on and cancels the check", failed && !c.isRunning)

        check("light reading: unreadable reply", CodeCheck.milFrom("NO DATA") == null)
        check("light reading: off, 0 codes", CodeCheck.milFrom("41 01 00 07 65 00") == Pair(false, 0))
    }

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
