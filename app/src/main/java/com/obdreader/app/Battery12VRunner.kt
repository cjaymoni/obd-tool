package com.obdreader.app

import java.io.IOException

/** A 12V check under way, for the screen. [volts] = the latest reading, null = none yet. */
data class Battery12VProgress(val kind: Battery12VCheckKind, val step: Step, val volts: Double?) {
    enum class Step {
        /** Reading the voltage (resting and charging checks). */
        READING,
        /** Starting check: learning the voltage before the start. Don't start the engine yet. */
        GET_READY,
        /** Starting check: the user can start the engine now. */
        START_ENGINE,
        /** Starting check: the starter is turning, or the app is asking the car whether the engine runs. */
        STARTING,
    }
}

/** The adapter lost power and forgot its settings: the connection has to be made again. */
class AdapterRestartedException : IOException("The adapter lost power and restarted")

/**
 * Runs one 12V check over [link]: reads the voltage and what the rules need from the car, and feeds the rules
 * ([Battery12VWatch], [Battery12VStart]). Adapter thread only. No Android in it, so tools/battery_check runs it
 * against the demo car.
 *
 * It only reads: the adapter's own voltage, engine speed (010C) and coolant temperature (0105).
 *
 * @param clock a clock that never jumps, in ms. @param pause waits that long.
 * @param log lines for [BatteryLog].
 * @param stopped true once the user has stopped the check or the connection has gone.
 */
class Battery12VRunner(
    private val link: ObdLink,
    private val kind: Battery12VCheckKind,
    private val highVoltageCar: Boolean,
    private val supported: Set<Int>,
    private val clock: () -> Long,
    private val pause: (Long) -> Unit,
    private val log: (String) -> Unit,
    private val stopped: () -> Boolean,
    private val onProgress: (Battery12VProgress) -> Unit,
) {
    /** How a check ended; [lowest] = the lowest single reading, starting check only. */
    data class Result(val outcome: Battery12VOutcome, val volts: Double?, val lowest: Double? = null)

    private val t0 = clock()
    private val watch = if (kind == Battery12VCheckKind.STARTING) null else Battery12VWatch(kind, highVoltageCar)

    private fun note(s: String) = log("${clock() - t0} ms: $s")

    /**
     * One reading of the resting or charging check, about every [Battery12VWatch.STEP_MS], so live values go on in between.
     * @return the result, or null to go on.
     * @throws IOException when the connection breaks or the adapter restarted.
     */
    fun step(): Result? {
        val w = requireNotNull(watch) { "the starting check runs with start()" }
        val volts = volts(READ_TIMEOUT_MS)
        val rpm = value(Pids.RPM)
        val coolant = if (kind == Battery12VCheckKind.RESTING) value(AlertMonitor.PID_COOLANT) else null
        note("${volts ?: "no"} V" + (rpm?.let { ", $it rpm" } ?: "") + (coolant?.let { ", coolant $it °C" } ?: ""))
        onProgress(Battery12VProgress(kind, Battery12VProgress.Step.READING, volts))
        return w.step(clock(), volts, rpm, coolant)?.let { finished(Result(it.outcome, it.volts)) }
    }

    /**
     * The whole starting check. Holds the adapter thread until the engine has started, or for at most
     * [Battery12VStart.TIMEOUT_MS]: anything else asked meanwhile would open a gap in the readings.
     * @return the result, or null when [stopped].
     * @throws IOException when the connection breaks or the adapter restarted.
     */
    fun start(): Result? {
        val start = Battery12VStart()
        if (engineRuns()) return finished(Result(Battery12VOutcome.START_ALREADY_RUNNING, null))
        fun show(volts: Double?) = onProgress(Battery12VProgress(kind, when (start.phase) {
            Battery12VStart.Phase.SETTLING -> Battery12VProgress.Step.GET_READY
            Battery12VStart.Phase.WAITING -> Battery12VProgress.Step.START_ENGINE
            else -> Battery12VProgress.Step.STARTING
        }, volts))
        var phase = start.phase
        var silent = 0
        show(null)
        while (!stopped()) {
            val volts = volts(Battery12VStart.READ_TIMEOUT_MS)
            silent = if (volts == null) silent + 1 else 0
            if (silent >= MAX_SILENT) return finished(Result(Battery12VOutcome.NO_VOLTAGE, null))
            var outcome = start.reading(clock(), volts)
            // every reading of the start itself; before it only what the voltage settled at
            if (start.phase != Battery12VStart.Phase.WAITING || phase != start.phase) note("${start.phase}: ${volts ?: "no"} V")
            if (start.phase != phase) { phase = start.phase; show(volts) }
            if (outcome == null && start.phase == Battery12VStart.Phase.ASK_ENGINE) {
                val runs = engineRunsSoon()
                note(if (runs) "the engine runs" else "the engine doesn't run")
                outcome = start.engine(runs)
                phase = start.phase; show(volts)
            }
            if (outcome != null) return finished(Result(outcome, start.held().takeIf { outcome.verdict != BatteryVerdict.NOT_CHECKED }, start.lowest))
            if (clock() - t0 > Battery12VStart.TIMEOUT_MS) {
                // running, but no drop seen: the readings missed it
                return finished(Result(if (engineRuns()) Battery12VOutcome.START_TOO_SLOW else Battery12VOutcome.START_NOT_SEEN, null))
            }
        }
        note("stopped")
        return null
    }

    private fun finished(r: Result): Result {
        note("result: ${r.outcome.verdict.label} (${r.outcome.name})" + (r.volts?.let { ", judged by $it V" } ?: "") +
            (r.lowest?.let { ", lowest $it V" } ?: ""))
        return r
    }

    private fun volts(timeoutMs: Long): Double? {
        val v = link.readVoltage(timeoutMs)
        if (v.restarted) { note("the adapter restarted"); throw AdapterRestartedException() }
        return v.volts
    }

    /** A live value from the car; null when it doesn't list it or doesn't answer. */
    private fun value(pid: Int): Double? {
        if (pid !in supported) return null
        val p = Pids.BY_ID.getValue(pid)
        return ObdParser.mode01Data(link.send("01%02X".format(pid), CAR_TIMEOUT_MS), pid, p.bytes)?.let(p::valueOf)
    }

    private fun engineRuns() = (value(Pids.RPM) ?: 0.0) > AlertMonitor.RUNNING_RPM

    /** The engine computer can take a few seconds to answer after a start, and the revs a moment to rise. */
    private fun engineRunsSoon(): Boolean {
        repeat(ENGINE_TRIES) {
            if (stopped()) return false
            if (engineRuns()) return true
            pause(ENGINE_RETRY_MS)
        }
        return false
    }

    private companion object {
        const val READ_TIMEOUT_MS = 2_000L
        const val CAR_TIMEOUT_MS = 2_000L
        const val ENGINE_TRIES = 6
        const val ENGINE_RETRY_MS = 500L
        /** This many voltage readings in a row with no answer: the adapter can't measure it. */
        const val MAX_SILENT = 10
    }
}
