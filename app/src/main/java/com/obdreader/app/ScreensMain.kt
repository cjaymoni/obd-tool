package com.obdreader.app

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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

/**
 * The car a code came from, which its meaning depends on: its VIN, and its saved model and year (the maker code
 * lists hold some meanings only for certain models or years). [current] for screens about the car now; [of] for a
 * saved check, which may be another car than the current one.
 */
class CodeCar(val vin: String?, val model: String?, val year: Int?, savedMake: String?) {
    /** The make, for a web search: from the VIN, else as typed for the saved car. */
    val make: String? = DtcDescriptions.Make.fromVin(vin)?.label ?: savedMake?.trim()?.takeIf { it.isNotEmpty() }

    fun info(code: String): DtcDescriptions.Info = DtcDescriptions.info(code, vin, model, year)

    fun describe(code: String): String = info(code).description.replaceFirstChar { it.uppercase() }

    companion object {
        /** No car known: maker codes only say their meaning depends on the make. */
        val UNKNOWN = CodeCar(null, null, null, null)

        /** The current car (null model and year for the demo car and a car that isn't saved). */
        fun current(): CodeCar = ObdController.currentCar.let { CodeCar(currentVin(), it?.model, it?.year, it?.make) }

        /** A saved check's own car, looked up in [carsById] (read once per draw), with the check's own VIN. */
        fun of(r: CheckRecord, carsById: Map<String, Car>): CodeCar =
            r.carId?.let { carsById[it] }.let { CodeCar(r.vin, it?.model, it?.year, it?.make) }
    }
}

/** A code's description for [car] (the current car unless given: saved checks pass their own). */
fun describeCode(code: String, car: CodeCar = CodeCar.current()): String = car.describe(code)

/** Where a web search for a code goes. */
private const val WEB_SEARCH = "https://www.google.com/search"

/**
 * Searches the web for [code] and the car's make: the code and make only, never the VIN or anything else
 * about the car.
 */
fun MainActivity.searchWeb(code: String, make: String?) {
    val query = listOfNotNull(code, make).joinToString(" ")
    openLink(android.net.Uri.parse(WEB_SEARCH).buildUpon().appendQueryParameter("q", query).build().toString(),
        "No browser found to search the web")
}

/** Plain-text report for WhatsApp / any app (the PDF version needs the owner's side). */
fun reportText(a: MainActivity): String {
    val df = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())
    val lines = mutableListOf("Car health report", a.carName.ifEmpty { "My car" }, df.format(Date()))
    currentVin()?.let { lines += "Chassis number (VIN): $it" }
    lines += ""
    // the same status and count as Home's card, the other computers' codes included, so it agrees with the list below
    val others = CarStatus.otherWarnings()
    lines += when (CarStatus.overallWithOthers(others)) {
        Level.GOOD -> "Status: no issues found"
        Level.ATTENTION -> "Status: needs attention (${CarStatus.plural(CarStatus.totalIssueCount(others), "issue")})"
        Level.CRITICAL -> "Status: serious issue found"
        Level.UNKNOWN -> "Status: not checked"
    }
    val car = CodeCar.current()
    val warnings = CarStatus.allWarnings()
    if (warnings.isNotEmpty()) {
        lines += ""; lines += "What we found:"
        warnings.forEach { d ->
            val kind = when (d.kind) { Dtc.Kind.STORED -> "confirmed"; Dtc.Kind.PENDING -> "seen once"; Dtc.Kind.PERMANENT -> "permanent" }
            // codes from the other computers say which one, since they aren't about the engine
            val notes = listOfNotNull(kind, d.module.takeIf { CarStatus.isOtherComputer(d.address) },
                "warning light on".takeIf { d.warningLightOn == true })
            lines += "• ${displayCode(d)} (${notes.joinToString(", ")}): ${car.describe(d.code)}"
        }
    }
    if (CarStatus.scanned) lines += CarStatus.checkedLine()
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
        add(body("The light goes off, but the problem isn't fixed. If it's still there, the warning comes back.", R.color.text_secondary))
        add(vbox(12) {
            background = shape(color(R.color.surface2), 18f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            add(hbox(12, center = false) {
                add(icon(R.drawable.ic_camera, R.color.red_text, 18))
                add(text("Deletes the snapshot from when the problem started (freeze frame). Your mechanic may want to see it.", 14f, spacing = Ui.PARAGRAPH), weight = 1f)
            })
            add(hbox(12, center = false) {
                add(icon(R.drawable.ic_cloud, R.color.red_text, 18))
                add(text("Resets the emissions checks. Your car may fail an emissions test until you've driven a few days.", 14f, spacing = Ui.PARAGRAPH), weight = 1f)
            })
            // a code clear (Mode 04) doesn't reach the other computers: never let it look as if it removes their codes
            if (CarStatus.otherWarnings().isNotEmpty()) add(hbox(12, center = false) {
                add(icon(R.drawable.ic_wrench, R.color.text, 18))
                add(text(CLEAR_REACH, 14f, spacing = Ui.PARAGRAPH), weight = 1f)
            })
            add(hbox(12, center = false) {
                add(icon(R.drawable.ic_info, R.color.text, 18))
                add(text("Key ON, engine OFF.", 14f, weight = Ui.Weight.MEDIUM, spacing = Ui.PARAGRAPH), weight = 1f)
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
        setPadding(dp(16), dp(14), dp(4), dp(14))
        add(icon(if (alert.critical) R.drawable.ic_octagon else R.drawable.ic_warning, fg, 20))
        add(vbox(4) {
            add(text(alert.title, 15f, fg, Ui.Weight.MEDIUM))
            add(text(alert.message, 15f, R.color.text, spacing = Ui.PARAGRAPH))
            if (aboutCodes) add(text("See what it means", 12f, fg, Ui.Weight.MEDIUM).apply { setPadding(0, dp(4), 0, 0) })
        }, weight = 1f)
        add(FrameLayout(c).apply {
            addView(icon(R.drawable.ic_close, fg, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            background = pressable(shape(0, 22f))
            contentDescription = "Dismiss: ${alert.title}"
            isClickable = true; setOnClickListener { a.ctl.dismissAlert(alert.kind) }
        }, width = 44, height = 44)
        background = if (aboutCodes) pressable(shape(color(bg), 20f)) else shape(color(bg), 20f)
        if (aboutCodes) { isClickable = true; setOnClickListener { a.push(CodesScreen(a)) } }
    }
}

fun kindColors(k: Dtc.Kind) = when (k) {
    Dtc.Kind.STORED -> R.color.red_text to R.color.red_bg
    Dtc.Kind.PENDING -> R.color.amber_text to R.color.amber_bg
    Dtc.Kind.PERMANENT -> R.color.blue_text to R.color.blue_bg
}

// Warnings: shared by Home, Health, Codes and Warning detail -------------------------------------

/** Codes grouped by the part of the car their computer looks after, in [Dtc.System] order. */
fun bySystem(codes: List<Dtc>): List<Pair<Dtc.System, List<Dtc>>> =
    codes.groupBy { it.system }.entries.sortedBy { it.key.ordinal }.map { it.key to it.value }

/** The code as a mechanic writes it: with the computer's failure type when it gave one ("C0035-1C"). */
fun displayCode(d: Dtc): String = d.failureType?.takeIf { it != 0 }?.let { String.format(Locale.ROOT, "%s-%02X", d.code, it) } ?: d.code

/** Misfire codes (P0300–P0312): the engine isn't running smoothly. */
fun isSeriousCode(code: String) = code.startsWith("P030") || code.startsWith("P031")

/**
 * How urgent a warning is, in the driver's words, with its status colours.
 * [step]: 0 can wait, 1 check soon, 2 see a mechanic now (the three-step bar on Warning detail).
 */
data class Urgency(val step: Int, val label: String, val fg: Int, val bg: Int, val dot: Int)

private val SEE_MECHANIC = Urgency(2, "See a mechanic today", R.color.red_text, R.color.red_bg, R.color.red)
private val CHECK_SOON = Urgency(1, "Check soon", R.color.amber_text, R.color.amber_bg, R.color.amber)
private val SEEN_ONCE = Urgency(0, "Seen once", R.color.amber_text, R.color.amber_bg, R.color.amber)

/**
 * A code's urgency. One from the other computers (ABS, airbags…) follows [CarStatus.otherCodeLevel], the rule
 * their Health row and Home's level use: its warning light on is the top step (the same words as the detail
 * screen's scale), confirmed with the light off "Check soon", pending "Seen once".
 */
fun urgencyOf(d: Dtc): Urgency = when {
    !CarStatus.isOtherComputer(d.address) -> urgencyOf(d.code, d.kind)
    CarStatus.otherCodeLevel(d) == Level.CRITICAL -> SEE_MECHANIC
    d.kind == Dtc.Kind.PENDING -> SEEN_ONCE
    else -> CHECK_SOON // these computers give no PERMANENT
}

fun urgencyOf(code: String, kind: Dtc.Kind): Urgency = when {
    isSeriousCode(code) && kind != Dtc.Kind.PERMANENT -> SEE_MECHANIC
    kind == Dtc.Kind.STORED -> CHECK_SOON
    kind == Dtc.Kind.PENDING -> SEEN_ONCE
    else -> Urgency(0, "Stays until fixed", R.color.blue_text, R.color.blue_bg, R.color.blue)
}

/** A code clear (Mode 04) reaches only the emissions computers: said wherever the others' codes are shown with it. */
const val CLEAR_REACH = "Clearing reaches the engine and gearbox only. The brakes, airbags and body keep their codes."

/** Said offline under codes from the last "Check other computers", which are kept after disconnecting. */
const val FROM_LAST_CONNECTION = "The brakes, airbags and body codes are from the last connection."

/** Share of the screen width an area row's state may take, so the area's name keeps room. */
private const val AREA_DETAIL_MAX_WIDTH = 0.45

/** Said under a code whose computer has its warning light on for it. */
const val WARNING_LIGHT_ON = "Its warning light is on"

/** A warning-light style icon for the part of the car a code is about. */
fun codeIcon(code: String): Int {
    val n = code.drop(1).toIntOrNull(16) ?: return R.drawable.ic_tt_engine
    return when {
        code.startsWith("C") -> R.drawable.ic_tt_road      // chassis: brakes, steering, suspension
        code.startsWith("U") -> R.drawable.ic_tt_plug      // the network between the computers
        code.startsWith("B") -> R.drawable.ic_wrench       // body: airbags, seats, lights
        code.startsWith("P04") -> R.drawable.ic_cloud                                   // exhaust and emissions
        n in 0x0560..0x0563 || n in 0x0620..0x0625 -> R.drawable.ic_tt_battery           // charging
        n in 0x0115..0x0119 || n in 0x0125..0x0128 || n == 0x0217 -> R.drawable.ic_tt_coolant
        n in 0x0087..0x0093 || n in 0x0170..0x0179 || code.startsWith("P02") -> R.drawable.ic_tt_fuel
        else -> R.drawable.ic_tt_engine
    }
}

/** Saved checks of the car on screen now (the demo car's when in demo), newest first. */
fun currentCarChecks(): List<CheckRecord> {
    val car = ObdController.currentCar
    val vin = currentVin()
    return ObdController.checkHistory().filter { r ->
        r.demo == Session.isDemo && when {
            Session.isDemo -> true
            car != null -> r.carId == car.id
            vin != null -> r.vin == vin
            else -> true
        }
    }
}

/**
 * A [Screen.shownKey] for the car-status screens (Home, Health, Warning codes): everything they draw from,
 * as one comparable value, plus [shown]: whatever else a screen shows, in the form it shows it. It's broad
 * on purpose (a key that misses something leaves a screen stale; one that has too much only redraws).
 * Raw live numbers are left out; the status levels and notes made from them are in.
 */
fun statusKey(a: MainActivity, vararg shown: Any?): List<Any?> = listOf(
    // the connection and what the app is doing
    a.ctl.state, Session.isDemo, Session.bridgeBusy, a.ctl.isLive, a.scanning, a.autoConnectFailed, a.ctl.lastAdapterName(),
    a.ctl.otherComputersUnavailable,
    // the car on screen
    a.ctl.currentCar, a.ctl.unsavedCarConnected, a.carName, Session.vin,
    Vehicles.current(a), Vehicles.colour(a, Vehicles.currentId()), a.ctl.units,
    // codes, alerts and their history ("Today" becomes "Yesterday" at midnight)
    Session.mil, Session.codes, Session.permanent, Session.dtcList, Session.computerScan, Session.readiness,
    Session.alerts, Session.modules, Session.activePids, currentCarChecks(), java.time.LocalDate.now(),
    // levels made from live readings (not the areas' details: those carry numbers, and only Health shows them)
    CarStatus.areas().map { it.level }, CarStatus.overallWithOthers(), CarStatus.coolantLevel(), CarStatus.batteryLevel(),
    CarStatus.batteryNote(), CarStatus.coolantNote(),
    // the battery reading when it isn't live (updated only by a check), and whether it's live
    Session.battery, CarStatus.batteryIsLive(),
) + shown

/** When [code] first showed up in an unbroken run of checks up to the latest one (null = not in the latest). */
fun firstSeen(code: String, checks: List<CheckRecord>): Long? =
    checks.takeWhile { r -> r.dtcs.any { it.code == code } }.lastOrNull()?.timeMs

/** "Today", "Yesterday" or "3 Dec". */
fun dayLabel(ms: Long): String {
    fun midnight(t: Long) = Calendar.getInstance().apply {
        timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val days = Math.round((midnight(System.currentTimeMillis()) - midnight(ms)) / 86_400_000.0)
    return when (days) {
        0L -> "Today"
        1L -> "Yesterday"
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(ms))
    }
}

/** "Today, 08:14" or "3 Dec, 08:14". */
fun dayTimeLabel(ms: Long): String = "${dayLabel(ms)}, ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))}"

/** "Toyota/Lexus code" for a maker's own code whose make is known; null for a standard code. */
fun makerLabel(info: DtcDescriptions.Info): String? = info.make?.takeIf { info.manufacturerSpecific }?.let { "$it code" }

/** A meaning the app is less sure of (a fallback, or from a code list rather than the maker's papers) shows quieter. */
fun isQuietMeaning(info: DtcDescriptions.Info): Boolean = !info.known || info.fromList

/**
 * One warning as a white card: part icon, what it means, how urgent and the code, and when it first showed up.
 * [showModule] names the computer (the Codes screen); a code from one of the other computers (ABS, airbags…)
 * always names its system, so it never reads as an engine warning.
 */
fun Ui.warningCard(a: MainActivity, d: Dtc, whenText: String?, showModule: Boolean = false, car: CodeCar = CodeCar.current()): View {
    val u = urgencyOf(d)
    val info = car.info(d.code)
    val meaning = info.description.replaceFirstChar { it.uppercase() }
    val where = when {
        showModule -> d.module.takeIf { it.isNotEmpty() }
        CarStatus.isOtherComputer(d.address) -> d.system.label
        else -> null
    }
    val sub = listOfNotNull(u.label, displayCode(d), where, makerLabel(info)).joinToString(" · ")
    val lightOn = d.warningLightOn == true
    return hbox(12) {
        minimumHeight = dp(72)
        setPadding(dp(12), dp(12), dp(16), dp(12))
        background = pressable(shape(color(R.color.surface), 20f))
        add(iconTile(codeIcon(d.code), R.color.text, color(R.color.surface2), 44, 18, 14f))
        add(vbox(2) {
            add(text(meaning, 15f, if (isQuietMeaning(info)) R.color.text_secondary else R.color.text,
                if (isQuietMeaning(info)) Ui.Weight.REGULAR else Ui.Weight.MEDIUM, maxLines = 2))
            add(text(sub, 12f, R.color.muted, maxLines = 2))
            if (lightOn) add(text(WARNING_LIGHT_ON, 12f, R.color.red_text, Ui.Weight.MEDIUM, maxLines = 1))
        }, weight = 1f)
        add(vbox(6) {
            gravity = Gravity.END
            add(dot(color(u.dot), 6))
            // wrap, not full width: full width in this column would be the dot's 6 dp and cut the date to "…"
            if (whenText != null) add(text(whenText, 12f, R.color.muted, maxLines = 1), width = ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        contentDescription = "$meaning. $sub" + (if (lightOn) ". $WARNING_LIGHT_ON" else "") + (whenText?.let { ". First seen $it" } ?: "")
        isClickable = true; setOnClickListener { a.push(FaultScreen(a, d.code, d.kind, d.address)) }
        Motion.pressable(this)
    }
}

/** When a code first showed up ("Today"), from the saved checks; none for the other computers' codes, which aren't saved. */
fun whenSeen(d: Dtc, checks: List<CheckRecord>): String? =
    if (d.source == Dtc.Source.UDS) null else firstSeen(d.code, checks)?.let { dayLabel(it) }

/** The green "nothing found" card, with a line saying which computers were checked, so it never overstates. */
fun Ui.noWarningsCard(headline: String): View = hbox(12) {
    setPadding(dp(20), dp(20), dp(20), dp(20))
    background = shape(color(R.color.surface), 20f)
    add(iconTile(R.drawable.ic_check, R.color.green_text, color(R.color.green_bg), 44, 18, 14f))
    add(vbox(4) {
        add(body(headline))
        add(note(CarStatus.checkedLine()))
    }, weight = 1f)
}

/** Section title with a muted count after it, and an optional link on the right ("Warnings 2 … View all"). */
fun Ui.sectionTitle(t: String, count: Int? = null, link: String? = null, onLink: (() -> Unit)? = null): View = hbox {
    setPadding(dp(8), 0, dp(8), 0)
    add(hbox(6) {
        add(text(t, 15f, weight = Ui.Weight.MEDIUM))
        if (count != null && count > 0) add(text(count.toString(), 15f, R.color.muted))
    }, weight = 1f)
    if (link != null && onLink != null) add(text(link, 12f, weight = Ui.Weight.MEDIUM).apply {
        minHeight = dp(44); gravity = Gravity.CENTER_VERTICAL
        isClickable = true; setOnClickListener { onLink() }
    })
}

/** Dot plus a short coloured word or two ("● Needs attention"). */
fun Ui.statusDot(label: String, dotRes: Int, textRes: Int): View = hbox(6) {
    add(dot(color(dotRes), 6))
    add(text(label, 12f, textRes, Ui.Weight.MEDIUM, maxLines = 1))
}

/** A row of rounded segments, one per item, each in its own colour (health areas, urgency). */
fun Ui.segments(colors: List<Int>, animate: Boolean = false): View = hbox(4) {
    colors.forEachIndexed { i, col -> add(View(c).apply {
        background = shape(col, 3f)
        if (animate) Motion.growIn(this, delay = 200L + i * 60L)
    }, weight = 1f, height = 6) }
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/**
 * A reading tile (Home and Health): icon and label, a status on the right (a dot, or dot and words),
 * the big number with its unit, and a footer (a tick bar, or the state in words).
 */
class ReadingTile(val view: View, val value: TextView, val status: TextView?, val dot: View)

fun Ui.readingTile(
    label: String, iconRes: Int, value: String, unit: String, level: Level, status: String?, footer: View, onClick: () -> Unit,
): ReadingTile {
    lateinit var valueTv: TextView
    var statusTv: TextView? = null
    lateinit var dotV: View
    val view = vbox(12) {
        setPadding(dp(20), dp(20), dp(20), dp(20))
        background = pressable(shape(color(R.color.surface), 24f))
        // label on its own line and the status under the number, so neither is cut off on narrow tiles
        add(hbox(6) {
            add(icon(iconRes, R.color.muted, 14))
            add(text(label, 12f, R.color.muted, maxLines = 1), weight = 1f)
        })
        add(hbox(4, center = false) {
            gravity = Gravity.BOTTOM
            valueTv = text(value, 32f).apply { letterSpacing = -0.03f }
            add(valueTv)
            if (unit.isNotEmpty()) add(text(unit, 15f, R.color.muted, maxLines = 1).apply { setPadding(0, 0, 0, dp(3)) })
        })
        add(hbox(6) {
            dotV = dot(color(CarStatus.fill(level)), 6)
            add(dotV)
            // no status: the footer (e.g. Health's state line) sits next to the dot instead
            if (status != null) add(text(status, 12f, CarStatus.textColor(level), Ui.Weight.MEDIUM, maxLines = 1).also { statusTv = it }, weight = 1f)
            else add(footer, weight = 1f)
        })
        if (status != null) add(footer)
        isClickable = true; setOnClickListener { onClick() }
        contentDescription = "$label $value $unit, ${status ?: ""}"
        Motion.pressable(this)
    }
    return ReadingTile(view, valueTv, statusTv, dotV)
}

/** Sets a view's top margin (the design's larger gaps between sections) and optionally its side margins. */
private fun View.gapAbove(px: Int, sides: Int = 0): View = apply {
    (layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.topMargin = px; it.leftMargin = sides; it.rightMargin = sides }
}

/** A text-only button in a status colour (e.g. "Clear this warning" under the main button). */
private fun Ui.plainButton(s: String, colorRes: Int, onClick: () -> Unit): View = hbox {
    gravity = Gravity.CENTER
    minimumHeight = dp(56)
    background = pressable(shape(Color.TRANSPARENT, 28f))
    add(text(s, 15f, colorRes, Ui.Weight.MEDIUM, maxLines = 1))
    contentDescription = s
    isClickable = true; setOnClickListener { onClick() }
}

private fun levelChip(l: Level) = when (l) {
    Level.GOOD -> "All good"; Level.ATTENTION -> "Needs attention"; Level.CRITICAL -> "Serious"; Level.UNKNOWN -> "Not checked"
}

/** The dot colour for a level, with the grey "off" tick for not checked. */
private fun Ui.segColor(l: Level) = color(if (l == Level.UNKNOWN) R.color.tick_off else CarStatus.fill(l))

// Home -------------------------------------------------------------------------------------------

class HomeScreen(a: MainActivity) : Screen(a) {
    override val navTab = 0
    private var coolant: Pair<ReadingTile, TickBar>? = null
    private var battery: Pair<ReadingTile, TickBar>? = null

    override fun build(): View = with(ui) {
        // anything read here that can change must be in shownKey() (see statusKey), or the screen goes stale
        val others = CarStatus.otherWarnings()
        // the other computers' codes count too, at the same level as their Health card
        val level = CarStatus.overallWithOthers(others)
        val count = CarStatus.totalIssueCount(others)
        val connected = a.ctl.state == State.CONNECTED
        val checks = currentCarChecks()
        page(gap = 0) {
            add(topBar(level, count))
            alertBanners(a)?.let { add(it).gapAbove(dp(16)) } // driving alerts first: they can need action now
            autoConnectNotice()?.let { add(it).gapAbove(dp(12)) }
            add(carTitle()).gapAbove(dp(24))
            add(carPicture()).gapAbove(dp(24), sides = dp(8))

            // straight into the driving views, without going through Health
            add(hbox(12) {
                add(button("Live view", Ui.Btn.SECONDARY, R.drawable.ic_pulse, height = 52) { a.push(LiveScreen(a)) }, weight = 1f)
                add(button("Dashboard", Ui.Btn.SECONDARY, R.drawable.ic_gauge, height = 52) { a.push(DashboardScreen(a)) }, weight = 1f)
            }).gapAbove(dp(8)) // the picture already ends in clear space under the wheels

            // car health
            add(card(pad = 24, gap = 16) {
                add(hbox {
                    add(hbox(8) {
                        add(icon(R.drawable.ic_pulse, R.color.muted, 16))
                        add(text("Car health · ${whenLabel(level, checks)}", 12f, R.color.muted, maxLines = 1))
                    }, weight = 1f)
                    add(statusDot(levelChip(level), if (level == Level.UNKNOWN) R.color.muted else CarStatus.fill(level), CarStatus.textColor(level)))
                })
                // not checked: a plain headline, since a lone dash in the big-number slot floats above the caption
                if (level == Level.UNKNOWN) add(title("No check yet"))
                else add(hbox(8, center = false) {
                    gravity = Gravity.BOTTOM
                    add(text(bigNumber(level, count), 56f, spacing = 1f).apply {
                        letterSpacing = -0.04f
                        if (intro) Motion.countUp(this)
                    })
                    add(text(caption(level, count), 15f, R.color.muted).apply { setPadding(0, 0, 0, dp(7)) }, weight = 1f)
                })
                add(body(bodyText(level, connected, others), R.color.text_secondary))
                val areas = CarStatus.areas()
                add(segments(areas.map { segColor(it.level) }, intro).apply { contentDescription = areasLine(areas) })
                add(button(if (a.scanning) "Checking…" else "Check my car", iconRes = R.drawable.ic_pulse, height = 52) {
                    if (!a.scanning) a.checkCar()
                }).gapAbove(dp(16)) // on top of the card gap: more room between the reading and the main action
            }).gapAbove(dp(12))

            // key readings
            add(hbox(12, center = false) {
                val v = CarStatus.batteryVolts()
                val bLevel = CarStatus.batteryLevel(v)
                val bBar = TickBar(c, 14, 28).apply { set(v?.let { ((it - 11) / 4.5).toFloat() } ?: 0f, color(CarStatus.fill(bLevel))) }
                val b = readingTile("Battery", R.drawable.ic_tt_battery, v?.let { "%.1f".format(it) } ?: Units.NO_VALUE, "V",
                    bLevel, CarStatus.batteryNote(v), bBar) { a.push(BatteryScreen(a)) }
                battery = b to bBar
                add(b.view, weight = 1f, height = ViewGroup.LayoutParams.MATCH_PARENT)

                val t = CarStatus.coolant()
                val tLevel = CarStatus.coolantLevel(t)
                val tBar = TickBar(c, 14, 28).apply { set(t?.let { ((it - 40) / 80).toFloat() } ?: 0f, color(CarStatus.fill(tLevel))) }
                val r = Units.temperature(t)
                val tt = readingTile("Engine temp", R.drawable.ic_tt_coolant, r.number, r.unit, tLevel, CarStatus.coolantNote(t), tBar) {
                    a.push(LiveScreen(a))
                }
                coolant = tt to tBar
                add(tt.view, weight = 1f, height = ViewGroup.LayoutParams.MATCH_PARENT)
                if (intro) { bBar.fillIn(260); tBar.fillIn(300) }
            }).gapAbove(dp(12))

            // warnings
            if (CarStatus.scanned || Session.computerScan != null) {
                val list = CarStatus.allWarnings()
                val car = CodeCar.current()
                add(sectionTitle("Warnings", list.size, "View all") { a.push(CodesScreen(a)) }).gapAbove(dp(20))
                if (list.isEmpty()) add(noWarningsCard("No warnings. Nice."))
                else add(vbox(8) {
                    list.take(3).forEach { d -> add(warningCard(a, d, whenSeen(d, checks), car = car)) }
                })
                // offline, the other computers' codes are the last connection's read (as on Codes)
                if (!connected && others.isNotEmpty()) add(note(FROM_LAST_CONNECTION).apply { setPadding(dp(8), 0, dp(8), 0) }).gapAbove(dp(8))
            }
        }
    }

    /** Profile on the left; share (after a check) and warnings on the right. */
    private fun Ui.topBar(level: Level, count: Int): View = hbox(8) {
        add(FrameLayout(c).apply {
            background = pressable(shape(color(R.color.stroke), 22f))
            addView(icon(R.drawable.ic_user, R.color.text, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            contentDescription = "Profile"
            isClickable = true; setOnClickListener { a.openTab(3) }
            setOnLongClickListener { a.openDevMenu(); true }
            Motion.pressable(this)
        }, width = 44, height = 44)
        add(View(c), weight = 1f)
        if (CarStatus.scanned) add(roundButton(R.drawable.ic_share, "Share report") { a.share(reportText(a), "Share report") })
        add(FrameLayout(c).apply {
            addView(roundButton(R.drawable.ic_bell, "Warnings") { a.push(CodesScreen(a)) })
            if (Session.alerts.isNotEmpty() || count > 0) {
                val alertColor = if (Session.alerts.any { it.critical } || level == Level.CRITICAL) R.color.red else R.color.amber
                addView(dot(color(alertColor), 7), FrameLayout.LayoutParams(dp(7), dp(7), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(11); rightMargin = dp(12)
                })
            }
        })
        setPadding(dp(8), 0, dp(8), 0)
    }

    /** The car's name (tap to switch car), its details, and the adapter's state. */
    private fun Ui.carTitle(): View = hbox(12, center = false) {
        setPadding(dp(8), 0, dp(8), 0)
        val car = ObdController.currentCar
        val name = car?.name ?: a.carName.ifEmpty { if (Session.isDemo) "Demo car" else "Your car" }
        val sub = when {
            Session.isDemo -> "A pretend car for trying the app"
            a.ctl.unsavedCarConnected -> "Not saved yet. Tap to save it."
            car != null -> carDetail(car)
            else -> null
        }
        add(vbox(4) {
            add(hbox(8) {
                minimumHeight = dp(44)
                add(text(name, 20f, weight = Ui.Weight.MEDIUM, maxLines = 1).apply { letterSpacing = -0.01f })
                add(FrameLayout(c).apply {
                    background = shape(color(R.color.surface), 12f)
                    addView(icon(R.drawable.ic_chevron, R.color.text, 12).apply { rotation = 90f },
                        FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER))
                }, width = 24, height = 24)
                isClickable = true
                contentDescription = "$name. Switch car"
                setOnClickListener { a.push(ChooseCarScreen(a)) }
                setOnLongClickListener { a.openDevMenu(); true }
            })
            if (sub != null) add(text(sub, 12f, R.color.muted, maxLines = 2))
        }, weight = 1f)
        add(connectionStatus().apply { setPadding(0, dp(14), 0, 0) })
    }

    /** The car picture with a tag and leader line for each problem area. */
    private fun Ui.carPicture(): View {
        val type = Vehicles.current(c)
        val view = HotspotCarView(c, CarPaint.drawable(c, type.picture, type.paint, Vehicles.colour(c, Vehicles.currentId())))
        val codes = (CarStatus.stored + CarStatus.pending).distinct()
        val engineCodes = codes.filter { !it.startsWith("P04") }
        val exhaustCodes = codes.filter { it.startsWith("P04") }
        val hot = CarStatus.coolantLevel() == Level.CRITICAL
        val spoken = mutableListOf<String>()
        if (CarStatus.engineIssue()) {
            val serious = engineCodes.any(::isSeriousCode) || hot
            val note = when {
                engineCodes.isEmpty() -> "Too hot"
                engineCodes.any(::isSeriousCode) -> "Misfiring"
                else -> CarStatus.plural(engineCodes.size, "warning")
            }
            val (dotRes, fg) = if (serious) R.color.red to R.color.red_text else R.color.amber to R.color.amber_text
            view.addSpot(type.engine, color(dotRes), spotTag("Engine", note, fg) {
                when {
                    engineCodes.isEmpty() -> a.push(LiveScreen(a))
                    engineCodes.size == 1 -> openWarning(engineCodes[0])
                    else -> a.push(CodesScreen(a))
                }
            }, left = true)
            spoken += "engine"
        }
        if (CarStatus.exhaustIssue()) {
            view.addSpot(type.exhaust, color(R.color.amber), spotTag("Exhaust", "Check soon", R.color.amber_text) {
                if (exhaustCodes.size == 1) openWarning(exhaustCodes[0]) else a.push(CodesScreen(a))
            }, left = false)
            spoken += "exhaust"
        }
        view.contentDescription = if (spoken.isEmpty()) "Your car" else "Your car. Warnings at: ${spoken.joinToString(" and ")}."
        return view
    }

    private fun openWarning(code: String) {
        val kind = CarStatus.warningList().firstOrNull { it.code == code }?.kind ?: Dtc.Kind.STORED
        a.push(FaultScreen(a, code, kind))
    }

    private fun Ui.spotTag(area: String, note: String, fg: Int, onClick: () -> Unit): View = vbox(4) {
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = pressable(shape(color(R.color.surface), 16f))
        lift(4)
        add(text(area, 12f, weight = Ui.Weight.MEDIUM))
        add(text(note, 12f, fg))
        contentDescription = "$area: $note"
        isClickable = true; setOnClickListener { onClick() }
        Motion.pressable(this)
    }

    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) {
        // health areas depend on live readings (temperature, fuel mix): redraw now and then
        if (redrawNowAndThen()) return
        val v = value ?: return
        when (pid.pid) {
            0x05 -> coolant?.let { (tile, bar) ->
                val level = CarStatus.coolantLevel(v)
                tile.value.text = Units.temperature(v).number
                bar.set(((v - 40) / 80).toFloat(), ui.color(CarStatus.fill(level)))
                tile.status?.text = CarStatus.coolantNote(v)
                tile.status?.setTextColor(ui.color(CarStatus.textColor(level)))
                tile.dot.background = ui.shape(ui.color(CarStatus.fill(level)), 3f)
            }
            0x42 -> battery?.let { (tile, bar) ->
                val level = CarStatus.batteryLevel(v)
                tile.value.text = "%.1f".format(v)
                bar.set(((v - 11) / 4.5).toFloat(), ui.color(CarStatus.fill(level)))
                tile.status?.text = CarStatus.batteryNote(v)
                tile.status?.setTextColor(ui.color(CarStatus.textColor(level)))
                tile.dot.background = ui.shape(ui.color(CarStatus.fill(level)), 3f)
            }
        }
    }

    override fun refreshesOn(e: Ev) =
        e in setOf(Ev.STATE, Ev.MIL, Ev.CODES, Ev.SCAN, Ev.CLEARED, Ev.VEHICLE, Ev.BRIDGE, Ev.LIVE_PIDS, Ev.ALERTS, Ev.CARS, Ev.HISTORY)

    // the battery and temperature tiles' numbers are left out: onLiveValue updates them in place
    override fun shownKey(): Any = statusKey(a)

    /**
     * The app connects to the last adapter by itself when it opens. Away from the car that can take
     * 20–40 s, so offer Cancel; and if it fails, say so, since nothing else would.
     */
    private fun Ui.autoConnectNotice(): View? = when {
        a.ctl.state == State.CONNECTING && !Session.isDemo -> hbox(10) {
            background = shape(color(R.color.blue_bg), 20f)
            setPadding(dp(16), dp(4), dp(8), dp(4))
            add(text("Connecting to ${a.ctl.lastAdapterName() ?: "your adapter"}…", 15f, R.color.blue_text, spacing = Ui.PARAGRAPH), weight = 1f)
            add(link("Cancel", R.color.blue_text) { a.ctl.disconnect() }.apply { setPadding(dp(8), 0, dp(8), 0) })
        }
        a.autoConnectFailed && a.ctl.state == State.OFFLINE -> hbox(10) {
            background = shape(color(R.color.amber_bg), 20f)
            setPadding(dp(16), dp(4), dp(8), dp(4))
            add(text("Couldn't reach ${a.ctl.lastAdapterName() ?: "your adapter"}. Is it plugged in, with the key ON?", 15f, R.color.amber_text, spacing = Ui.PARAGRAPH), weight = 1f)
            add(link("Try again", R.color.amber_text) { a.push(ConnectScreen(a)) }.apply { setPadding(dp(8), 0, dp(8), 0) })
        }
        else -> null
    }

    /** Coloured dot plus a word or two: the adapter's state. Tap it when offline to connect. */
    private fun Ui.connectionStatus(): View {
        val offline = a.ctl.state == State.OFFLINE
        val (label, dotRes, textRes) = when {
            a.ctl.state == State.CONNECTING -> Triple("Connecting…", R.color.amber, R.color.amber_text)
            offline -> Triple("Not connected", R.color.muted, R.color.muted)
            Session.bridgeBusy -> Triple("Laptop in use", R.color.blue, R.color.blue_text)
            Session.isDemo -> Triple("Demo running", R.color.blue, R.color.blue_text)
            else -> Triple("Connected", R.color.green, R.color.green_text)
        }
        return statusDot(label, dotRes, textRes).apply {
            contentDescription = "Adapter: $label" + if (offline) ". Tap to connect" else ""
            if (offline) { isClickable = true; setOnClickListener { a.push(ConnectScreen(a)) } }
        }
    }

    /** When the numbers on the health card are from. */
    private fun whenLabel(l: Level, checks: List<CheckRecord>): String = when {
        CarStatus.scanned -> checks.firstOrNull()?.let { dayLabel(it.timeMs) } ?: "Today"
        l != Level.UNKNOWN -> "Now"
        else -> checks.firstOrNull()?.let { "last check ${dayLabel(it.timeMs).lowercase()}" } ?: "Never"
    }

    private fun bigNumber(l: Level, n: Int) = if (l == Level.CRITICAL) maxOf(n, 1).toString() else n.toString()

    private fun caption(l: Level, n: Int) = when {
        l == Level.ATTENTION && CarStatus.lightOnUnread -> if (n == 1) "warning to read" else "warnings to read"
        else -> when (l) {
            Level.GOOD -> "warnings"
            Level.ATTENTION -> if (n == 1) "warning to look at" else "warnings to look at"
            Level.CRITICAL -> if (n <= 1) "serious warning" else "warnings, at least one serious"
            Level.UNKNOWN -> "" // not shown: the card uses a headline instead
        }
    }

    /** [others]: the other computers' codes (ABS, airbags…); when they alone make it serious, their systems are named. */
    private fun bodyText(l: Level, connected: Boolean, others: List<Dtc>): String = when (l) {
        // once the other computers answered with no codes, the brakes' electronics are covered too
        Level.GOOD -> if (CarStatus.otherComputers(others)?.level == Level.GOOD) "Nothing wrong. This doesn't cover tyres or brake wear."
            else "Nothing wrong. This doesn't cover brakes or tyres."
        Level.ATTENTION -> if (CarStatus.lightOnUnread) "Check-engine light is on. Tap Check my car to see why."
            else "Nothing urgent. See a mechanic in the next few weeks."
        Level.CRITICAL -> when {
            CarStatus.coolantLevel() == Level.CRITICAL -> "Your engine is running hot. Stop when it's safe and let it cool."
            // serious because of the brakes, airbags or body: name them, since the engine itself is fine
            CarStatus.seriousOnlyElsewhere(others) -> {
                val lit = others.filter { CarStatus.otherCodeLevel(it) == Level.CRITICAL }
                "A warning light is on for the ${CarStatus.systemWords(lit.map { it.system })}. See a mechanic today."
            }
            else -> "Your engine isn't running smoothly. See a mechanic today."
        }
        Level.UNKNOWN -> if (connected) "Tap Check my car to start." else "Plug in your adapter and tap Check my car."
    }

    private fun areasLine(areas: List<CarStatus.Area>): String {
        val known = areas.filter { it.level != Level.UNKNOWN }
        val bad = known.count { it.level != Level.GOOD }
        return when {
            known.isEmpty() -> "No areas checked yet"
            bad == 0 -> "${known.size} of ${areas.size} areas look normal"
            else -> "$bad of ${areas.size} areas need a look"
        }
    }
}

// Health -----------------------------------------------------------------------------------------

class HealthScreen(a: MainActivity) : Screen(a) {
    override val navTab = 1

    /** One thing for the driver to do, from the areas that need a look. */
    private class Todo(val title: String, val sub: String, val iconRes: Int, val fg: Int, val bg: Int, val dot: Int, val open: () -> Unit)

    override fun build(): View = with(ui) {
        // anything read here that can change must be in shownKey() (see statusKey), or the screen goes stale
        val connected = a.ctl.state == State.CONNECTED
        val checks = currentCarChecks()
        val areas = CarStatus.areas()
        page(gap = 0) {
            add(hbox(12) {
                setPadding(dp(8), 0, dp(8), 0)
                add(vbox(4) {
                    add(text("Health", 20f, weight = Ui.Weight.MEDIUM).apply { letterSpacing = -0.01f })
                    add(text(subtitle(connected, checks), 12f, R.color.muted))
                }, weight = 1f)
                add(hbox(8) {
                    gravity = Gravity.CENTER
                    minimumHeight = dp(44)
                    setPadding(dp(16), 0, dp(16), 0)
                    background = pressable(shape(color(R.color.surface), 22f))
                    add(dot(color(if (a.ctl.isLive) R.color.green else R.color.muted), 6))
                    add(text("Live view", 12f, weight = Ui.Weight.MEDIUM))
                    contentDescription = "Live view"
                    isClickable = true; setOnClickListener { a.push(LiveScreen(a)) }
                    Motion.pressable(this)
                })
            })

            // not connected: connecting is the first thing to do, so it sits at the top
            if (!connected) add(button("Connect adapter", iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) }).gapAbove(dp(16))

            add(carFromAbove()).gapAbove(dp(8))

            // the four main areas as tiles
            val engine = areas[0]; val battery = areas[1]; val temp = areas[2]; val perf = areas[3]; val emissions = areas[4]
            val v = CarStatus.batteryVolts()
            val t = Units.temperature(CarStatus.coolant())
            val tested = Session.readiness?.second?.filter { it.state != Readiness.State.NOT_SUPPORTED }
            val tiles = listOf(
                areaTile("Engine", R.drawable.ic_tt_engine, if (CarStatus.scanned) CarStatus.issueCount.toString() else Units.NO_VALUE,
                    if (CarStatus.scanned) (if (CarStatus.issueCount == 1) "warning" else "warnings") else "", engine.level, engineState(engine.level)) {
                    a.push(CodesScreen(a))
                },
                areaTile("Battery", R.drawable.ic_tt_battery, v?.let { "%.1f".format(it) } ?: Units.NO_VALUE, "V", battery.level, CarStatus.batteryNote(v)) {
                    a.push(BatteryScreen(a))
                },
                areaTile("Engine temp", R.drawable.ic_tt_coolant, t.number, t.unit, temp.level, CarStatus.coolantNote()) { a.push(LiveScreen(a)) },
                areaTile("Emissions test", R.drawable.ic_cloud, tested?.count { it.state == Readiness.State.COMPLETE }?.toString() ?: Units.NO_VALUE,
                    tested?.let { "/${it.size}" } ?: "", emissions.level, emissions.detail) { a.push(ReadinessScreen(a)) },
            )
            add(grid2(tiles, gap = 12)).gapAbove(dp(24))

            add(areaRow("Engine performance", R.drawable.ic_gauge, perf) { a.push(LiveScreen(a)) }).gapAbove(dp(12))
            // ABS, airbags, body: "Not checked yet" until they're read, so no codes elsewhere never reads as all fine
            val others = CarStatus.otherWarnings()
            val other = CarStatus.otherComputers(others)
            if (other != null) add(areaRow(other.name, other.iconRes, other) { a.push(CodesScreen(a)) }).gapAbove(dp(12))
            // no warnings: say what that covers, so it doesn't read as the whole car being fine
            if (CarStatus.scanned && CarStatus.allWarnings().isEmpty())
                add(note(CarStatus.checkedLine()).apply { setPadding(dp(8), 0, dp(8), 0) }).gapAbove(dp(8))

            val todos = todos(areas, other, others)
            val nothingKnown = areas.all { it.level == Level.UNKNOWN }
            // "What to do" only when there is something to do; nothing at all otherwise
            if (todos.isNotEmpty()) {
                add(sectionTitle("What to do", todos.size)).gapAbove(dp(24))
                add(vbox(8) { todos.forEach { add(todoCard(it)) } }).gapAbove(dp(4))
            } else if (nothingKnown && connected) add(
                button(if (a.scanning) "Checking…" else "Check my car", iconRes = R.drawable.ic_pulse) { if (!a.scanning) a.checkCar() }
            ).gapAbove(dp(24))
        }
    }

    private fun subtitle(connected: Boolean, checks: List<CheckRecord>): String = when {
        CarStatus.scanned -> checks.firstOrNull()?.let { "Checked ${dayTimeLabel(it.timeMs).replaceFirstChar { c -> c.lowercase() }}" } ?: "Checked today"
        connected -> "Live from your car"
        else -> "Connect your adapter to check"
    }

    private fun engineState(l: Level) = when (l) {
        Level.GOOD -> "No warnings"; Level.ATTENTION -> "Check soon"; Level.CRITICAL -> "See a mechanic today"; Level.UNKNOWN -> "Not checked yet"
    }

    private fun Ui.areaTile(label: String, iconRes: Int, value: String, unit: String, level: Level, state: String, onClick: () -> Unit): View =
        readingTile(label, iconRes, value, unit, level, null, text(state, 12f, CarStatus.textColor(level), Ui.Weight.MEDIUM, maxLines = 3), onClick).view

    /** Top view of the car (its body type's picture) with a dot and a tag on each area that needs a look, a line between them. */
    private fun Ui.carFromAbove(): View = LeaderFrame(c).apply {
        val engine = CarStatus.engineIssue(); val exhaust = CarStatus.exhaustIssue()
        val critical = CarStatus.overall() == Level.CRITICAL
        val engineColor = color(if (critical) R.color.red else R.color.amber)
        val top = Vehicles.current(c).top
        val carTop = 16; val carW = 160; val carH = 320
        // each tag sits level with its dot
        fun tagTop(at: PicturePoint) = dp(carTop + (at.y * carH).toInt() - 24)
        val picture = CarPaint.drawable(c, top.picture, top.paint, Vehicles.colour(c, Vehicles.currentId()))
        val car = CarView(c, picture, carW, carH).apply {
            if (engine) addDot(top.engine.x, top.engine.y, engineColor, 24)
            if (exhaust) addDot(top.exhaust.x, top.exhaust.y, color(R.color.amber), 24)
            contentDescription = "Your car from above" + when {
                engine && exhaust -> ". Warnings at the engine and the exhaust."
                engine -> ". Warning at the engine."
                exhaust -> ". Warning at the exhaust."
                else -> ""
            }
        }
        addView(car, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(carTop) })
        fun spot(at: PicturePoint) = { android.graphics.PointF(car.left + at.x * car.width, car.top + at.y * car.height) }
        if (engine) {
            val tag = calloutLabel("Engine", if (CarStatus.coolantLevel() == Level.CRITICAL && CarStatus.stored.isEmpty() && CarStatus.pending.isEmpty()) "Too hot"
                else CarStatus.plural(CarStatus.issueCount, "warning"), if (critical) R.color.red_text else R.color.amber_text) { a.push(CodesScreen(a)) }
            addView(tag, FrameLayout.LayoutParams(-2, -2, Gravity.END).apply { rightMargin = dp(8); topMargin = tagTop(top.engine) })
            link(tag, engineColor, 12, spot(top.engine))
        }
        if (exhaust) {
            val tag = calloutLabel("Exhaust", "Check soon", R.color.amber_text) { a.push(CodesScreen(a)) }
            addView(tag, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8); topMargin = tagTop(top.exhaust) })
            link(tag, color(R.color.amber), 12, spot(top.exhaust))
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(carTop + carH + 4))
    }

    /** A one-line area card: icon, name, its state in the level's colour, chevron. */
    private fun Ui.areaRow(title: String, iconRes: Int, area: CarStatus.Area, onClick: () -> Unit): View = hbox(12) {
        minimumHeight = dp(64)
        setPadding(dp(20), dp(12), dp(16), dp(12))
        background = pressable(shape(color(R.color.surface), 24f))
        add(icon(iconRes, R.color.text, 18))
        add(text(title, 15f), weight = 1f)
        // capped, so a long state ("Not reachable on this make") wraps instead of squeezing the title on a small phone
        add(text(area.detail, 12f, CarStatus.textColor(area.level), Ui.Weight.MEDIUM, maxLines = 2).apply {
            gravity = Gravity.END; maxWidth = (resources.displayMetrics.widthPixels * AREA_DETAIL_MAX_WIDTH).toInt()
        })
        add(icon(R.drawable.ic_chevron, R.color.muted, 16))
        contentDescription = "$title: ${area.detail}"
        isClickable = true; setOnClickListener { onClick() }
        Motion.pressable(this)
    }

    private fun Ui.calloutLabel(t: String, sub: String, fg: Int, onClick: () -> Unit): View = vbox(2) {
        background = pressable(shape(color(R.color.surface), 14f))
        lift()
        setPadding(dp(12), dp(8), dp(12), dp(8))
        add(text(t, 12f, weight = Ui.Weight.MEDIUM))
        add(text(sub, 12f, fg))
        contentDescription = "$t: $sub"
        isClickable = true; setOnClickListener { onClick() }
        Motion.pressable(this)
    }

    private fun todos(areas: List<CarStatus.Area>, other: CarStatus.Area?, others: List<Dtc>): List<Todo> {
        val out = mutableListOf<Todo>()
        val red = Triple(R.color.red_text, R.color.red_bg, R.color.red)
        val amber = Triple(R.color.amber_text, R.color.amber_bg, R.color.amber)
        val blue = Triple(R.color.blue_text, R.color.blue_bg, R.color.blue)
        fun todo(t: String, s: String, icon: Int, c: Triple<Int, Int, Int>, open: () -> Unit) { out += Todo(t, s, icon, c.first, c.second, c.third, open) }

        val codes = (CarStatus.stored + CarStatus.pending).distinct()
        if (CarStatus.coolantLevel() == Level.CRITICAL) todo("Stop and let the engine cool", "It's running too hot", R.drawable.ic_tt_coolant, red) { a.push(LiveScreen(a)) }
        else if (CarStatus.coolantLevel() == Level.ATTENTION) todo("Keep an eye on the temperature", "The engine is running warm", R.drawable.ic_tt_coolant, amber) { a.push(LiveScreen(a)) }
        val engineCodes = codes.filter { !it.startsWith("P04") }
        if (engineCodes.any(::isSeriousCode)) todo("See a mechanic today", "The engine isn't running smoothly", R.drawable.ic_tt_engine, red) { a.push(CodesScreen(a)) }
        else if (engineCodes.isNotEmpty()) todo("Get the engine checked", "In the next few weeks", R.drawable.ic_tt_engine, amber) { a.push(CodesScreen(a)) }
        if (codes.any { it.startsWith("P04") }) todo("Get the exhaust checked", "In the next few weeks", R.drawable.ic_cloud, amber) { a.push(CodesScreen(a)) }
        if (other != null && (other.level == Level.CRITICAL || other.level == Level.ATTENTION)) {
            val lit = others.any { CarStatus.otherCodeLevel(it) == Level.CRITICAL }
            todo("Get the ${CarStatus.systemWords(others.map { it.system })} checked", if (lit) "A warning light is on" else "Codes from their own computers",
                other.iconRes, if (other.level == Level.CRITICAL) red else amber) { a.push(CodesScreen(a)) }
        }
        val battery = areas[1]
        if (battery.level == Level.CRITICAL || battery.level == Level.ATTENTION)
            todo("Get the battery checked", CarStatus.batteryNote(), R.drawable.ic_tt_battery, if (battery.level == Level.CRITICAL) red else amber) { a.push(BatteryScreen(a)) }
        if (areas[3].level == Level.ATTENTION) todo("Ask a mechanic about the fuel mix", "The engine gets too much or too little fuel", R.drawable.ic_tt_fuel, amber) { a.push(LiveScreen(a)) }
        if (areas[4].level == Level.ATTENTION) todo("Drive normally for a few days", "Finishes the emissions test", R.drawable.ic_tt_road, blue) { a.push(ReadinessScreen(a)) }
        return out
    }

    private fun Ui.todoCard(t: Todo): View = hbox(12) {
        minimumHeight = dp(72)
        setPadding(dp(12), dp(12), dp(16), dp(12))
        background = pressable(shape(color(R.color.surface), 20f))
        add(iconTile(t.iconRes, t.fg, color(t.bg), 44, 18, 14f))
        add(vbox(2) {
            add(text(t.title, 15f, weight = Ui.Weight.MEDIUM))
            add(text(t.sub, 12f, R.color.muted))
        }, weight = 1f)
        add(dot(color(t.dot), 6))
        contentDescription = "${t.title}. ${t.sub}"
        isClickable = true; setOnClickListener { t.open() }
        Motion.pressable(this)
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.MIL, Ev.CODES, Ev.SCAN, Ev.CLEARED, Ev.VEHICLE, Ev.LIVE_PIDS, Ev.LIVE_RUNNING, Ev.CARS, Ev.HISTORY)

    // battery, temperature and fuel mix come from live readings
    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) { redrawNowAndThen() }

    // plus the areas' details (these carry the battery and temperature tiles' numbers, as shown)
    override fun shownKey(): Any = statusKey(a, CarStatus.areas())
}

// Battery ----------------------------------------------------------------------------------------

class BatteryScreen(a: MainActivity) : Screen(a) {
    private companion object {
        const val LO = 11.0
        const val HI = 15.5
        const val MODULE_VOLTAGE = 0x42
    }

    override fun build(): View = with(ui) {
        val v = CarStatus.batteryVolts()
        val running = (CarStatus.rpm() ?: 0.0) > 400
        val (level, state) = judge(v, running)
        val band = if (running) 13.7..14.7 else 12.4..12.9
        vbox(12) {
            add(header("Battery", { a.back() }))
            add(page(gap = 12) {
                add(card(pad = 24, gap = 16) {
                    add(hbox(12, center = false) {
                        add(hbox(4, center = false) {
                            gravity = Gravity.BOTTOM
                            add(text(v?.let { "%.1f".format(it) } ?: Units.NO_VALUE, 56f).apply { letterSpacing = -0.04f })
                            add(text("V", 20f, R.color.muted).apply { setPadding(0, 0, 0, dp(6)) })
                        }, weight = 1f)
                        add(vbox(4) {
                            gravity = Gravity.END
                            add(statusDot(state, if (level == Level.UNKNOWN) R.color.muted else CarStatus.fill(level), CarStatus.textColor(level)))
                            if (v != null) add(text(if (running) "Engine running" else "Engine off", 12f, R.color.muted))
                        })
                    })
                    add(TickBar(c, 24, 44).apply {
                        this.band = ((band.start - LO) / (HI - LO)).toFloat()..((band.endInclusive - LO) / (HI - LO)).toFloat()
                        flatBand = true
                        dimOutsideBand = level == Level.GOOD
                        bandOffColor = color(R.color.green_bg)
                        set(v?.let { ((it - LO) / (HI - LO)).toFloat() } ?: 0f, color(CarStatus.fill(level)))
                        if (intro) fillIn(200)
                    }.apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        contentDescription = (v?.let { "Battery %.1f volts. ".format(it) } ?: "") +
                            "Good range %.1f to %.1f volts.".format(band.start, band.endInclusive)
                    })
                    add(hbox {
                        add(text("11 V", 12f, R.color.muted), weight = 1f)
                        add(text("Good: %.1f–%.1f V".format(band.start, band.endInclusive), 12f, R.color.green_text, Ui.Weight.MEDIUM))
                        add(text("15.5 V", 12f, R.color.muted).apply { gravity = Gravity.END }, weight = 1f)
                    })
                    add(body(message(v, level, running), R.color.text_secondary))
                })

                // the latest reading with the engine off and with it running (last 15 minutes)
                val (off, on) = splitByEngine(v, running)
                add(grid2(listOf(stateTile("Engine off", off, false), stateTile("Engine running", on, true)), gap = 12))

                lastChecks()?.let { add(it) }

                val series = History.series(MODULE_VOLTAGE).map { it.value }
                if (series.size > 1) add(card(pad = 24, gap = 12) {
                    add(label("Last 15 minutes"))
                    add(SparkView(c).apply { set(series, LO, HI, color(R.color.ink), band, color(R.color.green_bg)) })
                })
            })
        }
    }

    /** Level and a word or two for a reading, by whether the engine is running (same limits as Home). */
    private fun judge(v: Double?, running: Boolean): Pair<Level, String> = when {
        v == null -> Level.UNKNOWN to "Not checked"
        running && v < 13.0 -> Level.ATTENTION to "Not charging"
        running && v > 15.0 -> Level.ATTENTION to "Charging too hard"
        running -> Level.GOOD to "Charging"
        v < 12.0 -> Level.CRITICAL to "Very low"
        v < 12.4 -> Level.ATTENTION to "Getting low"
        else -> Level.GOOD to "Healthy"
    }

    private fun message(v: Double?, level: Level, running: Boolean): String = when {
        v == null -> "Connect and check your car to read the battery."
        running && level == Level.GOOD -> "Charging well. Nothing to do."
        running && v < 13.0 -> "Your battery isn't charging. Get it checked soon, or the car may not start."
        running -> "It's charging too hard, which can wear the battery. Get the charging checked."
        level == Level.GOOD -> "Healthy. With the engine running it should read 13.7–14.7 V."
        level == Level.ATTENTION -> "Getting low. A longer drive tops it up. If this keeps happening, get the battery tested."
        else -> "Very low. The car may not start. Get the battery tested."
    }

    /**
     * The newest reading taken with the engine off and with it running, from the last 15 minutes
     * of live readings (engine running = more than 400 rpm at about the same moment), else the reading now.
     */
    private fun splitByEngine(now: Double?, running: Boolean): Pair<Double?, Double?> {
        val volts = History.series(MODULE_VOLTAGE)
        val rpms = History.series(Pids.RPM)
        fun runningAt(t: Long): Boolean? {
            if (rpms.isEmpty()) return null
            val i = rpms.binarySearch { it.timeMs.compareTo(t) }.let { if (it >= 0) it else (-it - 1).coerceAtMost(rpms.size - 1) }
            val near = listOfNotNull(rpms.getOrNull(i), rpms.getOrNull(i - 1)).minByOrNull { kotlin.math.abs(it.timeMs - t) } ?: return null
            return if (kotlin.math.abs(near.timeMs - t) <= 5_000) near.value > 400 else null
        }
        var off: Double? = null; var on: Double? = null
        for (s in volts.asReversed()) {
            when (runningAt(s.timeMs)) {
                true -> if (on == null) on = s.value
                false -> if (off == null) off = s.value
                null -> {}
            }
            if (off != null && on != null) break
        }
        if (running) on = on ?: now else off = off ?: now
        return off to on
    }

    private fun Ui.stateTile(label: String, v: Double?, running: Boolean): View {
        val (level, state) = judge(v, running)
        return vbox(12) {
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = shape(color(R.color.surface), 24f)
            add(text(label, 12f, R.color.muted))
            add(bigValue(v?.let { "%.1f".format(it) } ?: Units.NO_VALUE, "V"))
            add(text(if (v == null) (if (running) "Start the engine to see" else "Check with the engine off") else state,
                12f, if (v == null) R.color.muted else CarStatus.textColor(level), Ui.Weight.MEDIUM))
        }
    }

    /** The battery at each of the last six checks, as bars. Null when there are fewer than two. */
    private fun Ui.lastChecks(): View? {
        val checks = currentCarChecks().filter { it.batteryV != null }.take(6).reversed()
        if (checks.size < 2) return null
        val values = checks.map { it.batteryV!! }
        val lo = 11.5
        val hi = maxOf(13.0, values.max() + 0.2)
        val steady = values.max() - values.min() < 0.4 && values.all { it >= 12.4 }
        return card(pad = 24, gap = 16) {
            add(label("Your last checks"))
            add(hbox(8, center = false) {
                gravity = Gravity.BOTTOM
                minimumHeight = dp(120)
                checks.forEach { r ->
                    val x = r.batteryV!!
                    val barColor = when { x < 12.0 -> R.color.red; x < 12.4 -> R.color.amber; else -> R.color.green }
                    add(vbox(8) {
                        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                        add(View(c).apply { background = shape(color(barColor), 8f) },
                            height = (((x - lo) / (hi - lo)).coerceIn(0.06, 1.0) * 96).toInt())
                        add(text(SimpleDateFormat("d", Locale.getDefault()).format(Date(r.timeMs)), 12f, R.color.muted, center = true, maxLines = 1))
                    }, weight = 1f, height = ViewGroup.LayoutParams.MATCH_PARENT)
                }
                contentDescription = "Battery at each check: " + checks.joinToString { "%s %.1f volts".format(dayLabel(it.timeMs), it.batteryV) }
            })
            add(if (steady) text("Steady. No sign of wear.", 12f, R.color.green_text, Ui.Weight.MEDIUM)
                else note("Read at each check, with the engine on or off."))
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.VEHICLE, Ev.HISTORY, Ev.CARS)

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
                    add(card(pad = 24, gap = 16) {
                        add(iconTile(R.drawable.ic_cloud, R.color.blue_text, color(R.color.blue_bg), 44, 18, 14f))
                        add(text("Not checked yet", 20f, weight = Ui.Weight.MEDIUM))
                        add(body("Run a check to see if your car is ready for an emissions test.", R.color.text_secondary))
                        add(button("Check my car", iconRes = R.drawable.ic_pulse) { a.checkCar() })
                    })
                    return@page
                }
                val tested = r.second.filter { it.state != Readiness.State.NOT_SUPPORTED }
                val done = tested.count { it.state == Readiness.State.COMPLETE }
                val ready = done == tested.size
                add(card(pad = 24, gap = 16) {
                    add(hbox(12, center = false) {
                        add(bigValue("$done", "of ${tested.size} done", 56f), weight = 1f)
                        add(statusDot(if (ready) "Ready" else "Not ready yet", if (ready) R.color.green else R.color.amber,
                            if (ready) R.color.green_text else R.color.amber_text).apply { setPadding(0, dp(8), 0, 0) })
                    })
                    add(segments(tested.map { color(if (it.state == Readiness.State.COMPLETE) R.color.green else R.color.amber) }, intro))
                    add(body(if (ready) "Ready for an emissions test."
                        else "Your car tests itself as you drive. Drive normally for a few days, then check again.", R.color.text_secondary))
                })
                add(sectionTitle("Self-checks", tested.size).apply { setPadding(dp(8), dp(12), dp(8), 0) })
                add(listCard(tested.map { m ->
                    val ok = m.state == Readiness.State.COMPLETE
                    row(m.name, trailing = if (ok) "Done" else "Still running", trailingColorRes = if (ok) R.color.green_text else R.color.amber_text,
                        leading = iconTile(if (ok) R.drawable.ic_check else R.drawable.ic_clock, if (ok) R.color.green_text else R.color.amber_text,
                            color(if (ok) R.color.green_bg else R.color.amber_bg), 32, 14, 10f),
                        chevron = false, titleWeight = if (ok) Ui.Weight.REGULAR else Ui.Weight.MEDIUM)
                }))
                val unsupported = r.second.filter { it.state == Readiness.State.NOT_SUPPORTED }
                add(note((if (unsupported.isEmpty()) "" else "Not on this car: " + unsupported.joinToString { it.name.lowercase() } + ". ") +
                    "Clearing a warning restarts these checks.").apply { setPadding(dp(8), 0, dp(8), 0) })
            })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.VEHICLE, Ev.CLEARED)
}

// Codes (Engine area, and "All warning codes" for mechanics) -------------------------------------

class CodesScreen(a: MainActivity) : Screen(a) {
    private companion object {
        /** What each kind means, for the note under the list (urgency label, then the explanation). */
        val KIND_NOTES = linkedMapOf(
            Dtc.Kind.STORED to "Check soon: confirmed, seen more than once.",
            Dtc.Kind.PENDING to "Seen once: not confirmed yet. It may go away by itself.",
            Dtc.Kind.PERMANENT to "Stays until fixed: can't be cleared with a scanner. Goes away once your car confirms it's fixed.",
        )
    }

    override fun build(): View = with(ui) {
        // anything read here that can change must be in shownKey() (see statusKey), or the screen goes stale
        val connected = a.ctl.state == State.CONNECTED
        val emissions = CarStatus.warningList()
        val list = CarStatus.allWarnings()
        val scan = Session.computerScan
        val checks = currentCarChecks()
        val car = CodeCar.current()
        vbox(12) {
            add(header("Warning codes", { a.back() }))
            add(page {
                when {
                    !CarStatus.scanned && scan == null -> add(card(pad = 24, gap = 16) {
                        add(iconTile(R.drawable.ic_info, R.color.blue_text, color(R.color.blue_bg), 44, 18, 14f))
                        add(text("Not checked yet", 20f, weight = Ui.Weight.MEDIUM))
                        add(body(if (connected) "Run a check to see your warnings." else "Connect your adapter, then run a check.", R.color.text_secondary))
                    })
                    list.isEmpty() -> add(noWarningsCard("No warning codes."))
                    else -> {
                        // grouped by the part of the car, each code naming the computer that gave it
                        bySystem(list).forEach { (system, codes) ->
                            add(sectionTitle(system.label, codes.size).apply { setPadding(dp(8), dp(8), dp(8), 0) })
                            add(vbox(8) { codes.forEach { d -> add(warningCard(a, d, whenSeen(d, checks), showModule = true, car = car)) } })
                        }
                        val kinds = list.map { it.kind }.toSet()
                        add(note(KIND_NOTES.filterKeys { it in kinds }.values.joinToString(" ")).apply { setPadding(dp(8), 0, dp(8), 0) })
                        // offline, the other computers' codes are the last connection's read (kept like the VIN)
                        if (scan != null && !connected && list.any { CarStatus.isOtherComputer(it.address) })
                            add(note(FROM_LAST_CONNECTION).apply { setPadding(dp(8), 0, dp(8), 0) })
                    }
                }
                add(checkedCard(connected, scan, emissions))
                if (Session.modules.isNotEmpty()) add(card(pad = 24, gap = 0) {
                    add(label("Computers in your car that answered").apply { setPadding(0, 0, 0, dp(6)) })
                    Session.modules.forEach { m -> add(kv("${m.name} · ${m.address}", if (m.pidCount > 0) "${m.pidCount} readings" else "")) }
                })
                if (connected) add(vbox(8) {
                    setPadding(0, dp(12), 0, 0)
                    add(button(if (a.scanning) "Checking…" else "Check again", iconRes = R.drawable.ic_refresh) { if (!a.scanning) a.checkCar() })
                    if (emissions.any { it.kind != Dtc.Kind.PERMANENT }) {
                        add(plainButton("Clear warnings", R.color.red_text) { a.confirmClear() })
                        // a code clear (Mode 04) reaches only the engine and gearbox
                        if (list.any { CarStatus.isOtherComputer(it.address) }) add(note(CLEAR_REACH, R.color.muted).apply {
                            gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), 0)
                        })
                    }
                })
                else add(button("Connect adapter", iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) })
            })
        }
    }

    /**
     * Which computers were asked and how each answered, so "no codes" is never read as "all fine": the engine
     * and gearbox (the normal check), then each computer from the last "Check other computers", and the button
     * to read them (or why this car can't).
     */
    private fun Ui.checkedCard(connected: Boolean, scan: AllComputers.Scan?, emissions: List<Dtc>): View = card(pad = 24, gap = 0) {
        val lastConnection = scan != null && !connected
        add(label(if (lastConnection) "What was checked · last connection" else "What was checked").apply { setPadding(0, 0, 0, dp(6)) })
        // only the other computers read: the engine's own computer may be listed below with its codes, so this row
        // names the check that hasn't run rather than saying the engine wasn't checked
        val onlyOthersRead = !CarStatus.scanned && scan != null
        add(kv(if (onlyOthersRead) "Check my car (emissions codes)" else "Engine and gearbox", when {
            onlyOthersRead -> "Not run yet"
            !CarStatus.scanned -> "Not checked yet"
            emissions.isEmpty() -> "No codes"
            else -> CarStatus.plural(emissions.size, "code")
        }, if (CarStatus.scanned && emissions.isEmpty()) R.color.green_text else R.color.text))

        val notes = mutableListOf<String>()
        if (scan == null) {
            notes += a.ctl.otherComputersUnavailable
                ?: "The brakes, airbags, body and instruments have their own computers, which a normal check doesn't reach."
        } else {
            // the engine range's empty addresses are many and say nothing to a driver: counted, not listed
            val (silentEngine, shown) = scan.reports.partition {
                !CarStatus.isOtherComputer(it.computer.reply) && it.outcome == AllComputers.Outcome.NO_ANSWER
            }
            shown.forEach { r ->
                val n = scan.codes.count { it.address == r.computer.reply }
                val answered = r.outcome == AllComputers.Outcome.ANSWERED
                add(kv(r.computer.name, outcomeWords(r, n), when {
                    !answered -> R.color.muted
                    n == 0 -> R.color.green_text
                    else -> R.color.text
                }))
            }
            if (!scan.knowsMake) notes += "The ABS and airbags couldn't be reached: the app doesn't yet know where this make keeps them."
            if (shown.any { it.outcome != AllComputers.Outcome.ANSWERED })
                notes += "A computer that didn't answer wasn't checked, so its codes aren't known."
            if (silentEngine.isNotEmpty())
                notes += "${silentEngine.size} more ${if (silentEngine.size == 1) "address" else "addresses"} in the engine range " +
                    "didn't answer: most cars have only one or two computers there."
        }
        notes.forEach { add(note(it).apply { setPadding(0, dp(8), 0, 0) }) }

        // reading the other computers pauses live values for a few seconds, so it's never automatic
        if (connected && a.ctl.otherComputersUnavailable == null) {
            add(button(if (a.scanning) "Checking…" else if (scan == null) "Check other computers" else "Check them again", Ui.Btn.QUIET,
                iconRes = R.drawable.ic_wrench, height = 52) { if (!a.scanning) a.ctl.scanAllComputers() }).gapAbove(dp(16))
            add(note("ABS, airbags, body and instruments. Takes a few seconds; live readings pause meanwhile.").apply {
                gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0)
            })
        }
    }

    /** How a computer answered, in words: "No codes", "2 codes", "No answer", "Refused (…)". */
    private fun outcomeWords(r: AllComputers.Report, codes: Int): String = when {
        r.outcome != AllComputers.Outcome.ANSWERED -> r.text(codes).replaceFirstChar { it.uppercase() }
        codes == 0 -> "No codes"
        else -> CarStatus.plural(codes, "code")
    }

    // VEHICLE: the VIN arrives a moment after connecting, and gives maker-specific codes their meaning
    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.CODES, Ev.SCAN, Ev.CLEARED, Ev.MODULES, Ev.VEHICLE, Ev.HISTORY, Ev.CARS)

    override fun shownKey(): Any = statusKey(a)
}

// Warning detail ---------------------------------------------------------------------------------

/**
 * One warning in detail. [address] is the reply address of the computer it was read from with "Check other
 * computers" (null for the emissions scan's codes): such a code has no freeze frame, isn't in the saved checks,
 * and a code clear doesn't reach it.
 */
class FaultScreen(a: MainActivity, private val code: String, private val kind: Dtc.Kind, private val address: String? = null) : Screen(a) {
    private var showAllFreeze = false

    override fun build(): View = with(ui) {
        val list = CarStatus.allWarnings()
        val index = list.indexOfFirst { it.code == code && it.kind == kind && it.address == address }
        val dtc = list.getOrNull(index)
        val u = dtc?.let { urgencyOf(it) } ?: urgencyOf(code, kind)
        val fromComputer = address != null
        // the freeze frame is the engine's, from the emissions scan: never shown for a code read from one computer
        val freeze = Session.freezeFrame?.takeIf {
            !fromComputer && (it.code == code || (it.code == null && kind == Dtc.Kind.STORED)) && it.values.isNotEmpty()
        }
        val car = CodeCar.current()
        val info = car.info(code)
        val connected = a.ctl.state == State.CONNECTED
        vbox(12) {
            add(header(if (index >= 0 && list.size > 1) "Warning ${index + 1} of ${list.size}" else "Warning", { a.back() },
                right = roundButton(R.drawable.ic_share, "Share report") { a.share(reportText(a), "Share report") }))
            add(page(gap = 0) {
                // the warning in words
                add(vbox(12) {
                    setPadding(dp(8), dp(20), dp(8), 0)
                    add(hbox(8) {
                        add(text(dtc?.let { displayCode(it) } ?: code, 12f, weight = Ui.Weight.MEDIUM).apply {
                            background = shape(color(R.color.surface), 14f)
                            minHeight = dp(28); gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(12), 0, dp(12), 0); letterSpacing = 0.02f
                            setTextIsSelectable(true)
                        })
                        add(hbox(6) {
                            background = shape(color(u.bg), 14f)
                            minimumHeight = dp(28)
                            setPadding(dp(12), 0, dp(12), 0)
                            add(dot(color(u.dot), 6))
                            add(text(u.label, 12f, u.fg, Ui.Weight.MEDIUM, maxLines = 1))
                        })
                    })
                    makerLabel(info)?.let { add(text(it, 12f, R.color.muted, Ui.Weight.MEDIUM)) }
                    // a fallback ("… this code isn't in the app's list") is long and less certain: show it smaller
                    add(text(info.description.replaceFirstChar { it.uppercase() }, if (isQuietMeaning(info)) 20f else 32f,
                        if (isQuietMeaning(info)) R.color.text_secondary else R.color.text, Ui.Weight.MEDIUM, spacing = 1f).apply { letterSpacing = -0.02f })
                    if (info.fromList) add(note("From a code list, not the maker's own papers, so less certain. A mechanic can confirm it."))
                    if (!info.known) add(hbox {
                        add(link("Search the web for $code", R.color.blue_text) { a.searchWeb(code, car.make) })
                    })
                    add(body(explanation(fromComputer), R.color.text_secondary))
                })

                // how urgent
                add(card(pad = 24, gap = 16) {
                    val accent = if (u.step == 2) R.color.red else R.color.amber
                    add(segments((0..2).map { color(if (it == u.step) accent else R.color.tick_off) }))
                    add(hbox {
                        listOf("Can wait", "Check soon", "See a mechanic now").forEachIndexed { i, s ->
                            val on = i == u.step
                            add(text(s, 12f, if (on) (if (u.step == 2) R.color.red_text else R.color.amber_text) else R.color.muted,
                                if (on) Ui.Weight.MEDIUM else Ui.Weight.REGULAR).apply {
                                gravity = when (i) { 0 -> Gravity.START; 1 -> Gravity.CENTER; else -> Gravity.END }
                            }, weight = 1f)
                        }
                    })
                    add(vbox {
                        // the other computers' codes aren't in the saved checks: say which computer, and its light
                        if (fromComputer) {
                            // gone after a later read (an engine-range code a code scan has newer word on): no stale facts
                            if (dtc == null) fact("Now", "No longer reported")
                            else {
                                fact("Read from", dtc.module)
                                fact("Warning light", if (dtc.warningLightOn == true) "On" else "Off")
                            }
                        } else {
                            val seen = firstSeen(code, currentCarChecks())
                            fact("Found", seen?.let { dayTimeLabel(it) } ?: "Today")
                        }
                        fact("Safe to drive", when (u.step) { 2 -> "Drive gently"; 1 -> "Yes, for now"; else -> "Yes" })
                        fact("What to do", when {
                            u.step == 2 -> "See a mechanic today"
                            u.step == 1 -> "See a mechanic"
                            kind == Dtc.Kind.PENDING -> "Check again in a few days"
                            else -> "Nothing for now"
                        })
                    })
                }).gapAbove(dp(24))

                // the snapshot the car saved when the warning came on
                if (freeze != null) add(card(pad = 24, gap = 16) {
                    add(hbox(6) {
                        add(icon(R.drawable.ic_camera, R.color.muted, 14))
                        add(text("When the warning came on", 12f, R.color.muted), weight = 1f)
                        add(text("For your mechanic", 12f, R.color.muted))
                    })
                    val cells = freeze.values.map { (p, v) ->
                        val r = Units.live(p, v)
                        vbox(4) {
                            background = shape(color(R.color.surface2), 16f)
                            setPadding(dp(16), dp(12), dp(16), dp(12))
                            add(text(p.label, 12f, R.color.muted, maxLines = 1))
                            add(hbox(4, center = false) {
                                gravity = Gravity.BOTTOM
                                add(text(r.number, 20f, maxLines = 1).apply { letterSpacing = -0.02f })
                                if (r.unit.isNotEmpty()) add(text(r.unit, 12f, R.color.muted, maxLines = 1).apply { setPadding(0, 0, 0, dp(2)) })
                            })
                            contentDescription = "${p.label}: ${r.text}"
                        }
                    }
                    // four values are enough for most drivers; the rest stay one tap away for the mechanic
                    add(grid2(if (showAllFreeze) cells else cells.take(4), gap = 8))
                    if (cells.size > 4) add(button(if (showAllFreeze) "Show less" else "Show all ${cells.size}", Ui.Btn.QUIET, height = 44) {
                        showAllFreeze = !showAllFreeze; a.rerender()
                    })
                }).gapAbove(dp(12))

                add(vbox(8) {
                    add(button("Share with a mechanic", iconRes = R.drawable.ic_share) { a.share(reportText(a), "Share report") })
                    // a code clear (Mode 04) doesn't reach the ABS, airbag or body computers: no button that would promise it
                    if (CarStatus.isOtherComputer(address)) add(note(CLEAR_REACH).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), 0) })
                    else if (kind != Dtc.Kind.PERMANENT && connected) add(plainButton("Clear this warning", R.color.red_text) { a.confirmClear() })
                }).gapAbove(dp(24))
            })
        }
    }

    /** What this kind of warning means and what to do, in a sentence or two ([fromComputer]: read from one computer). */
    private fun explanation(fromComputer: Boolean): String = when (kind) {
        Dtc.Kind.STORED -> (if (fromComputer) "This computer has seen this more than once." else "Your car has seen this more than once.") +
            " Ask a mechanic to check it before replacing parts."
        Dtc.Kind.PENDING -> if (fromComputer) "Seen once, not confirmed yet. If it comes back, the computer will confirm it."
            else "Seen once, not confirmed yet. If it comes back, your car will confirm it."
        Dtc.Kind.PERMANENT -> "This stays until your car confirms the fix. It can't be cleared."
    }

    /** One line of the urgency card: label on the left, answer on the right, a hairline above. */
    private fun LinearLayout.fact(label: String, value: String) = with(ui) {
        add(divider(R.color.stroke))
        add(hbox(12) {
            minimumHeight = dp(44)
            add(text(label, 12f, R.color.muted), weight = 1f)
            add(text(value, 15f, weight = Ui.Weight.MEDIUM).apply { gravity = Gravity.END })
        })
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.FREEZE, Ev.STATE, Ev.VEHICLE, Ev.CODES, Ev.HISTORY, Ev.CARS)
}
