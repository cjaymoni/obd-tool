package com.obdreader.app

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import com.obdreader.app.CarStatus.Level
import com.obdreader.app.ObdController.State
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Battery health: the 12V battery and the main (high-voltage) battery, each with its own results ----

/** The colour a 12V result gets: weak is amber, one that needs a test red, no answer grey. */
private fun BatteryVerdict.level(): Level = when (this) {
    BatteryVerdict.GOOD -> Level.GOOD
    BatteryVerdict.GETTING_WEAK -> Level.ATTENTION
    BatteryVerdict.GET_TESTED -> Level.CRITICAL
    BatteryVerdict.NOT_CHECKED -> Level.UNKNOWN
}

/**
 * The latest 12V results in a word for Home: the worst of the last check of each kind. For a battery the user has said is
 * lithium since, earlier results don't count: they were judged by lead-acid limits.
 */
fun battery12VSummary(checks: List<Battery12VCheck>, type: Battery12VType?): Pair<Level, String> {
    if (type == Battery12VType.LITHIUM) return Level.UNKNOWN to "Not judged"
    val worst = checks.distinctBy { it.kind }.maxByOrNull { it.verdict.level().let { l -> if (l == Level.UNKNOWN) -1 else l.ordinal } }
        ?: return Level.UNKNOWN to "Not checked yet"
    return worst.verdict.level() to worst.verdict.label
}

/** Pick one of a few options, in the system's own list. */
private fun <T> choose(a: MainActivity, title: String, options: List<T>, current: T?, name: (T) -> String, pick: (T) -> Unit) {
    android.app.AlertDialog.Builder(a).setTitle(title)
        .setSingleChoiceItems(options.map(name).toTypedArray(), options.indexOfFirst { it == current }) { d, i -> d.dismiss(); pick(options[i]) }
        .show()
}

private fun volts(v: Double) = "%.1f V".format(v)

class BatteryScreen(a: MainActivity) : Screen(a) {
    private companion object {
        const val LO = 11.0
        const val HI = 16.0
        const val MODULE_VOLTAGE = 0x42
        const val SHORT_LIST = 5
        /** A rested lead-acid battery that's full; more is a charge (docs/battery-health.md). */
        const val REST_FULL_V = 12.9
    }

    /** The user said an unknown car is electric or a hybrid: show the main battery too. */
    private var mainAsked = false
    private var allChecks = false

    override fun build(): View = with(ui) {
        val power = a.ctl.powerType
        // an estimate saved for a car whose type isn't known says it has one too
        val hasMain = power.hasTractionBattery || mainAsked || a.ctl.reportsBatteryPack ||
            (power == PowerType.UNKNOWN && a.ctl.batteryEstimates().isNotEmpty())
        vbox(12) {
            add(header("Battery health", { a.back() }))
            add(page(gap = 12) {
                // the battery this car runs on first
                if (hasMain) { mainBattery().forEach { add(it) } }
                battery12V().forEach { add(it) }
                if (!hasMain && power == PowerType.UNKNOWN) add(listCard(listOf(
                    row("Electric or hybrid car?", "See its main battery here too") { mainAsked = true; a.rerender() })))
                add(listCard(listOf(row("Share battery log", "What the checks read, without your VIN or adapter address") {
                    val log = a.ctl.batteryLogText()
                    if (log.isEmpty()) a.toast("Nothing to share yet. Run a check first.") else a.share(log, "Share battery log")
                })))
            })
        }
    }

    // ------------------------------------------------------------------ 12V battery

    private fun Ui.battery12V(): List<View> {
        val type = a.ctl.battery12VType
        val checks = a.ctl.battery12VChecks()
        val out = mutableListOf<View>(sectionHead("12V battery"), voltageCard(type))
        out += listCard(listOf(row("Battery type", when {
            type == null -> "Needed before the app can judge it"
            a.ctl.battery12VChosen == null -> "Assumed. Change it if yours is lithium"
            else -> null
        }, trailing = type?.label ?: "Choose") { chooseType() }))
        if (type == Battery12VType.LEAD_ACID) out += listCard(a.ctl.battery12VKinds.map { kind ->
            val last = checks.firstOrNull { it.kind == kind }
            row(kind.label, last?.let { listOfNotNull(it.volts?.let(::volts), dayLabel(it.timeMs)).joinToString(" · ") } ?: what(kind),
                trailing = last?.verdict?.label ?: "Check", trailingColorRes = last?.let { CarStatus.textColor(it.verdict.level()) } ?: R.color.muted) {
                a.push(Battery12VCheckScreen(a, kind))
            }
        })
        if (checks.isNotEmpty()) {
            val shown = if (allChecks) checks else checks.take(SHORT_LIST)
            out += sectionHead("12V history", if (shown.size < checks.size) "See all ${checks.size}" else null) { allChecks = true; a.rerender() }
            out += listCard(shown.map { b ->
                row(b.kind.label, listOfNotNull(dayTimeLabel(b.timeMs), b.volts?.let(::volts)).joinToString(" · "),
                    trailing = b.verdict.label.takeIf { type != Battery12VType.LITHIUM }, trailingColorRes = CarStatus.textColor(b.verdict.level())) { showCheck(b) }
            })
        }
        lastVoltages(type)?.let { out += it }
        val series = History.series(MODULE_VOLTAGE).map { it.value }
        if (series.size > 1) out += lastMinutes(series, CarStatus.batteryVolts(), band(type))
        return out
    }

    private fun what(kind: Battery12VCheckKind) = when (kind) {
        Battery12VCheckKind.RESTING -> "After the car has been off for a few hours"
        Battery12VCheckKind.STARTING -> "While you start the engine"
        Battery12VCheckKind.CHARGING -> if (a.ctl.powerType.hasTractionBattery) "With the car on, ready to drive" else "With the engine running"
    }

    /** The voltages that are fine right now for a lead-acid battery; null = the app can't judge this one. */
    private fun band(type: Battery12VType?): ClosedFloatingPointRange<Double>? = when {
        type != Battery12VType.LEAD_ACID || CarStatus.batteryVolts() == null -> null
        CarStatus.carOn || (CarStatus.batteryVolts() ?: 0.0) >= Battery12V.CHARGING_V -> Battery12V.CHARGING_V..Battery12V.TOO_HIGH_V
        else -> Battery12V.REST_GOOD_V..REST_FULL_V
    }

    /** The voltage right now. One reading is no check: the words send the user to the check that says more. */
    private fun Ui.voltageCard(type: Battery12VType?): View {
        val v = CarStatus.batteryVolts()
        val live = CarStatus.battery12V(v)
        val level = CarStatus.batteryLevel(v)
        val band = band(type)
        fun at(x: Double) = ((x - LO) / (HI - LO)).toFloat()
        return card(pad = 24, gap = 16) {
            add(hbox(12, center = false) {
                add(bigValue(v?.let { "%.1f".format(it) } ?: Units.NO_VALUE, "V", 56f), weight = 1f)
                add(vbox(4) {
                    gravity = Gravity.END
                    add(statusDot(CarStatus.batteryNote(v), if (level == Level.UNKNOWN) R.color.muted else CarStatus.fill(level), CarStatus.textColor(level)))
                    if (v != null && CarStatus.rpm() != null) add(text(if (CarStatus.engineRunning) "Engine running" else "Engine off", 12f, R.color.muted))
                })
            })
            add(TickBar(c, 24, 44).apply {
                if (band != null) {
                    this.band = at(band.start)..at(band.endInclusive)
                    flatBand = true
                    dimOutsideBand = level == Level.GOOD
                    bandOffColor = color(R.color.green_bg)
                }
                set(v?.let(::at) ?: 0f, color(if (level == Level.UNKNOWN) R.color.ink else CarStatus.fill(level)))
                if (intro) fillIn(200)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                contentDescription = (v?.let { "12V battery %.1f volts. ".format(it) } ?: "") +
                    (band?.let { "Normal now: %.1f to %.1f volts.".format(it.start, it.endInclusive) } ?: "")
            })
            add(hbox {
                add(text("${LO.toInt()} V", 12f, R.color.muted), weight = 1f)
                if (band != null) add(text("Normal now: %.1f–%.1f V".format(band.start, band.endInclusive), 12f, R.color.green_text, Ui.Weight.MEDIUM))
                add(text("${HI.toInt()} V", 12f, R.color.muted).apply { gravity = Gravity.END }, weight = 1f)
            })
            add(body(when (live) {
                Battery12VLive.NONE -> "Connect the adapter to read it."
                Battery12VLive.NOT_JUDGED -> if (type == Battery12VType.LITHIUM)
                    "The app only has limits for lead-acid batteries, so it shows a lithium one's voltage without judging it."
                else "Many electric cars and some hybrids have a lithium 12V battery, which has other limits. Choose the type below."
                Battery12VLive.CHARGING -> "It's being charged."
                Battery12VLive.CHARGING_UNCLEAR -> "Many newer cars charge only when they need to, so this can be normal. The charging check watches it for longer."
                Battery12VLive.NOT_CHARGING -> "The car may not be charging it. Run the charging check."
                Battery12VLive.TOO_HIGH -> "Higher than it should be. Run the charging check."
                Battery12VLive.OFF_OK -> "Fine right now. The resting check says more, after a few hours with the car off."
                Battery12VLive.OFF_LOW -> "On the low side. The ignition and lights pull it down a little. The resting check says more."
                Battery12VLive.OFF_VERY_LOW -> "Very low: the car may not start. Charge it, then run the resting check."
            }, R.color.text_secondary))
        }
    }

    private fun chooseType() {
        val options = Battery12VType.entries + listOf(null)
        choose(a, "12V battery type", options, a.ctl.battery12VChosen, { it?.label ?: "Not sure" }) { a.ctl.setBattery12VType(it) }
    }

    private fun showCheck(b: Battery12VCheck) = a.sheet { dismiss ->
        val lithium = a.ctl.battery12VType == Battery12VType.LITHIUM
        vbox(12) {
            add(title(if (lithium) b.kind.label else "${b.kind.label}: ${b.verdict.label.lowercase()}", 20f))
            add(note(dayTimeLabel(b.timeMs)))
            add(body(if (lithium) "This was judged as a lead-acid battery, so the result doesn't hold for a lithium one." else b.outcome.text, R.color.text_secondary))
            voltageRows(b).forEach { add(it) }
            add(button("Done") { dismiss() })
            add(button("Delete this result", Ui.Btn.DANGER_TEXT) { dismiss(); a.ctl.deleteBatteryResult(b.id) })
        }
    }

    /** The voltage at each of the last three car checks, as bars. Null when there are fewer than two. */
    private fun Ui.lastVoltages(type: Battery12VType?): View? {
        val checks = currentCarChecks().filter { it.batteryV != null }.take(3).reversed()
        if (checks.size < 2) return null
        val today = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())
        fun whenLabel(ms: Long): String {
            val day = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date(ms))
            return SimpleDateFormat(if (day == today) "HH:mm" else "d MMM", Locale.getDefault()).format(Date(ms))
        }
        return card(pad = 24, gap = 16) {
            add(label("Voltage at your last car checks"))
            add(hbox(8, center = false) {
                gravity = Gravity.BOTTOM
                minimumHeight = dp(120)
                checks.forEach { r ->
                    val x = r.batteryV!!
                    // low with the engine off and with it running alike, so the colour holds for both
                    val barColor = when {
                        type != Battery12VType.LEAD_ACID -> R.color.ink
                        x < Battery12V.REST_VERY_LOW_V -> R.color.red
                        x < Battery12V.NOT_CHARGING_V -> R.color.amber_bar
                        else -> R.color.green
                    }
                    add(vbox(8) {
                        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                        add(View(c).apply { background = shape(color(barColor), 8f) },
                            height = (((x - LO) / (HI - LO)).coerceIn(0.06, 1.0) * 110).toInt())
                        add(text("${whenLabel(r.timeMs)}\u00A0· %.1f\u00A0V".format(x), 12f, R.color.muted, center = true, spacing = 1.2f))
                    }, weight = 1f, height = ViewGroup.LayoutParams.MATCH_PARENT)
                }
                contentDescription = "12V battery at each car check: " + checks.joinToString { "%s, %.1f volts".format(whenLabel(it.timeMs), it.batteryV) } + "."
            })
        }
    }

    /** The last 15 minutes as a line, over the normal band when the app can judge the battery. */
    private fun Ui.lastMinutes(series: List<Double>, now: Double?, band: ClosedFloatingPointRange<Double>?): View = card(pad = 24, gap = 12) {
        add(hbox(12) {
            add(label("Last 15 minutes"), weight = 1f)
            if (now != null) add(text("Now %.1f V".format(now), 15f, weight = Ui.Weight.MEDIUM, maxLines = 1))
        })
        add(hbox(8, center = false) {
            add(vbox {
                minimumWidth = dp(40)
                gravity = Gravity.END
                val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
                add(text("${HI.toInt()}\u00A0V", 12f, R.color.muted, maxLines = 1), width = wrap)
                add(View(c), weight = 1f, width = 1)
                add(text("${LO.toInt()}\u00A0V", 12f, R.color.muted, maxLines = 1), width = wrap)
            }, height = 96)
            add(SparkView(c).apply {
                set(series, LO, HI, color(R.color.ink), band, color(R.color.green_bg))
                bandEdgeColor = color(R.color.green)
            }, weight = 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "12V battery over the last 15 minutes, between %.1f and %.1f volts.".format(series.min(), series.max()) +
                (now?.let { " Now %.1f volts.".format(it) } ?: "")
        })
        add(hbox {
            setPadding(dp(48), 0, 0, 0)
            add(text("15 min ago", 12f, R.color.muted), weight = 1f)
            add(text("Now", 12f, R.color.muted))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        })
        if (band != null) add(hbox(8) {
            add(View(c).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(color(R.color.green_bg)); cornerRadius = dp(2).toFloat()
                    setStroke(dp(1), color(R.color.green), dp(3).toFloat(), dp(3).toFloat())
                }
            }, width = 16, height = 10)
            add(text("Green band: normal now, %.1f–%.1f V".format(band.start, band.endInclusive), 12f, R.color.muted))
        })
    }

    // ------------------------------------------------------------------ main battery

    /**
     * Health in this order: read from the car, else the latest estimate, else "Not available for this car". Nothing
     * reads health from a car yet. Each figure says where it's from; two are never mixed.
     */
    private fun Ui.mainBattery(): List<View> {
        val estimates = a.ctl.batteryEstimates()
        val latest = estimates.firstOrNull()
        val out = mutableListOf<View>(sectionHead("Main battery"), card(pad = 24, gap = 12) {
            if (latest != null) {
                add(resultHead("Health", latest.health.text, BatterySource.ESTIMATE))
                add(note("From the charge you entered ${dayTimeLabel(latest.timeMs).replaceFirstChar { it.lowercase() }}. " + ChargeEstimate.explanation(latest.input)))
                add(note(ChargeEstimate.DISCLAIMER))
            } else {
                add(label("Health"))
                add(text("Not available for this car", 20f, weight = Ui.Weight.MEDIUM))
                add(body("The app can't read this car's battery health. If you can plug it in, you can estimate it from one long charge.", R.color.text_secondary))
            }
            add(button(if (latest == null) "Estimate health" else "New estimate", Ui.Btn.SECONDARY) { a.push(BatteryEstimateScreen(a)) })
        })
        if (a.ctl.state == State.CONNECTED) out += card(pad = 24, gap = 8) {
            val charge = a.ctl.batteryPackPercent
            when {
                charge != null -> add(resultHead("Charge", "%.0f %%".format(charge), BatterySource.CAR))
                a.ctl.reportsBatteryPack -> { add(label("Charge")); add(body("Reading…", R.color.text_secondary)) }
                else -> { add(label("Charge")); add(body("This car doesn't report its battery level in a way the app can read.", R.color.text_secondary)) }
            }
        }
        if (estimates.isNotEmpty()) out += listCard(estimates.take(SHORT_LIST).map { e ->
            row(e.health.text, dayTimeLabel(e.timeMs), trailing = BatterySource.ESTIMATE.label) { showEstimate(e) }
        })
        return out
    }

    private fun showEstimate(e: CapacityEstimate) = a.sheet { dismiss ->
        vbox(8) {
            add(resultHead("Health", e.health.text, BatterySource.ESTIMATE))
            add(kv("Charged", "${Units.number(e.input.startPercent)} to ${Units.number(e.input.endPercent)} %"))
            add(kv("Energy added", "${Units.number(e.input.addedKwh)} kWh"))
            add(kv("Measured by", listOfNotNull(e.input.meter.label, e.input.chargeType?.label).joinToString(", ")))
            add(kv("Usable when new", "${Units.number(e.input.originalKwh)} kWh"))
            add(note(ChargeEstimate.explanation(e.input)))
            add(note(ChargeEstimate.DISCLAIMER))
            add(button("Done") { dismiss() })
            add(button("Delete this estimate", Ui.Btn.DANGER_TEXT) { dismiss(); a.ctl.deleteBatteryResult(e.id) })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.VEHICLE, Ev.HISTORY, Ev.CARS, Ev.LIVE_PIDS)

    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) { redrawNowAndThen() }
}

/** What a figure is, the figure, and where it comes from. */
private fun Ui.resultHead(name: String, value: String, source: BatterySource): View = vbox(4) {
    add(hbox(12) {
        add(label(name), weight = 1f)
        add(chip(source.label, R.color.blue_text, R.color.blue_bg))
    })
    add(text(value, 32f).apply { letterSpacing = -0.03f })
    contentDescription = "$name $value. ${source.label}"
}

private fun Ui.voltageRows(b: Battery12VCheck): List<View> = listOfNotNull(
    b.volts?.let { kv(when (b.kind) {
        Battery12VCheckKind.STARTING -> "Lowest held while starting"
        else -> "Voltage"
    }, volts(it)) },
    // the first jolt of the starter: shown, not judged
    b.lowest?.takeIf { it != b.volts }?.let { kv("Lowest single reading", volts(it)) },
)

// One 12V check ------------------------------------------------------------------------------------

/** One 12V check: what to do, then the reading as it runs, then the result. Leaving the screen stops it. */
class Battery12VCheckScreen(a: MainActivity, private val kind: Battery12VCheckKind) : Screen(a) {
    /** Started from this screen, so its result is the one to show. */
    private var started = false

    override fun onLeave() { a.ctl.stopBattery12VCheck() }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.BATTERY, Ev.CARS)

    override fun shownKey(): Any = listOf(a.ctl.state, a.ctl.battery12VProgress, a.ctl.battery12VResult, started, a.ctl.battery12VType)

    override fun build(): View = with(ui) {
        val progress = a.ctl.battery12VProgress?.takeIf { it.kind == kind }
        val result = a.ctl.battery12VResult?.takeIf { started && it.kind == kind }
        vbox(12) {
            add(header(kind.label, { a.back() }))
            add(page(gap = 12) {
                when {
                    progress != null -> running(progress).forEach { add(it) }
                    result != null -> finished(result).forEach { add(it) }
                    else -> instructions().forEach { add(it) }
                }
            })
        }
    }

    private val highVoltageCar get() = a.ctl.powerType.hasTractionBattery

    private fun Ui.instructions(): List<View> {
        val steps = when (kind) {
            Battery12VCheckKind.RESTING -> listOf(
                "Leave the car off for at least ${Battery12V.REST_HOURS} hours. Overnight is better.",
                if (highVoltageCar) "Switch the car on, but not ready to drive, if it lets you: ready to drive, it charges the 12V battery."
                else "Switch the ignition on, but don't start the engine.",
                "Switch off the lights, fan and radio.",
                "Connect the adapter and start the check straight away.",
            )
            Battery12VCheckKind.STARTING -> listOf(
                "Park somewhere safe, with the handbrake on and the car in park or neutral.",
                "Switch the ignition on, but don't start the engine, and connect the adapter.",
                "Tap the button below and wait until the app says to start the engine.",
            )
            Battery12VCheckKind.CHARGING -> listOf(
                if (highVoltageCar) "Switch the car on, ready to drive." else "Start the engine.",
                "Connect the adapter and start the check. It takes a few seconds, or up to 2 minutes if the answer isn't clear.",
            )
        }
        val note = when (kind) {
            Battery12VCheckKind.RESTING -> "The ignition pulls the voltage down a little, and adapters can be a few tenths of a volt off. If the result is close, check again another day."
            Battery12VCheckKind.STARTING -> "It's only judged when the adapter reads fast enough to catch the engine starting. Some adapters lose power for a moment then; the app reconnects."
            Battery12VCheckKind.CHARGING -> "Live values go on during the check."
        }
        val go = when (kind) {
            Battery12VCheckKind.RESTING -> "Off ${Battery12V.REST_HOURS}+ hours: check"
            else -> "Start the check"
        }
        return listOf(
            listCard(steps.mapIndexed { i, s -> numbered(i + 1, s) }),
            note(note).apply { setPadding(dp(8), 0, dp(8), 0) },
            if (a.ctl.state == State.CONNECTED) button(go, Ui.Btn.BRAND) { started = true; a.ctl.startBattery12VCheck(kind) }
            else button("Connect adapter", Ui.Btn.BRAND, iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) },
        )
    }

    private fun Ui.numbered(n: Int, s: String): View = hbox(12, center = false) {
        setPadding(0, dp(14), 0, dp(14))
        add(text("$n", 15f, R.color.muted, Ui.Weight.MEDIUM))
        add(body(s), weight = 1f)
    }

    private fun Ui.running(p: Battery12VProgress): List<View> {
        val (head, sub) = when (p.step) {
            Battery12VProgress.Step.READING -> "Reading the voltage…" to
                (if (kind == Battery12VCheckKind.CHARGING) "This takes a few seconds, or up to 2 minutes." else "This takes a few seconds.")
            Battery12VProgress.Step.GET_READY -> "Get ready" to "Don't start the engine yet."
            Battery12VProgress.Step.START_ENGINE -> "Start the engine now" to "Start it as you always do. The app is watching the voltage."
            Battery12VProgress.Step.STARTING -> "Measuring…" to "Leave the engine running."
        }
        return listOf(
            card(pad = 24, gap = 12) {
                add(text(head, 26f, weight = Ui.Weight.MEDIUM).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE })
                add(body(sub, R.color.text_secondary))
                p.volts?.let { add(bigValue("%.1f".format(it), "V", 32f)) }
            },
            button("Stop", Ui.Btn.SECONDARY) { a.ctl.stopBattery12VCheck() },
        )
    }

    private fun Ui.finished(b: Battery12VCheck): List<View> {
        val level = b.verdict.level()
        return listOf(
            card(pad = 24, gap = 12) {
                add(hbox(10) {
                    add(dot(color(if (level == Level.UNKNOWN) R.color.muted else CarStatus.fill(level)), 10))
                    add(text(b.verdict.label, 26f, CarStatus.textColor(level), Ui.Weight.MEDIUM), weight = 1f)
                })
                add(body(b.outcome.text, R.color.text_secondary))
                voltageRows(b).forEach { add(it) }
                if (b.verdict == BatteryVerdict.NOT_CHECKED) add(note("Not saved, since there's no result."))
            },
            button("Done") { a.back() },
            button("Check again", Ui.Btn.SECONDARY) { started = false; a.rerender() },
        )
    }
}

// Charging estimate --------------------------------------------------------------------------------

/** The main battery's health worked out from a charge the user made. Works without the adapter. */
class BatteryEstimateScreen(a: MainActivity) : Screen(a) {
    private var original = a.ctl.batteryEstimates().firstOrNull()?.input?.originalKwh?.let(Units::number).orEmpty()
    private var start = ""
    private var end = ""
    private var added = ""
    private var meter: EnergyMeter? = null
    private var chargeType: ChargeType? = null
    private var error: String? = null
    private var result: CapacityEstimate? = null

    // a redraw would take the keyboard away
    override fun refreshesOn(e: Ev) = false

    override fun build(): View = with(ui) {
        vbox(12) {
            add(header("Estimate health", { a.back() }))
            add(page(gap = 12) { result?.let { done(it) } ?: form() })
        }
    }

    private fun android.widget.LinearLayout.form() = with(ui) {
        add(body("Charge by at least ${ChargeEstimate.MIN_ADDED_PERCENT.toInt()} points in one go, for example from 20 to 80 %. Use the percentages on the car's screen.",
            R.color.text_secondary).apply { setPadding(dp(8), 0, dp(8), 0) })
        add(vbox {
            background = shape(color(R.color.surface), Ui.CARD_RADIUS)
            setPadding(dp(20), dp(8), dp(20), dp(8))
            add(formField("Usable capacity when new, in kWh", original, "e.g. 60", decimal = true) { original = it })
            add(divider())
            add(formField("Charge at the start, in %", start, "e.g. 20", decimal = true) { start = it })
            add(divider())
            add(formField("Charge at the end, in %", end, "e.g. 80", decimal = true) { end = it })
            add(divider())
            add(formField("Energy added, in kWh", added, "e.g. 38.5", decimal = true, last = true) { added = it })
            add(divider())
            add(formPicker("Where the kWh figure is from", meter?.label.orEmpty(), "Choose") {
                choose(a, "Where the kWh figure is from", EnergyMeter.entries, meter, { it.label }) { meter = it; error = null; a.rerender() }
            })
            if (meter != EnergyMeter.CAR) {
                add(divider())
                add(formPicker("How you charged", chargeType?.label.orEmpty(), "Choose") {
                    choose(a, "How you charged", ChargeType.entries, chargeType, { it.label }) { chargeType = it; error = null; a.rerender() }
                })
            }
        })
        add(note("Look up the usable (net) capacity of your exact version when it was new. The total (gross) capacity makes the result too low.")
            .apply { setPadding(dp(8), 0, dp(8), 0) })
        error?.let { add(text(it, 15f, R.color.red_text, spacing = Ui.PARAGRAPH).apply { setPadding(dp(8), 0, dp(8), 0) }) }
        add(button("Work it out", Ui.Btn.BRAND) { workOut() })
        Unit
    }

    private fun workOut() {
        fun number(s: String) = s.trim().replace(',', '.').toDoubleOrNull() ?: Double.NaN
        val m = meter
        error = if (m == null) "Choose where the kWh figure is from." else try {
            result = a.ctl.estimateBattery(ChargeInput(number(original), number(start), number(end), number(added), m, chargeType.takeIf { m != EnergyMeter.CAR }))
            null
        } catch (e: IllegalArgumentException) {
            e.message ?: "These numbers can't be used."
        }
        a.rerender()
    }

    private fun android.widget.LinearLayout.done(e: CapacityEstimate) = with(ui) {
        add(card(pad = 24, gap = 12) {
            add(resultHead("Health", e.health.text, BatterySource.ESTIMATE))
            add(body(ChargeEstimate.explanation(e.input), R.color.text_secondary))
            if (e.health.high > 100) add(note("Over 100 % can be right: some batteries start with a little more than their stated capacity."))
        })
        add(notice(ChargeEstimate.DISCLAIMER, R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
        add(button("Done") { a.back() })
        Unit
    }
}
