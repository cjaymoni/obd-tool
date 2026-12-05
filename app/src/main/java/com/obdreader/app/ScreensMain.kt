package com.obdreader.app

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.obdreader.app.CarStatus.Level
import com.obdreader.app.ObdController.State
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// Shared bits ------------------------------------------------------------------------------------

/** Tag on a page's section list, so the host can stagger its sections in when the screen opens. */
const val PAGE_TAG = "page"

/** Standard page: 16dp sides, 12dp between sections. */
fun Ui.page(gap: Int = 12, block: LinearLayout.() -> Unit): LinearLayout =
    vbox(gap, block).apply { setPadding(dp(16), dp(12), dp(16), 0); tag = PAGE_TAG }

/** Blueprint panel: grid backdrop with the car drawing centred. */
fun Ui.blueprint(car: CarView, heightDp: Int, dark: Boolean): FrameLayout = FrameLayout(c).apply {
    background = GridDrawable(
        color(if (dark) R.color.hero_track else R.color.blueprint_grid), dp(if (dark) 12 else 16).toFloat(),
        dp(if (dark) 12 else 24).toFloat(), if (dark) alpha(color(R.color.hero_bg), 0f) else color(R.color.surface2))
    addView(car, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp))
}

/** The current car's VIN, or null when it hasn't been read (so maker-specific codes get no wrong make). */
fun currentVin(): String? = Session.vin.takeIf { it != Session.VIN_UNKNOWN && it != Session.VIN_NOT_REPORTED }

/** A code's description for the current car (Codes, Warning detail, report). Saved checks pass their own VIN. */
fun describeCode(code: String, vin: String? = currentVin()): String =
    DtcDescriptions.describe(code, vin).replaceFirstChar { it.uppercase() }

/** Plain-text report for WhatsApp / any app (the PDF version needs the owner's side). */
fun reportText(a: MainActivity): String {
    val df = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())
    val stored = CarStatus.stored; val pending = CarStatus.pending
    val lines = mutableListOf("Car health report", a.carName.ifEmpty { "My car" }, df.format(Date()))
    currentVin()?.let { lines += "Chassis number (VIN): $it" }
    lines += ""
    lines += when (CarStatus.overall()) {
        Level.GOOD -> "Status: no issues found"
        Level.ATTENTION -> "Status: needs attention (${CarStatus.plural(CarStatus.issueCount, "issue")})"
        Level.CRITICAL -> "Status: serious issue found"
        Level.UNKNOWN -> "Status: not checked"
    }
    if (stored.isNotEmpty() || pending.isNotEmpty()) {
        lines += ""; lines += "What we found:"
        stored.forEach { lines += "• $it (confirmed): ${describeCode(it)}" }
        pending.forEach { lines += "• $it (seen once): ${describeCode(it)}" }
        Session.permanent.forEach { lines += "• $it (permanent): ${describeCode(it)}" }
    }
    lines += ""; lines += "Readings at the time:"
    CarStatus.batteryVolts()?.let { lines += "• Battery: %.1f V".format(it) }
    CarStatus.coolant()?.let { lines += "• Engine temperature: ${Units.temperature(it).text}" }
    Session.readiness?.second?.let { m ->
        val tested = m.filter { it.state != Readiness.State.NOT_SUPPORTED }
        lines += "• Emissions self-checks: ${tested.count { it.state == Readiness.State.COMPLETE }} of ${tested.size} done"
    }
    lines += ""
    lines += "This shows what the car's computer reported during the check. It isn't a full inspection, " +
        "and a mechanic should confirm the cause of any issue."
    return lines.joinToString("\n")
}

/** The "Clear this warning?" confirmation. Keeps the required safety points (see CLAUDE.md). */
fun MainActivity.confirmClear() = sheet { dismiss ->
    vbox(16) {
        add(iconTile(R.drawable.ic_eraser, R.color.red_text, color(R.color.red_bg), 48, 22, 24f))
        add(title("Clear this warning?", 24f))
        add(body("This switches the check-engine light off. It doesn't fix the problem. If the problem is still there, the warning will come back.", R.color.text_secondary))
        add(vbox(12) {
            background = shape(color(R.color.surface2), 18f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            add(hbox(12, center = false) {
                add(icon(R.drawable.ic_camera, R.color.red_text, 18))
                add(text("It erases the snapshot of what your car was doing when the problem started (freeze frame). Your mechanic may want to see it first.", 14f, spacing = Ui.PARAGRAPH), weight = 1f)
            })
            add(hbox(12, center = false) {
                add(icon(R.drawable.ic_cloud, R.color.red_text, 18))
                add(text("It resets your car's emissions self-checks. Your car may fail an emissions test until it has been driven enough to finish them again.", 14f, spacing = Ui.PARAGRAPH), weight = 1f)
            })
            add(hbox(12, center = false) {
                add(icon(R.drawable.ic_info, R.color.text, 18))
                add(text("Key ON, engine OFF. Only clear warnings with the key turned on and the engine not running.", 14f, weight = Ui.Weight.MEDIUM, spacing = Ui.PARAGRAPH), weight = 1f)
            })
        })
        add(hbox(12) {
            add(button("Keep it", Ui.Btn.QUIET) { dismiss() }, weight = 1f)
            add(button("Clear warning", Ui.Btn.DANGER) { dismiss(); ctl.clearCodes() }, weight = 1f)
        })
    }
}

/**
 * Driving alerts in force right now (overheating, battery, check-engine light, new codes), newest
 * first, or null when there are none. Shown on Home and Live; they also arrive as phone notifications.
 */
fun Ui.alertBanners(a: MainActivity): View? {
    val alerts = Session.alerts
    if (alerts.isEmpty()) return null
    return vbox(8) {
        alerts.forEach { add(alertBanner(a, it)) }
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
}

private fun Ui.alertBanner(a: MainActivity, alert: Alert): View {
    val (fg, bg) = if (alert.critical) R.color.red_text to R.color.red_bg else R.color.amber_text to R.color.amber_bg
    val aboutCodes = alert.kind == AlertKind.NEW_CODE || alert.kind == AlertKind.CHECK_ENGINE
    return hbox(12, center = false) {
        setPadding(dp(14), dp(12), dp(2), dp(12))
        add(icon(if (alert.critical) R.drawable.ic_octagon else R.drawable.ic_warning, fg, 20))
        add(vbox(3) {
            add(text(alert.title, 15f, fg, Ui.Weight.MEDIUM))
            add(text(alert.message, 13.5f, R.color.text, spacing = Ui.PARAGRAPH))
            if (aboutCodes) add(text("See what it means", 13.5f, fg, Ui.Weight.MEDIUM).apply { setPadding(0, dp(4), 0, 0) })
        }, weight = 1f)
        add(FrameLayout(c).apply {
            addView(icon(R.drawable.ic_close, fg, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            background = pressable(shape(0, 22f))
            contentDescription = "Dismiss: ${alert.title}"
            isClickable = true; setOnClickListener { a.ctl.dismissAlert(alert.kind) }
        }, width = 44, height = 44)
        background = if (aboutCodes) pressable(shape(color(bg), 18f)) else shape(color(bg), 18f)
        if (aboutCodes) { isClickable = true; setOnClickListener { a.push(CodesScreen(a)) } }
    }
}

// Home -------------------------------------------------------------------------------------------

class HomeScreen(a: MainActivity) : Screen(a) {
    override val navTab = 0
    private var coolantViews: Triple<TextView, TickBar, TextView>? = null
    private var batteryViews: Triple<TextView, TickBar, TextView>? = null

    override fun build(): View = with(ui) {
        val level = CarStatus.overall()
        val count = CarStatus.issueCount
        val connected = a.ctl.state == State.CONNECTED
        page {
            // greeting
            // greeting: one bold line, then the car name with the connection status inline
            add(vbox(4) {
                setPadding(dp(4), 0, dp(4), 0)
                add(text(greeting(), 22f, weight = Ui.Weight.MEDIUM).apply { letterSpacing = -0.02f })
                add(hbox(8) {
                    add(text(a.carName.ifEmpty { "Your car" }, 13.5f, R.color.muted, maxLines = 1).apply {
                        isClickable = true; contentDescription = "Your car. Tap to name it."
                        setOnClickListener { a.openTab(3) }
                    })
                    add(connectionStatus())
                })
                setOnLongClickListener { a.openDevMenu(); true }
            })
            alertBanners(a)?.let { add(it) } // driving alerts first: they can need action now
            autoConnectNotice()?.let { add(it) }

            // hero
            add(card(dark = true, gap = 18) {
                add(hbox {
                    add(heroChip(levelLabel(level), color(CarStatus.hero(level))))
                    add(View(c), weight = 1f)
                    if (CarStatus.scanned) add(hbox(4) {
                        add(text("Share report", 13f, R.color.hero_muted))
                        add(icon(R.drawable.ic_chevron, R.color.hero_muted, 14))
                        minimumHeight = dp(32); isClickable = true
                        setOnClickListener { a.share(reportText(a), "Share report") }
                    })
                })
                add(hbox(16) {
                    add(vbox {
                        add(text(bigNumber(level, count), 88f, R.color.hero_text, Ui.Weight.MEDIUM, spacing = 1f).apply {
                            letterSpacing = -0.05f
                            if (intro) Motion.countUp(this)
                        })
                        add(space(10))
                        add(text(caption(level, count), 20f, R.color.hero_text, Ui.Weight.MEDIUM))
                        add(space(8))
                        add(text(bodyText(level, connected), 14f, R.color.hero_muted, spacing = Ui.PARAGRAPH))
                    }, weight = 1f)
                    val car = CarView(c, top = true, tint = color(R.color.hero_text), wDp = 96, hDp = 202).apply {
                        alpha = 0.95f
                        if (CarStatus.engineIssue()) addDot(0.5f, 0.19f, color(CarStatus.hero(level)))
                        if (CarStatus.exhaustIssue()) addDot(0.5f, 0.87f, color(R.color.hero_amber))
                        contentDescription = "Drawing of your car from above" +
                            (if (CarStatus.engineIssue()) ", issue at the engine" else "") +
                            (if (CarStatus.exhaustIssue()) ", issue at the exhaust" else "")
                    }
                    add(blueprint(car, 202, dark = true), width = 96)
                })
                val areas = CarStatus.areas()
                add(vbox(8) {
                    add(hbox(4) { areas.forEachIndexed { i, a -> add(View(c).apply {
                        background = shape(if (a.level == Level.UNKNOWN) color(R.color.hero_track) else color(CarStatus.hero(a.level)), 3f)
                        if (intro) Motion.growIn(this, delay = 200L + i * 60L)
                    }, weight = 1f, height = 6) } })
                    add(text(areasLine(areas), 13f, R.color.hero_muted))
                })
                add(button(if (a.scanning) "Checking…" else "Check my car", Ui.Btn.ON_DARK, R.drawable.ic_pulse, height = 54) {
                    if (!a.scanning) a.checkCar()
                })
            })

            // key readings
            add(hbox(12, center = false) {
                add(readingTile("Battery", R.drawable.ic_battery, CarStatus.batteryVolts(), { Units.of(it, "V", 1) }, 11.0, 15.5,
                    CarStatus.batteryLevel(), CarStatus.batteryNote()) { a.push(BatteryScreen(a)) }
                    .also { batteryViews = it.second }.first, weight = 1f)
                add(readingTile("Engine temp", R.drawable.ic_thermo, CarStatus.coolant(), { Units.temperature(it) }, 40.0, 120.0,
                    CarStatus.coolantLevel(), CarStatus.coolantNote()) { a.push(LiveScreen(a)) }
                    .also { coolantViews = it.second }.first, weight = 1f)
            })

            add(listCard(listOf(row(
                if (connected) "See every reading live" else "Connect your adapter",
                leading = icon(if (connected) R.drawable.ic_gauge else R.drawable.ic_bluetooth, R.color.muted, 18),
                titleWeight = Ui.Weight.REGULAR,
            ) { if (connected) a.push(LiveScreen(a)) else a.push(ConnectScreen(a)) })))
        }
    }

    private fun Ui.readingTile(
        label: String, iconRes: Int, value: Double?, show: (Double?) -> Units.Reading, lo: Double, hi: Double,
        level: Level, note: String, onClick: () -> Unit,
    ): Pair<View, Triple<TextView, TickBar, TextView>> {
        val reading = show(value)
        val unit = reading.unit
        val valueTv = text(reading.number, 32f, weight = Ui.Weight.MEDIUM).apply { letterSpacing = -0.03f }
        val bar = TickBar(c).apply { set(value?.let { ((it - lo) / (hi - lo)).toFloat() } ?: 0f, color(CarStatus.fill(level))) }
        val noteTv = text(note, 13f, CarStatus.textColor(level), Ui.Weight.MEDIUM)
        val tile = card(gap = 10) {
            add(hbox { add(text(label, 13f, R.color.muted), weight = 1f); add(icon(iconRes, R.color.muted, 16)) })
            add(hbox(4, center = false) { gravity = Gravity.BOTTOM; add(valueTv); add(text(unit, 15f, R.color.muted, Ui.Weight.MEDIUM).apply { setPadding(0, 0, 0, dp(3)) }) })
            add(bar)
            add(noteTv)
            background = pressable(shape(color(R.color.surface), 24f))
            isClickable = true; setOnClickListener { onClick() }
            contentDescription = "$label ${valueTv.text} $unit, $note"
            Motion.pressable(this)
        }
        if (intro) bar.fillIn(delay = 260)
        return tile to Triple(valueTv, bar, noteTv)
    }


    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) {
        // health areas depend on live readings (temperature, fuel mix): redraw now and then
        if (redrawNowAndThen()) return
        val views = when (pid.pid) { 0x05 -> coolantViews; else -> null } ?: return
        val v = value ?: return
        val level = CarStatus.coolantLevel(v)
        views.first.text = Units.temperature(v).number
        views.second.set(((v - 40) / 80).toFloat(), ui.color(CarStatus.fill(level)))
        views.third.text = CarStatus.coolantNote(v)
        views.third.setTextColor(ui.color(CarStatus.textColor(level)))
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.MIL, Ev.CODES, Ev.SCAN, Ev.CLEARED, Ev.VEHICLE, Ev.BRIDGE, Ev.LIVE_PIDS, Ev.ALERTS)

    /**
     * The app connects to the last adapter by itself when it opens. Away from the car that can take
     * 20–40 s, so offer Cancel; and if it fails, say so, since nothing else would.
     */
    private fun Ui.autoConnectNotice(): View? = when {
        a.ctl.state == State.CONNECTING && !Session.isDemo -> hbox(10) {
            background = shape(color(R.color.blue_bg), 14f)
            setPadding(dp(14), dp(4), dp(6), dp(4))
            add(text("Connecting to ${a.ctl.lastAdapterName() ?: "your adapter"}…", 13.5f, R.color.blue_text, spacing = Ui.PARAGRAPH), weight = 1f)
            add(link("Cancel", R.color.blue_text) { a.ctl.disconnect() }.apply { setPadding(dp(8), 0, dp(8), 0) })
        }
        a.autoConnectFailed && a.ctl.state == State.OFFLINE -> hbox(10) {
            background = shape(color(R.color.amber_bg), 14f)
            setPadding(dp(14), dp(4), dp(6), dp(4))
            add(text("Couldn't reach ${a.ctl.lastAdapterName() ?: "your adapter"}. Is it plugged in, with the key ON?", 13.5f, R.color.amber_text, spacing = Ui.PARAGRAPH), weight = 1f)
            add(link("Try again", R.color.amber_text) { a.push(ConnectScreen(a)) }.apply { setPadding(dp(8), 0, dp(8), 0) })
        }
        else -> null
    }

    /** Coloured dot plus a word or two: the adapter's state, shown next to the car name. */
    private fun Ui.connectionStatus(): View {
        val (label, dotRes, textRes) = when {
            a.ctl.state == State.CONNECTING -> Triple("Connecting…", R.color.amber, R.color.amber_text)
            a.ctl.state == State.OFFLINE -> Triple("Not connected", R.color.muted, R.color.muted)
            Session.bridgeBusy -> Triple("Laptop in use", R.color.blue, R.color.blue_text)
            Session.isDemo -> Triple("Demo car", R.color.blue, R.color.blue_text)
            else -> Triple("Connected", R.color.green, R.color.green_text)
        }
        return hbox(5) {
            add(dot(color(dotRes), 7))
            add(text(label, 13.5f, textRes, Ui.Weight.MEDIUM, maxLines = 1))
            contentDescription = "Adapter: $label"
        }
    }

    private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }

    private fun levelLabel(l: Level) = when (l) { Level.GOOD -> "Good"; Level.ATTENTION -> "Needs attention"; Level.CRITICAL -> "Critical"; Level.UNKNOWN -> "Not checked" }

    private fun bigNumber(l: Level, n: Int) = when (l) { Level.UNKNOWN -> "–"; Level.CRITICAL -> maxOf(n, 1).toString(); else -> n.toString() }

    private fun caption(l: Level, n: Int) = when {
        l == Level.ATTENTION && CarStatus.lightOnUnread -> if (n == 1) "warning to read" else "warnings to read"
        else -> captionFor(l, n)
    }

    private fun captionFor(l: Level, n: Int) = when (l) {
        Level.GOOD -> "issues found"
        Level.ATTENTION -> if (n == 1) "issue to look into" else "issues to look into"
        Level.CRITICAL -> if (n <= 1) "serious issue" else "issues, one serious"
        Level.UNKNOWN -> "no check yet"
    }

    private fun bodyText(l: Level, connected: Boolean) = when (l) {
        Level.GOOD -> "Nothing worrying showed up. This covers what your car's computer watches, not brakes or tyres."
        Level.ATTENTION -> if (CarStatus.lightOnUnread) "Your check-engine light is on. Tap Check my car to see what it means."
            else "Nothing urgent. Get a mechanic to look in the next few weeks."
        Level.CRITICAL -> if (CarStatus.coolantLevel() == Level.CRITICAL) "Your engine is running hot. Stop when it's safe and let it cool."
            else "Your engine isn't running smoothly. See a mechanic today."
        Level.UNKNOWN -> if (connected) "Tap Check my car to read your car's computer." else "Plug in your adapter and run your first check."
    }

    private fun areasLine(areas: List<CarStatus.Area>): String {
        val known = areas.filter { it.level != Level.UNKNOWN }
        val bad = known.count { it.level != Level.GOOD }
        return when {
            known.isEmpty() -> "5 areas waiting for a check"
            bad == 0 -> "${known.size} of 5 areas look normal"
            else -> "$bad of 5 areas need a look"
        }
    }
}

// Health -----------------------------------------------------------------------------------------

class HealthScreen(a: MainActivity) : Screen(a) {
    override val navTab = 1

    override fun build(): View = with(ui) {
        val connected = a.ctl.state == State.CONNECTED
        page {
            add(hbox {
                add(vbox(4) {
                    add(title("Health", 32f))
                    add(text(if (connected) (if (CarStatus.scanned) "From your latest check" else "Live from your car") else "Connect your adapter to check", 13.5f, R.color.muted))
                }, weight = 1f)
                add(pill("Live view", R.drawable.ic_pulse) { a.push(LiveScreen(a)) })
            })

            // blueprint with labels
            val panel = FrameLayout(c).apply {
                val car = CarView(c, top = true, tint = color(R.color.text), wDp = 140, hDp = 294).apply {
                    if (CarStatus.engineIssue()) addDot(0.5f, 0.19f, color(R.color.amber), 24)
                    if (CarStatus.exhaustIssue()) addDot(0.5f, 0.87f, color(R.color.amber), 24)
                    alpha = 0.9f
                    contentDescription = "Drawing of your car from above with issue areas marked"
                }
                addView(blueprint(car, 314, dark = false))
                addView(text("TOP VIEW", 11f, R.color.muted, Ui.Weight.MEDIUM).apply { letterSpacing = 0.08f },
                    FrameLayout.LayoutParams(-2, -2).apply { leftMargin = dp(14); topMargin = dp(12) })
                if (CarStatus.engineIssue()) addView(calloutLabel("Engine", CarStatus.plural(CarStatus.issueCount, "issue")) { a.push(CodesScreen(a)) },
                    FrameLayout.LayoutParams(-2, -2, Gravity.END).apply { rightMargin = dp(12); topMargin = dp(40) })
                if (CarStatus.exhaustIssue()) addView(calloutLabel("Exhaust", "Needs a check") { a.push(CodesScreen(a)) },
                    FrameLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12); topMargin = dp(240) })
            }
            add(panel)

            add(listCard(CarStatus.areas().map { area ->
                row(area.name, trailing = area.detail, trailingColorRes = CarStatus.textColor(area.level),
                    leading = iconTile(CarStatus.icon(area.level), CarStatus.textColor(area.level), color(CarStatus.soft(area.level)), 28, 15, 9f)) {
                    a.push(when (area.target) {
                        CarStatus.Target.CODES -> CodesScreen(a)
                        CarStatus.Target.BATTERY -> BatteryScreen(a)
                        CarStatus.Target.LIVE -> LiveScreen(a)
                        CarStatus.Target.READINESS -> ReadinessScreen(a)
                    })
                }
            }))
            if (!connected) add(button("Connect adapter", iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) })
        }
    }

    private fun Ui.calloutLabel(t: String, sub: String, onClick: () -> Unit): View = vbox(1) {
        background = pressable(shape(color(R.color.surface), 14f))
        lift()
        setPadding(dp(12), dp(8), dp(12), dp(8))
        add(text(t, 13.5f, weight = Ui.Weight.MEDIUM))
        add(text(sub, 12f, R.color.amber_text, Ui.Weight.MEDIUM))
        isClickable = true; setOnClickListener { onClick() }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.MIL, Ev.CODES, Ev.CLEARED, Ev.VEHICLE, Ev.LIVE_PIDS)

    // battery, temperature and fuel mix rows come from live readings
    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) { redrawNowAndThen() }
}

// Live view --------------------------------------------------------------------------------------

class LiveScreen(a: MainActivity) : Screen(a) {
    private class TileViews(val value: TextView, val bar: BarView, val extra: TextView)
    private val tiles = mutableMapOf<Int, TileViews>()
    private var rpmDial: DialView? = null
    private var speedDial: DialView? = null
    private var spark: SparkView? = null
    private var graphValue: TextView? = null
    private var selected = 0x05

    override fun build(): View = with(ui) {
        tiles.clear()
        val connected = a.ctl.state == State.CONNECTED
        val running = a.ctl.isLive
        val pids = Session.activePids
        if (pids.none { it.pid == selected }) selected = pids.firstOrNull { it.pid != Pids.RPM && it.pid != Pids.SPEED }?.pid ?: 0x05
        vbox(12) {
            add(header("Live view", { a.back() }, if (connected) hbox(7) {
                gravity = Gravity.CENTER
                minimumHeight = dp(40)
                setPadding(dp(14), 0, dp(14), 0)
                background = pressable(shape(color(R.color.surface), 20f)); lift()
                add(dot(color(if (running) R.color.green else R.color.muted)))
                add(text(if (running) "Live" else if (Session.bridgeBusy) "Paused" else "Resume", 13.5f, weight = Ui.Weight.MEDIUM))
                isClickable = true; contentDescription = if (running) "Pause live readings" else "Resume live readings"
                setOnClickListener { if (!Session.bridgeBusy) a.ctl.toggleLive() }
            } else null))
            add(page {
                if (!connected) {
                    add(notice("Connect your adapter to see live readings.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
                    add(button("Connect adapter", iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) })
                    return@page
                }
                alertBanners(a)?.let { add(it) }
                if (Session.bridgeBusy) add(notice("A laptop is using the adapter. Live readings are paused until it disconnects.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_laptop))

                // dials
                add(card(dark = true, pad = 12) {
                    add(hbox(4, center = false) {
                        rpmDial = DialView(c).apply { maxValue = 8000f; redFrom = 6500f; unit = "rpm"; maxLabel = "8k"; value = History.latest(Pids.RPM)?.toFloat() }
                        val top = speedTop()
                        speedDial = DialView(c).apply { maxValue = top.toFloat(); unit = Units.speed(null).unit; maxLabel = Units.number(top); value = shownSpeed(History.latest(Pids.SPEED)) }
                        listOf(rpmDial!! to "Engine speed", speedDial!! to "Speed").forEach { (dial, label) ->
                            add(vbox(4) {
                                gravity = Gravity.CENTER_HORIZONTAL
                                add(dial, width = -2)
                                add(text(label, 13f, R.color.hero_text, Ui.Weight.MEDIUM, center = true))
                            }, weight = 1f)
                        }
                    })
                })

                // graph
                val sel = pids.firstOrNull { it.pid == selected }
                if (sel != null) add(card {
                    graphValue = text(fmt(sel, History.latest(sel.pid)), 26f, weight = Ui.Weight.MEDIUM)
                    add(vbox(2) {
                        add(label("${sel.label} · last 15 min"))
                        add(graphValue!!)
                    })
                    spark = SparkView(c)
                    add(spark!!)
                    updateSpark(sel)
                    add(hbox { add(text("15 min ago", 12f, R.color.muted), weight = 1f); add(text("Now", 12f, R.color.muted)) })
                    val choices = pids.filter { it.pid in listOf(0x05, 0x42, Pids.SPEED, Pids.RPM, 0x06, 0x04, 0x11) }.take(5)
                    add(android.widget.HorizontalScrollView(c).apply {
                        isHorizontalScrollBarEnabled = false
                        clipToPadding = false
                    }.also { it.addView(hbox(6) {
                        choices.forEach { p ->
                            val on = p.pid == selected
                            add(text(shortLabel(p), 13f, if (on) R.color.on_ink else R.color.text_secondary, Ui.Weight.MEDIUM).apply {
                                background = shape(color(if (on) R.color.ink else R.color.surface2), 17f)
                                setPadding(dp(12), dp(8), dp(12), dp(8))
                                isClickable = true
                                setOnClickListener { selected = p.pid; a.rerender() }
                            })
                        }
                    }) })
                })

                // all readings
                val others = pids.filter { it.pid != Pids.RPM && it.pid != Pids.SPEED }
                add(hbox {
                    setPadding(dp(4), dp(6), dp(4), 0)
                    add(text("All readings", 15f, weight = Ui.Weight.MEDIUM), weight = 1f)
                    add(text("${pids.size} from your car", 13f, R.color.muted))
                })
                add(grid2(others.map { p -> liveTile(p) }))
            })
        }
    }

    private fun Ui.liveTile(p: Pid): View {
        val v = History.latest(p.pid)
        // number and unit in one line that shrinks to fit: "-2.008 inH2O" is wider than a tile on a small phone
        val value = text(tileText(p, v), 22f, weight = Ui.Weight.MEDIUM, maxLines = 1).apply {
            letterSpacing = -0.02f
            setAutoSizeTextTypeUniformWithConfiguration(12, 22, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        val bar = BarView(c).apply { color = tileColor(p, v); setFraction(frac(p, v)) }
        val extra = text("", 12f, R.color.muted).apply { visibility = View.GONE }
        tiles[p.pid] = TileViews(value, bar, extra)
        return vbox(8) {
            background = shape(color(R.color.surface), 20f); lift()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            add(text(p.label, 12.5f, R.color.muted, maxLines = 2))   // "Distance sinc…" and "Distance with…" looked the same
            add(value)
            add(extra)
            add(bar, height = 4)
        }
    }

    /** "82 °C" with the unit smaller and muted, as before when they were two views. */
    private fun tileText(p: Pid, v: Double?): CharSequence {
        val number = Units.live(p, v).number
        val unit = Units.liveUnit(p)
        if (unit.isEmpty()) return number
        return android.text.SpannableString("$number $unit").apply {
            setSpan(android.text.style.RelativeSizeSpan(13f / 22f), number.length, length, 0)
            setSpan(android.text.style.ForegroundColorSpan(ui.color(R.color.muted)), number.length, length, 0)
        }
    }

    private fun frac(p: Pid, v: Double?) = if (v == null) 0f else ((v - p.min) / (p.max - p.min)).toFloat()

    private fun fmt(p: Pid, v: Double?) = Units.live(p, v).text

    /** Top of the speed dial: 240 km/h, or the same in mph rounded up to a tidy 10 (150). */
    private fun speedTop(): Double = kotlin.math.ceil((Units.speed(240.0).value ?: 240.0) / 10) * 10

    private fun shownSpeed(kmh: Double?) = Units.speed(kmh).value?.toFloat()

    private fun shortLabel(p: Pid) = when (p.pid) { 0x05 -> "Engine temp"; 0x42 -> "Battery"; Pids.SPEED -> "Speed"; Pids.RPM -> "Engine speed"; 0x06 -> "Fuel mix"; 0x04 -> "Load"; 0x11 -> "Accelerator"; else -> p.label }

    /** Same meanings as before: red = overheat, amber = warning, blue = temperatures. */
    private fun tileColor(p: Pid, v: Double?): Int = ui.color(when {
        v == null -> R.color.muted
        p.pid == 0x05 && v >= 105 -> R.color.red
        p.pid == 0x5C && v >= 130 -> R.color.red
        (p.pid == 0x06 || p.pid == 0x07) && kotlin.math.abs(v) > 10 -> R.color.amber
        p.pid == 0x2F && v < 15 -> R.color.amber
        p.pid == 0x05 || p.pid == 0x0F || p.pid == 0x5C || p.pid == 0x46 -> R.color.blue
        else -> R.color.ink
    })

    private fun updateSpark(p: Pid) {
        val series = History.series(p.pid).map { it.value }
        val lo = minOf(p.min, series.minOrNull() ?: p.min)
        val hi = maxOf(minOf(p.max, (series.maxOrNull() ?: p.max) * 1.15), (series.maxOrNull() ?: 0.0) + 1)
        spark?.set(series, lo, hi, ui.color(if (p.pid == 0x05 || p.pid == 0x0F) R.color.blue else R.color.ink))
    }

    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) {
        when (pid.pid) {
            Pids.RPM -> rpmDial?.value = value?.toFloat()
            Pids.SPEED -> speedDial?.value = shownSpeed(value)
        }
        tiles[pid.pid]?.let { t ->
            t.value.text = tileText(pid, value)
            t.bar.color = tileColor(pid, value); t.bar.setFraction(frac(pid, value))
            t.extra.text = extra.orEmpty(); t.extra.visibility = if (extra.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        if (pid.pid == selected) { graphValue?.text = fmt(pid, value); updateSpark(pid) }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.LIVE_PIDS, Ev.LIVE_RUNNING, Ev.BRIDGE, Ev.ALERTS)
}

// Battery ----------------------------------------------------------------------------------------

class BatteryScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        val v = CarStatus.batteryVolts()
        val level = CarStatus.batteryLevel(v)
        val running = (CarStatus.rpm() ?: 0.0) > 400
        val band = if (running) 13.7..14.7 else 12.4..12.9
        vbox(12) {
            add(header("Battery and charging", { a.back() }))
            add(page(10) {
                add(chip(when (level) { Level.GOOD -> "Good"; Level.ATTENTION -> "Needs attention"; Level.CRITICAL -> "Low"; Level.UNKNOWN -> "Not checked" },
                    CarStatus.textColor(level), CarStatus.soft(level), CarStatus.icon(level)), width = -2)
                add(bigValue(v?.let { "%.1f".format(it) } ?: "—", "volts", 88f))
                add(text(if (v == null) "Connect and check your car to read the battery." else (if (running) "Engine running · " else "Engine off · ") + CarStatus.batteryNote(v).lowercase(), 15f, R.color.muted))
                add(card(gap = 10) {
                    add(TickBar(c, 32, 56).apply {
                        this.band = ((band.start - 11) / 4.5).toFloat()..((band.endInclusive - 11) / 4.5).toFloat()
                        bandOffColor = color(R.color.green_bg)
                        set(v?.let { ((it - 11) / 4.5).toFloat() } ?: 0f, color(CarStatus.fill(level)))
                    })
                    add(hbox {
                        add(text("11 V", 12f, R.color.muted), weight = 1f)
                        add(text("Healthy: %.1f–%.1f V".format(band.start, band.endInclusive), 12f, R.color.green_text, Ui.Weight.MEDIUM))
                        add(text("15.5 V", 12f, R.color.muted).apply { gravity = Gravity.END }, weight = 1f)
                    })
                })
                val series = History.series(0x42).map { it.value }
                if (series.size > 1) add(card {
                    add(label("Last 15 minutes"))
                    add(SparkView(c).apply { set(series, 11.0, 15.5, color(R.color.ink), band, color(R.color.green_bg)) })
                })
                add(vbox(6) {
                    setPadding(dp(4), dp(4), dp(4), 0)
                    add(text("What this means", 15f, weight = Ui.Weight.MEDIUM))
                    add(body(if (running) "When the engine is running, your car should keep the battery topped up at about 13.7 to 14.7 volts. If it's lower, the part that charges it may need a look."
                        else "With the engine off, a healthy battery sits at about 12.4 to 12.9 volts. Below 12 volts it may struggle to start the car.", R.color.text_secondary))
                })
            })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.VEHICLE)

    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) { redrawNowAndThen() }
}

// Emissions readiness ----------------------------------------------------------------------------

class ReadinessScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        val r = Session.readiness
        vbox(12) {
            add(header("Emissions test", { a.back() }))
            add(page {
                if (r == null) {
                    add(notice("Run a check to see whether your car's emissions self-checks have finished.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
                    add(button("Check my car", iconRes = R.drawable.ic_pulse) { a.checkCar() })
                    return@page
                }
                val tested = r.second.filter { it.state != Readiness.State.NOT_SUPPORTED }
                val done = tested.count { it.state == Readiness.State.COMPLETE }
                val ready = done == tested.size
                add(vbox(12) {
                    background = shape(color(if (ready) R.color.green_bg else R.color.amber_bg), 24f)
                    setPadding(dp(18), dp(18), dp(18), dp(18))
                    val fg = if (ready) R.color.green_text else R.color.amber_text
                    add(hbox {
                        add(icon(if (ready) R.drawable.ic_check else R.drawable.ic_clock, fg, 16))
                        add(text(if (ready) "  Ready" else "  Not ready yet", 13f, fg, Ui.Weight.MEDIUM), weight = 1f)
                        add(text("$done of ${tested.size} done", 13f, fg, Ui.Weight.MEDIUM))
                    })
                    add(hbox(4) { tested.forEach { m -> add(View(c).apply {
                        background = shape(color(if (m.state == Readiness.State.COMPLETE) R.color.green else R.color.amber), 3f)
                    }, weight = 1f, height = 6) } })
                    add(body(if (ready) "All of your car's emissions self-checks have finished, so it's ready for an emissions test."
                        else "Your car runs these self-checks by itself while you drive. An emissions test needs all of them finished. Drive normally for a few days, with a mix of town and open road, and check again."))
                })
                add(listCard(tested.map { m ->
                    val ok = m.state == Readiness.State.COMPLETE
                    row(m.name, trailing = if (ok) "Done" else "Still running", trailingColorRes = if (ok) R.color.green_text else R.color.amber_text,
                        leading = iconTile(if (ok) R.drawable.ic_check else R.drawable.ic_clock, if (ok) R.color.green_text else R.color.amber_text,
                            color(if (ok) R.color.green_bg else R.color.amber_bg), 24, 13, 12f),
                        chevron = false, titleWeight = if (ok) Ui.Weight.REGULAR else Ui.Weight.MEDIUM)
                }))
                val unsupported = r.second.filter { it.state == Readiness.State.NOT_SUPPORTED }
                add(note((if (unsupported.isEmpty()) "" else "Not on this car: " + unsupported.joinToString { it.name.lowercase() } + ". ") +
                    "Clearing a warning resets all of these self-checks.").apply { setPadding(dp(8), 0, dp(8), 0) })
            })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.VEHICLE, Ev.CLEARED)
}

// Codes (Engine area, and "All warning codes" for mechanics) -------------------------------------

class CodesScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        val connected = a.ctl.state == State.CONNECTED
        val list = Session.dtcList.ifEmpty {
            CarStatus.stored.map { Dtc(it, Dtc.Kind.STORED, "") } + CarStatus.pending.map { Dtc(it, Dtc.Kind.PENDING, "") } +
                Session.permanent.map { Dtc(it, Dtc.Kind.PERMANENT, "") }
        }
        vbox(12) {
            add(header("Warning codes", { a.back() }))
            add(page {
                when {
                    !CarStatus.scanned -> {
                        add(notice(if (connected) "Not checked yet. Run a check to read your car's warning codes." else "Connect your adapter, then run a check.",
                            R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
                    }
                    list.isEmpty() -> add(vbox(10) {
                        gravity = Gravity.CENTER_HORIZONTAL
                        background = shape(color(R.color.surface), 24f); lift()
                        setPadding(dp(20), dp(28), dp(20), dp(28))
                        add(iconTile(R.drawable.ic_check, R.color.green_text, color(R.color.green_bg), 52, 24, 26f), width = 52, height = 52)
                        add(text("No warning codes", 17f, weight = Ui.Weight.MEDIUM, center = true))
                        add(note("Your car's computer has no stored, pending or permanent codes.").apply { gravity = Gravity.CENTER })
                    })
                    else -> listOf(
                        Triple(Dtc.Kind.STORED, "Confirmed", "Your car has seen these more than once."),
                        Triple(Dtc.Kind.PENDING, "Seen once", "Not confirmed yet. It may go away by itself."),
                        Triple(Dtc.Kind.PERMANENT, "Permanent", "Can't be cleared with a scanner. Goes away once your car confirms it's fixed."),
                    ).forEach { (kind, t, n) ->
                        val codes = list.filter { it.kind == kind }
                        if (codes.isEmpty()) return@forEach
                        val (fg, bg) = kindColors(kind)
                        add(card(pad = 16, gap = 6) {
                            add(text(t, 14f, fg, Ui.Weight.MEDIUM))
                            add(note(n))
                            codes.forEach { d ->
                                add(row(describeCode(d.code), d.module.ifEmpty { null },
                                    leading = text(d.code, 12.5f, fg, Ui.Weight.MEDIUM).apply {
                                        background = shape(color(bg), 8f); setPadding(dp(8), dp(4), dp(8), dp(4)); letterSpacing = 0.03f
                                    }) { a.push(FaultScreen(a, d.code, d.kind)) })
                            }
                        })
                    }
                }
                if (Session.modules.isNotEmpty()) add(card(pad = 16, gap = 0) {
                    add(text("Computers in your car that answered", 14f, weight = Ui.Weight.MEDIUM).apply { setPadding(0, 0, 0, dp(6)) })
                    Session.modules.forEach { m -> add(kv("${m.name} · ${m.address}", if (m.pidCount > 0) "${m.pidCount} readings" else "")) }
                })
                if (connected) add(hbox(12) {
                    add(button(if (a.scanning) "Checking…" else "Check again", iconRes = R.drawable.ic_refresh) { if (!a.scanning) a.checkCar() }, weight = 1f)
                    if (list.any { it.kind != Dtc.Kind.PERMANENT }) add(button("Clear warnings", Ui.Btn.DANGER_TEXT) { a.confirmClear() }, weight = 1f)
                })
                else add(button("Connect adapter", iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) })
            })
        }
    }

    // VEHICLE: the VIN arrives a moment after connecting, and gives maker-specific codes their meaning
    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.CODES, Ev.SCAN, Ev.CLEARED, Ev.MODULES, Ev.VEHICLE)
}

fun kindColors(k: Dtc.Kind) = when (k) {
    Dtc.Kind.STORED -> R.color.red_text to R.color.red_bg
    Dtc.Kind.PENDING -> R.color.amber_text to R.color.amber_bg
    Dtc.Kind.PERMANENT -> R.color.blue_text to R.color.blue_bg
}

// Warning detail ---------------------------------------------------------------------------------

class FaultScreen(a: MainActivity, private val code: String, private val kind: Dtc.Kind) : Screen(a) {
    override fun build(): View = with(ui) {
        val serious = code.startsWith("P030") || code.startsWith("P031")
        val (chipText, chipColor) = when {
            serious -> "Serious" to R.color.hero_red
            kind == Dtc.Kind.STORED -> "Needs attention" to R.color.hero_amber
            kind == Dtc.Kind.PENDING -> "Seen once" to R.color.hero_amber
            else -> "Permanent" to R.color.hero_muted
        }
        val urgency = when { serious -> 2; kind == Dtc.Kind.STORED -> 1; else -> 0 }
        val freeze = Session.freeze?.takeIf { (it.first == code || (it.first == null && kind == Dtc.Kind.STORED)) && it.second.isNotEmpty() }
        vbox(12) {
            add(header("Warning detail", { a.back() }))
            add(page {
                add(card(dark = true, gap = 16) {
                    add(hbox {
                        add(heroChip(chipText, color(chipColor)))
                        add(View(c), weight = 1f)
                        add(text(code, 13f, R.color.hero_text, Ui.Weight.MEDIUM).apply {
                            background = shape(color(R.color.hero_soft), 999f); setPadding(dp(10), dp(6), dp(10), dp(6)); letterSpacing = 0.04f
                        })
                    })
                    add(vbox(8) {
                        // a fallback ("… this code isn't in the app's list") is long and less certain: show it smaller
                        val info = DtcDescriptions.info(code, currentVin())
                        add(text(info.description.replaceFirstChar { it.uppercase() }, if (info.known) 26f else 20f,
                            if (info.known) R.color.hero_text else R.color.hero_muted, Ui.Weight.MEDIUM, spacing = Ui.PARAGRAPH))
                        add(text(when (kind) { Dtc.Kind.STORED -> "Confirmed by your car"; Dtc.Kind.PENDING -> "Seen once, not confirmed yet"; else -> "Stays until your car confirms the fix" } +
                            " · show the code to your mechanic", 13f, R.color.hero_muted))
                    })
                    add(vbox(8) {
                        add(View(c).apply { setBackgroundColor(color(R.color.hero_soft)) }, height = 1)
                        add(hbox(4) { (0..2).forEach { i -> add(View(c).apply {
                            background = shape(color(if (i == urgency) (if (urgency == 2) R.color.hero_red else R.color.hero_amber) else R.color.hero_track), 3f)
                        }, weight = 1f, height = 6) } })
                        add(hbox {
                            listOf("Can wait", "Check soon", "See a mechanic now").forEachIndexed { i, s ->
                                add(text(s, 12.5f, if (i == urgency) (if (urgency == 2) R.color.hero_red else R.color.hero_amber) else R.color.hero_muted,
                                    if (i == urgency) Ui.Weight.MEDIUM else Ui.Weight.REGULAR).apply {
                                    gravity = when (i) { 0 -> Gravity.START; 1 -> Gravity.CENTER; else -> Gravity.END }
                                }, weight = 1f)
                            }
                        })
                    })
                })

                add(card {
                    add(label("What it means"))
                    add(body("Your car's computer reported: ${DtcDescriptions.describe(code, currentVin())}."))
                    add(note("A mechanic will recognise this code. Share the report so they see exactly what your car reported."))
                })

                if (freeze != null) add(card {
                    add(hbox { add(label("What your car was doing at the time"), weight = 1f); add(icon(R.drawable.ic_camera, R.color.muted, 16)) })
                    add(grid2(freeze.second.take(8).map { (k, v) -> vbox(2) {
                        background = shape(color(R.color.surface2), 14f)
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        add(text(k, 12f, R.color.muted, maxLines = 1))
                        add(text(v, 16f, weight = Ui.Weight.MEDIUM, maxLines = 1))
                    } }, gap = 8))
                    add(note("Your car saved this snapshot the moment it noticed the issue. It helps a mechanic see the conditions it happened in."))
                })

                add(vbox(12) {
                    background = shape(color(R.color.amber_bg), 24f)
                    setPadding(dp(18), dp(18), dp(18), dp(18))
                    add(text("What to do", 13f, R.color.amber_text, Ui.Weight.MEDIUM))
                    add(body(when (kind) {
                        Dtc.Kind.STORED -> "Ask a mechanic to check this before replacing any parts. Show them the code" +
                            (if (freeze != null) " and the snapshot above." else ".")
                        Dtc.Kind.PENDING -> "Your car has seen this once. If it comes back, it will be confirmed. Keep an eye on how the car feels."
                        Dtc.Kind.PERMANENT -> "This goes away by itself once your car has re-checked and confirmed the fix. It can't be cleared with a scanner."
                    }))
                })

                add(button("Share report", iconRes = R.drawable.ic_share) { a.share(reportText(a), "Share report") })
                if (kind != Dtc.Kind.PERMANENT && a.ctl.state == State.CONNECTED)
                    add(button("Clear this warning", Ui.Btn.DANGER_TEXT, R.drawable.ic_eraser) { a.confirmClear() })
            })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.FREEZE, Ev.STATE, Ev.VEHICLE)
}
