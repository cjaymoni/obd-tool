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

/** What a driver checks, in this order, ahead of the rest. */
private val EVERYDAY = listOf(COOLANT, BATTERY, FUEL, OIL, 0x04)

/** Shorter, plainer names than the PID table's for the values a driver knows. */
private val PLAIN_NAMES = mapOf(COOLANT to "Engine temp", BATTERY to "12V battery", FUEL to "Fuel", OIL to "Oil temp", 0x04 to "Engine load")

/** A line under a mechanic's value saying what it is. Values not listed show none. */
private val MEANINGS = mapOf(
    0x11 to "How far the accelerator is pressed",
    0x45 to "How far the throttle is open",
    0x49 to "Accelerator pedal position",
    0x0F to "Temperature of the air going in",
    0x0B to "Air pressure going into the engine",
    0x10 to "Air going into the engine",
    0x0E to "When the spark fires",
    0x43 to "How hard the engine is working",
    0x46 to "Temperature outside",
    0x33 to "Air pressure outside",
    0x1F to "Time since the engine started",
    0xA6 to "Total distance driven",
    0x06 to "Fuel being added or taken away right now",
    0x08 to "Fuel being added or taken away right now",
    0x07 to "Fuel correction the engine has learned",
    0x09 to "Fuel correction the engine has learned",
    0x5E to "Fuel being used right now",
    0x0A to "Pressure in the fuel line",
    0x2C to "Exhaust fed back into the engine",
    0x2E to "Fuel vapour drawn back into the engine",
    0x3C to "Catalytic converter temperature",
    0x3D to "Catalytic converter temperature",
    0x78 to "Exhaust temperature",
    0x79 to "Exhaust temperature",
    0x7C to "Soot filter temperature",
    0x61 to "Pulling power asked for",
    0x62 to "Pulling power the engine gives",
    0x21 to "Driven with the engine light on",
    0x4D to "Time with the engine light on",
    0x31 to "Driven since issues were last cleared",
    0x4E to "Time since issues were last cleared",
    0x30 to "Warm-ups since issues were last cleared",
)

private fun plainName(p: Pid) = PLAIN_NAMES[p.pid] ?: p.label

/** One word for a reading out of its normal range (null when it's in range). */
private fun readingWord(pid: Int, v: Double?, level: Level): String? = when {
    v == null || level == Level.GOOD || level == Level.UNKNOWN -> null
    pid == COOLANT || pid == OIL -> if (level == Level.CRITICAL) "Too hot" else "Running hot"
    pid == BATTERY -> if (v > Battery12V.TOO_HIGH_V) "Too high" else "Low"
    pid == FUEL -> "Low"
    else -> "Unusual"
}

// Live view --------------------------------------------------------------------------------------

class LiveScreen(a: MainActivity) : Screen(a) {
    private class TileViews(val root: View, val value: TextView, val flag: View, val flagDot: View, val flagWord: TextView,
                            val ticks: TickBar, val extra: TextView)
    private val tiles = mutableMapOf<Int, TileViews>()
    private var speedNum: TextView? = null
    private var rpmNum: TextView? = null
    private var graph: LiveGraphView? = null
    private var graphValue: TextView? = null
    private var selected: Int? = null

    /** What the graph can switch between, when the car reports it. */
    private val choices = listOf(Pids.SPEED to "Speed", Pids.RPM to "Engine speed", COOLANT to "Engine temp", BATTERY to "12V battery")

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
                    add(button("Connect adapter", Ui.Btn.BRAND, iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) })
                    return@page
                }
                add(text("Live view", 20f, weight = Ui.Weight.MEDIUM).apply { letterSpacing = -0.01f; setPadding(dp(8), 0, dp(8), 0) })
                alertBanners(a)?.let { add(it) }
                if (Session.bridgeBusy) add(notice("A laptop is using the adapter. Readings come back when it's done.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_laptop))

                // speed and engine speed, side by side
                add(hbox(12, center = false) {
                    speedNum = bigNumber()
                    rpmNum = bigNumber()
                    add(bigCard("Speed", speedNum!!, Units.speed(null).unit), weight = 1f)
                    add(bigCard("Engine speed", rpmNum!!, "rpm"), weight = 1f)
                })
                showSpeed(History.latest(Pids.SPEED)); showRpm(History.latest(Pids.RPM))

                pids.firstOrNull { it.pid == selected }?.let { add(graphCard(it, offered)) }

                val others = pids.filter { it.pid != Pids.RPM && it.pid != Pids.SPEED }
                val everyday = EVERYDAY.mapNotNull { pid -> others.firstOrNull { it.pid == pid } }
                val rest = others - everyday.toSet()
                add(hbox(6) {
                    setPadding(dp(8), dp(20), dp(8), 0)
                    add(text("Everything your car reports", 15f, weight = Ui.Weight.MEDIUM))
                    add(text("${pids.size}", 15f, R.color.muted))
                })
                if (everyday.isNotEmpty()) add(grid2(everyday.map { liveTile(it) }, gap = 12))
                if (rest.isNotEmpty()) {
                    // with no everyday values the heading above already covers these
                    if (everyday.isNotEmpty()) add(text("For mechanics", 12f, R.color.muted, Ui.Weight.MEDIUM).apply { setPadding(dp(8), dp(20), dp(8), 0) })
                    add(grid2(rest.map { liveTile(it, MEANINGS[it.pid]) }, gap = 12))
                }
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
                minimumHeight = dp(48)
                setPadding(dp(14), 0, dp(14), 0)
                background = pressable(shape(0, 24f))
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
            minimumHeight = dp(48)
            setPadding(dp(16), 0, dp(16), 0)
            background = pressable(shape(color(R.color.surface), 24f))
            add(icon(R.drawable.ic_gauge, R.color.text, 16))
            add(text("Dashboard", 12f, weight = Ui.Weight.MEDIUM))
            isClickable = true; contentDescription = "Open the driving dashboard"
            setOnClickListener { a.push(DashboardScreen(a)) }
            Motion.pressable(this)
        }) else add(View(c), width = 48, height = 48)
    }

    private fun Ui.bigNumber() = text(Units.NO_VALUE, 56f, maxLines = 1).apply {
        letterSpacing = -0.04f
        // "6500" is wider than half a small phone at 56: shrink to fit rather than cut it off
        setAutoSizeTextTypeUniformWithConfiguration(24, 56, 1, TypedValue.COMPLEX_UNIT_SP)
    }

    private fun Ui.bigCard(label: String, number: TextView, unit: String): View = card(gap = 12) {
        add(text(label, 12f, R.color.muted))
        add(number, height = 76)   // Manrope lines are ~1.37× the size; less and autosize shrinks it
        add(text(unit, 12f, R.color.muted))
    }

    private fun showSpeed(kmh: Double?) { speedNum?.text = Units.speed(kmh).number }
    private fun showRpm(rpm: Double?) { rpmNum?.text = Units.number(rpm) }

    private fun Ui.graphCard(sel: Pid, offered: List<Pair<Int, String>>): View = card(pad = 24, gap = 16) {
        val inTabs = offered.any { it.first == sel.pid }
        graphValue = text(Units.live(sel, History.latest(sel.pid)).text, 12f, weight = Ui.Weight.MEDIUM, maxLines = 1)
        add(hbox(12) {
            add(text(if (inTabs) "Last 15 minutes" else "${plainName(sel)} · last 15 minutes", 12f, R.color.muted, maxLines = 1), weight = 1f)
            add(graphValue!!)
        })
        graph = LiveGraphView(c)
        add(graph!!)
        updateGraph(sel)
        if (offered.size > 1) add(hbox(4) {
            background = shape(color(R.color.surface2), 28f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            offered.forEach { (pid, label) ->
                val on = pid == sel.pid
                // "Engine speed" and "Engine temp" take two lines on a phone: the chip grows rather than cut them
                add(text(label, 12f, if (on) R.color.on_ink else R.color.muted, Ui.Weight.MEDIUM, maxLines = 2, center = true).apply {
                    gravity = Gravity.CENTER
                    minimumHeight = dp(48)
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    background = if (on) shape(color(R.color.ink), 24f) else pressable(shape(0, 24f))
                    isClickable = true
                    contentDescription = "Graph $label" + if (on) ", selected" else ""
                    setOnClickListener { selected = pid; a.rerender() }
                }, weight = 1f, height = ViewGroup.LayoutParams.MATCH_PARENT)
            }
        })
    }

    /** One value: name, reading, a word only when it's out of range, a 12-tick bar, and what it is (mechanics' values). */
    private fun Ui.liveTile(p: Pid, meaning: String? = null): View {
        val v = History.latest(p.pid)
        val value = text(tileText(p, v), 32f, maxLines = 1).apply {
            letterSpacing = -0.03f
            // "-2.008 inH2O" is wider than a tile on a small phone: shrink rather than cut off
            setAutoSizeTextTypeUniformWithConfiguration(14, 32, 1, TypedValue.COMPLEX_UNIT_SP)
        }
        val flagDot = View(c)
        val flagWord = text("", 12f, weight = Ui.Weight.MEDIUM, maxLines = 1)
        val flag = hbox(6) { add(flagDot, width = 8, height = 8); add(flagWord) }
        val ticks = TickBar(c, count = 12, heightDp = 16)
        val extra = text("", 12f, R.color.muted).apply { visibility = View.GONE }
        val root = vbox(12) {
            background = pressable(shape(color(R.color.surface), Ui.CARD_RADIUS))
            setPadding(dp(20), dp(20), dp(20), dp(20))
            add(text(plainName(p), 12f, R.color.muted, maxLines = 2))
            add(vbox(4) { add(value, height = 44); add(flag) })
            add(extra)
            add(ticks)
            if (meaning != null) add(text(meaning, 12f, R.color.muted))
            isClickable = true
            setOnClickListener { selected = p.pid; a.rerender() }
        }
        tiles[p.pid] = TileViews(root, value, flag, flagDot, flagWord, ticks, extra)
        showTile(p, v, null)
        return root
    }

    private fun showTile(p: Pid, v: Double?, extra: String?) {
        val t = tiles[p.pid] ?: return
        t.value.text = tileText(p, v)
        val level = readingLevel(p.pid, v)
        val word = readingWord(p.pid, v, level)
        t.flag.visibility = if (word == null) View.GONE else View.VISIBLE
        if (word != null) {
            t.flagWord.text = word
            t.flagWord.setTextColor(ui.color(CarStatus.textColor(level)))
            t.flagDot.background = ui.shape(ui.color(CarStatus.fill(level)), 4f)
        }
        t.ticks.set(frac(p, v), ui.color(when (level) {
            Level.CRITICAL -> R.color.red
            Level.ATTENTION -> R.color.amber_bar
            else -> R.color.ink
        }))
        t.extra.text = extra.orEmpty(); t.extra.visibility = if (extra.isNullOrEmpty()) View.GONE else View.VISIBLE
        val meaning = MEANINGS[p.pid]?.takeIf { p.pid !in EVERYDAY }
        t.root.contentDescription = listOfNotNull(plainName(p), Units.live(p, v).text, word?.lowercase(), meaning).joinToString(", ") +
            ". Double-tap to see its graph."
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
        tileValues(m).zip(tripTiles).forEach { (v, tv) -> tv.text = valueWithUnit(v.first, stacked = v.second) }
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
            add(dashHeader())
            ring = RevRingView(c)
            add(FrameLayout(c).apply {
                addView(ring, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL))
            }.also { it.setPadding(0, dp(24), 0, 0) })
            add(lightsRow(m.lights).also { it.setPadding(0, dp(16), 0, 0) })
            m.banner?.let { b ->
                add(hbox(12) {
                    background = shape(b.bg, Ui.CARD_RADIUS)
                    setPadding(dp(20), dp(16), dp(20), dp(16))
                    // the symbol on a circle of the alert's colour: dark on amber (white is too faint on it), white on red
                    add(FrameLayout(c).apply {
                        background = shape(b.dot, 14f)
                        addView(icon(b.iconRes, if (b.dot == color(R.color.red)) R.color.on_status else R.color.on_amber, 18),
                            FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
                    }, width = 28, height = 28)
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
            val tiles = listOf(R.drawable.ic_tt_battery to "12V battery", R.drawable.ic_tt_road to "Trip", R.drawable.ic_tt_drop to "Fuel use")
            val values = mutableListOf<TextView>()
            add(wrap(hbox(12, center = false) {
                tiles.zip(tileValues(m)).forEach { (tile, value) ->
                    val (shown, stacked) = value
                    add(vbox(8) {
                        background = shape(color(R.color.dash_card), Ui.CARD_RADIUS)
                        setPadding(dp(16), dp(16), dp(16), dp(16))
                        // the icon above the name: "12V battery" doesn't fit beside it on a 360 dp phone
                        add(icon(tile.first, sizeDp = 16, colorInt = color(R.color.dash_muted)), width = 16)
                        add(text(tile.second, 12f, R.color.dash_muted, maxLines = 2))
                        val tv = text(valueWithUnit(shown, stacked), 20f, R.color.dash_text, maxLines = if (stacked) 2 else 1).apply {
                            letterSpacing = -0.02f
                            if (!stacked) setAutoSizeTextTypeUniformWithConfiguration(12, 20, 1, TypedValue.COMPLEX_UNIT_SP)
                            values += this
                        }
                        if (stacked) add(tv) else add(tv, height = 30)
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

    /** Close on the left, the connection in the middle, the issues on the right. */
    private fun Ui.dashHeader(): View = hbox(8) {
        add(dashButton(R.drawable.ic_close, "Leave dashboard") { a.back() })
        val state = a.ctl.state
        val (level, label) = when {
            state == State.CONNECTING -> Level.ATTENTION to "Reconnecting"
            state != State.CONNECTED -> Level.ATTENTION to "Not connected"
            Session.bridgeBusy -> null to "Laptop using adapter"
            !a.ctl.isLive -> Level.ATTENTION to "Readings paused"
            else -> Level.GOOD to "Connected"
        }
        add(hbox(6) {
            gravity = Gravity.CENTER
            add(dot(color(level?.let { CarStatus.fill(it) } ?: R.color.blue), 8))
            add(text(label, 13f, level?.let { CarStatus.textColor(it) } ?: R.color.blue_text, Ui.Weight.MEDIUM, maxLines = 1))
        }, weight = 1f)
        add(issuesPill())
    }

    private fun Ui.dashButton(iconRes: Int, description: String, onClick: () -> Unit): View = FrameLayout(c).apply {
        background = pressable(shape(color(R.color.dash_card), 28f))
        addView(icon(iconRes, sizeDp = 18, colorInt = color(R.color.dash_text)), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        contentDescription = description
        isClickable = true; setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
        Motion.pressable(this)
    }

    /** How serious the issues are and how many (0 = the check-engine light is on but nothing's been read); null = none. */
    private fun issues(): Pair<Level, Int>? {
        val all = CarStatus.allWarnings()
        val lightOn = Session.mil.first == true
        if (all.isEmpty() && !lightOn) return null
        return (if (lightOn || all.any { CarStatus.codeLevel(it) == Level.CRITICAL }) Level.CRITICAL else Level.ATTENTION) to all.size
    }

    private fun issuesLabel(count: Int) = if (count == 0) "Check engine" else CarStatus.plural(count, "issue")

    /** "3 issues ›" in the worst one's colour, opening Issues; "Check engine ›" when the light is on before a check. */
    private fun Ui.issuesPill(): View {
        val (level, count) = issues() ?: return View(c).apply { layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)) }
        val label = issuesLabel(count)
        return hbox(4) {
            minimumHeight = dp(56)
            setPadding(dp(20), 0, dp(14), 0)
            background = pressable(shape(color(R.color.dash_card), 28f))
            add(text(label, 14f, CarStatus.textColor(level), Ui.Weight.MEDIUM, maxLines = 1))
            add(icon(R.drawable.ic_chevron, CarStatus.textColor(level), 16))
            contentDescription = "$label. See them"
            isClickable = true; setOnClickListener { a.push(CodesScreen(a)) }
            Motion.pressable(this)
        }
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
        background = shape(color(R.color.dash_card), Ui.CARD_RADIUS)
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
    /** 12V battery, trip and fuel use, each saying whether its unit goes under the number ("L/100 km" is too wide beside it). */
    private fun tileValues(m: DashModel) = listOf(m.battery to false, m.trip to false, m.average to true)

    private fun valueWithUnit(s: String, stacked: Boolean = false): CharSequence {
        val number = s.substringBefore(' ')
        if (number.length == s.length) return s
        val shown = if (stacked) number + "\n" + s.substringAfter(' ').replace(' ', '\u00A0') else s
        return SpannableString(shown).apply {
            setSpan(RelativeSizeSpan(12f / 20f), number.length, length, 0)
            setSpan(ForegroundColorSpan(ui.color(R.color.dash_muted)), number.length, length, 0)
        }
    }

    // ---- sideways

    private fun Ui.capsuleLayout(m: DashModel): View = FrameLayout(c).apply {
        capsule = CapsuleView(c)
        addView(capsule, FrameLayout.LayoutParams(-1, -1))
        addView(dashButton(R.drawable.ic_close, "Leave dashboard") { a.back() },
            FrameLayout.LayoutParams(dp(56), dp(56), Gravity.TOP or Gravity.START).apply { setMargins(dp(12), dp(10), 0, 0) })
        // the engine symbol with the number of issues, opening Issues (the upright pill, made round)
        issues()?.let { (level, count) ->
            addView(FrameLayout(c).apply {
                background = pressable(shape(color(R.color.dash_card), 28f))
                addView(icon(R.drawable.ic_tt_engine, CarStatus.fill(level), 22), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                if (count > 0) addView(text("$count", 12f, R.color.on_status, Ui.Weight.MEDIUM, center = true).apply {
                    background = shape(color(CarStatus.fill(level)), 10f)
                    minWidth = dp(20); setPadding(dp(6), 0, dp(6), 0); gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(-2, dp(20), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(4), dp(4), 0) })
                contentDescription = issuesLabel(count) + ". See them"
                isClickable = true; setOnClickListener { a.push(CodesScreen(a)) }
                Motion.pressable(this)
            }, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(10), dp(12), 0) })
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
            DashLight("12V battery not charging", R.drawable.ic_tt_battery,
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
        AlertKind.BATTERY_NOT_CHARGING -> "12V battery isn't charging. Get it checked soon."
        AlertKind.BATTERY_OVERCHARGING -> "12V battery is overcharging. Get it checked soon."
        AlertKind.CHECK_ENGINE -> "Check-engine light came on."
        AlertKind.NEW_CODE -> "New issue found. Check it when you stop."
    }
}

/**
 * The system bars of a full-screen page (the dashboard, Welcome): painted in its background, with icons that
 * show on it, and hidden when [paint] is asked for immersive. Remembers how they were and puts them back.
 */
class SystemBars(private val a: MainActivity) {
    private val window = a.window
    @Suppress("DEPRECATION") private val statusColor = window.statusBarColor
    @Suppress("DEPRECATION") private val navColor = window.navigationBarColor
    @Suppress("DEPRECATION") private val uiFlags = window.decorView.systemUiVisibility
    private val appearance = if (Build.VERSION.SDK_INT >= 30) window.insetsController?.systemBarsAppearance ?: 0 else 0

    /** The dashboard's: its background, dark icons in the light theme and light in the dark; hidden when sideways. */
    fun dashboard(immersive: Boolean) = paint(a.getColor(R.color.dash_bg),
        darkIcons = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES,
        immersive = immersive)

    @Suppress("DEPRECATION")
    fun paint(bg: Int, darkIcons: Boolean, immersive: Boolean = false) {
        window.statusBarColor = bg; window.navigationBarColor = bg
        val light = darkIcons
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
