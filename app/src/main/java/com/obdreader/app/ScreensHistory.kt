package com.obdreader.app

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.obdreader.app.CarStatus.Level
import com.obdreader.app.CarStatus.plural
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// History: saved checks, what changed, and warnings that came back after clearing -----------------

/** How a saved check turned out. Colours keep their fixed meanings (see CLAUDE.md). */
enum class CheckTone(val fg: Int, val bg: Int, val iconRes: Int, val fill: Int, val status: String) {
    FAULT(R.color.red_text, R.color.red_bg, R.drawable.ic_warning, R.color.red, "Needs attention"),
    WARNING(R.color.amber_text, R.color.amber_bg, R.drawable.ic_warning, R.color.amber, "Worth watching"),
    INFO(R.color.blue_text, R.color.blue_bg, R.drawable.ic_info, R.color.blue, "Waiting to clear"),
    OK(R.color.green_text, R.color.green_bg, R.drawable.ic_check, R.color.green, "All good"),
}

fun checkTone(r: CheckRecord): CheckTone = when {
    r.milOn == true || r.dtcs.any { it.kind == Dtc.Kind.STORED } || r.misfire == MisfireSummary.Verdict.PROBLEM -> CheckTone.FAULT
    r.dtcs.any { it.kind == Dtc.Kind.PENDING } || r.misfire == MisfireSummary.Verdict.WATCH -> CheckTone.WARNING
    r.dtcs.isNotEmpty() -> CheckTone.INFO // only permanent codes left
    else -> CheckTone.OK
}

/** One line on what the check found, e.g. "2 warnings". */
fun checkHeadline(r: CheckRecord): String {
    val permanent = r.dtcs.filter { it.kind == Dtc.Kind.PERMANENT }.map { it.code }.distinct()
    return when {
        r.codes.isNotEmpty() -> plural(r.codes.size, "warning")
        permanent.isNotEmpty() -> plural(permanent.size, "permanent code")
        r.milOn == true -> "Warning light on"
        r.misfire == MisfireSummary.Verdict.PROBLEM -> "Misfire problem"
        r.misfire == MisfireSummary.Verdict.WATCH -> "Misfires worth watching"
        else -> "No warnings"
    }
}

/** Headline plus what changed since the check before, e.g. "2 warnings · 1 new". */
fun checkSummary(r: CheckRecord, diff: CheckDiff?): String {
    val parts = mutableListOf(checkHeadline(r))
    if (diff == null) parts += "first check"
    else {
        if (diff.newCodes.isNotEmpty()) parts += "${diff.newCodes.size} new"
        if (diff.goneCodes.isNotEmpty()) parts += "${diff.goneCodes.size} gone"
    }
    return parts.joinToString(" · ")
}

/** "Today, 14:32", "Yesterday, 09:10", "3 Dec, 14:32", or "3 Dec 2025, 14:32" for another year. */
fun checkTime(ms: Long, now: Long = System.currentTimeMillis()): String {
    val t = Calendar.getInstance().apply { timeInMillis = ms }
    val today = Calendar.getInstance().apply { timeInMillis = now }
    val yesterday = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
    return when {
        sameDay(t, today) -> "Today, $time"
        sameDay(t, yesterday) -> "Yesterday, $time"
        t.get(Calendar.YEAR) == today.get(Calendar.YEAR) -> SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(ms))
        else -> SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(ms))
    }
}

private fun sameDay(a: Calendar, b: Calendar) =
    a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

private fun shortDate(ms: Long) = SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(ms))

/** Timeline section: "This week", then the month ("November", or "November 2025" for another year). */
private fun groupTitle(ms: Long, now: Long = System.currentTimeMillis()): String {
    val weekStart = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        set(Calendar.DAY_OF_WEEK, firstDayOfWeek)
    }
    if (ms >= weekStart.timeInMillis) return "This week"
    val sameYear = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.YEAR) == weekStart.get(Calendar.YEAR)
    return SimpleDateFormat(if (sameYear) "LLLL" else "LLLL yyyy", Locale.getDefault()).format(Date(ms))
}


private fun kindLabel(k: Dtc.Kind) = when (k) {
    Dtc.Kind.STORED -> "Confirmed"
    Dtc.Kind.PENDING -> "Seen once"
    Dtc.Kind.PERMANENT -> "Permanent"
}

private fun kindTone(k: Dtc.Kind) = when (k) {
    Dtc.Kind.STORED -> R.color.red_text to R.color.red_bg
    Dtc.Kind.PENDING -> R.color.amber_text to R.color.amber_bg
    Dtc.Kind.PERMANENT -> R.color.blue_text to R.color.blue_bg
}

/** "JTDBR3•••••4821": enough to recognise the car without giving the whole number away on screen. */
private fun maskVin(vin: String) = if (vin.length < 11) vin else vin.take(6) + "•".repeat(vin.length - 10) + vin.takeLast(4)

/** Which car a check belongs to, for the screen and the report: "Mum's Corolla · 2014", "Demo car", or null. */
private fun carLine(a: MainActivity, r: CheckRecord): String? {
    if (r.demo) return "Demo car"
    val car = r.carId?.let { id -> a.ctl.cars().firstOrNull { it.id == id } } ?: return null
    val year = car.year?.toString()?.takeIf { it !in car.name }
    return listOfNotNull(car.name, year).joinToString(" · ")
}

/**
 * The check before [r] of the same car: the one its [CheckDiff] compares with. Same rule as the history's own
 * (saved cars decide when both checks have one, otherwise VINs where both are known).
 */
private fun previousCheck(a: MainActivity, r: CheckRecord): CheckRecord? = a.ctl.checkHistory().firstOrNull { c ->
    c.timeMs < r.timeMs && c.demo == r.demo &&
        if (c.carId != null && r.carId != null) c.carId == r.carId else c.vin == null || r.vin == null || c.vin == r.vin
}

/** Code in a small coloured box. */
private fun Ui.codeChip(code: String, fg: Int, bg: Int, width: Int = 64, height: Int = 44): View =
    text(code, 12f, fg, Ui.Weight.MEDIUM, maxLines = 1, center = true).apply {
        background = shape(color(bg), 14f)
        layoutParams = LinearLayout.LayoutParams(dp(width), dp(height))
    }

/** Small rounded tag, e.g. "1 new". */
private fun Ui.tag(s: String, fg: Int, bg: Int): View = text(s, 12f, fg, Ui.Weight.MEDIUM, maxLines = 1).apply {
    background = shape(color(bg), 12f)
    minHeight = dp(24); gravity = Gravity.CENTER_VERTICAL
    setPadding(dp(8), 0, dp(8), 0)
}

/** Status with a dot in front, e.g. "● Worth watching". */
private fun Ui.statusLabel(tone: CheckTone): View = hbox(6) {
    add(dot(color(tone.fill), 6))
    add(text(tone.status, 12f, tone.fg, Ui.Weight.MEDIUM, maxLines = 1))
}

/** White rounded row: icon and title on the left, a value and chevron on the right. */
private fun Ui.linkRow(iconRes: Int, title: String, value: String?, onClick: () -> Unit): View = hbox(8) {
    background = pressable(shape(color(R.color.surface), 24f))
    minimumHeight = dp(56)
    setPadding(dp(20), dp(8), dp(16), dp(8))
    add(icon(iconRes, R.color.muted, 16))
    add(text(title, 15f), weight = 1f)
    if (value != null) add(text(value, 12f, R.color.muted, maxLines = 1))
    add(icon(R.drawable.ic_chevron, R.color.muted, 14))
    isClickable = true; contentDescription = listOfNotNull(title, value).joinToString(", ")
    setOnClickListener { onClick() }
    Motion.pressable(this)
}

/** Choice between a few options in a grey track (the design's segmented control). */
private fun Ui.segmented(options: List<String>, selected: Int, onPick: (Int) -> Unit): View = hbox(4) {
    background = shape(color(R.color.tabs_bg), 22f)
    setPadding(dp(4), dp(4), dp(4), dp(4))
    options.forEachIndexed { i, label ->
        val on = i == selected
        add(text(label, 12f, if (on) R.color.text else R.color.muted, Ui.Weight.MEDIUM, maxLines = 1, center = true).apply {
            minHeight = dp(40)
            if (on) background = shape(color(R.color.tab_selected), 18f)
            isSelected = on; isClickable = true
            setOnClickListener { if (!on) onPick(i) }
        }, weight = 1f)
    }
}

class HistoryScreen(a: MainActivity) : Screen(a) {
    override val navTab = 2

    /** How many checks are listed; "Show older checks" adds another page. */
    private var shown = PAGE
    private var filter = Filter.ALL
    /** The car whose checks are shown: null = the app's current car, [NO_CAR] = checks not under a car. Only this screen. */
    private var viewCar: String? = null

    private enum class Filter(val label: String) { ALL("All"), WARNINGS("Warnings"), GOOD("All good") }

    override fun build(): View = with(ui) {
        // Session.isDemo stays set after a demo disconnect, so only count it while connected
        val demo = Session.isDemo && a.ctl.state != ObdController.State.OFFLINE
        val cars = a.ctl.cars()
        val all = a.ctl.checkHistory()
        val carId = when {
            demo || viewCar == NO_CAR -> null
            viewCar != null && cars.any { it.id == viewCar } -> viewCar
            else -> a.ctl.currentCar?.id
        }
        val car = cars.firstOrNull { it.id == carId }
        // demo checks only while demo mode is on, so the simulated car never mixes with a real one
        val checks = all.filter { it.demo == demo && (demo || it.carId == carId) }
        val times = checks.map { it.timeMs }.toSet()
        val comebacks = a.ctl.comebacks(demo, carId).filter { it.backAtMs in times }
        val canSwitch = !demo && cars.isNotEmpty()

        vbox {
            add(historyHeader(subtitle(demo, car, cars.isEmpty(), checks.size), canSwitch) { chooseCar(cars, carId, all) })
            add(page(gap = 24) {
                if (checks.isEmpty()) add(emptyState(car, hiddenDemoChecks = !demo && all.any { it.demo }))
                else {
                    if (comebacks.isNotEmpty()) add(comebackCard(comebacks, checks, cars.associateBy { it.id }))
                    if (checks.size > 1) add(segmented(Filter.values().map { it.label }, filter.ordinal) {
                        filter = Filter.values()[it]; shown = PAGE; a.rerender()
                    })
                    val listed = checks.filter { r ->
                        when (filter) {
                            Filter.ALL -> true
                            Filter.WARNINGS -> checkTone(r) != CheckTone.OK
                            Filter.GOOD -> checkTone(r) == CheckTone.OK
                        }
                    }
                    if (listed.isEmpty()) add(note(if (filter == Filter.WARNINGS) "No checks with warnings." else "No checks without warnings.")
                        .apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)) })
                    val cameBack = comebacks.map { it.backAtMs }.toSet()
                    listed.take(shown).groupBy { groupTitle(it.timeMs) }.forEach { (title, items) ->
                        add(timelineGroup(title, items, cameBack))
                    }
                    if (listed.size > shown) add(link("Show older checks (${listed.size - shown} more)") { shown += PAGE; a.rerender() }
                        .apply { gravity = Gravity.CENTER })
                }
                add(vbox(8) {
                    add(hbox(8) {
                        if (all.isNotEmpty()) add(button("Back up history", Ui.Btn.SECONDARY, R.drawable.ic_upload, height = 48) { confirmBackup() }, weight = 1f)
                        add(button("Restore", Ui.Btn.SECONDARY, R.drawable.ic_download, height = 48) { a.importHistory() }, weight = 1f)
                    })
                    // only beside checks the user can see: on an empty screen it would wipe checks they can't (other cars, demo)
                    if (checks.isNotEmpty()) add(button("Delete all history", Ui.Btn.DANGER_TEXT, R.drawable.ic_trash, height = 48) { confirmDeleteAll() })
                })
            })
        }
    }

    private fun subtitle(demo: Boolean, car: Car?, noCars: Boolean, count: Int): String {
        val checks = plural(count, "check")
        return when {
            demo -> "Demo car · $checks"
            car != null || noCars -> checks
            else -> "No saved car · $checks"
        }
    }

    /** "History" with the car and number of checks under it; tapping the car shows another car's checks. */
    private fun Ui.historyHeader(sub: String, canSwitch: Boolean, onSwitch: () -> Unit): View = vbox(4) {
        setPadding(dp(24), dp(16), dp(24), 0)
        add(title("History", 20f).apply { letterSpacing = -0.01f })
        add(hbox(4) {
            add(text(sub, 12f, R.color.muted, maxLines = 2), weight = if (canSwitch) 0f else 1f)
            if (canSwitch) {
                add(icon(R.drawable.ic_chevron, R.color.muted, 12).apply { rotation = 90f })
                minimumHeight = dp(32)
                background = pressable(shape(android.graphics.Color.TRANSPARENT, 8f))
                isClickable = true; contentDescription = "$sub. Show another car's checks"
                setOnClickListener { onSwitch() }
            }
        })
    }

    /** Pick whose checks to show. Only changes this screen: the car the app is connected to stays the same. */
    private fun chooseCar(cars: List<Car>, selected: String?, all: List<CheckRecord>) = a.sheet { dismiss ->
        vbox(12) {
            add(title("Show checks for", 20f))
            val real = all.filter { !it.demo }
            val options = cars.map { Triple(it.id, it.name, real.count { r -> r.carId == it.id }) } +
                listOfNotNull(real.count { it.carId == null }.takeIf { it > 0 }?.let { Triple(NO_CAR, "No saved car", it) })
            add(listCard(options.map { (id, name, n) ->
                val on = (id == NO_CAR && selected == null) || id == selected
                row(name, plural(n, "check"), leading = icon(R.drawable.ic_check, if (on) R.color.text else R.color.surface, 18),
                    chevron = false) { dismiss(); viewCar = id; shown = PAGE; a.rerender() }
            }))
        }
    }

    /** One section of the timeline ("This week", "November"…): a dot per check, joined by a line. */
    private fun Ui.timelineGroup(title: String, items: List<CheckRecord>, cameBack: Set<Long>): View = vbox(12) {
        add(text(title, 12f, R.color.muted, Ui.Weight.MEDIUM).apply { setPadding(dp(8), 0, dp(8), 0) })
        add(vbox(8) {
            items.forEachIndexed { i, r ->
                add(hbox(12, center = false) {
                    add(vbox {
                        gravity = Gravity.CENTER_HORIZONTAL
                        val line = { show: Boolean -> View(c).apply { if (show) setBackgroundColor(color(R.color.btn_outline_stroke)) } }
                        add(line(i > 0), weight = 1f, width = 2)
                        add(View(c).apply { background = shape(color(checkTone(r).fill), 7f, color(R.color.bg), 2f) }, width = 14, height = 14)
                        add(line(i < items.size - 1), weight = 1f, width = 2)
                    }, width = 20, height = LinearLayout.LayoutParams.MATCH_PARENT)
                    add(checkCard(r, r.timeMs in cameBack), weight = 1f)
                })
            }
        })
    }

    private fun Ui.checkCard(r: CheckRecord, cameBack: Boolean): View = vbox(8) {
        val tone = checkTone(r)
        background = pressable(shape(color(R.color.surface), 20f))
        setPadding(dp(20), dp(16), dp(20), dp(16))
        add(hbox(8) {
            add(text(checkTime(r.timeMs), 12f, R.color.muted, maxLines = 1), weight = 1f)
            add(statusLabel(tone))
        })
        add(text(checkHeadline(r), 15f, weight = Ui.Weight.MEDIUM))
        val diff = a.ctl.checkDiff(r)
        val tags = buildList {
            if (diff == null) add(tag("First check", R.color.text_secondary, R.color.surface2))
            else {
                if (diff.newCodes.isNotEmpty()) add(tag("${diff.newCodes.size} new", R.color.amber_text, R.color.amber_bg))
                if (diff.stillThere.isNotEmpty()) add(tag("${diff.stillThere.size} still there", R.color.text_secondary, R.color.surface2))
                if (diff.goneCodes.isNotEmpty()) add(tag("${diff.goneCodes.size} gone", R.color.green_text, R.color.green_bg))
            }
            if (r.demo) add(tag("Demo car", R.color.blue_text, R.color.blue_bg))
        }
        // "Came back after clearing" is long: it gets its own line so the tags never run off the card
        if (cameBack) add(hbox { add(tag("Came back after clearing", R.color.red_text, R.color.red_bg)) })
        if (tags.isNotEmpty()) add(hbox(4) { tags.forEach { add(it) } })
        isClickable = true
        contentDescription = "${checkTime(r.timeMs)}, ${tone.status}, ${checkSummary(r, diff)}"
        setOnClickListener { a.push(CheckDetailScreen(a, r)) }
        Motion.pressable(this)
    }

    /** Warnings that were cleared and came back: the headline of the tab when there are any. */
    private fun Ui.comebackCard(comebacks: List<Comeback>, checks: List<CheckRecord>, carsById: Map<String, Car>): View = card(gap = 0) {
        val byTime = checks.associateBy { it.timeMs }
        add(hbox(12, center = false) {
            add(iconTile(R.drawable.ic_refresh, R.color.red_text, color(R.color.red_bg), 44, 18, 14f))
            add(vbox(4) {
                add(text(if (comebacks.size == 1) "A warning came back" else "${comebacks.size} warnings came back", 15f, weight = Ui.Weight.MEDIUM))
                comebacks.take(MAX_COMEBACKS).forEach { cb ->
                    // described for the car of the check it came back in, never the current car
                    val what = (byTime[cb.backAtMs]?.let { CodeCar.of(it, carsById) } ?: CodeCar.UNKNOWN).describe(cb.code)
                    add(text("$what (${cb.code}) was cleared on ${shortDate(cb.clearedAtMs)} and came back on ${shortDate(cb.backAtMs)}.",
                        12f, R.color.text_secondary, spacing = 1.1f))
                }
                if (comebacks.size > MAX_COMEBACKS) add(note("And ${comebacks.size - MAX_COMEBACKS} more."))
                add(text("Switched off, not fixed. Worth showing a mechanic.", 12f, R.color.text_secondary, spacing = 1.1f))
            }, weight = 1f)
        })
        byTime[comebacks.first().backAtMs]?.let { r ->
            background = pressable(shape(color(R.color.surface), 28f))
            isClickable = true; setOnClickListener { a.push(CheckDetailScreen(a, r)) }
            Motion.pressable(this)
        }
    }

    private fun Ui.emptyState(car: Car?, hiddenDemoChecks: Boolean): View = vbox(12) {
        gravity = Gravity.CENTER_HORIZONTAL
        background = shape(color(R.color.surface), 28f)
        setPadding(dp(24), dp(32), dp(24), dp(32))
        add(iconTile(R.drawable.ic_clock, R.color.text, color(R.color.surface2), 64, 28, 32f), width = 64, height = 64)
        add(text("No checks yet", 20f, weight = Ui.Weight.MEDIUM, center = true))
        add(note("Every check is saved here, so you can see what changed and spot warnings that come back.")
            .apply { gravity = Gravity.CENTER })
        if (hiddenDemoChecks) add(note("Checks made with the demo car only show while demo mode is on.").apply { gravity = Gravity.CENTER })
    }

    /** The backup holds the VIN, car names and the time of every check, so say so before it's sent anywhere. */
    private fun confirmBackup() = a.sheet { dismiss ->
        vbox(14) {
            add(title("Back up your history", 20f))
            add(body("You get two files: a backup for your new phone and a spreadsheet you can read.", R.color.text_secondary))
            add(notice("Both include your car's chassis number (VIN), your car names and the time of every check. " +
                "Only send them to people you trust.", R.color.amber_text, R.color.amber_bg, R.drawable.ic_info))
            add(hbox(12) {
                add(button("Cancel", Ui.Btn.QUIET) { dismiss() }, weight = 1f)
                add(button("Back up") { dismiss(); a.exportHistory() }, weight = 1f)
            })
        }
    }

    private fun confirmDeleteAll() = a.sheet { dismiss ->
        vbox(14) {
            add(title("Delete all history?", 20f))
            add(body("Removes every saved check from this phone, for every car, demo ones too. " +
                "The app also forgets which warnings were cleared, so it can't tell you if one comes back.", R.color.text_secondary))
            add(hbox(12) {
                add(button("Keep it", Ui.Btn.QUIET) { dismiss() }, weight = 1f)
                add(button("Delete all", Ui.Btn.DANGER) { dismiss(); a.ctl.clearHistory() }, weight = 1f)
            })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.HISTORY, Ev.CARS, Ev.STATE)

    private companion object {
        const val PAGE = 30
        const val MAX_COMEBACKS = 3
        const val NO_CAR = ""
    }
}

/** One saved check: its codes, what changed since the check before, and the readings saved with it. */
class CheckDetailScreen(a: MainActivity, private val opened: CheckRecord) : Screen(a) {
    /** The check as saved now (moving it to another car changes it), or as it was opened if it's gone. */
    private val latest: CheckRecord get() = a.ctl.checkHistory().firstOrNull { it.id == opened.id } ?: opened

    /** A reading saved with this check; [colorRes] is how the screen shows the value. */
    private class Reading(val label: String, val value: String, val colorRes: Int = R.color.text)

    override fun build(): View = with(ui) {
        val r = latest
        val diff = a.ctl.checkDiff(r)
        val prev = previousCheck(a, r)
        val cameBack = a.ctl.comebacks(r.demo).filter { it.backAtMs == r.timeMs }.map { it.code }.toSet()
        vbox(12) {
            add(header(checkTime(r.timeMs), { a.back() }, roundButton(R.drawable.ic_share, "Share this check") { shareSheet(r) }))
            add(page(gap = 12) {
                add(resultCard(r, diff, prev))
                add(hbox(6) {
                    setPadding(dp(8), dp(20), dp(8), 0)
                    add(text("Warnings found", 15f, weight = Ui.Weight.MEDIUM))
                    add(text(r.dtcs.map { it.code }.distinct().size.toString(), 15f, R.color.muted))
                })
                add(codesList(r, diff, cameBack, CodeCar.of(r, a.ctl.cars().associateBy { it.id })))
                readingsCard(r)?.let { add(it) }
                if (prev != null) add(linkRow(R.drawable.ic_clock, "Check before", checkTime(prev.timeMs)) { a.push(CheckDetailScreen(a, prev)) })
                val cars = a.ctl.cars()
                if (!r.demo && cars.isNotEmpty()) {
                    val under = cars.firstOrNull { it.id == r.carId }?.name ?: "None"
                    add(linkRow(R.drawable.ic_pin, "Car", under) { moveSheet(r, cars) })
                }
                add(vbox(8) {
                    setPadding(0, dp(12), 0, 0)
                    add(button("Share", iconRes = R.drawable.ic_share) { shareSheet(r) })
                    add(button("Delete this check", Ui.Btn.DANGER_TEXT) { confirmDelete(r) })
                })
            })
        }
    }

    private fun Ui.resultCard(r: CheckRecord, diff: CheckDiff?, prev: CheckRecord?): View = card(pad = 24, gap = 16) {
        val tone = checkTone(r)
        add(hbox(8) {
            add(View(c), weight = 1f) // the car isn't repeated here: the user already chose it
            add(statusLabel(tone))
        })
        val n = r.codes.size
        if (n > 0) add(hbox(6, center = false) {
            gravity = Gravity.BOTTOM
            add(text(n.toString(), 56f).apply { letterSpacing = -0.04f })
            add(text(if (n == 1) "warning" else "warnings", 20f, R.color.muted).apply { setPadding(0, 0, 0, dp(6)) })
        })
        else add(title(checkHeadline(r), 32f))
        add(text(when (r.milOn) {
            true -> "Check-engine light was on."
            false -> "Check-engine light was off."
            null -> "Check-engine light wasn't read."
        }, 15f, R.color.text_secondary))
        if (diff != null) {
            add(hbox(8, center = false) {
                add(changeTile(diff.newCodes.size, "New", R.color.amber_text, R.color.amber_bg), weight = 1f, height = LinearLayout.LayoutParams.MATCH_PARENT)
                add(changeTile(diff.stillThere.size, "Still there", R.color.text, R.color.surface2), weight = 1f, height = LinearLayout.LayoutParams.MATCH_PARENT)
                add(changeTile(diff.goneCodes.size, "Gone", R.color.green_text, R.color.green_bg), weight = 1f, height = LinearLayout.LayoutParams.MATCH_PARENT)
            })
            add(note(prev?.let { "Compared with your check on ${shortDate(it.timeMs)}" } ?: "Compared with the check before"))
        } else add(note("This is the first check saved for this car, so there's nothing to compare with yet."))
        if (r.demo) add(hbox { add(chip("Demo car", R.color.blue_text, R.color.blue_bg)) })
    }

    /** "1 / New": coloured only when there's something in it. */
    private fun Ui.changeTile(n: Int, label: String, fg: Int, bg: Int): View = vbox(4) {
        background = shape(color(if (n > 0) bg else R.color.surface2), 16f)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        add(text(n.toString(), 20f, if (n > 0) fg else R.color.text).apply { letterSpacing = -0.02f })
        add(text(label, 12f, R.color.muted, maxLines = 2))
    }

    /** [car]: the check's own car, which its codes are described for. */
    private fun Ui.codesList(r: CheckRecord, diff: CheckDiff?, cameBack: Set<String>, car: CodeCar): View = vbox(8) {
        if (r.dtcs.isEmpty()) add(card { add(note("Your car reported no warning codes.")) })
        r.dtcs.forEach { d ->
            val back = d.code in cameBack
            val (fg, bg) = if (back) R.color.red_text to R.color.red_bg else kindTone(d.kind)
            val change = when {
                back -> "came back after clearing"
                diff == null || d.kind == Dtc.Kind.PERMANENT -> null
                d.code in diff.newCodes -> "new"
                else -> "still there"
            }
            val meta = listOfNotNull(kindLabel(d.kind), d.module.ifEmpty { null }, change).joinToString(" · ")
            add(codeRow(d.code, car.describe(d.code), meta, fg, bg))
        }
        if (diff != null && diff.goneCodes.isNotEmpty()) {
            add(text("Gone since the check before", 12f, R.color.muted).apply { setPadding(dp(8), dp(8), dp(8), 0) })
            diff.goneCodes.forEach { code -> add(codeRow(code, car.describe(code), "Not reported this time", R.color.green_text, R.color.green_bg)) }
        }
    }

    private fun Ui.codeRow(code: String, title: String, meta: String, fg: Int, bg: Int): View = hbox(12) {
        background = shape(color(R.color.surface), 20f)
        minimumHeight = dp(72)
        setPadding(dp(12), dp(12), dp(16), dp(12))
        add(codeChip(code, fg, bg))
        add(vbox(2) {
            add(text(title, 15f, weight = Ui.Weight.MEDIUM, spacing = 1.05f))
            add(text(meta, 12f, R.color.muted))
        }, weight = 1f)
    }

    /** Only the readings this check actually saved: the card and the shared report both list these (not the VIN). */
    private fun readings(r: CheckRecord): List<Reading> = buildList {
        r.batteryV?.let { add(Reading("Battery", Units.of(it, "V", 1).text)) }
        r.coolantC?.let { c -> add(Reading("Engine temp", Units.temperature(c).text, levelText(CarStatus.coolantLevel(c)))) }
        if (r.readinessComplete != null && r.readinessTotal != null) {
            if (r.readinessTotal == 0) add(Reading("Emissions test", "Not reported"))
            else add(Reading("Emissions test", "${r.readinessComplete} of ${r.readinessTotal} done",
                if (r.readinessComplete >= r.readinessTotal) R.color.green_text else R.color.amber_text))
        }
        r.misfire?.let { add(Reading("Misfires", misfireText(r, it), misfireColor(it))) }
        r.testsFailed?.let { n ->
            add(Reading("Self-tests outside limits", if (n == 0) "None" else n.toString(), if (n == 0) R.color.green_text else R.color.red_text))
        }
    }

    /** Null when the check saved nothing to show. The VIN is masked until tapped. */
    private fun Ui.readingsCard(r: CheckRecord): View? {
        val rows = readings(r)
        if (rows.isEmpty() && r.vin == null && r.adapter == null) return null
        return vbox {
            background = shape(color(R.color.surface), 24f)
            setPadding(dp(20), dp(8), dp(20), dp(8))
            add(text("Readings at the time", 12f, R.color.muted).apply { setPadding(0, dp(12), 0, dp(4)) })
            var first = true
            fun line(label: String, value: String, colorRes: Int = R.color.text): TextView {
                if (!first) add(divider())
                first = false
                val v = text(value, 15f, colorRes, Ui.Weight.MEDIUM).apply { gravity = Gravity.END }
                add(hbox(16) {
                    minimumHeight = dp(48)
                    add(text(label, 15f, R.color.text_secondary), weight = 1f)
                    add(v, weight = 1f)
                })
                return v
            }
            rows.forEach { line(it.label, it.value, it.colorRes) }
            r.vin?.let { vin ->
                val v = line("Chassis number (VIN)", maskVin(vin))
                (v.parent as View).apply {
                    isClickable = true; contentDescription = "Chassis number, hidden. Tap to show it."
                    setOnClickListener { v.text = vin; v.setTextIsSelectable(true); contentDescription = null; setOnClickListener(null) }
                }
            }
            r.adapter?.let { line("Adapter", it) }
        }
    }

    private fun misfireText(r: CheckRecord, v: MisfireSummary.Verdict): String {
        val where = r.misfireCylinder?.let { " (cylinder $it)" }.orEmpty()
        return when (v) {
            MisfireSummary.Verdict.OK -> "None"
            MisfireSummary.Verdict.WATCH -> "Worth watching$where"
            MisfireSummary.Verdict.PROBLEM -> "Problem$where"
        }
    }

    private fun misfireColor(v: MisfireSummary.Verdict) = when (v) {
        MisfireSummary.Verdict.OK -> R.color.green_text
        MisfireSummary.Verdict.WATCH -> R.color.amber_text
        MisfireSummary.Verdict.PROBLEM -> R.color.red_text
    }

    private fun levelText(l: Level) = when (l) {
        Level.CRITICAL -> R.color.red_text
        Level.ATTENTION -> R.color.amber_text
        else -> R.color.text
    }

    // ------------------------------------------------------------------ share

    /** Send the check as plain text to a mechanic, WhatsApp, email… The VIN is left out unless asked for. */
    private fun shareSheet(r: CheckRecord) = a.sheet { dismiss ->
        val hasReadings = readings(r).isNotEmpty()
        var withReadings = hasReadings
        var withVin = false
        vbox(16) {
            add(vbox(4) {
                add(title("Share this check", 20f).apply { letterSpacing = -0.01f })
                add(body("Send it to a mechanic or keep a copy.", R.color.muted))
            })
            val caption = note("")
            val extraLines = mutableListOf<View>()
            fun refresh() {
                caption.text = listOfNotNull(checkHeadline(r), "readings".takeIf { withReadings }, "VIN".takeIf { withVin }).joinToString(" · ")
                extraLines.forEach { it.visibility = if (withReadings) View.VISIBLE else View.GONE }
            }
            add(hbox(16) {
                background = shape(color(R.color.surface2), 20f)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                add(docThumb(checkTone(r), extraLines))
                add(vbox(4) {
                    add(text("Car check report", 15f, weight = Ui.Weight.MEDIUM))
                    add(note(listOfNotNull(carLine(a, r), checkTime(r.timeMs)).joinToString(" · ")))
                    add(caption)
                    add(text("Plain text: fits in WhatsApp, a text message or an email.", 12f, R.color.text_secondary, spacing = 1.1f)
                        .apply { setPadding(0, dp(4), 0, 0) })
                }, weight = 1f)
            })
            add(vbox {
                if (hasReadings) add(switchRow("Readings at the time", "Battery, engine temp, emissions test", withReadings) { withReadings = it; refresh() })
                if (r.vin != null) add(switchRow("Chassis number (VIN)", "Identifies your car. Only add it for people you trust.", withVin) { withVin = it; refresh() })
            })
            add(button("Share", iconRes = R.drawable.ic_share) { dismiss(); a.share(reportText(r, withReadings, withVin), "Share this check") })
            refresh()
        }
    }

    /** A tiny drawing of a report page, as the share preview. [extra] gets the lines that stand for the readings. */
    private fun Ui.docThumb(tone: CheckTone, extra: MutableList<View>): View = vbox(5) {
        background = shape(color(R.color.surface), 8f)
        lift(2)
        setPadding(dp(8), dp(10), dp(8), dp(10))
        layoutParams = LinearLayout.LayoutParams(dp(88), dp(116))
        fun bar(widthDp: Int, heightDp: Int, colorRes: Int) = View(c).apply {
            background = shape(color(colorRes), 2f)
            layoutParams = LinearLayout.LayoutParams(dp(widthDp), dp(heightDp))
        }
        add(bar(43, 5, R.color.ink))
        add(bar(58, 3, R.color.btn_outline_stroke))
        add(hbox(3) { setPadding(0, dp(4), 0, 0); add(dot(color(tone.fill), 5)); add(bar(36, 4, R.color.text_secondary)) })
        add(bar(65, 3, R.color.btn_outline_stroke))
        add(bar(54, 3, R.color.btn_outline_stroke))
        add(bar(61, 3, R.color.btn_outline_stroke))
        extra += add(bar(50, 3, R.color.btn_outline_stroke))
        extra += add(bar(43, 3, R.color.btn_outline_stroke))
    }

    /** Label and hint with an on/off switch; the whole row toggles it. */
    private fun Ui.switchRow(label: String, hint: String, initial: Boolean, onChange: (Boolean) -> Unit): View {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        fun pill(on: Int, off: Int, w: Int, h: Int) = GradientDrawable().apply {
            cornerRadius = dp(h / 2f).toFloat(); setSize(dp(w), dp(h))
            setColor(ColorStateList(states, intArrayOf(color(on), color(off))))
        }
        val sw = Switch(c).apply {
            isChecked = initial; showText = false; text = null
            thumbDrawable = InsetDrawable(pill(R.color.on_ink, R.color.surface, 26, 26), dp(3))
            trackDrawable = pill(R.color.ink, R.color.btn_outline_stroke, 52, 32)
            contentDescription = label
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        return hbox(16) {
            minimumHeight = dp(56)
            setPadding(0, dp(8), 0, dp(8))
            add(vbox(2) {
                add(text(label, 15f))
                add(text(hint, 12f, R.color.muted, spacing = 1.1f))
            }, weight = 1f)
            add(sw)
            isClickable = true
            setOnClickListener { sw.toggle() }
        }.let { row -> vbox { add(divider()); add(row) } }
    }

    /** The check as plain text, laid out like the screen: what was found, what changed, the readings. */
    private fun reportText(r: CheckRecord, withReadings: Boolean, withVin: Boolean): String {
        val diff = a.ctl.checkDiff(r)
        val cameBack = a.ctl.comebacks(r.demo).filter { it.backAtMs == r.timeMs }.map { it.code }.toSet()
        val car = CodeCar.of(r, a.ctl.cars().associateBy { it.id })
        val lines = mutableListOf("Car check report")
        carLine(a, r)?.let { lines += it }
        lines += SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(r.timeMs))
        if (r.demo) lines += "Made with the demo car (simulated, not a real car)"
        if (withVin) r.vin?.let { lines += "Chassis number (VIN): $it" }
        lines += ""
        lines += "Result: ${checkHeadline(r)} (${checkTone(r).status.lowercase()})"
        lines += when (r.milOn) {
            true -> "Check-engine light: on"
            false -> "Check-engine light: off"
            null -> "Check-engine light: not read"
        }
        if (r.dtcs.isNotEmpty()) {
            lines += ""; lines += "Warnings found:"
            r.dtcs.forEach { d ->
                val notes = listOfNotNull(kindLabel(d.kind).lowercase(), d.module.ifEmpty { null },
                    "came back after clearing".takeIf { d.code in cameBack })
                lines += "• ${d.code} (${notes.joinToString(", ")}): ${car.describe(d.code)}"
            }
        }
        if (diff != null) {
            lines += ""; lines += "Since the check before:"
            lines += if (diff.newCodes.isEmpty()) "• No new warnings" else "• New: ${diff.newCodes.joinToString(", ")}"
            if (diff.stillThere.isNotEmpty()) lines += "• Still there: ${diff.stillThere.joinToString(", ")}"
            if (diff.goneCodes.isNotEmpty()) lines += "• Gone: ${diff.goneCodes.joinToString(", ")}"
        }
        if (withReadings) readings(r).takeIf { it.isNotEmpty() }?.let { rs ->
            lines += ""; lines += "Readings at the time:"
            rs.forEach { lines += "• ${it.label}: ${it.value}" }
        }
        lines += ""
        lines += "This shows what the car's computer reported during the check. It isn't a full inspection, " +
            "and a mechanic should confirm the cause of any issue."
        return lines.joinToString("\n")
    }

    // ------------------------------------------------------------------ move and delete

    /** Put the check under the car it was really made on (e.g. an old check from before cars were saved). */
    private fun moveSheet(r: CheckRecord, cars: List<Car>) = a.sheet { dismiss ->
        vbox(12) {
            add(title("Which car was this?", 20f))
            add(body("Move this check to the car it was made on.", R.color.text_secondary))
            val options = cars.map { Pair<String?, String>(it.id, it.name) } + Pair<String?, String>(null, "No car")
            add(listCard(options.map { (id, name) ->
                val on = id == r.carId
                row(name, leading = icon(R.drawable.ic_check, if (on) R.color.text else R.color.surface, 18), chevron = false) {
                    dismiss(); if (!on) a.ctl.assignCheck(r.id, id)
                }
            }))
            if (r.vin != null) add(note("A check with a saved car's chassis number goes back under that car when it's next connected."))
        }
    }

    private fun confirmDelete(r: CheckRecord) = a.sheet { dismiss ->
        vbox(14) {
            add(title("Delete this check?", 20f))
            add(body("It will be removed from your phone for good.", R.color.text_secondary))
            add(hbox(12) {
                add(button("Keep it", Ui.Btn.QUIET) { dismiss() }, weight = 1f)
                add(button("Delete", Ui.Btn.DANGER) { dismiss(); a.ctl.deleteCheck(r.id); a.back() }, weight = 1f)
            })
        }
    }

    override fun refreshesOn(e: Ev) = e == Ev.HISTORY || e == Ev.CARS
}
