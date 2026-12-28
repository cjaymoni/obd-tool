package com.obdreader.app

import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.obdreader.app.CarStatus.Level
import com.obdreader.app.ObdController.State
import kotlin.math.exp

/**
 * One "Run diagnostics" as the check screen shows it. The controller reports no percentage, so progress comes from
 * its reads finishing, in the order they run on the adapter: the warning codes, then the battery and the emissions
 * self-checks, then the other computers (brakes, airbags, body) where the car's make lets the app reach them.
 * An object, so closing and reopening the screen, or a theme change rebuilding the activity, picks the run up.
 */
object CheckRun {
    enum class Phase { CODES, READINGS, COMPUTERS }

    /** The readings send nothing when the adapter isn't ready for them: stop waiting after this. */
    private const val READINGS_WAIT_MS = 15_000L

    var stopped = false; private set
    var computersAsked = false; private set
    private var startedAt = 0L
    private val doneAt = mutableMapOf<Phase, Long>()
    private var scansEnded = 0
    /** How much slower than a newer car this one answers (the demo car is quicker, older cars slower). */
    private var pace = 1.0

    val phases: List<Phase> get() = if (computersAsked) Phase.entries else listOf(Phase.CODES, Phase.READINGS)
    /** The read running now (null when none is). */
    fun current(): Phase? = if (running) phases.firstOrNull { !isDone(it) } else null
    fun isDone(p: Phase) = p in doneAt
    val finished: Boolean get() = startedAt != 0L && !stopped && phases.all(::isDone)
    val running: Boolean get() = startedAt != 0L && !stopped && !finished

    fun start(computers: Boolean, demo: Boolean, can: Boolean) {
        startedAt = now(); stopped = false; computersAsked = computers
        doneAt.clear(); scansEnded = 0
        pace = if (demo) 0.35 else if (can) 1.0 else 3.0
    }

    /** A code read ended: the check's own first, then (when asked) the other computers'. */
    fun onScanEnded() {
        if (!running) return
        scansEnded++
        mark(Phase.CODES)
        // the readings run between the two reads on the adapter, so they're over by now even if they sent nothing
        if (computersAsked && scansEnded >= 2) { mark(Phase.READINGS); mark(Phase.COMPUTERS) }
    }

    fun onReadings() { if (running && isDone(Phase.CODES)) mark(Phase.READINGS) }

    fun onConnection(state: State) { if (running && state != State.CONNECTED) stopped = true }

    /** Called while the screen shows. True when it changed what's done. */
    fun tick(): Boolean {
        val codes = doneAt[Phase.CODES] ?: return false
        if (!running || isDone(Phase.READINGS) || computersAsked || now() - codes < READINGS_WAIT_MS) return false
        mark(Phase.READINGS)
        return true
    }

    /** 0–1. Each read eases toward its share while it runs and fills it when it ends, so the ring never stalls or jumps back. */
    fun progress(): Float {
        if (finished) return 1f
        var sum = 0.05   // connected
        var from = startedAt
        for (p in phases) {
            val end = doneAt[p]
            if (end != null) { sum += share(p); from = end; continue }
            sum += share(p) * 0.9 * (1 - exp(-(now() - from).toDouble() / expectedMs(p)))
            break
        }
        return sum.toFloat().coerceAtMost(0.99f)
    }

    private fun share(p: Phase) = if (computersAsked) when (p) {
        Phase.CODES -> 0.45; Phase.READINGS -> 0.15; Phase.COMPUTERS -> 0.35
    } else when (p) {
        Phase.CODES -> 0.7; Phase.READINGS -> 0.25; Phase.COMPUTERS -> 0.0
    }

    private fun expectedMs(p: Phase) = (pace * when (p) {
        Phase.CODES -> 10_000; Phase.READINGS -> 4_000; Phase.COMPUTERS -> 12_000
    }).toLong()

    private fun mark(p: Phase) { if (p !in doneAt) doneAt[p] = now() }
    private fun now() = SystemClock.uptimeMillis()
}

/** The check while it runs: a ring, what it's reading now, and the result when it's done. */
class CheckScreen(a: MainActivity) : Screen(a) {
    private val body = CheckBody()
    private val ticker = CheckTicker(a, this, body::showProgress)

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.SCAN, Ev.CODES, Ev.VEHICLE, Ev.HISTORY)

    override fun shownKey(): Any = listOf(CheckRun.phases.map(CheckRun::isDone), CheckRun.stopped, CarStatus.allWarnings().size, readinessText())

    override fun build(): View = with(ui) {
        val run = CheckRun
        vbox(12) {
            add(hbox {
                gravity = Gravity.END
                setPadding(dp(16), dp(8), dp(16), 0)
                minimumHeight = dp(56)
                // the controller can't stop a check part-way: this only closes the screen, and Home's button reopens it
                if (run.running) add(button("Close", Ui.Btn.SECONDARY, height = 48) { a.back() })
            })
            add(page {
                body.addTo(this, ui)
                if (run.finished) add(button("See results") { a.back() })
                else if (run.stopped) add(button("Close", Ui.Btn.SECONDARY) { a.back() })
            })
        }.also { body.showProgress(); ticker.restart() }
    }

    override fun onLeave() { ticker.stop() }
}

/**
 * The check as Home's check and the first check both show it: the ring and percentage (in the result's colour once
 * done), what it's doing or found, and a row per read. Keeps the ring and number so [showProgress] moves them between
 * rebuilds. [title] is the heading once it's done; [started] false = the first check is still waiting for the adapter.
 */
class CheckBody(private val title: String = "Check done") {
    var started = true
    private var connection = State.CONNECTED
    private var ring: RingView? = null
    private var percent: TextView? = null

    private val finished get() = started && CheckRun.finished
    private val stopped get() = connection == State.OFFLINE || (started && CheckRun.stopped)

    fun addTo(page: LinearLayout, ui: Ui, connection: State = State.CONNECTED) = with(ui) {
        this@CheckBody.connection = connection
        val warnings = CarStatus.allWarnings()
        val serious = warnings.count { CarStatus.codeLevel(it) == Level.CRITICAL }
        val level = when { serious > 0 -> Level.CRITICAL; warnings.isNotEmpty() -> Level.ATTENTION; else -> Level.GOOD }
        val ringColor = when { finished -> CarStatus.fill(level); stopped -> R.color.muted; else -> R.color.ink }
        page.add(FrameLayout(c).apply {
            ring = RingView(c, color(R.color.fill), color(ringColor), dp(10).toFloat()).also {
                addView(it, FrameLayout.LayoutParams(dp(200), dp(200), Gravity.CENTER))
            }
            // done: the number takes the result's colour with the ring (red issues, amber ones to watch, green none)
            percent = text("", 56f, if (finished) CarStatus.textColor(level) else R.color.text, center = true, maxLines = 1)
                .apply { letterSpacing = -0.04f }
            addView(percent, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }, height = 200)
        page.add(vbox(8) {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(12), dp(8), 0)
            add(text(when { finished -> title; stopped -> "Check stopped"; else -> "Checking your car" },
                20f, weight = Ui.Weight.MEDIUM, center = true))
            add(text(lead(warnings.size, serious), 15f, R.color.muted, center = true, spacing = Ui.PARAGRAPH).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
        })
        page.add(listCard(checkSteps(connection)))
    }

    private fun lead(total: Int, serious: Int): String = when {
        stopped -> "The adapter stopped answering. Plug it back in and check again."
        !finished -> "Keep the adapter plugged in."
        total == 0 -> "We found no issues."
        serious == 0 -> "We found ${CarStatus.plural(total, "issue")}. None needs a mechanic today."
        else -> "We found ${CarStatus.plural(total, "issue")}. $serious ${if (serious == 1) "needs" else "need"} a mechanic today."
    }

    fun showProgress() {
        val p = when { !started -> 0f; finished -> 1f; else -> CheckRun.progress() }
        ring?.progress = p
        val pct = (p * 100).toInt()
        percent?.text = if (stopped) Units.NO_VALUE else "$pct%"
        percent?.contentDescription = "Check progress: $pct percent"
    }
}

/**
 * The check's rows, in the order the reads run, so the spinner moves down the list (the check screen and the
 * first check). [state] is the connection: the first check can open while the adapter is still connecting.
 */
fun Ui.checkSteps(state: State = State.CONNECTED): List<View> {
    val run = CheckRun
    val engine = CarStatus.allWarnings().filterNot { CarStatus.isOtherComputer(it.address) }
    val readings = readinessText()
    fun row(label: String, phase: CheckRun.Phase, busyText: String, result: () -> Pair<String, Int>): View {
        val done = run.isDone(phase)
        val busy = run.running && !done && run.current() == phase
        val (status, colorRes) = when {
            done -> result()
            busy -> busyText to R.color.text
            run.stopped -> "Not read" to R.color.muted
            else -> "Waiting" to R.color.muted
        }
        return checkStep(label, status, ok = done, busy = busy, statusColor = colorRes)
    }
    return listOfNotNull(
        when (state) {
            State.CONNECTED -> checkStep("Connected to adapter", "Done", ok = true, busy = false, statusColor = R.color.green_text)
            State.CONNECTING -> checkStep("Connected to adapter", "Connecting…", ok = false, busy = true, statusColor = R.color.text)
            State.OFFLINE -> checkStep("Connected to adapter", "Not connected", ok = false, busy = false)
        },
        row("Engine, gearbox and exhaust", CheckRun.Phase.CODES, "Looking…") { found(engine) },
        row("12V battery and temperature", CheckRun.Phase.READINGS, "Reading…") { "Done" to R.color.green_text },
        row("Emissions self-checks", CheckRun.Phase.READINGS, "Reading…") {
            val all = Session.readiness?.second?.filter { it.state != Readiness.State.NOT_SUPPORTED }
            when {
                readings == null || all.isNullOrEmpty() -> "Not reported" to R.color.muted
                all.all { it.state == Readiness.State.COMPLETE } -> readings to R.color.green_text
                else -> readings to R.color.amber_text
            }
        },
        if (run.computersAsked) row("Brakes, airbags and body", CheckRun.Phase.COMPUTERS, "Looking…") {
            val scan = Session.computerScan
            // knowsMake false: only the engine's own addresses were asked, so the brakes and airbags weren't reached
            if (scan == null || !scan.knowsMake) "Can't reach" to R.color.muted else found(CarStatus.otherWarnings())
        } else checkStep("Brakes, airbags and body", "Can't reach", ok = false, busy = false),
    )
}

private fun found(codes: List<Dtc>): Pair<String, Int> {
    val n = codes.map { it.code }.distinct().size
    return when {
        n == 0 -> "None found" to R.color.green_text
        codes.any { CarStatus.codeLevel(it) == Level.CRITICAL } -> "$n found" to R.color.red_text
        else -> "$n found" to R.color.amber_text
    }
}

/** Moves a check's ring between the reads' callbacks, four times a second, while the check runs and [screen] shows. */
class CheckTicker(private val a: MainActivity, private val screen: Screen, private val show: () -> Unit) : Runnable {
    override fun run() {
        if (!a.isShowing(screen) || !CheckRun.running) return
        if (CheckRun.tick()) { a.redrawIfChanged(screen); return }   // the rebuild starts the next tick
        show()
        a.window.decorView.postDelayed(this, 250)
    }

    fun restart() {
        stop()
        if (CheckRun.running) a.window.decorView.postDelayed(this, 250)
    }

    fun stop() { a.window.decorView.removeCallbacks(this) }
}
