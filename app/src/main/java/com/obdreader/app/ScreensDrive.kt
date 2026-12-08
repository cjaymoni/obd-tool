package com.obdreader.app

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import com.obdreader.app.CarStatus.Level
import com.obdreader.app.ObdController.State

private const val COOLANT = 0x05
private const val FUEL = 0x2F
private const val BATTERY = 0x42
private const val AMBIENT = 0x46
private const val OIL = 0x5C

/** Fuel type codes (PID 51) for diesel: diesel, hybrid diesel, bi-fuel diesel. */
private val DIESEL_FUELS = setOf(4, 19, 23)

/**
 * A diesel revs lower, so its rev dial is shorter: the car says so in its readiness reply (compression ignition)
 * or its fuel type. Unknown counts as petrol.
 */
private fun isDiesel() = Session.readiness?.first == true || Session.fuelType in DIESEL_FUELS

/** A live value's state, for its dot and bar. Colours keep their fixed meanings (see CLAUDE.md). */
private fun readingLevel(pid: Int, v: Double?): Level = when {
    v == null -> Level.UNKNOWN
    pid == COOLANT -> CarStatus.coolantLevel(v).let { if (it == Level.UNKNOWN) Level.GOOD else it }
    pid == OIL && v >= 130 -> Level.CRITICAL
    (pid == 0x06 || pid == 0x07) && kotlin.math.abs(v) > 10 -> Level.ATTENTION
    pid == FUEL && v < 15 -> Level.ATTENTION
    pid == BATTERY -> CarStatus.batteryLevel(v)
    else -> Level.GOOD
}

// Live view --------------------------------------------------------------------------------------

class LiveScreen(a: MainActivity) : Screen(a) {
    private class TileViews(val value: TextView, val dot: View, val ticks: TickBar, val extra: TextView)
    private val tiles = mutableMapOf<Int, TileViews>()
    private var speedNum: TextView? = null
    private var rpmNum: TextView? = null
    private var graph: LiveGraphView? = null
    private var graphValue: TextView? = null
    private var selected: Int? = null

    /** What the graph can switch between, when the car reports it. */
    private val choices = listOf(Pids.SPEED to "Speed", Pids.RPM to "RPM", COOLANT to "Temp", BATTERY to "Battery")

    override fun build(): View = with(ui) {
        tiles.clear()
        val connected = a.ctl.state == State.CONNECTED
        val pids = Session.activePids
        val offered = choices.filter { (pid, _) -> pids.any { it.pid == pid } }
        if (pids.none { it.pid == selected }) selected = offered.firstOrNull()?.first ?: pids.firstOrNull()?.pid
        vbox(12) {
            add(liveHeader(connected))
            add(page {
                if (!connected) {
                    add(notice("Connect your adapter to see live readings.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
                    add(button("Connect adapter", iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) })
                    return@page
                }
                alertBanners(a)?.let { add(it) }
                if (Session.bridgeBusy) add(notice("A laptop is using the adapter. Readings come back when it's done.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_laptop))

                // speed and engine speed, side by side
                add(hbox(12, center = false) {
                    speedNum = bigNumber(R.color.hero_text)
                    rpmNum = bigNumber(R.color.text)
                    add(bigCard("Speed", speedNum!!, Units.speed(null).unit, dark = true), weight = 1f)
                    add(bigCard("Engine speed", rpmNum!!, "rpm", dark = false), weight = 1f)
                })
                showSpeed(History.latest(Pids.SPEED)); showRpm(History.latest(Pids.RPM))

                pids.firstOrNull { it.pid == selected }?.let { add(graphCard(it, offered)) }

                val others = pids.filter { it.pid != Pids.RPM && it.pid != Pids.SPEED }
                add(hbox(6) {
                    setPadding(dp(8), dp(20), dp(8), 0)
                    add(text("Everything your car reports", 15f, weight = Ui.Weight.MEDIUM))
                    add(text("${pids.size}", 15f, R.color.muted))
                })
                add(grid2(others.map { liveTile(it) }, gap = 12))
            })
        }
    }

    /** Back, the Live / Paused switch in the middle, and the way into the dashboard. */
    private fun Ui.liveHeader(connected: Boolean): View = hbox {
        setPadding(dp(24), dp(16), dp(24), 0)
        add(roundButton(R.drawable.ic_back, "Back") { a.back() })
        val running = a.ctl.isLive
        add(FrameLayout(c).apply {
            if (connected) addView(hbox(8) {
                gravity = Gravity.CENTER
                minimumHeight = dp(44)
                setPadding(dp(14), 0, dp(14), 0)
                background = pressable(shape(0, 22f))
                add(dot(color(if (running) R.color.green else R.color.muted), 6))
                add(text(if (running) "Live" else if (Session.bridgeBusy) "Paused" else "Paused · tap to resume", 15f, weight = Ui.Weight.MEDIUM, maxLines = 1))
                isClickable = true
                contentDescription = if (running) "Live. Tap to pause readings" else "Paused. Tap to resume readings"
                setOnClickListener { if (!Session.bridgeBusy) a.ctl.toggleLive() }
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            else addView(text("Live", 15f, weight = Ui.Weight.MEDIUM), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }, weight = 1f)
        if (connected) add(hbox(8) {
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(16), 0, dp(16), 0)
            background = pressable(shape(color(R.color.surface), 22f))
            add(icon(R.drawable.ic_gauge, R.color.text, 16))
            add(text("Dashboard", 12f, weight = Ui.Weight.MEDIUM))
            isClickable = true; contentDescription = "Open the driving dashboard"
            setOnClickListener { a.push(DashboardScreen(a)) }
            Motion.pressable(this)
        }) else add(View(c), width = 44, height = 44)
    }

    private fun Ui.bigNumber(colorRes: Int) = text(Units.NO_VALUE, 56f, colorRes, maxLines = 1).apply {
        letterSpacing = -0.04f
        // "6500" is wider than half a small phone at 56: shrink to fit rather than cut it off
        setAutoSizeTextTypeUniformWithConfiguration(24, 56, 1, TypedValue.COMPLEX_UNIT_SP)
    }

    private fun Ui.bigCard(label: String, number: TextView, unit: String, dark: Boolean): View = vbox(12) {
        background = shape(color(if (dark) R.color.hero_bg else R.color.surface), 28f)
        setPadding(dp(20), dp(20), dp(20), dp(20))
        val sub = if (dark) R.color.hero_muted else R.color.muted
        add(text(label, 12f, sub))
        add(number, height = 76)   // Manrope lines are ~1.37× the size; less and autosize shrinks it
        add(text(unit, 12f, sub))
    }

    private fun showSpeed(kmh: Double?) { speedNum?.text = Units.speed(kmh).number }
    private fun showRpm(rpm: Double?) { rpmNum?.text = Units.number(rpm) }

    private fun Ui.graphCard(sel: Pid, offered: List<Pair<Int, String>>): View = card(pad = 24, gap = 16) {
        val inTabs = offered.any { it.first == sel.pid }
        graphValue = text(Units.live(sel, History.latest(sel.pid)).text, 12f, weight = Ui.Weight.MEDIUM, maxLines = 1)
        add(hbox(12) {
            add(text(if (inTabs) "Last 15 minutes" else "${sel.label} · last 15 minutes", 12f, R.color.muted, maxLines = 1), weight = 1f)
            add(graphValue!!)
        })
        graph = LiveGraphView(c)
        add(graph!!)
        updateGraph(sel)
        if (offered.size > 1) add(hbox(4) {
            background = shape(color(R.color.surface2), 22f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            offered.forEach { (pid, label) ->
                val on = pid == sel.pid
                add(text(label, 12f, if (on) R.color.on_ink else R.color.muted, Ui.Weight.MEDIUM, maxLines = 1, center = true).apply {
                    background = if (on) shape(color(R.color.ink), 18f) else pressable(shape(0, 18f))
                    isClickable = true
                    contentDescription = "Graph $label" + if (on) ", selected" else ""
                    setOnClickListener { selected = pid; a.rerender() }
                }, weight = 1f, height = 40)
            }
        })
    }

    private fun Ui.liveTile(p: Pid): View {
        val v = History.latest(p.pid)
        val value = text(tileText(p, v), 32f, maxLines = 1).apply {
            letterSpacing = -0.03f
            // "-2.008 inH2O" is wider than a tile on a small phone: shrink rather than cut off
            setAutoSizeTextTypeUniformWithConfiguration(14, 32, 1, TypedValue.COMPLEX_UNIT_SP)
        }
        val dot = dot(color(R.color.muted), 6)
        val ticks = TickBar(c, count = 12, heightDp = 16)
        val extra = text("", 12f, R.color.muted).apply { visibility = View.GONE }
        tiles[p.pid] = TileViews(value, dot, ticks, extra)
        showTile(p, v, null)
        return vbox(12) {
            background = pressable(shape(color(R.color.surface), 24f))
            setPadding(dp(20), dp(20), dp(20), dp(20))
            add(hbox(8) {
                add(text(p.label, 12f, R.color.muted, maxLines = 2), weight = 1f)
                add(dot)
            })
            add(value, height = 44)
            add(extra)
            add(ticks)
            isClickable = true
            contentDescription = "${p.label}. Tap to graph it"
            setOnClickListener { selected = p.pid; a.rerender() }
        }
    }

    private fun showTile(p: Pid, v: Double?, extra: String?) {
        val t = tiles[p.pid] ?: return
        t.value.text = tileText(p, v)
        val level = readingLevel(p.pid, v)
        t.dot.background = ui.shape(ui.color(CarStatus.fill(level)), 3f)
        t.ticks.set(frac(p, v), ui.color(when (level) {
            Level.CRITICAL -> R.color.red
            Level.ATTENTION -> R.color.amber
            else -> R.color.ink
        }))
        t.extra.text = extra.orEmpty(); t.extra.visibility = if (extra.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    /** "88 °C" with the unit smaller and muted. */
    private fun tileText(p: Pid, v: Double?): CharSequence {
        val number = Units.live(p, v).number
        val unit = Units.liveUnit(p)
        if (unit.isEmpty() || v == null) return number
        return SpannableString("$number $unit").apply {
            setSpan(RelativeSizeSpan(15f / 32f), number.length, length, 0)
            setSpan(ForegroundColorSpan(ui.color(R.color.muted)), number.length, length, 0)
        }
    }

    private fun frac(p: Pid, v: Double?) = if (v == null) 0f else ((v - p.min) / (p.max - p.min)).toFloat()

    private fun updateGraph(p: Pid) {
        val series = History.series(p.pid).map { it.value }
        val lo = minOf(p.min, series.minOrNull() ?: p.min)
        val hi = maxOf(minOf(p.max, (series.maxOrNull() ?: p.max) * 1.15), (series.maxOrNull() ?: 0.0) + 1)
        graph?.set(series, lo, hi)
    }

    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) {
        when (pid.pid) {
            Pids.RPM -> showRpm(value)
            Pids.SPEED -> showSpeed(value)
        }
        showTile(pid, value, extra)
        if (pid.pid == selected) { graphValue?.text = Units.live(pid, value).text; updateGraph(pid) }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.LIVE_PIDS, Ev.LIVE_RUNNING, Ev.BRIDGE, Ev.ALERTS)
}

// Driving dashboard -------------------------------------------------------------------------------

/**
 * Marks a screen that draws edge to edge itself (its own dark background under the status bar,
 * its own insets). The host should give it no padding and hide the status-bar band; see the
 * dashboard's notes in the report for the one-line hook in MainActivity.applyContentPadding.
 */
interface FullBleed

/**
 * Full-screen dark view for driving: big speed, engine speed, car-style warning lights, engine
 * temperature and fuel. Upright it's a stacked cluster; turned sideways it becomes the wide
 * capsule. The screen stays on while it's open.
 *
 * Sideways works in code only (the app is portrait in the manifest): it asks for the sensor's
 * orientation while open and goes back to portrait when it closes. The activity handles the
 * rotation itself (configChanges in the manifest), so nothing is rebuilt but this screen, which
 * notices its new shape and redraws.
 */
class DashboardScreen(a: MainActivity) : Screen(a), FullBleed {
    override val scrolls = false

    private var wide = false
    /** The shape the screen was last laid out in (wider than tall?), once known; wins over the orientation. */
    private var shapeWide: Boolean? = null
    private var ring: RevRingView? = null
    private var temp: HalfDialView? = null
    private var fuel: HalfDialView? = null
    private var fuelCard: View? = null
    private var fuelLabel: TextView? = null
    private var capsule: CapsuleView? = null
    private var tripTiles: List<TextView> = emptyList()
    /** Which lights were lit when built: a change (fuel running low, engine heating up) redraws the screen. */
    private var lit = ""
    private var bars: SystemBars? = null

    override fun build(): View = with(ui) {
        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        wide = shapeWide ?: (a.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        (bars ?: SystemBars(a).also { bars = it }).dashboard(immersive = wide)
        ring = null; temp = null; fuel = null; fuelCard = null; fuelLabel = null; capsule = null; tripTiles = emptyList()
        val m = readDash()
        lit = litKey(m)
        val content = if (wide) capsuleLayout(m) else uprightLayout(m)
        DashRoot(content)
    }

    override fun onLeave() {
        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (a.ctl.state != State.CONNECTED) a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        bars?.restore(); bars = null
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.LIVE_PIDS, Ev.LIVE_RUNNING, Ev.ALERTS, Ev.MIL, Ev.CODES, Ev.BRIDGE)

    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) {
        if (pid.pid !in setOf(Pids.RPM, Pids.SPEED, COOLANT, FUEL, BATTERY, AMBIENT, OIL)) return
        val m = readDash()
        if (litKey(m) != lit) { a.rerender(); return }   // a light came on or went off
        show(m)
    }

    private fun show(m: DashModel) {
        ring?.set(m)
        capsule?.set(m)
        temp?.set(m.tempFrac, numberOf(m.tempText), unitOf(m.tempText),
            ui.color(if (m.tempHot) R.color.red else R.color.blue), ui.color(if (m.tempHot) R.color.dash_red_text else R.color.dash_text))
        fuel?.set(m.fuelFrac, numberOf(m.fuelText ?: Units.NO_VALUE), "%",
            ui.color(if (m.fuelLow) R.color.amber else R.color.dash_text), ui.color(if (m.fuelLow) R.color.dash_amber_text else R.color.dash_text))
        fuelLabel?.text = fuelLine(m)
        fuelCard?.contentDescription = fuelDescription(m)
        listOf(m.battery, m.trip, m.average).zip(tripTiles).forEach { (s, tv) -> tv.text = valueWithUnit(s) }
    }

    private fun numberOf(s: String) = s.substringBefore(' ')
    private fun unitOf(s: String) = s.substringAfter(' ', "")

    private fun litKey(m: DashModel) = m.lights.joinToString { "${it.name}=${it.color}" }

    /**
     * Root that notices when the phone is turned: a sideways shape while built upright (or the other
     * way round) redraws the screen in the other layout. It also keeps clear of the system bars and
     * the camera cutout itself, and paints the host behind it in the dashboard's background.
     */
    private inner class DashRoot(content: View) : FrameLayout(a) {
        init {
            setBackgroundColor(ui.color(R.color.dash_bg))
            addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            if (Build.VERSION.SDK_INT >= 35) setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                // the host may already pad the top and bottom (until it knows FullBleed screens)
                val host = v.parent as? View
                v.setPadding(bars.left, (bars.top - (host?.paddingTop ?: 0)).coerceAtLeast(0),
                    bars.right, (bars.bottom - (host?.paddingBottom ?: 0)).coerceAtLeast(0))
                insets
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            (parent as? View)?.setBackgroundColor(ui.color(R.color.dash_bg))   // the host's container (reused for this screen's redraws)
            requestApplyInsets()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0 || (w > h) == wide) return
            shapeWide = w > h
            post { if (a.isShowing(this@DashboardScreen)) a.rerender() }
        }
    }

    // ---- upright

    private fun Ui.uprightLayout(m: DashModel): View = ScrollView(c).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(vbox {
            setPadding(dp(16), dp(16), dp(16), dp(32))
            add(dashHeader(m))
            ring = RevRingView(c)
            add(FrameLayout(c).apply {
                addView(ring, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL))
            }.also { it.setPadding(0, dp(24), 0, 0) })
            add(lightsRow(m.lights).also { it.setPadding(0, dp(16), 0, 0) })
            m.banner?.let { b ->
                add(hbox(12) {
                    background = shape(b.bg, 20f)
                    setPadding(dp(20), dp(16), dp(20), dp(16))
                    add(icon(b.iconRes, sizeDp = 22, colorInt = b.dot))
                    add(text(b.text, 15f, weight = Ui.Weight.MEDIUM, colorInt = b.fg, spacing = Ui.PARAGRAPH), weight = 1f)
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }.let { wrap(it, top = 24) })
            }
            add(wrap(hbox(12, center = false) {
                temp = HalfDialView(c, "C", "H", CapsuleView.TEMP_HOT_FRAC, 1f, color(R.color.dash_red_zone))
                fuel = HalfDialView(c, "E", "F", 0f, 0.15f, color(R.color.dash_amber_zone))
                add(halfCard(temp!!, R.drawable.ic_tt_coolant, "Engine temp", if (m.tempHot) R.color.red else R.color.dash_muted,
                    "Engine temperature ${m.tempText}"), weight = 1f)
                fuelCard = halfCard(fuel!!, R.drawable.ic_tt_fuel, fuelLine(m), if (m.fuelLow) R.color.amber else R.color.dash_muted,
                    fuelDescription(m)) { fuelLabel = it }
                add(fuelCard!!, weight = 1f)
            }, top = if (m.banner != null) 12 else 24))
            val tiles = listOf(Triple(R.drawable.ic_tt_battery, "Battery", m.battery),
                Triple(R.drawable.ic_tt_road, "Trip", m.trip), Triple(R.drawable.ic_tt_drop, "Average", m.average))
            val values = mutableListOf<TextView>()
            add(wrap(hbox(12, center = false) {
                tiles.forEach { (iconRes, label, value) ->
                    add(vbox(8) {
                        background = shape(color(R.color.dash_card), 20f)
                        setPadding(dp(16), dp(16), dp(16), dp(16))
                        add(hbox(6) {
                            add(icon(iconRes, sizeDp = 16, colorInt = color(R.color.dash_muted)))
                            add(text(label, 12f, R.color.dash_muted, maxLines = 1))
                        })
                        add(text(valueWithUnit(value), 20f, R.color.dash_text, maxLines = 1).apply {
                            letterSpacing = -0.02f
                            setAutoSizeTextTypeUniformWithConfiguration(12, 20, 1, TypedValue.COMPLEX_UNIT_SP)
                            values += this
                        }, height = 30)
                    }, weight = 1f, height = ViewGroup.LayoutParams.MATCH_PARENT)
                }
            }, top = 12))
            tripTiles = values
            add(View(c), weight = 1f)
            add(text("Screen stays on. Turn your phone sideways for the wide view.", 12f, R.color.dash_faint, center = true)
                .also { it.setPadding(dp(8), dp(24), dp(8), 0) })
        }, ViewGroup.LayoutParams(-1, -2))
        show(m)
    }

    private fun Ui.wrap(v: View, top: Int): View = FrameLayout(c).apply {
        setPadding(0, dp(top), 0, 0)
        addView(v, FrameLayout.LayoutParams(-1, -2))
    }

    /** Close on the left, connection and clock in the middle, warnings on the right. */
    private fun Ui.dashHeader(m: DashModel): View = hbox {
        add(dashButton(R.drawable.ic_close, "Leave dashboard") { a.back() })
        val state = a.ctl.state
        val (dotRes, label) = when {
            state == State.CONNECTING -> R.color.amber to "Reconnecting"
            state != State.CONNECTED -> R.color.amber to "Not connected"
            Session.bridgeBusy -> R.color.blue to "Laptop using adapter"
            !a.ctl.isLive -> R.color.amber to "Readings paused"
            else -> R.color.green to "Connected"
        }
        add(hbox(8) {
            gravity = Gravity.CENTER
            add(dot(color(dotRes), 6))
            add(text("$label · ", 12f, R.color.dash_muted, maxLines = 1))
            add(TextClock(c).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(color(R.color.dash_muted))
                typeface = regular; fontFeatureSettings = "tnum"; includeFontPadding = false
                format12Hour = "h:mm"; format24Hour = "HH:mm"
            })
        }, weight = 1f)
        add(warningsPill(m))
    }

    private fun Ui.dashButton(iconRes: Int, description: String, onClick: () -> Unit): View = FrameLayout(c).apply {
        background = pressable(shape(color(R.color.dash_card), 22f))
        addView(icon(iconRes, sizeDp = 18, colorInt = color(R.color.dash_text)), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        contentDescription = description
        isClickable = true; setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        Motion.pressable(this)
    }

    /** "2 warnings" with the most serious light's symbol; opens the codes when codes are involved. */
    private fun Ui.warningsPill(m: DashModel): View {
        val on = m.lights.filter { it.color != null }
        if (on.isEmpty()) return View(c).apply { layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)) }
        val top = on.firstOrNull { it.color == color(R.color.red) } ?: on.first()
        val serious = top.color == color(R.color.red)
        val label = if (on.size == 1) shortName(top) else "${on.size} warnings"
        return hbox(8) {
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(16), 0, dp(16), 0)
            background = pressable(shape(color(R.color.dash_card), 22f))
            add(icon(top.iconRes, sizeDp = 18, colorInt = top.color))
            add(text(label, 12f, if (serious) R.color.dash_red_text else R.color.dash_amber_text, Ui.Weight.MEDIUM, maxLines = 1))
            contentDescription = "Warning lights on: ${on.joinToString { it.name }}"
            if (on.any { it.iconRes == R.drawable.ic_tt_engine }) {
                isClickable = true; setOnClickListener { a.push(CodesScreen(a)) }
                Motion.pressable(this)
            }
        }
    }

    private fun shortName(l: DashLight) = when (l.iconRes) {
        R.drawable.ic_tt_coolant -> "Too hot"
        R.drawable.ic_tt_battery -> "Battery"
        R.drawable.ic_tt_fuel -> "Fuel low"
        R.drawable.ic_tt_plug -> "No adapter"
        else -> "Check engine"
    }

    private fun Ui.lightsRow(lights: List<DashLight>): View = hbox(8) {
        gravity = Gravity.CENTER
        lights.forEach { l ->
            add(FrameLayout(c).apply {
                l.color?.let { lit ->
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT
                        gradientRadius = dp(22).toFloat()
                        colors = intArrayOf(alpha(lit, 0.4f), alpha(lit, 0f))
                    }
                }
                addView(icon(l.iconRes, sizeDp = 28, colorInt = l.color ?: color(R.color.dash_off)),
                    FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
            }, width = 44, height = 44)
        }
        val names = lights.filter { it.color != null }.map { it.name }
        contentDescription = if (names.isEmpty()) "No warning lights on" else "Warning lights on: ${names.joinToString()}"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** Under the fuel gauge: how far the fuel goes when that's known, e.g. "412 km left". */
    private fun fuelLine(m: DashModel) = when {
        m.fuelText == null -> "Fuel: not reported"
        m.rangeText != null -> "${m.rangeText} left"
        else -> "Fuel"
    }

    private fun fuelDescription(m: DashModel) = when (m.fuelText) {
        null -> "Fuel level: this car doesn't report it"
        else -> "Fuel ${m.fuelText}" + (m.rangeText?.let { ", about $it left" } ?: "")
    }

    private fun Ui.halfCard(dial: HalfDialView, iconRes: Int, label: String, iconColor: Int, description: String,
                            labelView: (TextView) -> Unit = {}): View = vbox(8) {
        gravity = Gravity.CENTER_HORIZONTAL
        background = shape(color(R.color.dash_card), 24f)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        add(dial, width = -2)
        add(hbox(6) {
            gravity = Gravity.CENTER
            add(icon(iconRes, sizeDp = 16, colorInt = color(iconColor)))
            add(text(label, 12f, R.color.dash_muted, maxLines = 1).also(labelView))
        }, width = -2)
        contentDescription = description
    }

    /** "14.1 V" as a big number with a small muted unit. */
    private fun valueWithUnit(s: String): CharSequence {
        val number = s.substringBefore(' ')
        if (number.length == s.length) return s
        return SpannableString(s).apply {
            setSpan(RelativeSizeSpan(12f / 20f), number.length, length, 0)
            setSpan(ForegroundColorSpan(ui.color(R.color.dash_muted)), number.length, length, 0)
        }
    }

    // ---- sideways

    private fun Ui.capsuleLayout(m: DashModel): View = FrameLayout(c).apply {
        capsule = CapsuleView(c)
        addView(capsule, FrameLayout.LayoutParams(-1, -1))
        addView(dashButton(R.drawable.ic_close, "Leave dashboard") { a.back() },
            FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.START).apply { setMargins(dp(12), dp(12), 0, 0) })
        val on = m.lights.filter { it.color != null }
        if (on.isNotEmpty()) {
            val top = on.firstOrNull { it.color == color(R.color.red) } ?: on.first()
            addView(FrameLayout(c).apply {
                background = pressable(shape(color(R.color.dash_card), 22f))
                addView(icon(top.iconRes, sizeDp = 22, colorInt = top.color), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                addView(text("${on.size}", 12f, R.color.dash_bg, Ui.Weight.MEDIUM, center = true).apply {
                    background = shape(top.color!!, 9f)
                    minWidth = dp(18); setPadding(dp(5), 0, dp(5), 0)
                }, FrameLayout.LayoutParams(-2, dp(18), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(2), dp(2), 0) })
                contentDescription = "Warning lights on: ${on.joinToString { it.name }}"
                if (on.any { it.iconRes == R.drawable.ic_tt_engine }) { isClickable = true; setOnClickListener { a.push(CodesScreen(a)) } }
            }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(12), dp(12), 0) })
        }
        show(m)
    }

    // ---- data

    /** Reads everything the dashboard shows from the session, the live readings and the trip. */
    private fun readDash(): DashModel {
        val c = a
        val state = a.ctl.state
        val supported = Session.activePids.map { it.pid }.toSet()
        val kmh = History.latest(Pids.SPEED, 5_000)
        val rpm = History.latest(Pids.RPM, 5_000)
        val diesel = isDiesel()
        val coolant = CarStatus.coolant()
        val fuelPct = if (FUEL in supported) History.latest(FUEL, 120_000) else null
        val speedTop = kotlin.math.ceil((Units.speed(160.0).value ?: 160.0) / 20) * 20
        val speedNow = Units.speed(kmh)
        val tempLevel = CarStatus.coolantLevel(coolant)
        val trip = a.ctl.trip
        val volts = CarStatus.batteryVolts()

        val alerts = Session.alerts
        fun alertColor(kinds: Set<AlertKind>): Int? = alerts.filter { it.kind in kinds }
            .let { list -> if (list.isEmpty()) null else c.getColor(if (list.any { it.critical }) R.color.red else R.color.amber) }
        val engineLight = when {
            Session.mil.first == true || CarStatus.stored.isNotEmpty() -> c.getColor(R.color.red)
            else -> alertColor(setOf(AlertKind.CHECK_ENGINE, AlertKind.NEW_CODE))
                ?: if (CarStatus.pending.isNotEmpty()) c.getColor(R.color.amber) else null
        }
        val hotLight = alertColor(setOf(AlertKind.COOLANT_HOT, AlertKind.OIL_HOT)) ?: when (tempLevel) {
            Level.CRITICAL -> c.getColor(R.color.red)
            Level.ATTENTION -> c.getColor(R.color.amber)
            else -> null
        }
        val lights = listOfNotNull(
            DashLight("Check engine", R.drawable.ic_tt_engine, engineLight),
            DashLight("Engine too hot", R.drawable.ic_tt_coolant, hotLight),
            DashLight("Battery not charging", R.drawable.ic_tt_battery,
                alertColor(setOf(AlertKind.BATTERY_NOT_CHARGING, AlertKind.BATTERY_OVERCHARGING))),
            if (FUEL in supported) DashLight("Fuel low", R.drawable.ic_tt_fuel, if (fuelPct != null && fuelPct < 15) c.getColor(R.color.amber) else null) else null,
            DashLight("Adapter not connected", R.drawable.ic_tt_plug, if (state != State.CONNECTED) c.getColor(R.color.amber) else null),
        )

        val red = Triple(c.getColor(R.color.red), c.getColor(R.color.dash_red_text), c.getColor(R.color.dash_red_bg))
        val amber = Triple(c.getColor(R.color.amber), c.getColor(R.color.dash_amber_text), c.getColor(R.color.dash_amber_bg))
        fun banner(iconRes: Int, tone: Triple<Int, Int, Int>, text: String) = DashBanner(iconRes, tone.first, tone.second, tone.third, text)
        val top = alerts.sortedByDescending { it.critical }.firstOrNull()
        val banner = when {
            state == State.CONNECTING -> banner(R.drawable.ic_tt_plug, amber, "Connection lost. Reconnecting…")
            state != State.CONNECTED -> banner(R.drawable.ic_tt_plug, amber, "Adapter not connected.")
            top != null -> banner(alertIcon(top.kind), if (top.critical) red else amber, alertLine(top))
            else -> null
        }

        return DashModel(
            speedText = speedNow.number, speedUnit = speedNow.unit,
            speedFrac = kmh?.let { ((speedNow.value ?: 0.0) / speedTop).toFloat().coerceIn(0f, 1f) },
            speedScale = (0..4).map { Units.number(speedTop * it / 4) },
            rpm = rpm?.toFloat(),
            rpmMax = if (diesel) 6000f else 8000f, rpmAmber = if (diesel) 3500f else 5000f, rpmRed = if (diesel) 4500f else 6500f,
            tempText = Units.temperature(coolant).text,
            tempFrac = coolant?.let { ((it - 40) / 90).toFloat().coerceIn(0f, 1f) },
            tempHot = tempLevel == Level.CRITICAL,
            fuelText = if (FUEL in supported) Units.number(fuelPct).let { if (fuelPct == null) it else "$it %" } else null,
            fuelFrac = fuelPct?.let { (it / 100).toFloat() }, fuelLow = fuelPct != null && fuelPct < 15,
            rangeText = a.ctl.rangeKm?.takeIf { fuelPct != null }?.let { Units.distance(it, decimals = 0).text },
            battery = volts?.let { "%.1f V".format(it) } ?: Units.NO_VALUE,
            trip = Units.distance(trip.distanceKm).text,
            average = Units.economy(trip.avgLPer100km).text,
            outside = if (AMBIENT in supported) Units.temperature(History.latest(AMBIENT, 120_000)).text else Units.NO_VALUE,
            lights = lights, banner = banner,
            spot = if (state != State.CONNECTED) null else listOf(hotLight, engineLight).firstOrNull { it != null },
        )
    }

    private fun alertIcon(kind: AlertKind) = when (kind) {
        AlertKind.COOLANT_HOT, AlertKind.OIL_HOT -> R.drawable.ic_tt_coolant
        AlertKind.BATTERY_NOT_CHARGING, AlertKind.BATTERY_OVERCHARGING -> R.drawable.ic_tt_battery
        AlertKind.CHECK_ENGINE, AlertKind.NEW_CODE -> R.drawable.ic_tt_engine
    }

    /** One short line for a glance while driving; the full message is on Home and in the notification. */
    private fun alertLine(alert: Alert) = when (alert.kind) {
        AlertKind.COOLANT_HOT -> "Engine too hot. Pull over safely and switch off."
        AlertKind.OIL_HOT -> "Oil too hot. Ease off and let the engine cool."
        AlertKind.BATTERY_NOT_CHARGING -> "Battery isn't charging. Get it checked soon."
        AlertKind.BATTERY_OVERCHARGING -> "Battery is overcharging. Get it checked soon."
        AlertKind.CHECK_ENGINE -> "Check-engine light came on."
        AlertKind.NEW_CODE -> "${alert.title}."
    }
}

/**
 * System bars in the dashboard's background while it's open (dark icons in the light theme, light in the dark),
 * hidden when sideways.
 * Remembers how they were and puts them back when the dashboard closes.
 */
private class SystemBars(private val a: MainActivity) {
    private val window = a.window
    @Suppress("DEPRECATION") private val statusColor = window.statusBarColor
    @Suppress("DEPRECATION") private val navColor = window.navigationBarColor
    @Suppress("DEPRECATION") private val uiFlags = window.decorView.systemUiVisibility
    private val appearance = if (Build.VERSION.SDK_INT >= 30) window.insetsController?.systemBarsAppearance ?: 0 else 0

    @Suppress("DEPRECATION")
    fun dashboard(immersive: Boolean) {
        val bg = a.getColor(R.color.dash_bg)
        window.statusBarColor = bg; window.navigationBarColor = bg
        val light = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES
        if (Build.VERSION.SDK_INT >= 30) {
            val c = window.insetsController ?: return
            val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            c.setSystemBarsAppearance(if (light) mask else 0, mask)
            c.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (immersive) c.hide(WindowInsets.Type.systemBars()) else c.show(WindowInsets.Type.systemBars())
        } else {
            val lightFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            var f = (uiFlags and lightFlags.inv()) or (if (light) lightFlags else 0)
            if (immersive) f = f or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            window.decorView.systemUiVisibility = f
        }
    }

    @Suppress("DEPRECATION")
    fun restore() {
        window.statusBarColor = statusColor; window.navigationBarColor = navColor
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.let {
            it.show(WindowInsets.Type.systemBars())
            val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            it.setSystemBarsAppearance(appearance and mask, mask)
        } else window.decorView.systemUiVisibility = uiFlags
    }
}
