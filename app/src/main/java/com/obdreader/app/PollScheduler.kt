package com.obdreader.app

/**
 * Decides which live value to ask the adapter for next, one request at a time.
 *
 * The adapter answers one request at a time (roughly 5–12 per second over Bluetooth), so the order
 * decides how fresh each value is. Instead of fixed rounds, every value has a target interval:
 *  - "Strict" values (RPM, speed, and the ones driving alerts rely on) are asked for as soon as
 *    they're due, before anything else; among those, the one furthest past its due time first (so
 *    a 3.5 s alert value isn't always beaten by RPM, which is due every 200 ms).
 *  - Every other value shares the remaining requests in proportion to how often it should update,
 *    so throttle and load refresh faster than temperatures.
 *  - At most [MAX_STRICT_IN_A_ROW] strict requests in a row: on a slow adapter RPM and speed alone
 *    could use every request, so the other values always keep at least a third of them.
 *  - The [anchor] value (RPM) goes before a second other strict value: several alert values fall
 *    due together, and without this they'd hold the RPM dial back by four or five replies.
 *
 * In the background ([Mode.BACKGROUND], see [forBackground]) only the values [polls] lets through are asked
 * for, and with [onlyWhenDue] nothing is asked until one is due, so the adapter (and the phone) rest between.
 * [firstWhenDue] values go before any other due value (RPM and speed there, which go stale after 5 s).
 *
 * Pure (no Android, no I/O) and not thread-safe: the controller uses it from the adapter thread only.
 */
class PollScheduler(
    private val intervalFor: (Int) -> Long,
    private val isStrict: (Int) -> Boolean,
    private val anchor: Int? = null,
    /** Whether to ask for a value, given every value the car has (the second argument). */
    private val polls: (pid: Int, carPids: Set<Int>) -> Boolean = { _, _ -> true },
    private val onlyWhenDue: Boolean = false,
    private val firstWhenDue: Set<Int> = emptySet(),
    /** Which [Mode] this scheduler is for, so the controller can tell when to swap it. */
    val mode: Mode = Mode.FULL,
) {

    /**
     * FULL: every live value the car has, as fast as the adapter answers (someone may be looking at them).
     * BACKGROUND: screen off or app out of sight (#77): only what the driving alerts and the trip computer
     * need, less often, to save the phone's battery.
     */
    enum class Mode { FULL, BACKGROUND }

    companion object {
        /** RPM moves fastest and drives the main dial. */
        const val RPM_MS = 200L
        const val SPEED_MS = 400L
        /** Values that follow the driver's foot: throttle, pedal, load, intake pressure, air flow, timing, fuel rate. */
        const val RESPONSIVE_MS = 700L
        const val DEFAULT_MS = 1_500L
        /** Temperatures, fuel level, pressures that change slowly, counters. */
        const val SLOW_MS = 3_000L
        /** Values the driving alerts watch: their hold timers need a reading at least this often. */
        const val ALERT_MS = 3_500L
        const val MAX_STRICT_IN_A_ROW = 2

        private val RESPONSIVE = setOf(0x04, 0x0B, 0x0E, 0x10, 0x11, 0x43, 0x44, 0x45, 0x47, 0x48, 0x49, 0x4A, 0x4B, 0x4C, 0x5E)
        private val SLOW = setOf(0x05, 0x0F, 0x1F, 0x21, 0x2F, 0x30, 0x31, 0x33, 0x3C, 0x3D, 0x3E, 0x3F, 0x42, 0x46,
            0x4D, 0x4E, 0x5C, 0x7F, 0xA6)

        /**
         * Background intervals. RPM, speed and the fuel values stay well under 5 s, the age after which the
         * alert rules (engine running) and the trip computer (distance, idle time, fuel) stop counting a
         * reading, leaving room for a slow reply, the code check and the adapter voltage read; alert values keep
         * [ALERT_MS] for their hold timers. The fuel level only feeds the range, and the battery pack (5B) only
         * the battery level shown, each keeping a reading 2 minutes.
         */
        const val BACKGROUND_RPM_MS = 2_000L
        const val BACKGROUND_SPEED_MS = 2_000L
        const val BACKGROUND_FUEL_MS = 2_500L
        const val BACKGROUND_FUEL_LEVEL_MS = 60_000L
        const val BACKGROUND_PACK_MS = 60_000L
        private const val FUEL_RATE = 0x5E
        private const val AIR_FLOW = 0x10
        private const val FUEL_LEVEL = 0x2F
        private const val BATTERY_PACK = 0x5B
        /** Polling ticks in the foreground: a short pause after each, the adapter's reply time is the pace. */
        const val FOREGROUND_TICK_MS = 10L
        /**
         * Polling ticks in the background, at a fixed rate (a reply overlaps the wait, so a slow adapter
         * doesn't stretch the gaps past 5 s). Most ticks find nothing due, and waking 100 times a second for
         * that would cost battery for nothing.
         */
        const val BACKGROUND_TICK_MS = 250L

        /** How often the polling task runs in [mode]; the background one at a fixed rate (see [BACKGROUND_TICK_MS]). */
        fun tickMsFor(mode: Mode): Long = if (mode == Mode.BACKGROUND) BACKGROUND_TICK_MS else FOREGROUND_TICK_MS

        /**
         * Which [Mode] to poll in: FULL while the app is on screen ([appVisible]) or a drive is being recorded
         * ([recording]: every column of the recording needs its value), else BACKGROUND.
         */
        fun modeFor(appVisible: Boolean, recording: Boolean): Mode =
            if (appVisible || recording) Mode.FULL else Mode.BACKGROUND

        /**
         * The values polled in the background: RPM, speed, the [alertPids], the fuel level (for the range), the
         * hybrid / electric battery pack (5B, so the level shown doesn't lapse to "not reported") and the
         * trip computer's fuel flow: the car's fuel rate, or air flow (MAF) only when [carPids] has no fuel rate
         * (Trip.fuelRate prefers the fuel rate; one the car lists but never answers is hidden, and air flow
         * then takes over).
         */
        fun pollsInBackground(pid: Int, alertPids: Set<Int>, carPids: Set<Int>): Boolean = when (pid) {
            Pids.RPM, Pids.SPEED, FUEL_RATE, FUEL_LEVEL, BATTERY_PACK -> true
            AIR_FLOW -> FUEL_RATE !in carPids
            else -> pid in alertPids
        }

        /** The scheduler for [mode]. */
        fun forMode(mode: Mode, alertPids: Set<Int>): PollScheduler = when (mode) {
            Mode.FULL -> forLiveData(alertPids)
            Mode.BACKGROUND -> forBackground(alertPids)
        }

        /**
         * The background scheduler: only [pollsInBackground] values, each at its background interval, RPM and
         * speed before the others when due, and nothing in between (no request until one is due).
         */
        fun forBackground(alertPids: Set<Int>) = PollScheduler(
            intervalFor = { pid ->
                when (pid) {
                    Pids.RPM -> BACKGROUND_RPM_MS
                    Pids.SPEED -> BACKGROUND_SPEED_MS
                    in alertPids -> ALERT_MS
                    FUEL_LEVEL -> BACKGROUND_FUEL_LEVEL_MS
                    BATTERY_PACK -> BACKGROUND_PACK_MS
                    else -> BACKGROUND_FUEL_MS
                }
            },
            isStrict = { true }, // every value left is one something relies on: each is asked when due
            anchor = null,
            polls = { pid, carPids -> pollsInBackground(pid, alertPids, carPids) },
            onlyWhenDue = true,
            firstWhenDue = setOf(Pids.RPM, Pids.SPEED),
            mode = Mode.BACKGROUND,
        )

        /** The app's intervals: RPM and speed first, then alert values, then by how fast each changes. */
        fun forLiveData(alertPids: Set<Int>) = PollScheduler(
            intervalFor = { pid ->
                when (pid) {
                    Pids.RPM -> RPM_MS
                    Pids.SPEED -> SPEED_MS
                    in alertPids -> ALERT_MS
                    in RESPONSIVE -> RESPONSIVE_MS
                    in SLOW -> SLOW_MS
                    else -> DEFAULT_MS
                }
            },
            isStrict = { pid -> pid == Pids.RPM || pid == Pids.SPEED || pid in alertPids },
            anchor = Pids.RPM,
        )
    }

    private var pids: List<Int> = emptyList()
    private val lastAsked = HashMap<Int, Long>()
    private var strictInARow = 0
    /** Other strict values asked since the anchor was last asked. */
    private var strictSinceAnchor = 0
    private var hasNonStrict = false

    /**
     * The values the car has (display order is kept for ties); only those [polls] lets through are asked for.
     * Values no longer listed are forgotten.
     */
    fun setPids(list: List<Int>) {
        val carPids = list.toSet()
        pids = list.distinct().filter { polls(it, carPids) }
        lastAsked.keys.retainAll(pids.toSet())
        hasNonStrict = pids.any { !isStrict(it) }
    }

    /**
     * The value to ask for now, or null if there's none (with [onlyWhenDue], also when none is due yet).
     * Never asked before counts as most overdue. Call [asked] once the request has been sent.
     */
    fun next(nowMs: Long): Int? {
        if (pids.isEmpty()) return null
        // strict values that are due: the one furthest past its due time first
        if (strictInARow < MAX_STRICT_IN_A_ROW) {
            val due = pids.filter { isStrict(it) && overdue(it, nowMs) >= 1.0 }
            due.filter { it in firstWhenDue }.maxByOrNull { pastDueMs(it, nowMs) }?.let { return it }
            if (anchor != null && strictSinceAnchor >= 1 && anchor in due) return anchor
            due.maxByOrNull { pastDueMs(it, nowMs) }?.let { return it }
        }
        // the other values share by how overdue they are; with none, the strict ones do
        val next = pids.filter { !isStrict(it) }.maxByOrNull { overdue(it, nowMs) }
            ?: pids.maxByOrNull { overdue(it, nowMs) }
        return next?.takeUnless { onlyWhenDue && overdue(it, nowMs) < 1.0 }
    }

    fun asked(pid: Int, nowMs: Long) {
        lastAsked[pid] = nowMs
        // with only strict values there's nothing to make room for
        strictInARow = if (isStrict(pid) && hasNonStrict) strictInARow + 1 else 0
        when {
            pid == anchor -> strictSinceAnchor = 0
            isStrict(pid) -> strictSinceAnchor++
        }
    }

    /** Milliseconds since [pid] was due (Long.MAX_VALUE if never asked). */
    private fun pastDueMs(pid: Int, nowMs: Long): Long {
        val last = lastAsked[pid] ?: return Long.MAX_VALUE
        return nowMs - last - intervalFor(pid)
    }

    /** How many intervals have passed since [pid] was last asked for (infinite if never). */
    private fun overdue(pid: Int, nowMs: Long): Double {
        val last = lastAsked[pid] ?: return Double.POSITIVE_INFINITY
        return (nowMs - last).toDouble() / intervalFor(pid)
    }
}

/**
 * How fast live data really is: requests per second, reply times, and how often RPM is refreshed.
 * Writes one line to the adapter log every [EVERY_MS], so a drive shows the real numbers.
 * Not thread-safe: the controller uses it from the adapter thread only.
 */
class LiveTiming(private val log: (String) -> Unit = { Session.log(it) }) {
    companion object {
        const val EVERY_MS = 10_000L
        /** A longer RPM gap is a pause (live data off, a code scan), not polling speed. */
        const val MAX_RPM_GAP_MS = 5_000L
    }

    private var windowStart = 0L
    private var requests = 0
    private var totalMs = 0L
    private var slowestMs = 0L
    private var lastRpmAt = 0L
    private var rpmGaps = 0
    private var rpmGapTotal = 0L

    fun reset() { windowStart = 0L; requests = 0; totalMs = 0L; slowestMs = 0L; lastRpmAt = 0L; rpmGaps = 0; rpmGapTotal = 0L }

    /** A request for [pid] sent at [startedMs] got its reply at [endedMs]. */
    fun request(pid: Int, startedMs: Long, endedMs: Long) {
        if (windowStart == 0L) windowStart = startedMs
        val took = endedMs - startedMs
        requests++; totalMs += took; slowestMs = maxOf(slowestMs, took)
        if (pid == Pids.RPM) {
            val gap = startedMs - lastRpmAt
            if (lastRpmAt != 0L && gap <= MAX_RPM_GAP_MS) { rpmGaps++; rpmGapTotal += gap }
            lastRpmAt = startedMs
        }
    }

    /** The summary line for the window so far, or null if there's nothing to report. */
    fun summary(nowMs: Long): String? {
        if (requests == 0 || nowMs <= windowStart) return null
        val perSecond = requests * 1000.0 / (nowMs - windowStart)
        val rpm = if (rpmGaps > 0) ", RPM every ${rpmGapTotal / rpmGaps} ms" else ""
        return String.format(java.util.Locale.US, "Live timing: %.1f values/s, reply %d ms on average (slowest %d ms)%s",
            perSecond, totalMs / requests, slowestMs, rpm)
    }

    /** Log the summary and start a new window, once [EVERY_MS] has passed. */
    fun logIfDue(nowMs: Long = System.currentTimeMillis()) {
        if (windowStart == 0L || nowMs - windowStart < EVERY_MS) return
        summary(nowMs)?.let(log)
        val keepRpm = lastRpmAt
        reset()
        lastRpmAt = keepRpm
        windowStart = nowMs
    }
}

/**
 * Decides when a live value the car listed but doesn't answer should be hidden: after at least
 * [minMisses] unanswered requests in a row spanning at least [minMs]. Time matters, not only the
 * count: values are asked several times a second now, and some (air flow, fuel rate) only answer
 * once the engine starts. Not thread-safe: the controller uses it from the adapter thread only.
 */
class MissTracker(private val minMisses: Int, private val minMs: Long) {
    private val firstMissAt = HashMap<Int, Long>()
    private val count = HashMap<Int, Int>()

    /** [pid] went unanswered at [nowMs]. @return true if it's time to hide it. */
    fun missed(pid: Int, nowMs: Long): Boolean {
        val first = firstMissAt.getOrPut(pid) { nowMs }
        val n = (count[pid] ?: 0) + 1
        count[pid] = n
        return n >= minMisses && nowMs - first >= minMs
    }

    /** [pid] answered: start counting again. */
    fun answered(pid: Int) { firstMissAt.remove(pid); count.remove(pid) }

    fun clear() { firstMissAt.clear(); count.clear() }
}
