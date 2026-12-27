package com.obdreader.app

/**
 * The 12V battery's checks: the rules, with no adapter or Android in them, so they can be checked on a computer
 * (tools/battery_check). The voltages come from the adapter ([ObdLink.readVoltage]), so no car needs a profile.
 *
 * Every limit here is for a lead-acid battery (flooded, EFB or AGM). None is ever applied to a lithium one, and
 * a car with a high-voltage battery isn't judged until the user says which it has ([Battery12V.typeFor]).
 * A voltage can't give a battery's health in percent, so nothing here does. Sources: docs/battery-health.md.
 */

/** What a 12V battery is made of, as far as the limits care. */
enum class Battery12VType(val label: String) {
    LEAD_ACID("Lead-acid or AGM"),
    LITHIUM("Lithium"),
}

/** What a check comes to. */
enum class BatteryVerdict(val label: String) {
    GOOD("Good"),
    GETTING_WEAK("Getting weak"),
    GET_TESTED("Get it tested"),
    NOT_CHECKED("Couldn't check"),
}

enum class Battery12VCheckKind(val label: String) {
    /** The voltage after the car has been off for hours. */
    RESTING("Resting check"),
    /** The lowest voltage while the engine starts (petrol and diesel). */
    STARTING("Starting check"),
    /** Whether the car charges it. */
    CHARGING("Charging check"),
}

/**
 * How a check ended: its [verdict] and a sentence to show as it is. Saved by name (never rename one), so a saved
 * check's words follow the app's.
 */
enum class Battery12VOutcome(val verdict: BatteryVerdict, val text: String) {
    REST_GOOD(BatteryVerdict.GOOD, "It holds its charge at rest."),
    REST_LOW(BatteryVerdict.GETTING_WEAK, "It's low for a rested battery. It may only need a longer drive or a charger. " +
        "If it's low again after that, it's getting weak."),
    REST_VERY_LOW(BatteryVerdict.GET_TESTED, "It's nearly empty for a rested battery. Charge it, then have it tested: " +
        "it may be worn, or something may be draining it."),
    REST_ENGINE_ON(BatteryVerdict.NOT_CHECKED, "The engine is running, so this isn't a resting voltage."),
    REST_ENGINE_WARM(BatteryVerdict.NOT_CHECKED, "The engine is still warm, so the car hasn't rested long enough. Try again " +
        "after at least ${Battery12V.REST_HOURS} hours."),
    REST_ON_CHARGE(BatteryVerdict.NOT_CHECKED, "The voltage is higher than a resting battery's: something is charging it, or " +
        "just was."),

    START_GOOD(BatteryVerdict.GOOD, "It holds up well while starting the engine."),
    START_WEAK(BatteryVerdict.GETTING_WEAK, "It drops close to the limit while starting the engine. Cold weather makes " +
        "this lower; if it's warm, the battery is getting weak."),
    START_LOW(BatteryVerdict.GET_TESTED, "It drops too far while starting the engine. The battery may be worn or just " +
        "low on charge, or a connection may be bad."),
    START_TOO_SLOW(BatteryVerdict.NOT_CHECKED, "Couldn't measure: the adapter reads the voltage too slowly to catch the " +
        "engine starting."),
    START_NOT_SEEN(BatteryVerdict.NOT_CHECKED, "Couldn't measure: the app didn't see the engine start."),
    START_ALREADY_RUNNING(BatteryVerdict.NOT_CHECKED, "The engine is already running. Switch it off, then the ignition on " +
        "without starting, and try again."),
    START_ADAPTER_LOST(BatteryVerdict.NOT_CHECKED, "Couldn't measure: the adapter lost power while the engine was " +
        "starting. Some adapters do that on a healthy battery too."),

    CHARGE_GOOD(BatteryVerdict.GOOD, "The car is charging it."),
    CHARGE_NOT(BatteryVerdict.GET_TESTED, "The car isn't charging it. Have the alternator and its belt looked at soon: " +
        "the car can stop once the battery runs down."),
    CHARGE_TOO_HIGH(BatteryVerdict.GET_TESTED, "The charging voltage is too high, which can damage the battery and the " +
        "electronics. Have the charging system looked at."),
    CHARGE_UNCLEAR(BatteryVerdict.NOT_CHECKED, "Many newer cars charge only when they need to, so this voltage can be " +
        "normal. Try again after a cold start or with the headlights on."),
    CHARGE_CAR_OFF(BatteryVerdict.NOT_CHECKED, "Nothing is charging it right now. Switch the car on so it's ready to drive, " +
        "then try again."),
    CHARGE_ENGINE_OFF(BatteryVerdict.NOT_CHECKED, "The engine has to run for this check."),

    NO_VOLTAGE(BatteryVerdict.NOT_CHECKED, "The adapter didn't give a voltage."),
    ADAPTER_LOST(BatteryVerdict.NOT_CHECKED, "The connection to the adapter was lost."),
}

/** One finished check. [volts] is what it's judged by; [lowest] the lowest single reading (starting check only). */
data class Battery12VCheck(
    val id: Long,                 // = time in ms, like CheckRecord
    val timeMs: Long,
    val demo: Boolean,
    val kind: Battery12VCheckKind,
    val outcome: Battery12VOutcome,
    val volts: Double?,
    val lowest: Double? = null,
    val carId: String? = null,    // the saved car it belongs to; null = not under a car
) {
    val verdict: BatteryVerdict get() = outcome.verdict
}

/** What one voltage says while the app watches (not a check: the car may have been on for a while). */
enum class Battery12VLive { NONE, NOT_JUDGED, CHARGING, CHARGING_UNCLEAR, NOT_CHARGING, TOO_HIGH, OFF_OK, OFF_LOW, OFF_VERY_LOW }

object Battery12V {
    /** How long the car should have been off for the resting check. */
    const val REST_HOURS = 4
    /** A rested lead-acid battery: about three quarters charged or more. */
    const val REST_GOOD_V = 12.4
    /** Below this it's about a quarter charged or less. */
    const val REST_VERY_LOW_V = 12.0
    /** Workshops want at least this while the engine is cranking. */
    const val START_LOW_V = 9.6
    /** Some want this; between the two it's close to the limit. */
    const val START_GOOD_V = 10.0
    /** Above any resting voltage of a lead-acid battery, so something is charging it. */
    const val CHARGING_V = 13.2
    /** The driving alerts' own limits, so a check and an alert never disagree. */
    const val NOT_CHARGING_V = AlertMonitor.LOW_V_RAISE
    const val TOO_HIGH_V = AlertMonitor.HIGH_V_RAISE

    /**
     * The type the limits go by: what the user said ([chosen]); else lead-acid for a car with only an engine;
     * else null, which means ask: many electric cars and some hybrids have a lithium 12V battery.
     * @param noEngineValues the connected car reports neither engine speed nor coolant temperature, so with
     *   [power] unknown it may well be electric.
     */
    fun typeFor(chosen: Battery12VType?, power: PowerType, noEngineValues: Boolean): Battery12VType? = when {
        chosen != null -> chosen
        power.hasTractionBattery || power == PowerType.UNKNOWN && noEngineValues -> null
        else -> Battery12VType.LEAD_ACID
    }

    /** The checks this car can have. Only a car whose engine the 12V battery starts, and that reports its speed, gets the starting one. */
    fun kindsFor(power: PowerType, reportsRpm: Boolean): List<Battery12VCheckKind> =
        Battery12VCheckKind.entries.filter { it != Battery12VCheckKind.STARTING || reportsRpm && !power.hasTractionBattery }

    /** What [volts] says right now. [on] = the engine is running, or an electric car is driving. */
    fun live(volts: Double?, on: Boolean, type: Battery12VType?): Battery12VLive = when {
        volts == null -> Battery12VLive.NONE
        type != Battery12VType.LEAD_ACID -> Battery12VLive.NOT_JUDGED
        volts > TOO_HIGH_V -> Battery12VLive.TOO_HIGH
        volts >= CHARGING_V -> Battery12VLive.CHARGING
        on && volts < NOT_CHARGING_V -> Battery12VLive.NOT_CHARGING
        on -> Battery12VLive.CHARGING_UNCLEAR
        volts < REST_VERY_LOW_V -> Battery12VLive.OFF_VERY_LOW
        volts < REST_GOOD_V -> Battery12VLive.OFF_LOW
        else -> Battery12VLive.OFF_OK
    }

    fun restOutcome(volts: Double): Battery12VOutcome = when {
        volts >= CHARGING_V -> Battery12VOutcome.REST_ON_CHARGE
        volts >= REST_GOOD_V -> Battery12VOutcome.REST_GOOD
        volts >= REST_VERY_LOW_V -> Battery12VOutcome.REST_LOW
        else -> Battery12VOutcome.REST_VERY_LOW
    }

    fun startOutcome(volts: Double): Battery12VOutcome = when {
        volts >= START_GOOD_V -> Battery12VOutcome.START_GOOD
        volts >= START_LOW_V -> Battery12VOutcome.START_WEAK
        else -> Battery12VOutcome.START_LOW
    }

    internal fun median(values: List<Double>): Double = values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
}

/**
 * The resting or charging check while it runs: give it one [step] about every [STEP_MS] until it returns a result.
 * @param highVoltageCar the car has a high-voltage battery, which charges the 12V one instead of an engine.
 */
class Battery12VWatch(private val kind: Battery12VCheckKind, private val highVoltageCar: Boolean) {
    /** What it came to, and the voltage it's judged by. */
    data class Result(val outcome: Battery12VOutcome, val volts: Double?)

    private var firstMs: Long? = null
    private var steps = 0
    private val readings = mutableListOf<Double>()
    private var tooHighSince: Long? = null

    init { require(kind != Battery12VCheckKind.STARTING) { "the starting check needs Battery12VStart" } }

    /**
     * One reading. [rpm] = engine speed, null when the car doesn't report it; [coolantC] likewise.
     * @return the result once it's clear, else null: go on.
     */
    fun step(nowMs: Long, volts: Double?, rpm: Double?, coolantC: Double?): Result? {
        val elapsed = nowMs - (firstMs ?: nowMs.also { firstMs = it })
        steps++
        if (volts != null) readings += volts
        val engineOn = rpm != null && rpm > AlertMonitor.RUNNING_RPM
        return if (kind == Battery12VCheckKind.RESTING) resting(engineOn, coolantC) else charging(nowMs, elapsed, volts, rpm, engineOn)
    }

    private fun resting(engineOn: Boolean, coolantC: Double?): Result? = when {
        engineOn -> Result(Battery12VOutcome.REST_ENGINE_ON, readings.lastOrNull())
        coolantC != null && coolantC > WARM_ENGINE_C -> Result(Battery12VOutcome.REST_ENGINE_WARM, readings.lastOrNull())
        readings.size >= REST_READINGS -> Battery12V.median(readings).let { Result(Battery12V.restOutcome(it), it) }
        steps >= 2 * REST_READINGS -> Result(Battery12VOutcome.NO_VOLTAGE, null)
        else -> null
    }

    private fun charging(nowMs: Long, elapsed: Long, volts: Double?, rpm: Double?, engineOn: Boolean): Result? {
        // a hybrid's engine is often off while its high-voltage battery charges the 12V one
        if (rpm != null && !engineOn && !highVoltageCar) return Result(Battery12VOutcome.CHARGE_ENGINE_OFF, readings.lastOrNull())
        if (volts != null) {
            if (volts <= Battery12V.TOO_HIGH_V) tooHighSince = null
            else if (tooHighSince == null) tooHighSince = nowMs
        }
        val last = readings.takeLast(CHARGE_READINGS)
        val now = if (last.isEmpty()) null else Battery12V.median(last)
        tooHighSince?.let { if (nowMs - it >= AlertMonitor.HIGH_V_HOLD_MS) return Result(Battery12VOutcome.CHARGE_TOO_HIGH, now) }
        if (last.size == CHARGE_READINGS && last.all { it in Battery12V.CHARGING_V..Battery12V.TOO_HIGH_V }) return Result(Battery12VOutcome.CHARGE_GOOD, now)
        if (elapsed < AlertMonitor.LOW_V_HOLD_MS) return null
        return when {
            readings.size < CHARGE_READINGS -> Result(Battery12VOutcome.NO_VOLTAGE, null)
            // only an engine known to be running says the alternator should be charging
            engineOn && !highVoltageCar && readings.all { it < Battery12V.NOT_CHARGING_V } -> Result(Battery12VOutcome.CHARGE_NOT, now)
            // unclear on a car with no engine speed: it may be electric, or an old car
            engineOn && !highVoltageCar -> Result(Battery12VOutcome.CHARGE_UNCLEAR, now)
            else -> Result(Battery12VOutcome.CHARGE_CAR_OFF, now)
        }
    }

    companion object {
        const val STEP_MS = 1_000L
        const val REST_READINGS = 5
        const val CHARGE_READINGS = 5
        /** Coolant above this means the engine ran within the last few hours, even on a hot day. */
        const val WARM_ENGINE_C = 60.0
    }
}

/**
 * The starting check while it runs: every voltage reading goes to [reading], as fast as the adapter gives them. It
 * finds the drop while the starter turns, and only trusts it when the readings came close enough together to have
 * caught it. The app never asks the car anything while waiting for the start: the readings are the adapter's own.
 */
class Battery12VStart {
    enum class Phase {
        /** Learning the voltage before the start. */
        SETTLING,
        /** Ready: the user can start the engine. */
        WAITING,
        /** The voltage has dropped: the starter is turning. */
        CRANKING,
        /** Something happened: ask the car whether the engine runs, and say so with [engine]. */
        ASK_ENGINE,
    }

    var phase = Phase.SETTLING
        private set

    /** The voltage before the start, learned from the latest steady readings. */
    var before: Double? = null
        private set

    private var lastMs: Long? = null
    private val settled = ArrayDeque<Double>()
    private val gaps = mutableListOf<Long>()
    /** The readings below the voltage before, with when they came. */
    private val drop = mutableListOf<Pair<Long, Double>>()
    private var dropWorstGapMs = 0L
    private var recovered = 0
    private var risen = 0

    /** The lowest single reading during the drop, once there's an outcome. */
    var lowest: Double? = null
        private set

    /** One reading at [atMs] (when its reply came); null [volts] = the adapter gave none, which only widens the gap. @return an outcome once there is one. */
    fun reading(atMs: Long, volts: Double?): Battery12VOutcome? {
        if (volts == null) return null
        val gap = lastMs?.let { atMs - it }
        lastMs = atMs
        when (phase) {
            Phase.SETTLING -> {
                gap?.let { gaps += it }
                settled += volts
                if (settled.size < SETTLE_READINGS) return null
                // told before the user starts the engine for nothing
                if (gaps.sorted()[gaps.size / 2] > MAX_GAP_MS) return Battery12VOutcome.START_TOO_SLOW
                before = Battery12V.median(settled.toList())
                phase = Phase.WAITING
            }
            Phase.WAITING -> {
                val base = before!!
                when {
                    volts < base - DROP_V -> { phase = Phase.CRANKING; drop.clear(); drop += atMs to volts; dropWorstGapMs = gap ?: 0; recovered = 0 }
                    // the alternator is charging already: the drop was missed
                    volts > base + RISE_V -> { if (++risen >= STEADY_READINGS) phase = Phase.ASK_ENGINE }
                    else -> {
                        risen = 0
                        settled += volts
                        if (settled.size > SETTLE_READINGS) settled.removeFirst()
                        before = Battery12V.median(settled.toList()) // lights or the fan change it a little
                    }
                }
            }
            Phase.CRANKING -> {
                dropWorstGapMs = maxOf(dropWorstGapMs, gap ?: 0)
                if (volts < before!! - DROP_V) { drop += atMs to volts; recovered = 0 }
                else if (++recovered >= STEADY_READINGS) phase = Phase.ASK_ENGINE
            }
            Phase.ASK_ENGINE -> {}
        }
        return null
    }

    /**
     * The answer to [Phase.ASK_ENGINE]: is the engine running? No, after a drop below the limit = the battery couldn't
     * start it, which is an answer too. No, otherwise = it was something else (a diesel's glow plugs, the ignition
     * switched off and on, the key let go too soon): wait again.
     * @return the outcome, or null to go on.
     */
    fun engine(running: Boolean): Battery12VOutcome? {
        val caught = drop.size >= MIN_DROP_READINGS && dropWorstGapMs <= MAX_GAP_MS
        val held = held()
        if (!running && !(caught && held != null && held < Battery12V.START_LOW_V)) {
            phase = Phase.SETTLING
            settled.clear(); gaps.clear(); drop.clear(); risen = 0; recovered = 0; lastMs = null
            return null
        }
        if (!caught || held == null) return Battery12VOutcome.START_TOO_SLOW
        lowest = drop.minOf { it.second }
        return Battery12V.startOutcome(held)
    }

    /**
     * What the check is judged by: the lowest voltage the battery surely stayed at for [HOLD_MS]. The starter's first
     * jolt pulls even a healthy battery far down for a moment, and whether a reading (or, with a fast adapter, several)
     * falls in it is luck. A reply can also come late, so a reading is only known to be from after the reply before
     * it: a run of readings counts from its first to its last but one. Null when the drop was too short to say.
     */
    fun held(): Double? = drop.indices.mapNotNull { i ->
        val lastButOne = (i + 1 until drop.size - 1).firstOrNull { drop[it].first - drop[i].first >= HOLD_MS } ?: return@mapNotNull null
        (i..lastButOne + 1).maxOf { drop[it].second }
    }.minOrNull()

    companion object {
        /** Readings further apart than this could miss the drop: an engine often starts within a second. */
        const val MAX_GAP_MS = 300L
        const val MIN_DROP_READINGS = 3
        const val HOLD_MS = 150L
        const val SETTLE_READINGS = 7
        const val STEADY_READINGS = 3
        /** A starter pulls the voltage down further than lights or a fan do. */
        const val DROP_V = 1.0
        const val RISE_V = 0.7
        /** Give up waiting for the start after this. */
        const val TIMEOUT_MS = 90_000L
        /** Longest wait for one reading: a slower one has missed the start anyway. */
        const val READ_TIMEOUT_MS = 500L
    }
}
