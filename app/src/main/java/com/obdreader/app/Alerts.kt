package com.obdreader.app

import java.util.Locale

/**
 * Alerts while driving: overheating, battery charging faults, and fault codes that appear mid-drive.
 *
 * Functionality side. Pure logic (no Android, no adapter): [ObdController] feeds readings in and
 * publishes [AlertMonitor.alerts] to [Session.alerts]; notifications are posted by [ObdService].
 */
enum class AlertKind {
    COOLANT_HOT, OIL_HOT, BATTERY_NOT_CHARGING, BATTERY_OVERCHARGING, CHECK_ENGINE, NEW_CODE,
}

/**
 * One active alert. [critical] = red (stop soon); otherwise amber (get it looked at).
 * [title] and [message] are plain sentences the UI can show as they are.
 */
data class Alert(
    val kind: AlertKind,
    val critical: Boolean,
    val title: String,
    val message: String,
    val raisedAtMs: Long,
)

/** What a reading did to the alerts: a new alert (replacing any earlier one of its kind), or one that ended. */
sealed class AlertChange {
    data class Raised(val alert: Alert) : AlertChange()
    data class Cleared(val kind: AlertKind) : AlertChange()
}

/**
 * Turns a condition that flickers into a steady on/off: it must hold for [holdMs] before the state
 * changes, both ways. "Raise" and "clear" are separate tests, so a value sitting between the two
 * thresholds (hysteresis) changes nothing. A gap longer than [staleMs] between readings restarts
 * the timer, so two readings a minute apart don't count as a minute of overheating.
 */
class Debounce(private val holdMs: Long, private val staleMs: Long = DEFAULT_STALE_MS) {
    var isActive = false
        private set
    private var since: Long? = null
    private var lastMs: Long? = null
    private var paused = false

    /** @return true when [isActive] changed. */
    fun update(raise: Boolean, clear: Boolean, nowMs: Long): Boolean {
        val gap = lastMs?.let { nowMs - it }
        lastMs = nowMs
        if (paused) {
            // the time since the last paused reading belongs to the pause: shift it out, no stale check
            paused = false
            if (gap != null) since = since?.let { it + gap }
        } else if (gap != null && gap > staleMs) {
            since = null
        }
        val towardsChange = if (isActive) clear else raise
        if (!towardsChange) { since = null; return false }
        val start = since ?: nowMs.also { since = it }
        if (nowMs - start < holdMs) return false
        isActive = !isActive
        since = null
        return true
    }

    /**
     * No judgement possible right now (e.g. the engine is off): keep the time counted so far, but
     * don't let the time since the last reading count towards the hold.
     */
    fun pause(nowMs: Long) {
        val last = lastMs
        if (last != null) since = since?.let { it + (nowMs - last) }
        lastMs = nowMs
        paused = true
    }

    fun reset() { isActive = false; since = null; lastMs = null; paused = false }

    companion object {
        const val DEFAULT_STALE_MS = 20_000L
    }
}

/**
 * The rules. One instance per connection; not thread-safe (the controller uses it from the worker only).
 */
class AlertMonitor(
    /** A temperature (°C) as the driver reads it, e.g. "248 °F"; the rules themselves stay in °C. */
    private val temperatureText: (Double) -> String = { String.format(Locale.US, "%.0f °C", it) },
    /**
     * True for a car with a high-voltage battery ([PowerType.hasTractionBattery]): its 12 V battery is
     * charged from that battery (a DC-DC converter) whenever the car is on, engine or not, so the battery
     * rule also judges it while driving. Asked at each reading: the power type can become known mid-drive.
     */
    private val chargesWhileDriving: () -> Boolean = { false },
    /**
     * False for a car whose 12V battery the user said is lithium: the voltage limits are for lead-acid ones, so the
     * battery rules are off. Asked at each reading: the user can say so mid-drive.
     */
    private val leadAcidLimitsApply: () -> Boolean = { true },
    // last, so `AlertMonitor { code -> … }` keeps meaning the description, as before
    private val describe: (String) -> String = { "" },
) {

    companion object {
        // Coolant: most engines run 85–105 °C, but map-thermostat engines (BMW, VW/Audi, Mercedes)
        // run up to about 112 °C at light load by design. 115+ for several seconds is overheating.
        const val COOLANT_RAISE_C = 115.0
        const val COOLANT_CLEAR_C = 110.0
        const val COOLANT_HOLD_MS = 5_000L
        // Engine oil normally runs below about 120 °C; 130+ is too hot.
        const val OIL_RAISE_C = 130.0
        const val OIL_CLEAR_C = 125.0
        const val OIL_HOLD_MS = 5_000L
        // A running engine normally holds 13.5–14.7 V, but smart-charging alternators (most 2012+
        // cars with stop-start) deliberately sit at 12.4–12.8 V when the battery is full. Below
        // 12.3 V for two minutes while running means the battery is draining: not charging.
        const val LOW_V_RAISE = 12.3
        const val LOW_V_CLEAR = 12.8
        const val LOW_V_HOLD_MS = 120_000L
        // Regenerative charging on overrun briefly reaches 15–15.5 V. Above 15.5 V for half a minute
        // means the regulator has failed and is overcharging.
        const val HIGH_V_RAISE = 15.5
        const val HIGH_V_CLEAR = 15.0
        const val HIGH_V_HOLD_MS = 30_000L
        /** RPM above which the engine counts as running (cranking and stalls are below it). */
        const val RUNNING_RPM = 400.0
        /** Speed above which a car with a high-voltage battery counts as driving, so its 12 V battery should be charging. */
        const val DRIVING_KMH = 5.0

        const val PID_COOLANT = 0x05
        const val PID_OIL = 0x5C
        const val PID_MODULE_VOLTAGE = 0x42
    }

    private val coolant = Debounce(COOLANT_HOLD_MS)
    private val oil = Debounce(OIL_HOLD_MS)
    private val lowVoltage = Debounce(LOW_V_HOLD_MS)
    private val highVoltage = Debounce(HIGH_V_HOLD_MS)
    private val active = LinkedHashMap<AlertKind, Alert>()

    /** Codes seen this connection (null = no baseline yet), and the check-engine light last time. */
    private var knownCodes: Set<String>? = null
    private var milWasOn: Boolean? = null

    /** Active alerts, newest first. */
    val alerts: List<Alert> get() = active.values.sortedByDescending { it.raisedAtMs }

    /**
     * A live reading. [rpm] = latest engine speed and [speedKmh] latest road speed (null = unknown), for
     * the battery rules.
     */
    fun reading(pid: Int, value: Double, rpm: Double?, nowMs: Long, speedKmh: Double? = null): List<AlertChange> = when (pid) {
        PID_COOLANT -> temperature(coolant, AlertKind.COOLANT_HOT, value >= COOLANT_RAISE_C, value < COOLANT_CLEAR_C, nowMs) {
            Alert(AlertKind.COOLANT_HOT, critical = true, "Engine is overheating",
                "Coolant is at ${temperatureText(value)}. Stop somewhere safe and let the engine cool down. " +
                    "Don't open the radiator cap while it's hot.", nowMs)
        }
        PID_OIL -> temperature(oil, AlertKind.OIL_HOT, value >= OIL_RAISE_C, value < OIL_CLEAR_C, nowMs) {
            Alert(AlertKind.OIL_HOT, critical = true, "Engine oil is too hot",
                "Oil is at ${temperatureText(value)}. Ease off and let the engine cool down.", nowMs)
        }
        PID_MODULE_VOLTAGE -> voltage(value, rpm, nowMs, speedKmh)
        else -> emptyList()
    }

    /**
     * Battery voltage from any source (the car's module voltage or the adapter's own reading).
     * [rpm] and [speedKmh]: latest engine and road speed, null = unknown.
     */
    fun voltage(volts: Double, rpm: Double?, nowMs: Long, speedKmh: Double? = null): List<AlertChange> {
        if (!leadAcidLimitsApply()) {
            lowVoltage.reset(); highVoltage.reset()
            return listOfNotNull(clear(AlertKind.BATTERY_NOT_CHARGING), clear(AlertKind.BATTERY_OVERCHARGING))
        }
        val engineRunning = rpm != null && rpm > RUNNING_RPM
        // An electric car has no RPM, and a hybrid's engine is often off while it drives; their 12 V battery
        // is charged from the high-voltage one while the car is on, so driving counts too. Parked "ready"
        // isn't judged: standard OBD can't tell it from switched on with the high-voltage side off.
        val electrified = chargesWhileDriving()
        val running = engineRunning || (electrified && speedKmh != null && speedKmh > DRIVING_KMH)
        val out = mutableListOf<AlertChange?>()
        // Only judged while running. Engine off (a stop-start stop, or parked) pauses it: it neither
        // raises nor ends it, keeps the running time already counted and adds none, so stop-start
        // traffic can't hide a dead alternator, a long stop can't fake two minutes of it, and it
        // doesn't re-alert at every traffic light.
        if (!running) lowVoltage.pause(nowMs)
        else if (lowVoltage.update(raise = volts < LOW_V_RAISE, clear = volts >= LOW_V_CLEAR, nowMs)) {
            out += if (lowVoltage.isActive) raise(if (electrified) Alert(AlertKind.BATTERY_NOT_CHARGING, critical = false,
                "12V battery isn't charging",
                "${tenths(volts)} V while the car is running. Its high-voltage battery should be charging it; " +
                    "the car can shut down once the 12V battery runs down.", nowMs)
            else Alert(AlertKind.BATTERY_NOT_CHARGING, critical = false,
                "12V battery isn't charging",
                "${tenths(volts)} V with the engine running. The alternator may not be charging; " +
                    "the car can stop once the battery runs down.", nowMs))
            else clear(AlertKind.BATTERY_NOT_CHARGING)
        }
        if (highVoltage.update(raise = volts > HIGH_V_RAISE, clear = volts < HIGH_V_CLEAR, nowMs)) {
            out += if (highVoltage.isActive) raise(Alert(AlertKind.BATTERY_OVERCHARGING, critical = false,
                "12V battery is overcharging",
                "${tenths(volts)} V. A faulty voltage regulator can damage the battery and electronics.", nowMs))
            else clear(AlertKind.BATTERY_OVERCHARGING)
        }
        return out.filterNotNull()
    }

    /**
     * A periodic code check. The first call only learns what's already there (those were on the
     * screen when connecting). After that, a code not seen before, or the check-engine light
     * turning on, raises an alert. [milOn] null = unknown.
     */
    fun codes(milOn: Boolean?, stored: List<String>, pending: List<String>, nowMs: Long): List<AlertChange> {
        val current = (stored + pending).distinct()
        val known = knownCodes
        val wasOn = milWasOn
        knownCodes = (known.orEmpty() + current)
        if (milOn != null) milWasOn = milOn
        if (known == null) return emptyList()

        val out = mutableListOf<AlertChange?>()
        if (milOn == false) out += clear(AlertKind.CHECK_ENGINE)
        val fresh = current.filter { it !in known }
        val freshStored = fresh.filter { it in stored }
        if (milOn == true && wasOn == false) {
            val detail = if (freshStored.isEmpty()) "The car has found a fault. Open the app to read the code."
            else listCodes(freshStored)
            out += raise(Alert(AlertKind.CHECK_ENGINE, critical = true, "Check-engine light came on", detail, nowMs))
        } else if (fresh.isNotEmpty()) {
            val critical = freshStored.isNotEmpty()
            val title = when {
                fresh.size > 1 -> "New fault codes"
                critical -> "New fault code"
                else -> "New pending fault code"
            }
            out += raise(Alert(AlertKind.NEW_CODE, critical, title, listCodes(fresh), nowMs))
        }
        return out.filterNotNull()
    }

    /** A full scan read these codes: they're known now and won't raise an alert later. */
    fun codesRead(milOn: Boolean?, codes: Collection<String>) {
        knownCodes = knownCodes.orEmpty() + codes
        if (milOn != null) milWasOn = milOn
    }

    /** Codes were cleared: anything that shows up from now on is new (a code coming back is news). */
    fun codesCleared(milOn: Boolean?): List<AlertChange> {
        knownCodes = emptySet()
        milWasOn = milOn ?: false
        return listOfNotNull(clear(AlertKind.CHECK_ENGINE), clear(AlertKind.NEW_CODE))
    }

    /**
     * The car stopped answering for [pid] (the app hides it). An alert that depends on it can't end
     * by itself any more, so end it now rather than leave it showing for the rest of the drive.
     */
    fun readingLost(pid: Int): List<AlertChange> = when (pid) {
        PID_COOLANT -> { coolant.reset(); listOfNotNull(clear(AlertKind.COOLANT_HOT)) }
        PID_OIL -> { oil.reset(); listOfNotNull(clear(AlertKind.OIL_HOT)) }
        else -> emptyList() // voltage falls back to the adapter's own reading
    }

    /** The user dismissed an alert. It comes back only if its condition ends and starts again. */
    fun dismiss(kind: AlertKind): AlertChange? = clear(kind)

    private inline fun temperature(
        d: Debounce, kind: AlertKind, raise: Boolean, clear: Boolean, nowMs: Long, alert: () -> Alert,
    ): List<AlertChange> {
        if (!d.update(raise, clear, nowMs)) return emptyList()
        return listOfNotNull(if (d.isActive) raise(alert()) else clear(kind))
    }

    private fun raise(a: Alert): AlertChange { active[a.kind] = a; return AlertChange.Raised(a) }

    private fun clear(kind: AlertKind): AlertChange? = active.remove(kind)?.let { AlertChange.Cleared(kind) }

    private fun listCodes(codes: List<String>): String = codes.joinToString("\n") { code ->
        describe(code).takeIf { it.isNotBlank() }?.let { "$code: $it" } ?: code
    }

    private fun tenths(v: Double) = String.format(Locale.US, "%.1f", v)
}
