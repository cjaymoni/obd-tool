package com.obdreader.app

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.obdreader.app.CarStatus.Level
import com.obdreader.app.ObdController.State
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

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

    /** The code in a driver's words ([PlainTitles]; the mechanic's description when there's none). */
    fun describe(code: String): String = PlainTitles.of(info(code).description).replaceFirstChar { it.uppercase() }

    /** For a shared report: the driver's words, then the mechanic's name for the garage when it's different. */
    fun reportLine(code: String): String {
        val mechanic = info(code).description
        val plain = PlainTitles.of(mechanic)
        return if (plain == mechanic) plain.replaceFirstChar { it.uppercase() }
        else "${plain.replaceFirstChar { it.uppercase() }} (mechanic's name: $mechanic)"
    }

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
            lines += "• ${displayCode(d)} (${notes.joinToString(", ")}): ${car.reportLine(d.code)}"
        }
    }
    if (CarStatus.scanned) lines += CarStatus.checkedLine()
    lines += ""; lines += "Readings at the time:"
    CarStatus.batteryVolts()?.let { lines += "• Battery: %.1f V".format(it) }
    CarStatus.coolant()?.let { lines += "• Engine temperature: ${Units.temperature(it).text}" }
    Session.readiness?.second?.let { m ->
        val tested = m.filter { it.state != Readiness.State.NOT_SUPPORTED }
        lines += "• Emissions self-checks: ${tested.count { it.state == Readiness.State.COMPLETE }} of ${tested.size} ready"
    }
    lines += ""
    lines += "This shows what the car's computer reported during the check. It isn't a full inspection, " +
        "and a mechanic should confirm the cause of any issue."
    return lines.joinToString("\n")
}

/** How many issues a clear removes: every engine and gearbox code at once (Mode 04 can't pick one). */
fun clearableCount(): Int = Session.dtcList.filter { it.kind != Dtc.Kind.PERMANENT }.map { it.code }.distinct().size

/** The "Clear issues?" confirmation. Keeps the required safety points (see CLAUDE.md). */
fun MainActivity.confirmClear() = sheet { dismiss ->
    // a code clear (Mode 04) reaches the engine and gearbox only
    val n = clearableCount()
    val all = CarStatus.allWarnings().size
    vbox(16) {
        add(iconTile(R.drawable.ic_eraser, R.color.red_text, color(R.color.red_bg), 48, 22, 24f))
        add(title(if (n == all) "Clear all ${CarStatus.plural(n, "issue")}?" else "Clear ${CarStatus.plural(n, "issue")}?", 24f))
        add(body("This only turns off the engine light. It fixes nothing, and brake, airbag and body issues stay."))
        add(vbox(12) {
            background = shape(color(R.color.surface2), 8f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            fun point(iconRes: Int, iconColor: Int, s: String, bold: Boolean = false) = add(hbox(12, center = false) {
                add(icon(iconRes, iconColor, 18))
                add(text(s, 14f, weight = if (bold) Ui.Weight.MEDIUM else Ui.Weight.REGULAR, spacing = Ui.PARAGRAPH), weight = 1f)
            })
            point(R.drawable.ic_camera, R.color.red_text, "Deletes each issue’s snapshot, which a mechanic may want to see.")
            point(R.drawable.ic_cloud, R.color.red_text, "Resets the emissions self-checks, so the car may fail an emissions test for a few days.")
            point(R.drawable.ic_info, R.color.text, "Turn the key to ON, engine off.", bold = true)
        })
        add(hbox(12) {
            add(button("Keep issues", Ui.Btn.SECONDARY) { dismiss() }, weight = 1f)
            add(button("Clear ${CarStatus.plural(n, "issue")}", Ui.Btn.DANGER) { dismiss(); ctl.clearCodes() }, weight = 1f)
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
    // critical: solid red so it can't blend into the page; the rest on soft amber
    val (fg, bg) = if (alert.critical) R.color.on_alert to R.color.alert else R.color.amber_text to R.color.amber_bg
    val body = if (alert.critical) R.color.on_alert else R.color.text
    val aboutCodes = alert.kind == AlertKind.NEW_CODE || alert.kind == AlertKind.CHECK_ENGINE
    return hbox(12) {
        minimumHeight = dp(64)
        setPadding(dp(12), dp(8), dp(4), dp(8))
        add(FrameLayout(c).apply {
            background = shape(alpha(color(fg), 0.18f), 18f)
            addView(icon(R.drawable.ic_alert, fg, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        }, width = 36, height = 36)
        add(vbox(2) {
            // the controller's "New pending fault code" in the app's own word, as the Dashboard says it
            val title = if (alert.kind == AlertKind.NEW_CODE) (if (alert.message.lines().size > 1) "New issues found" else "New issue found") else alert.title
            add(text(title, 15f, fg, Ui.Weight.MEDIUM))
            add(text(alert.message, 13f, body, spacing = 1.1f))
            if (aboutCodes) add(text("See what it means", 12f, fg, Ui.Weight.MEDIUM).apply { setPadding(0, dp(4), 0, 0) })
        }, weight = 1f)
        add(FrameLayout(c).apply {
            addView(icon(R.drawable.ic_close, fg, 16), FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
            background = pressable(shape(0, 24f), onDark = alert.critical)
            contentDescription = "Dismiss: ${alert.title}"
            isClickable = true; setOnClickListener { a.ctl.dismissAlert(alert.kind) }
        }, width = 48, height = 48)
        background = if (aboutCodes) pressable(shape(color(bg), Ui.CARD_RADIUS), onDark = alert.critical) else shape(color(bg), Ui.CARD_RADIUS)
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

/** A code's urgency as a list says it: "Seen once" adds when to look again. */
fun urgencyLine(u: Urgency): String = if (u == SEEN_ONCE) "Seen once · check again in a few days" else u.label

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
    a.ctl.state, Session.isDemo, Session.bridgeBusy, a.ctl.isLive, a.checking, a.autoConnectFailed, a.ctl.lastAdapterName(),
    a.ctl.otherComputersUnavailable,
    // the car on screen
    a.ctl.currentCar, a.ctl.unsavedCarConnected, a.carName, Session.vin,
    Vehicles.current(a), Vehicles.currentColour(a), a.ctl.units,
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
    val meaning = PlainTitles.of(info.description).replaceFirstChar { it.uppercase() }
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
        background = pressable(shape(color(R.color.surface), Ui.CARD_RADIUS))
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
    background = shape(color(R.color.surface), Ui.CARD_RADIUS)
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
        background = pressable(shape(color(R.color.surface), Ui.CARD_RADIUS))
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

/**
 * Home: the car's name and connection, then either a first-time view (nothing checked yet), the car from above
 * with a pill on each part that has issues and the headline, or, with no issues, the car from the side; then Check
 * again, Live view and Dashboard, the reading cards and every area of the car (with "See all N issues", which
 * opens Issues). It's also where the Health tab's areas now live.
 */
class HomeScreen(a: MainActivity) : Screen(a) {
    override val navTab = MainActivity.TAB_HOME

    /** A reading card that live values update in place: its number and tick bar. */
    private class LiveTile(val value: TextView, val unit: TextView, val bar: TickBar, val level: (Double) -> Level, val fraction: (Double) -> Float) {
        /** The number and its unit turn red together when the reading is critical. */
        fun tint(l: Level) {
            val red = l == Level.CRITICAL
            value.setTextColor(value.context.getColor(if (red) R.color.red_text else R.color.text))
            unit.setTextColor(unit.context.getColor(if (red) R.color.red_text else R.color.muted))
        }
    }
    private val liveTiles = mutableMapOf<Int, LiveTile>()

    override fun build(): View = with(ui) {
        // anything read here that can change must be in shownKey() (see statusKey), or the screen goes stale
        liveTiles.clear()
        val checks = currentCarChecks()
        val all = CarStatus.allWarnings()
        val checked = CarStatus.scanned || Session.computerScan != null
        page(gap = 0) {
            add(carHeader(checked))
            alertBanners(a)?.let { add(it).gapAbove(dp(12)) } // driving alerts first: they can need action now
            autoConnectNotice()?.let { add(it).gapAbove(dp(12)) }
            if (!checked) firstTime(this, checks)
            else {
                val parts = CarStatus.parts(all)
                val withIssues = parts.filter { it.level == Level.CRITICAL || it.level == Level.ATTENTION }
                if (withIssues.isEmpty() && all.isEmpty()) add(noIssues(checks)).gapAbove(dp(8))
                else {
                    add(carMap(withIssues)).gapAbove(dp(16))
                    add(headline(all)).gapAbove(dp(12))
                }
                add(checkButton(checks)).gapAbove(dp(20))
                add(driveButtons()).gapAbove(dp(12))
                add(readingCards()).gapAbove(dp(12))
                if (all.isNotEmpty()) add(seeAllIssues(all.size), width = ViewGroup.LayoutParams.WRAP_CONTENT).gapAbove(dp(16))
                add(listCard(areaRows(parts))).gapAbove(if (all.isEmpty()) dp(16) else 0)
            }
        }
    }

    /** One line: the car's name (tap to switch car) on the left, and the adapter's state in a pill on the right. */
    private fun Ui.carHeader(checked: Boolean): View = hbox(12) {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        val car = ObdController.currentCar
        val name = car?.name ?: a.carName.ifEmpty { if (Session.isDemo) "Demo car" else "Your car" }
        val conn = connection()
        // the name shrinks with "…" before the arrow or the pill is pushed out: a row that only wraps its content
        // gives the name what's left, and no more
        add(FrameLayout(c).apply {
            addView(hbox(6) {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(8), 0, dp(8), 0)
                makerLogo(car?.make, 22)?.let { add(it) }
                add(text(name, 20f, weight = Ui.Weight.MEDIUM, maxLines = 1).apply { letterSpacing = -0.01f },
                    weight = 1f, width = ViewGroup.LayoutParams.WRAP_CONTENT)
                add(icon(R.drawable.ic_chevron, R.color.text, 16).apply { rotation = 90f })
            }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL))
            isClickable = true
            contentDescription = "$name. Switch car"
            setOnClickListener { a.push(ChooseCarScreen(a)) }
            setOnLongClickListener { a.openDevMenu(); true }
        }, weight = 1f)
        // first time, the page below says what to do, so the header keeps to the car's name
        if (checked || a.ctl.state != State.OFFLINE) add(hbox(6) {
            background = shape(color(conn.bg), 999f)
            setPadding(dp(12), 0, dp(12), 0)
            minimumHeight = dp(32)
            add(dot(color(conn.dot), 8))
            add(text(conn.label, 13f, conn.text, Ui.Weight.MEDIUM, maxLines = 1))
        })
    }

    /** What the car is doing or when it was last checked, for the line under the result; null when there's nothing to say. */
    private fun lastCheckLine(checks: List<CheckRecord>): String? = when {
        a.ctl.unsavedCarConnected -> "Not saved yet"
        a.checking -> "Checking now"
        else -> checks.firstOrNull()?.let { "Last check ${dayTimeLabel(it.timeMs).replaceFirstChar { c -> c.lowercase() }}" }
    }

    /** The adapter's state in a word or two, with its pill's dot, text and background colours. */
    private class Connection(val label: String, val dot: Int, val text: Int, val bg: Int)

    private fun connection(): Connection = when {
        a.ctl.state == State.CONNECTING -> Connection("Connecting…", R.color.amber, R.color.amber_text, R.color.amber_bg)
        a.ctl.state == State.OFFLINE -> Connection("Not connected", R.color.muted, R.color.muted, R.color.surface)
        Session.bridgeBusy -> Connection("Laptop in use", R.color.blue, R.color.blue_text, R.color.blue_bg)
        Session.isDemo -> Connection("Demo running", R.color.blue, R.color.blue_text, R.color.blue_bg)
        else -> Connection("Connected", R.color.green, R.color.green_text, R.color.green_bg)
    }

    /** Nothing checked on this connection yet: the car faded, what to do, and the one button that does it. */
    private fun Ui.firstTime(page: LinearLayout, checks: List<CheckRecord>) = with(page) {
        val ready = a.ctl.state == State.CONNECTED
        val before = checks.isNotEmpty()
        val top = Vehicles.current(c).top
        add(FrameLayout(c).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(ImageView(c).apply {
                setImageDrawable(Pictures.drawable(c, top.pictures[Vehicles.currentColour(c)]))
                scaleType = ImageView.ScaleType.FIT_XY
                alpha = 0.45f
            }, FrameLayout.LayoutParams(dp(120), dp(240), Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8) })
        }, height = 256).gapAbove(dp(12))
        add(text(when { !ready -> "Let’s check your car"; before -> "Ready to check again"; else -> "Ready for a first check" }, 22f, weight = Ui.Weight.MEDIUM, center = true)
            .apply { letterSpacing = -0.01f }).gapAbove(dp(16))
        val sub = when {
            ready && CarStatus.lightOnUnread -> "Your check-engine light is on. Check your car to see why."
            ready && before -> "Check again to see how your car is doing now."
            ready -> "We’ll check the engine, gearbox, brakes, airbags, battery and exhaust, and tell you what we find."
            else -> "Plug in the adapter to see how your car is doing."
        }
        add(text(sub, 14f, R.color.muted, center = true, spacing = 1.1f).apply { setPadding(dp(24), 0, dp(24), 0) }).gapAbove(dp(8))
        lastCheckLine(checks)?.let { add(text(it, 12f, R.color.muted, center = true)).gapAbove(dp(8)) }
        if (ready) {
            add(checkButton(checks)).gapAbove(dp(24))
            add(driveButtons()).gapAbove(dp(12))
        } else {
            add(listCard(CONNECT_STEPS.mapIndexed { i, s -> stepRow(i + 1, s) })).gapAbove(dp(20))
            add(button("Connect adapter", Ui.Btn.BRAND, iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) }).gapAbove(dp(16))
        }
    }

    private fun Ui.stepRow(n: Int, s: String): View = hbox(12) {
        minimumHeight = dp(52)
        setPadding(0, dp(12), 0, dp(12))
        add(FrameLayout(c).apply {
            background = shape(color(R.color.bg), 12f)
            addView(text(n.toString(), 12f, weight = Ui.Weight.MEDIUM, center = true), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }, width = 24, height = 24)
        add(text(s, 14f, spacing = 1.1f), weight = 1f)
    }

    /** "Run diagnostics" the first time, "Check again" after; it opens the check's progress. */
    private fun Ui.checkButton(checks: List<CheckRecord>): View {
        val first = checks.isEmpty() && !CarStatus.scanned
        return button(if (a.checking) "Checking…" else if (first) "Run diagnostics" else "Check again", Ui.Btn.BRAND, iconRes = R.drawable.ic_diagnostics) {
            a.checkCar()
        }
    }

    private fun Ui.driveButtons(): View = hbox(12) {
        add(button("Live view", Ui.Btn.SECONDARY, R.drawable.ic_pulse, height = 52) { a.push(LiveScreen(a)) }, weight = 1f)
        add(button("Dashboard", Ui.Btn.SECONDARY, R.drawable.ic_gauge, height = 52) { a.push(DashboardScreen(a)) }, weight = 1f)
    }

    /** The car from above with a dot and a pill on each part that has issues ([withIssues]); the rest aren't shown. */
    private fun Ui.carMap(withIssues: List<CarStatus.PartStatus>): View {
        val top = Vehicles.current(c).top
        val map = CarMapView(c, Pictures.drawable(c, top.pictures[Vehicles.currentColour(c)]))
        withIssues.forEach { p ->
            val (at, right, name) = when (p.part) {
                CarStatus.Part.ENGINE -> Triple(top.engine, false, "Engine")
                CarStatus.Part.GEARBOX -> Triple(PicturePoint(0.5f, 0.42f), true, "Gearbox")
                CarStatus.Part.OTHERS -> Triple(PicturePoint(0.22f, 0.55f), false, "Brakes and airbags")
                CarStatus.Part.EXHAUST -> Triple(PicturePoint(0.6f, top.exhaust.y), true, "Exhaust")
            }
            val open = { a.push(CodesScreen(a)) }
            map.add(CarMapView.Spot(at.x, at.y, right, color(CarStatus.fill(p.level)), mapPill(name, p, open)))
        }
        map.contentDescription = "Your car seen from above"
        return map
    }

    /**
     * A part's pill: its number of issues in a circle of their colour, then its name, on one line. A part that's
     * an issue without codes (the engine too hot) gets "!" in the circle.
     */
    private fun Ui.mapPill(name: String, p: CarStatus.PartStatus, onClick: () -> Unit): View = hbox(6) {
        minimumHeight = dp(36)
        setPadding(dp(9), 0, dp(14), 0)
        background = pressable(shape(color(R.color.surface), 18f))
        lift(4)
        add(text(if (p.codes.isEmpty()) "!" else p.codes.size.toString(), 11f, R.color.on_status, Ui.Weight.MEDIUM, center = true).apply {
            minWidth = dp(18); minHeight = dp(18)
            setPadding(dp(5), 0, dp(5), 0)
            background = shape(color(CarStatus.fill(p.level)), 9f)
        })
        add(text(name, 12f, weight = Ui.Weight.MEDIUM, maxLines = 1), weight = 1f, width = ViewGroup.LayoutParams.WRAP_CONTENT)
        contentDescription = "$name: ${p.note}"
        isClickable = true; setOnClickListener { onClick() }
        Motion.pressable(this)
    }

    /** No issues: the car from the side on a soft floor shadow, then a green tick, "No issues found" and the last check. */
    private fun Ui.noIssues(checks: List<CheckRecord>): View = vbox {
        setPadding(dp(20), dp(20), dp(20), dp(20))
        add(FrameLayout(c).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(View(c).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(alpha(color(R.color.text), 0.07f))
                }
            }, FrameLayout.LayoutParams(-1, dp(26)).apply { topMargin = dp(178); leftMargin = dp(36); rightMargin = dp(36) })
            val side = Vehicles.current(c).side[Vehicles.currentColour(c)]
            val car = ImageView(c).apply {
                setImageDrawable(Pictures.drawable(c, side, c.resources.displayMetrics.widthPixels))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            addView(car, FrameLayout.LayoutParams(-1, -1))
            if (intro) Motion.slideIn(car)
        }, height = 212)
        add(hbox(12) {
            add(FrameLayout(c).apply {
                background = shape(color(R.color.green), 20f)
                addView(icon(R.drawable.ic_mark_ok, R.color.on_status, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            }, width = 40, height = 40)
            add(vbox(2) {
                add(text("No issues found", 17f, R.color.green_text, Ui.Weight.MEDIUM))
                lastCheckLine(checks)?.let { add(text(it, 13f, R.color.muted)) }
            }, weight = 1f)
        }).gapAbove(dp(16))
    }

    /** Above Car areas when there are issues: "See all 3 issues ›" on the left, which opens Issues. */
    private fun Ui.seeAllIssues(n: Int): View = hbox(2) {
        minimumHeight = dp(48)
        setPadding(dp(8), 0, dp(8), 0)
        val s = if (n == 1) "See 1 issue" else "See all $n issues"
        add(text(s, 13f, R.color.muted, Ui.Weight.MEDIUM, maxLines = 1))
        add(icon(R.drawable.ic_chevron, R.color.muted, 14))
        contentDescription = s
        isClickable = true; setOnClickListener { a.push(CodesScreen(a)) }
    }

    /** One line under the map: how many issues need a mechanic today, or that there are none. */
    private fun Ui.headline(all: List<Dtc>): View {
        val serious = all.count { CarStatus.codeLevel(it) == Level.CRITICAL }
        val (s, level) = when {
            serious > 0 -> "${CarStatus.plural(serious, "issue")} ${if (serious == 1) "needs" else "need"} a mechanic today" to Level.CRITICAL
            all.isNotEmpty() -> "${CarStatus.plural(all.size, "issue")} to check soon" to Level.ATTENTION
            CarStatus.coolantLevel() == Level.CRITICAL -> "Engine is too hot" to Level.CRITICAL
            else -> "No issues" to Level.GOOD
        }
        return text(s, 17f, CarStatus.textColor(level), Ui.Weight.MEDIUM, center = true).apply { letterSpacing = -0.01f }
    }

    /** Battery, engine temperature, and fuel and oil temperature when the car reports them, as cards of two. */
    private fun Ui.readingCards(): View {
        val reports = Session.activePids.map { it.pid }.toSet()
        val cards = mutableListOf<View>()
        val v = CarStatus.batteryVolts()
        cards += readingCard(0x42, "Battery", R.drawable.ic_tt_battery, v, { "%.1f".format(it) }, "V", null,
            { CarStatus.batteryLevel(it) }, { ((it - 11) / 4.5).toFloat() }) { a.push(BatteryScreen(a)) }
        cards += readingCard(0x05, "Engine temp", R.drawable.ic_tt_coolant, CarStatus.coolant(), { Units.temperature(it).number },
            Units.temperature(CarStatus.coolant()).unit, null, { CarStatus.coolantLevel(it) }, { ((it - 40) / 80).toFloat() }) { a.push(LiveScreen(a)) }
        val fuel = CarStatus.fuel()
        if (0x2F in reports || fuel != null) cards += readingCard(0x2F, "Fuel", R.drawable.ic_tt_fuel, fuel, { Units.number(it) }, "%",
            a.ctl.rangeKm?.let { "· ${Units.distance(it, decimals = 0).text} left" }, { CarStatus.fuelLevel(it) }, { (it / 100).toFloat() }) { a.push(DashboardScreen(a)) }
        val oil = CarStatus.oil()
        if (0x5C in reports || oil != null) cards += readingCard(0x5C, "Oil temp", R.drawable.ic_oil, oil, { Units.temperature(it).number },
            Units.temperature(oil).unit, null, { CarStatus.oilLevel(it) }, { ((it - 40) / 100).toFloat() }) { a.push(LiveScreen(a)) }
        return grid2(cards, gap = 12)
    }

    private fun Ui.readingCard(
        pid: Int, label: String, iconRes: Int, value: Double?, format: (Double) -> String, unit: String, extra: String?,
        level: (Double) -> Level, fraction: (Double) -> Float, onClick: () -> Unit,
    ): View = vbox(12) {
        setPadding(dp(20), dp(20), dp(20), dp(20))
        background = pressable(shape(color(R.color.surface), Ui.CARD_RADIUS))
        add(hbox(6) {
            add(icon(iconRes, R.color.muted, 14))
            add(text(label, 12f, R.color.muted, maxLines = 1), weight = 1f)
        })
        val l = value?.let(level) ?: Level.UNKNOWN
        val number = text(value?.let(format) ?: Units.NO_VALUE, 27f).apply { letterSpacing = -0.03f }
        val unitTv = text(unit, 13f, maxLines = 1).apply { setPadding(0, 0, 0, dp(3)) }
        add(hbox(4, center = false) {
            gravity = Gravity.BOTTOM
            add(number)
            add(unitTv)
            if (extra != null) add(text(extra, 12f, R.color.muted, maxLines = 1).apply { setPadding(0, 0, 0, dp(3)) }, weight = 1f)
        }).apply { (layoutParams as ViewGroup.MarginLayoutParams).topMargin = -dp(6) }
        val bar = TickBar(c, 14, 15).apply { set(value?.let(fraction) ?: 0f, color(CarStatus.fill(l))) }
        add(bar)
        if (intro) bar.fillIn(260)
        liveTiles[pid] = LiveTile(number, unitTv, bar, level, fraction).also { it.tint(l) }
        contentDescription = "$label, ${value?.let(format) ?: "no reading"} $unit"
        isClickable = true; setOnClickListener { onClick() }
        Motion.pressable(this)
    }

    /** Engine, exhaust, gearbox, brakes and body, and the emissions self-checks, each with its state. */
    private fun Ui.areaRows(parts: List<CarStatus.PartStatus>): List<View> =
        parts.map { p -> areaRow(p.part.label, p.part.iconRes, p.note, p.level) { a.push(CodesScreen(a)) } } +
            (CarStatus.readinessNote() ?: (Level.UNKNOWN to "Not checked yet")).let { (level, note) ->
                areaRow("Emissions self-checks", R.drawable.ic_cloud, note, level) { a.push(ReadinessScreen(a)) }
            }

    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) {
        // the map's states depend on live readings (temperature, battery): redraw now and then
        if (redrawNowAndThen()) return
        val v = value ?: return
        val tile = liveTiles[pid.pid] ?: return
        val level = tile.level(v)
        tile.value.text = when (pid.pid) {
            0x42 -> "%.1f".format(v)
            0x2F -> Units.number(v)
            else -> Units.temperature(v).number
        }
        tile.tint(level)
        tile.bar.set(tile.fraction(v), ui.color(CarStatus.fill(level)))
    }

    override fun refreshesOn(e: Ev) =
        e in setOf(Ev.STATE, Ev.MIL, Ev.CODES, Ev.SCAN, Ev.CLEARED, Ev.VEHICLE, Ev.BRIDGE, Ev.LIVE_PIDS, Ev.ALERTS, Ev.CARS, Ev.HISTORY)

    // the reading cards' numbers are left out: onLiveValue updates them in place
    override fun shownKey(): Any = statusKey(a, CarStatus.oilLevel(), CarStatus.fuelLevel(), a.ctl.rangeKm?.roundToInt())

    /**
     * The app connects to the last adapter by itself when it opens. Away from the car that can take
     * 20–40 s, so offer Cancel; and if it fails, say so, since nothing else would.
     */
    private fun Ui.autoConnectNotice(): View? = when {
        a.ctl.state == State.CONNECTING && !Session.isDemo -> hbox(10) {
            background = shape(color(R.color.blue_bg), Ui.CARD_RADIUS)
            setPadding(dp(16), dp(4), dp(8), dp(4))
            add(text("Connecting to ${a.ctl.lastAdapterName() ?: "your adapter"}…", 15f, R.color.blue_text, spacing = Ui.PARAGRAPH), weight = 1f)
            add(link("Cancel", R.color.blue_text) { a.ctl.disconnect() }.apply { setPadding(dp(8), 0, dp(8), 0) })
        }
        a.autoConnectFailed && a.ctl.state == State.OFFLINE -> hbox(10) {
            background = shape(color(R.color.amber_bg), Ui.CARD_RADIUS)
            setPadding(dp(16), dp(4), dp(8), dp(4))
            add(text("Couldn't reach ${a.ctl.lastAdapterName() ?: "your adapter"}. Is it plugged in, with the key ON?", 15f, R.color.amber_text, spacing = Ui.PARAGRAPH), weight = 1f)
            add(link("Try again", R.color.amber_text) { a.push(ConnectScreen(a)) }.apply { setPadding(dp(8), 0, dp(8), 0) })
        }
        else -> null
    }


}

/** A section's title, with an optional link on the right ("See all 3 ›"). */
fun Ui.sectionHead(t: String, link: String? = null, onLink: (() -> Unit)? = null): View = hbox {
    minimumHeight = dp(48)
    add(text(t, 15f, weight = Ui.Weight.MEDIUM).apply { setPadding(dp(8), 0, dp(8), 0) }, weight = 1f)
    if (link != null && onLink != null) add(hbox(2) {
        minimumHeight = dp(48)
        setPadding(dp(8), 0, dp(8), 0)
        add(text(link, 13f, R.color.muted, Ui.Weight.MEDIUM, maxLines = 1))
        add(icon(R.drawable.ic_chevron, R.color.muted, 14))
        contentDescription = link
        isClickable = true; setOnClickListener { onLink() }
    })
}

/** One issue as a list row: what it means and how urgent (in its colour); it opens the issue. */
fun Ui.issueRow(a: MainActivity, d: Dtc, car: CodeCar, detailed: Boolean = false): View {
    val u = urgencyOf(d)
    val info = car.info(d.code)
    val meaning = PlainTitles.of(info.description).replaceFirstChar { it.uppercase() }
    val line = urgencyLine(u)
    val where = if (detailed && CarStatus.isOtherComputer(d.address)) d.system.label else null
    return hbox(12) {
        minimumHeight = dp(64)
        setPadding(0, dp(12), 0, dp(12))
        if (detailed) add(icon(codeIcon(d.code), R.color.text, 18))
        add(vbox(4) {
            add(text(meaning, 15f, if (isQuietMeaning(info)) R.color.text_secondary else R.color.text, spacing = 1.05f))
            add(text(android.text.SpannableStringBuilder(line).apply {
                setSpan(android.text.style.ForegroundColorSpan(color(u.fg)), 0, line.length, 0)
                setSpan(FontSpan(medium), 0, line.length, 0)
                if (detailed) append(listOfNotNull(displayCode(d), where).joinToString(" · ", prefix = " · "))
            }, 12f, R.color.muted, spacing = 1.1f))
        }, weight = 1f)
        add(icon(R.drawable.ic_chevron, R.color.muted, 16))
        contentDescription = "$meaning. $line" + if (detailed) ". ${displayCode(d)}" else ""
        background = pressable(shape(Color.TRANSPARENT, 8f))
        isClickable = true; setOnClickListener { a.push(FaultScreen(a, d.code, d.kind, d.address)) }
    }
}

/** An area of the car as a list row: its icon, name and state in its colour. */
/** One car area: icon, name, and its state beside the arrow. */
fun Ui.areaRow(title: String, iconRes: Int, status: String, level: Level, onClick: (() -> Unit)?): View = hbox(12) {
    minimumHeight = dp(54)
    setPadding(0, dp(12), 0, dp(12))
    add(icon(iconRes, R.color.text, 20))
    add(text(title, 15f), weight = 1f)
    add(text(status, 12f, CarStatus.textColor(level), Ui.Weight.MEDIUM, maxLines = 1))
    if (onClick != null) {
        add(icon(R.drawable.ic_chevron, R.color.muted, 16))
        background = pressable(shape(Color.TRANSPARENT, 8f))
        isClickable = true; setOnClickListener { onClick() }
    }
    contentDescription = "$title. $status"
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
                    if (level != Level.GOOD) add(body(message(v, level, running), R.color.text_secondary))
                })

                // the latest reading with the engine running and with it off (last 15 minutes)
                val (off, on) = splitByEngine(v, running)
                add(listCard(listOf(engineRow("Engine running", on, true), engineRow("Engine off", off, false))))

                lastChecks()?.let { add(it) }

                val series = History.series(MODULE_VOLTAGE).map { it.value }
                if (series.size > 1) add(lastMinutes(series, v, band))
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

    /** "Engine running   14.2 V", or what to do to get the reading. */
    private fun Ui.engineRow(label: String, v: Double?, running: Boolean): View {
        if (v == null) return vbox(2) {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(0, dp(12), 0, dp(12))
            add(text("$label: not read yet", 15f, weight = Ui.Weight.MEDIUM))
            add(text(if (running) "Start the engine and we read it in a few seconds."
                else "We read it when you connect before starting the engine.", 12f, R.color.muted, spacing = 1.2f))
        }
        val (level, state) = judge(v, running)
        return hbox(12) {
            minimumHeight = dp(64)
            setPadding(0, dp(12), 0, dp(12))
            add(text(label, 15f, weight = Ui.Weight.MEDIUM), weight = 1f)
            add(text("%.1f V".format(v), 20f, if (level == Level.GOOD) R.color.text else CarStatus.textColor(level), maxLines = 1)
                .apply { letterSpacing = -0.02f })
            contentDescription = "$label: %.1f volts, %s".format(v, state.lowercase())
        }
    }

    /** The battery at each of the last three checks, as bars on the same 11–15.5 V scale. Null when there are fewer than two. */
    private fun Ui.lastChecks(): View? {
        val checks = currentCarChecks().filter { it.batteryV != null }.take(3).reversed()
        if (checks.size < 2) return null
        val low = checks.minOf { it.batteryV!! }
        val (level, word) = when {
            low < 12.0 -> Level.CRITICAL to "Very low at a check"
            low < 12.4 -> Level.ATTENTION to "Low at a check"
            low >= 13.7 -> Level.GOOD to "Charging well"
            else -> Level.GOOD to "Healthy"
        }
        val today = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())
        fun whenLabel(ms: Long): String {
            val day = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date(ms))
            return SimpleDateFormat(if (day == today) "HH:mm" else "d MMM", Locale.getDefault()).format(Date(ms))
        }
        return card(pad = 24, gap = 16) {
            add(hbox(12) {
                add(label("Your last checks"), weight = 1f)
                add(statusDot(word, CarStatus.fill(level), CarStatus.textColor(level)))
            })
            add(hbox(8, center = false) {
                gravity = Gravity.BOTTOM
                minimumHeight = dp(120)
                checks.forEach { r ->
                    val x = r.batteryV!!
                    val barColor = when { x < 12.0 -> R.color.red; x < 12.4 -> R.color.amber_bar; else -> R.color.green }
                    add(vbox(8) {
                        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                        add(View(c).apply { background = shape(color(barColor), 8f) },
                            height = (((x - LO) / (HI - LO)).coerceIn(0.06, 1.0) * 110).toInt())
                        add(text("${whenLabel(r.timeMs)}\u00A0· %.1f\u00A0V".format(x), 12f, R.color.muted, center = true, spacing = 1.2f))
                    }, weight = 1f, height = ViewGroup.LayoutParams.MATCH_PARENT)
                }
                contentDescription = "Battery at each check: " + checks.joinToString { "%s, %.1f volts".format(whenLabel(it.timeMs), it.batteryV) } + ". $word."
            })
        }
    }

    /** The last 15 minutes as a line over the good band, with its scale, its time span and a key. */
    private fun Ui.lastMinutes(series: List<Double>, now: Double?, band: ClosedFloatingPointRange<Double>): View = card(pad = 24, gap = 12) {
        add(hbox(12) {
            add(label("Last 15 minutes"), weight = 1f)
            if (now != null) add(text("Now %.1f V".format(now), 15f, weight = Ui.Weight.MEDIUM, maxLines = 1))
        })
        add(hbox(8, center = false) {
            add(vbox {
                minimumWidth = dp(40)
                gravity = Gravity.END
                val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
                add(text("15.5\u00A0V", 12f, R.color.muted, maxLines = 1), width = wrap)
                add(View(c), weight = 1f, width = 1)
                add(text("11\u00A0V", 12f, R.color.muted, maxLines = 1), width = wrap)
            }, height = 96)
            add(SparkView(c).apply {
                set(series, LO, HI, color(R.color.ink), band, color(R.color.green_bg))
                bandEdgeColor = color(R.color.green)
            }, weight = 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Battery over the last 15 minutes, between %.1f and %.1f volts.".format(series.min(), series.max()) +
                (now?.let { " Now %.1f volts.".format(it) } ?: "")
        })
        add(hbox {
            setPadding(dp(48), 0, 0, 0)
            add(text("15 min ago", 12f, R.color.muted), weight = 1f)
            add(text("Now", 12f, R.color.muted))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        })
        add(hbox(8) {
            add(View(c).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(color(R.color.green_bg)); cornerRadius = dp(2).toFloat()
                    setStroke(dp(1), color(R.color.green), dp(3).toFloat(), dp(3).toFloat())
                }
            }, width = 16, height = 10)
            add(text("Green band: good, %.1f–%.1f V".format(band.start, band.endInclusive), 12f, R.color.muted))
        })
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.VEHICLE, Ev.HISTORY, Ev.CARS)

    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) { redrawNowAndThen() }
}

// Emissions readiness ----------------------------------------------------------------------------

class ReadinessScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        val r = Session.readiness
        vbox(12) {
            add(header("Ready for an emissions test?", { a.back() }))
            add(page {
                if (r == null) {
                    add(card(pad = 24, gap = 16) {
                        add(iconTile(R.drawable.ic_cloud, R.color.blue_text, color(R.color.blue_bg), 44, 18, 14f))
                        add(text("Not checked yet", 20f, weight = Ui.Weight.MEDIUM))
                        add(body("Run a check to see if your car is ready for an emissions test.", R.color.text_secondary))
                        add(button("Run diagnostics", Ui.Btn.BRAND, iconRes = R.drawable.ic_diagnostics) { a.checkCar() })
                    })
                    return@page
                }
                val tested = r.second.filter { it.state != Readiness.State.NOT_SUPPORTED }
                val done = tested.count { it.state == Readiness.State.COMPLETE }
                val ready = done == tested.size
                add(card(pad = 24, gap = 16) {
                    add(hbox(12, center = false) {
                        add(bigValue("$done", "of ${tested.size} ready", 56f), weight = 1f)
                        add(statusDot(if (ready) "Ready" else "Not ready yet", if (ready) R.color.green else R.color.amber,
                            if (ready) R.color.green_text else R.color.amber_text).apply { setPadding(0, dp(8), 0, 0) })
                    })
                    add(segments(tested.map { color(if (it.state == Readiness.State.COMPLETE) R.color.green else R.color.amber_bar) }, intro))
                    val left = tested.size - done
                    add(body(when {
                        ready -> "Ready for an emissions test."
                        left == 1 -> "Almost. One self-check hasn’t finished yet. Drive normally for a few days, then check again."
                        else -> "$left self-checks haven’t finished yet. Drive normally for a few days, then check again."
                    }, R.color.text_secondary))
                })
                add(sectionTitle("Emissions self-checks", tested.size).apply { setPadding(dp(8), dp(12), dp(8), 0) })
                add(listCard(tested.map { m ->
                    val ok = m.state == Readiness.State.COMPLETE
                    row(plainName(m.name), trailing = if (ok) "Ready" else "Not finished yet", trailingColorRes = if (ok) R.color.green_text else R.color.amber_text,
                        leading = iconTile(if (ok) R.drawable.ic_check else R.drawable.ic_clock, if (ok) R.color.green_text else R.color.amber_text,
                            color(if (ok) R.color.green_bg else R.color.amber_bg), 32, 14, 10f),
                        chevron = false, titleWeight = if (ok) Ui.Weight.REGULAR else Ui.Weight.MEDIUM)
                }))
            })
        }
    }

    private companion object {
        /** The self-checks' names in a driver's words (the car side names them as a mechanic would). */
        val PLAIN = mapOf(
            "Misfire" to "Engine firing", "Components" to "Engine sensors", "Catalyst" to "Catalytic converter",
            "Heated catalyst" to "Catalytic converter heater", "Evaporative system" to "Fuel vapour system",
            "Secondary air" to "Exhaust air pump", "A/C refrigerant" to "Air conditioning gas", "O2 sensor heater" to "Oxygen sensor heater",
            "EGR / VVT" to "Exhaust gas return and valve timing", "NMHC catalyst" to "Diesel catalytic converter",
            "NOx / SCR" to "NOx exhaust cleaner", "Boost pressure" to "Turbo boost", "Particulate filter" to "Soot filter",
        )
        fun plainName(name: String) = PLAIN[name] ?: name
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.VEHICLE, Ev.CLEARED)
}

// Codes (Engine area, and "All warning codes" for mechanics) -------------------------------------

// Issues -----------------------------------------------------------------------------------------

/**
 * Issues: every issue the last check found, grouped by the part of the car, then the parts that couldn't be checked;
 * Check again and Clear issues at the end. Issues only: parts with none aren't listed (Home's map shows them).
 * Home's "See all", its map and History open it.
 */
class CodesScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        // anything read here that can change must be in shownKey() (see statusKey), or the screen goes stale
        val connected = a.ctl.state == State.CONNECTED
        val all = CarStatus.allWarnings()
        val checked = CarStatus.scanned || Session.computerScan != null
        val checks = currentCarChecks()
        val car = CodeCar.current()
        val sub = when {
            a.checking -> "Checking now"
            checked -> checks.firstOrNull()?.let { "Checked ${dayTimeLabel(it.timeMs).replaceFirstChar { c -> c.lowercase() }}" }
            else -> null
        }
        vbox(12) {
            add(header("Issues", { a.back() }, sub = sub,
                right = if (checked) roundButton(R.drawable.ic_share, "Share check") { a.share(reportText(a), "Share check") } else null))
            add(page {
                if (!checked) add(card(pad = 24, gap = 8) {
                    add(text("Not checked yet", 20f, weight = Ui.Weight.MEDIUM))
                    add(body(if (connected) "Run a check to see your car’s issues." else "Connect your adapter, then run a check.", R.color.text_secondary))
                }) else {
                    val parts = CarStatus.parts(all)
                    parts.filter { it.codes.isNotEmpty() }.forEach { p ->
                        add(groupTitle(p.part.label, p.codes.size))
                        add(listCard(p.codes.map { issueRow(a, it, car, detailed = true) }))
                    }
                    if (all.isEmpty()) add(card(pad = 24, gap = 8) {
                        add(text("No issues found", 20f, weight = Ui.Weight.MEDIUM))
                        add(body("Your last check found nothing to fix.", R.color.text_secondary))
                    })
                    // a part never asked isn't "no issues": say so, and why
                    val unknown = parts.filter { it.codes.isEmpty() && it.level == Level.UNKNOWN }
                    if (unknown.isNotEmpty()) {
                        add(groupTitle("Not checked"))
                        add(listCard(unknown.map { partRow(it.part, it.note) }))
                    }
                    if (!connected && all.any { CarStatus.isOtherComputer(it.address) })
                        add(note(FROM_LAST_CONNECTION).apply { setPadding(dp(8), 0, dp(8), 0) })
                }
                add(vbox(8) {
                    setPadding(0, dp(12), 0, 0)
                    if (connected) {
                        add(button(if (a.checking) "Checking…" else "Check again", iconRes = R.drawable.ic_refresh) { a.checkCar() })
                        if (CarStatus.warningList().any { it.kind != Dtc.Kind.PERMANENT }) {
                            add(plainButton("Clear issues", R.color.red_text) { a.confirmClear() })
                            // a code clear (Mode 04) reaches only the engine and gearbox
                            if (all.any { CarStatus.isOtherComputer(it.address) }) add(note(CLEAR_REACH).apply {
                                gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), 0)
                            })
                        }
                    } else add(button("Connect adapter", Ui.Btn.BRAND, iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) })
                })
            })
        }
    }

    private fun Ui.groupTitle(t: String, count: Int? = null): View = hbox(6) {
        setPadding(dp(8), dp(8), dp(8), 0)
        add(text(t, 15f, weight = Ui.Weight.MEDIUM))
        if (count != null) add(text(count.toString(), 15f, R.color.muted))
        contentDescription = if (count != null) "$t, ${CarStatus.plural(count, "issue")}" else t
    }

    /** A part with no issues, or one that couldn't be checked ([why]). */
    private fun Ui.partRow(part: CarStatus.Part, why: String?): View = hbox(12) {
        minimumHeight = dp(64)
        setPadding(0, dp(12), 0, dp(12))
        add(icon(part.iconRes, R.color.text, 18))
        add(vbox(4) {
            add(text(part.label, 15f))
            if (why != null) add(text(why, 12f, R.color.muted))
        }, weight = 1f)
    }

    // VEHICLE: the VIN arrives a moment after connecting, and gives maker-specific codes their meaning
    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.CODES, Ev.SCAN, Ev.CLEARED, Ev.MODULES, Ev.VEHICLE, Ev.HISTORY, Ev.CARS)

    override fun shownKey(): Any = statusKey(a)
}

/** Every code by computer, with which computers answered (For mechanics and enthusiasts). */
class AllCodesScreen(a: MainActivity) : Screen(a) {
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
            add(header("All warning codes", { a.back() }))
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
                    add(button(if (a.checking) "Checking…" else "Check again", iconRes = R.drawable.ic_refresh) { a.checkCar() })
                    if (emissions.any { it.kind != Dtc.Kind.PERMANENT }) {
                        add(plainButton("Clear issues", R.color.red_text) { a.confirmClear() })
                        // a code clear (Mode 04) reaches only the engine and gearbox
                        if (list.any { CarStatus.isOtherComputer(it.address) }) add(note(CLEAR_REACH, R.color.muted).apply {
                            gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), 0)
                        })
                    }
                })
                else add(button("Connect adapter", Ui.Btn.BRAND, iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) })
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
        add(kv(if (onlyOthersRead) "Run diagnostics (emissions codes)" else "Engine and gearbox", when {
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
            add(button(if (a.checking) "Checking…" else if (scan == null) "Check other computers" else "Check them again", Ui.Btn.QUIET,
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
            add(header(if (index >= 0 && list.size > 1) "Issue ${index + 1} of ${list.size}" else "Issue", { a.back() },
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
                        // how often the car has seen it, in one tag (the urgency is the scale below)
                        add(hbox(6) {
                            background = shape(color(u.bg), 14f)
                            minimumHeight = dp(28)
                            setPadding(dp(12), 0, dp(12), 0)
                            add(dot(color(u.dot), 6))
                            add(text(seenTag(), 12f, u.fg, Ui.Weight.MEDIUM, maxLines = 1))
                        })
                    })
                    makerLabel(info)?.let { add(text(it, 12f, R.color.muted, Ui.Weight.MEDIUM)) }
                    // the driver's words; a fallback ("… this code isn't in the app's list") is long and less certain: smaller
                    val plain = PlainTitles.of(info.description)
                    add(text(plain.replaceFirstChar { it.uppercase() }, if (isQuietMeaning(info)) 18f else 21f,
                        if (isQuietMeaning(info)) R.color.text_secondary else R.color.text, Ui.Weight.MEDIUM, spacing = 1.1f).apply { letterSpacing = -0.02f })
                    // the mechanic's name, for the garage or a web search
                    if (plain != info.description) add(text("Mechanic’s term: " + info.description.replaceFirstChar { it.uppercase() },
                        12f, R.color.muted, spacing = 1.2f).apply { setTextIsSelectable(true) })
                    if (info.fromList) add(note("From a code list, not the maker's own papers, so less certain. A mechanic can confirm it."))
                    if (!info.known) add(hbox {
                        add(link("Search the web for $code", R.color.blue_text) { a.searchWeb(code, car.make) })
                    })
                })

                // how urgent: the three steps, this one marked
                add(card(pad = 24, gap = 16) {
                    val bar = when { u.step == 2 -> R.color.red; u.dot == R.color.amber -> R.color.amber_bar; else -> u.dot }
                    val scale = vbox(8) {
                        add(segments((0..2).map { color(if (it == u.step) bar else R.color.fill) }))
                        add(hbox(8, center = false) {
                            URGENCY_STEPS.forEachIndexed { i, s ->
                                val on = i == u.step
                                // the tick sits in the text, so a label that wraps keeps it beside its first word
                                val label = if (on) android.text.SpannableStringBuilder("  $s").apply {
                                    val tick = c.getDrawable(R.drawable.ic_check)!!.mutate().apply {
                                        setTint(color(u.fg)); setBounds(0, 0, dp(14), dp(14))
                                    }
                                    setSpan(android.text.style.ImageSpan(tick, android.text.style.ImageSpan.ALIGN_BASELINE), 0, 1, 0)
                                } else s
                                add(text(label, 12f, if (on) u.fg else R.color.muted, if (on) Ui.Weight.MEDIUM else Ui.Weight.REGULAR, spacing = 1.1f).apply {
                                    gravity = when (i) { 0 -> Gravity.START; 1 -> Gravity.CENTER_HORIZONTAL; else -> Gravity.END }
                                }, weight = 1f)
                            }
                        })
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        contentDescription = "Urgency: ${URGENCY_STEPS[u.step]}"
                    }
                    add(scale)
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
                        fact("Safe to drive", when {
                            u.step == 2 && code.startsWith("P030") -> "Yes, gently. If the engine light flashes, pull over."
                            u.step == 2 -> "Yes, gently."
                            else -> "Yes."
                        })
                        fact("What to do", when {
                            u.step == 2 -> "Book a mechanic for today. Until then, drive gently and avoid long trips."
                            u.step == 1 -> "Book a check in the next week or two."
                            kind == Dtc.Kind.PENDING -> "Nothing to do yet. If it comes back, book a check."
                            else -> "Nothing to do for now."
                        })
                    })
                }).gapAbove(dp(24))

                // the snapshot the car saved when the warning came on
                if (freeze != null) add(card(pad = 24, gap = 16) {
                    add(text("When the issue came on", 15f, weight = Ui.Weight.MEDIUM))
                    val cells = freeze.values.map { (p, v) ->
                        val r = Units.live(p, v)
                        vbox(4) {
                            background = shape(color(R.color.surface2), 8f)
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
                    if (cells.size > 4) add(button(if (showAllFreeze) "Show less" else "Show all ${cells.size}", Ui.Btn.SECONDARY, height = 48) {
                        showAllFreeze = !showAllFreeze; a.rerender()
                    }.also { b -> (b as LinearLayout).addView(icon(R.drawable.ic_chevron, R.color.text, 16).apply { rotation = if (showAllFreeze) -90f else 90f }) })
                }).gapAbove(dp(12))

                add(vbox(8) {
                    add(button("Share with a mechanic", iconRes = R.drawable.ic_share) { a.share(reportText(a), "Share report") })
                    // a code clear (Mode 04) doesn't reach the ABS, airbag or body computers: no button that would promise it
                    if (CarStatus.isOtherComputer(address)) add(note(CLEAR_REACH).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), 0) })
                    else if (kind != Dtc.Kind.PERMANENT && connected) add(plainButton("Clear issues", R.color.red_text) { a.confirmClear() })
                }).gapAbove(dp(24))
            })
        }
    }

    /**
     * How often the car has seen it: "Seen once" (pending), "Repeat issue" (confirmed, so seen again, or back after a
     * clear) or "Stays until fixed" (permanent). One tag in place of a sentence saying the same.
     */
    private fun seenTag(): String = when {
        kind == Dtc.Kind.PERMANENT -> "Stays until fixed"
        kind == Dtc.Kind.STORED -> "Repeat issue"
        a.ctl.comebacks(carId = a.ctl.currentCar?.id).any { it.code == code } -> "Repeat issue"
        else -> "Seen once"
    }

    /** One line of the urgency card: the question small, the answer under it, a hairline above. */
    private fun LinearLayout.fact(label: String, value: String) = with(ui) {
        add(divider(R.color.stroke))
        add(vbox(4) {
            setPadding(0, dp(12), 0, dp(12))
            add(text(label, 12f, R.color.muted))
            add(text(value, 15f, weight = Ui.Weight.MEDIUM, spacing = 1.1f))
        })
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.FREEZE, Ev.STATE, Ev.VEHICLE, Ev.CODES, Ev.HISTORY, Ev.CARS)

    private companion object {
        /** The urgency scale, mildest first (an issue's step picks one). */
        val URGENCY_STEPS = listOf("Keep an eye on it", "Check soon", "See a mechanic today")
    }
}

/** How to plug the adapter in: the same words on Home before the first check and on the Connect screen. */
val CONNECT_STEPS = listOf(
    "The socket is under the dashboard, near your knees.",
    "Turn the key to ON, or press Start once without your foot on the brake. Don’t start the engine.",
    "Plug the adapter in. Its light comes on.",
)
