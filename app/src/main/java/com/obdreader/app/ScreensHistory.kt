package com.obdreader.app

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import com.obdreader.app.CarStatus.Level
import com.obdreader.app.CarStatus.plural
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// History: saved checks, what changed, and issues that came back after clearing -------------------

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

/** One line on what the check found, e.g. "2 issues". */
fun checkHeadline(r: CheckRecord): String {
    val permanent = r.dtcs.filter { it.kind == Dtc.Kind.PERMANENT }.map { it.code }.distinct()
    return when {
        r.codes.isNotEmpty() -> plural(r.codes.size, "issue")
        permanent.isNotEmpty() -> plural(permanent.size, "permanent code")
        r.milOn == true -> "Warning light on"
        r.misfire == MisfireSummary.Verdict.PROBLEM -> "Misfire problem"
        r.misfire == MisfireSummary.Verdict.WATCH -> "Misfires worth watching"
        else -> "No issues"
    }
}

/** What changed since the check before: "First check", "1 new · 2 still there", "No change". */
fun checkChange(diff: CheckDiff?): String {
    if (diff == null) return "First check"
    val parts = listOfNotNull(
        diff.newCodes.size.takeIf { it > 0 }?.let { "$it new" },
        diff.goneCodes.size.takeIf { it > 0 }?.let { "$it gone" },
        diff.stillThere.size.takeIf { it > 0 }?.let { "$it still there" },
    )
    return parts.joinToString(" · ").ifEmpty { "No change" }
}

/** Headline plus what changed since the check before, e.g. "2 issues · 1 new". */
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
        background = shape(color(bg), 8f)
        layoutParams = LinearLayout.LayoutParams(dp(width), dp(height))
    }

/** Status with a dot in front, e.g. "● Worth watching". */
private fun Ui.statusLabel(tone: CheckTone): View = hbox(6) {
    add(dot(color(tone.fill), 6))
    add(text(tone.status, 12f, tone.fg, Ui.Weight.MEDIUM, maxLines = 1))
}

/** White rounded row: icon and title on the left, a value and chevron on the right. */
private fun Ui.linkRow(iconRes: Int, title: String, value: String?, onClick: () -> Unit): View = hbox(8) {
    background = pressable(shape(color(R.color.surface), Ui.CARD_RADIUS))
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

class HistoryScreen(a: MainActivity) : Screen(a) {
    override val navTab = MainActivity.TAB_HISTORY

    /** How many checks are listed; "Show older checks" adds another page. */
    private var shown = PAGE
    private var filter = Filter.ALL

    private enum class Filter(val label: String) { ALL("All"), ISSUES("Issues"), GOOD("All good") }

    override fun build(): View = with(ui) {
        // Session.isDemo stays set after a demo disconnect, so only count it while connected
        val demo = Session.isDemo && a.ctl.state != ObdController.State.OFFLINE
        val cars = a.ctl.cars()
        val all = a.ctl.checkHistory()
        // the current car's checks: switching car (Home's car name) shows another car's
        val carId = if (demo) null else a.ctl.currentCar?.id
        // demo checks only while demo mode is on, so the simulated car never mixes with a real one
        val checks = all.filter { it.demo == demo && (demo || it.carId == carId) }
        val times = checks.map { it.timeMs }.toSet()
        val comebacks = a.ctl.comebacks(demo, carId).filter { it.backAtMs in times }

        vbox {
            add(hbox(8) {
                setPadding(dp(24), dp(16), dp(16), 0)
                minimumHeight = dp(64)
                add(title("History", 20f).apply { letterSpacing = -0.01f }, weight = 1f)
                // with nothing saved at all, Restore sits on the page itself, so the menu would hold nothing more
                if (all.isNotEmpty()) {
                    lateinit var more: View
                    more = roundButton(R.drawable.ic_more, "More options") { menu(more, hasChecks = true, canDelete = checks.isNotEmpty()) }
                    add(more)
                }
            })
            add(page(gap = 24) {
                if (checks.isEmpty()) add(emptyState(hiddenDemoChecks = !demo && all.any { it.demo }, restore = all.isEmpty()))
                else {
                    if (comebacks.isNotEmpty()) add(comebackCard(comebacks, checks, cars.associateBy { it.id }))
                    if (checks.size > 1) add(filters())
                    val listed = checks.filter { r ->
                        when (filter) {
                            Filter.ALL -> true
                            Filter.ISSUES -> checkTone(r) != CheckTone.OK
                            Filter.GOOD -> checkTone(r) == CheckTone.OK
                        }
                    }
                    if (listed.isEmpty()) add(note(if (filter == Filter.ISSUES) "No checks with issues." else "No checks without issues.")
                        .apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)) })
                    val cameBack = comebacks.map { it.backAtMs }.toSet()
                    listed.take(shown).groupBy { groupTitle(it.timeMs) }.forEach { (title, items) ->
                        add(vbox(12) {
                            add(text(title, 12f, R.color.muted, Ui.Weight.MEDIUM).apply { setPadding(dp(8), 0, dp(8), 0) })
                            add(listCard(items.map { checkRow(it, it.timeMs in cameBack) }))
                        })
                    }
                    if (listed.size > shown) add(link("Show older checks (${listed.size - shown} more)") { shown += PAGE; a.rerender() }
                        .apply { gravity = Gravity.CENTER })
                }
            })
        }
    }

    /** All, Issues, All good: pills, the chosen one in ink. */
    private fun Ui.filters(): View = hbox(8) {
        Filter.values().forEach { f ->
            val on = f == filter
            add(FrameLayout(c).apply {
                minimumHeight = dp(48)
                addView(text(f.label, 13f, if (on) R.color.on_ink else R.color.text, Ui.Weight.MEDIUM, maxLines = 1).apply {
                    background = pressable(shape(color(if (on) R.color.ink else R.color.surface), 18f), onDark = on)
                    minHeight = dp(36); gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), 0, dp(16), 0)
                }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL))
                isSelected = on; isClickable = true
                contentDescription = f.label
                setOnClickListener { if (!on) { filter = f; shown = PAGE; a.rerender() } }
            })
        }
    }

    /** One saved check: when, how many issues (in its colour) and what changed; it opens the check. */
    private fun Ui.checkRow(r: CheckRecord, cameBack: Boolean): View = hbox(12) {
        val tone = checkTone(r)
        val diff = a.ctl.checkDiff(r)
        minimumHeight = dp(64)
        setPadding(0, dp(12), 0, dp(12))
        add(vbox(4) {
            add(text(checkTime(r.timeMs), 15f))
            val head = checkHeadline(r)
            val rest = listOfNotNull(checkChange(diff), "came back after clearing".takeIf { cameBack })
            add(text(android.text.SpannableStringBuilder(head).apply {
                setSpan(android.text.style.ForegroundColorSpan(color(tone.fg)), 0, head.length, 0)
                setSpan(FontSpan(medium), 0, head.length, 0)
                append(rest.joinToString(" · ", prefix = " · "))
            }, 12f, R.color.muted, spacing = 1.1f))
        }, weight = 1f)
        add(icon(R.drawable.ic_chevron, R.color.muted, 16))
        background = pressable(shape(android.graphics.Color.TRANSPARENT, 8f))
        isClickable = true
        contentDescription = "${checkTime(r.timeMs)}, ${checkSummary(r, diff)}"
        setOnClickListener { a.push(CheckDetailScreen(a, r)) }
    }

    /** Back up, restore and delete all, under the "More options" button. */
    private fun menu(anchor: View, hasChecks: Boolean, canDelete: Boolean) = with(ui) {
        lateinit var popup: android.widget.PopupWindow
        fun item(iconRes: Int, label: String, sub: String?, danger: Boolean = false, onClick: () -> Unit) = hbox(12) {
            minimumHeight = dp(if (sub != null) 64 else 56)
            setPadding(0, dp(12), 0, dp(12))
            add(icon(iconRes, if (danger) R.color.red_text else R.color.text, 18))
            add(vbox(2) {
                add(text(label, 15f, if (danger) R.color.red_text else R.color.text, if (danger) Ui.Weight.MEDIUM else Ui.Weight.REGULAR))
                if (sub != null) add(text(sub, 12f, R.color.muted))
            }, weight = 1f)
            background = pressable(shape(android.graphics.Color.TRANSPARENT, 8f))
            isClickable = true; setOnClickListener { popup.dismiss(); onClick() }
        }
        val content = vbox {
            background = shape(color(R.color.surface), Ui.CARD_RADIUS)
            elevation = dp(8).toFloat()
            setPadding(dp(16), dp(4), dp(16), dp(4))
            if (hasChecks) add(item(R.drawable.ic_upload, "Back up history", "Saves a file you can move to a new phone") { confirmBackup() })
            add(item(R.drawable.ic_download, "Restore history", null) { a.importHistory() })
            // only beside checks the user can see: on an empty list it would wipe checks they can't (other cars, demo)
            if (canDelete) {
                add(View(c).apply { setBackgroundColor(color(R.color.stroke)) }, height = 1)
                add(item(R.drawable.ic_trash, "Delete all history", null, danger = true) { confirmDeleteAll() })
            }
        }
        popup = android.widget.PopupWindow(content, dp(288), ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            elevation = dp(8).toFloat()
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            showAsDropDown(anchor, anchor.width - dp(288), dp(8))
        }
    }

    /** Issues that were cleared and came back: the headline of the tab when there are any. */
    private fun Ui.comebackCard(comebacks: List<Comeback>, checks: List<CheckRecord>, carsById: Map<String, Car>): View = card(gap = 0) {
        val byTime = checks.associateBy { it.timeMs }
        add(hbox(12, center = false) {
            add(iconTile(R.drawable.ic_refresh, R.color.red_text, color(R.color.red_bg), 44, 18, 14f))
            add(vbox(4) {
                add(text(if (comebacks.size == 1) "An issue came back" else "${comebacks.size} issues came back", 15f, weight = Ui.Weight.MEDIUM))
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

    /**
     * No checks yet: a faded list showing what will collect here, what it's for, and the one next step (connect, or
     * check). [restore]: nothing is saved on this phone at all, so a new phone's backup is offered too.
     */
    private fun Ui.emptyState(hiddenDemoChecks: Boolean, restore: Boolean): View = vbox(24) {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(560)
        add(listCard(listOf(R.color.red to 112, R.color.amber to 96, R.color.green to 120).map { (dotRes, width) ->
            hbox(12) {
                minimumHeight = dp(56)
                add(dot(color(dotRes), 10))
                add(vbox(6) {
                    add(View(c).apply { background = shape(color(R.color.fill), 5f) }, width = width, height = 10)
                    add(View(c).apply { background = shape(color(R.color.stroke), 4f) }, width = width / 2, height = 8)
                }, weight = 1f)
                add(icon(R.drawable.ic_chevron, R.color.fill, 14))
            }
        }).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }).apply {
            (layoutParams as LinearLayout.LayoutParams).apply { leftMargin = dp(24); rightMargin = dp(24) }
        }
        add(vbox(8) {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), 0, dp(16), 0)
            add(text("No checks yet", 22f, weight = Ui.Weight.MEDIUM, center = true).apply { letterSpacing = -0.01f })
            add(text("Every check is saved here, so you can see what changed and spot issues that come back after they were cleared.",
                15f, R.color.muted, center = true, spacing = Ui.PARAGRAPH))
        })
        if (hiddenDemoChecks) add(notice("Checks made with the demo car only show while the demo is running.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
        add(vbox(8) {
            if (a.ctl.state == ObdController.State.CONNECTED) add(button(if (a.checking) "Checking…" else "Run diagnostics", Ui.Btn.BRAND, iconRes = R.drawable.ic_diagnostics) {
                a.checkCar()
            }) else add(button("Connect adapter", Ui.Btn.BRAND, iconRes = R.drawable.ic_bluetooth) { a.push(ConnectScreen(a)) })
            if (restore) {
                add(button("Restore from a backup", Ui.Btn.GHOST, R.drawable.ic_download) { a.importHistory() })
                add(note("New phone? Restore brings your saved checks and cars across.").apply {
                    gravity = Gravity.CENTER; setPadding(dp(16), dp(4), dp(16), 0)
                })
            }
        })
    }

    /** The backup holds the VIN, car names and the time of every check, so say so before it's sent anywhere. */
    private fun confirmBackup() = a.sheet { dismiss ->
        vbox(16) {
            add(iconTile(R.drawable.ic_upload, R.color.blue_text, color(R.color.blue_bg), 48, 22, 24f))
            add(title("Back up history", 24f))
            add(body("The file includes your cars’ names, chassis numbers (VIN) and the time of every check. Only send it to people you trust."))
            add(hbox(12) {
                add(button("Cancel", Ui.Btn.SECONDARY) { dismiss() }, weight = 1f)
                add(button("Back up") { dismiss(); a.exportHistory() }, weight = 1f)
            })
        }
    }

    private fun confirmDeleteAll() = a.sheet { dismiss ->
        vbox(16) {
            add(iconTile(R.drawable.ic_trash, R.color.red_text, color(R.color.red_bg), 48, 22, 24f))
            add(title("Delete all history?", 24f))
            add(body("This removes every saved check and battery result from this phone, for every car. It can’t be undone. Back up first if you might need them."))
            add(hbox(12) {
                add(button("Keep history", Ui.Btn.SECONDARY) { dismiss() }, weight = 1f)
                add(button("Delete all", Ui.Btn.DANGER) { dismiss(); a.ctl.clearHistory() }, weight = 1f)
            })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.HISTORY, Ev.CARS, Ev.STATE, Ev.SCAN)

    private companion object {
        const val PAGE = 30
        const val MAX_COMEBACKS = 3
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
                val cars = a.ctl.cars()
                codeCards(r, diff, cameBack, CodeCar.of(r, cars.associateBy { it.id })).forEach { add(it) }
                readingsCard(r)?.let { add(it) }
                if (prev != null) add(linkRow(R.drawable.ic_clock, "Check before", checkTime(prev.timeMs)) { a.push(CheckDetailScreen(a, prev)) })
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
            add(text(if (n == 1) "issue" else "issues", 20f, R.color.muted).apply { setPadding(0, 0, 0, dp(6)) })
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

    /** What was found, and what's gone since the check before, each in one card. [car]: the check's own car, which its codes are described for. */
    private fun Ui.codeCards(r: CheckRecord, diff: CheckDiff?, cameBack: Set<String>, car: CodeCar): List<View> {
        val found = if (r.dtcs.isEmpty()) listOf(text("Your car reported no issues.", 15f, R.color.text_secondary).apply {
            setPadding(0, dp(8), 0, dp(12))
        }) else r.dtcs.map { d ->
            val back = d.code in cameBack
            val (fg, bg) = if (back) R.color.red_text to R.color.red_bg else kindTone(d.kind)
            val change = when {
                back -> "came back after clearing"
                diff == null || d.kind == Dtc.Kind.PERMANENT -> null
                d.code in diff.newCodes -> "new"
                else -> "still there"
            }
            val meta = listOfNotNull(kindLabel(d.kind), d.module.ifEmpty { null }, change).joinToString(" · ")
            codeRow(d.code, car.describe(d.code), meta, fg, bg)
        }
        val gone = diff?.goneCodes.orEmpty().map { code ->
            codeRow(code, car.describe(code), "Not reported this time", R.color.green_text, R.color.green_bg)
        }
        return listOfNotNull(labelledCard("Issues found", found), gone.takeIf { it.isNotEmpty() }?.let { labelledCard("Gone since the check before", it) })
    }

    private fun Ui.codeRow(code: String, title: String, meta: String, fg: Int, bg: Int): View = hbox(12) {
        minimumHeight = dp(64)
        setPadding(0, dp(12), 0, dp(12))
        add(codeChip(code, fg, bg))
        add(vbox(2) {
            add(text(title, 15f, weight = Ui.Weight.MEDIUM, spacing = 1.05f))
            add(text(meta, 12f, R.color.muted))
        }, weight = 1f)
    }

    /** A card with a small grey label at the top and its rows split by lines: the saved check's cards all look like this. */
    private fun Ui.labelledCard(label: String, rows: List<View>): View = vbox {
        background = shape(color(R.color.surface), Ui.CARD_RADIUS)
        setPadding(dp(20), dp(8), dp(20), dp(8))
        add(text(label, 12f, R.color.muted).apply { setPadding(0, dp(12), 0, dp(4)) })
        rows.forEachIndexed { i, row -> if (i > 0) add(divider()); add(row) }
    }

    /** Only the readings this check actually saved: the card and the shared report both list these (not the VIN). */
    private fun readings(r: CheckRecord): List<Reading> = buildList {
        r.batteryV?.let { add(Reading("12V battery", Units.of(it, "V", 1).text)) }
        r.coolantC?.let { c -> add(Reading("Engine temp", Units.temperature(c).text, levelText(CarStatus.coolantLevel(c)))) }
        if (r.readinessComplete != null && r.readinessTotal != null) {
            if (r.readinessTotal == 0) add(Reading("Emissions self-checks", "Not reported"))
            else add(Reading("Emissions self-checks", "${r.readinessComplete} of ${r.readinessTotal} ready",
                if (r.readinessComplete >= r.readinessTotal) R.color.green_text else R.color.amber_text))
        }
        r.misfire?.let { add(Reading("Misfires", misfireText(r, it), misfireColor(it))) }
        r.testsFailed?.let { n ->
            add(Reading("Self-tests outside limits", if (n == 0) "None" else n.toString(), if (n == 0) R.color.green_text else R.color.red_text))
        }
    }

    /** Null when the check saved nothing to show. The VIN isn't shown here (the driver doesn't need it); a share can add it. */
    private fun Ui.readingsCard(r: CheckRecord): View? {
        val rows = readings(r)
        if (rows.isEmpty() && r.adapter == null) return null
        fun line(label: String, value: String, colorRes: Int = R.color.text) = hbox(16) {
            minimumHeight = dp(48)
            add(text(label, 15f, R.color.text_secondary), weight = 1f)
            add(text(value, 15f, colorRes, Ui.Weight.MEDIUM).apply { gravity = Gravity.END }, weight = 1f)
        }
        return labelledCard("Readings at the time",
            rows.map { line(it.label, it.value, it.colorRes) } + listOfNotNull(r.adapter?.let { line("Adapter", it) }))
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
                if (hasReadings) add(switchRow("Readings at the time", "12V battery, engine temp, emissions self-checks", withReadings) { withReadings = it; refresh() })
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
            lines += ""; lines += "Issues found:"
            r.dtcs.forEach { d ->
                val notes = listOfNotNull(kindLabel(d.kind).lowercase(), d.module.ifEmpty { null },
                    "came back after clearing".takeIf { d.code in cameBack })
                lines += "• ${d.code} (${notes.joinToString(", ")}): ${car.reportLine(d.code)}"
            }
        }
        if (diff != null) {
            lines += ""; lines += "Since the check before:"
            lines += if (diff.newCodes.isEmpty()) "• No new issues" else "• New: ${diff.newCodes.joinToString(", ")}"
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
