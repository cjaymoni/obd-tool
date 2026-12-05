package com.obdreader.app

import android.view.View
import com.obdreader.app.CarStatus.Level
import com.obdreader.app.CarStatus.plural
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// History: saved checks, what changed, and warnings that came back after clearing -----------------

/** How a saved check turned out. Colours keep their fixed meanings (see CLAUDE.md). */
enum class CheckTone(val fg: Int, val bg: Int, val iconRes: Int) {
    FAULT(R.color.red_text, R.color.red_bg, R.drawable.ic_warning),
    WARNING(R.color.amber_text, R.color.amber_bg, R.drawable.ic_warning),
    INFO(R.color.blue_text, R.color.blue_bg, R.drawable.ic_info),
    OK(R.color.green_text, R.color.green_bg, R.drawable.ic_check),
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

/** A saved check's code, described with that check's own VIN (never the current car's: it may be another car). */
private fun describe(code: String, vin: String?) = describeCode(code, vin)

private fun kindLabel(k: Dtc.Kind) = when (k) {
    Dtc.Kind.STORED -> "Confirmed"
    Dtc.Kind.PENDING -> "Seen once"
    Dtc.Kind.PERMANENT -> "Permanent"
}

/** Code in a small coloured box, as on the Codes screen. */
private fun Ui.codeChip(code: String, fg: Int, bg: Int): View = text(code, 12.5f, fg, Ui.Weight.MEDIUM).apply {
    background = shape(color(bg), 8f); setPadding(dp(8), dp(4), dp(8), dp(4)); letterSpacing = 0.03f
}

class HistoryScreen(a: MainActivity) : Screen(a) {
    override val navTab = 2

    /** How many checks are listed; "Show older checks" adds another page. */
    private var shown = PAGE

    override fun build(): View = with(ui) {
        // Session.isDemo stays set after a demo disconnect, so only count it while connected
        val demo = Session.isDemo && a.ctl.state != ObdController.State.OFFLINE
        val all = a.ctl.checkHistory()
        // demo checks only while demo mode is on, so the simulated car never mixes with the real one
        val checks = all.filter { it.demo == demo }
        val comebacks = a.ctl.comebacks(demo)
        page {
            add(title("History", 32f))
            if (demo) add(notice("Showing checks made with the demo car.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
            if (checks.isEmpty()) add(emptyState(hiddenDemoChecks = !demo && all.any { it.demo }))
            else {
                if (comebacks.isNotEmpty()) add(comebackCard(comebacks, checks))
                add(label("Past checks").apply { setPadding(dp(4), dp(4), 0, 0) })
                add(listCard(checks.take(shown).map { checkRow(it) }))
                if (checks.size > shown) add(link("Show older checks (${checks.size - shown} more)") { shown += PAGE; a.rerender() }
                    .apply { gravity = android.view.Gravity.CENTER })
            }
            if (CarStatus.scanned) add(button("Share today's report", Ui.Btn.SECONDARY, R.drawable.ic_share) { a.share(reportText(a), "Share report") })
            add(backupCard(hasChecks = all.isNotEmpty()))
            if (all.isNotEmpty()) add(button("Delete all history", Ui.Btn.DANGER_TEXT, R.drawable.ic_trash) { confirmDeleteAll() })
        }
    }

    /** Move the history to a new phone: share a backup file, or load one. */
    private fun Ui.backupCard(hasChecks: Boolean): View = card {
        add(vbox(2) {
            add(text("Keep your history", 15f, weight = Ui.Weight.MEDIUM))
            add(note("Back it up to move it to a new phone. You also get a spreadsheet copy to read."))
        })
        add(hbox(10) {
            if (hasChecks) add(button("Back up", Ui.Btn.QUIET, R.drawable.ic_share, height = 48) { confirmBackup() }, weight = 1f)
            add(button("Restore", Ui.Btn.QUIET, R.drawable.ic_refresh, height = 48) { a.importHistory() }, weight = 1f)
        })
    }

    /** The backup holds the car's VIN and the time of every check, so say so before it's sent anywhere. */
    private fun confirmBackup() = a.sheet { dismiss ->
        vbox(14) {
            add(title("Back up your history", 22f))
            add(body("You'll get two files to save or send: a backup to restore on another phone, and a spreadsheet you can read.", R.color.text_secondary))
            add(notice("Both include your car's chassis number (VIN) and when each check was made. Only send them to people you trust.",
                R.color.amber_text, R.color.amber_bg, R.drawable.ic_info))
            add(hbox(12) {
                add(button("Cancel", Ui.Btn.QUIET) { dismiss() }, weight = 1f)
                add(button("Back up") { dismiss(); a.exportHistory() }, weight = 1f)
            })
        }
    }

    private fun Ui.emptyState(hiddenDemoChecks: Boolean): View = vbox(12) {
        gravity = android.view.Gravity.CENTER_HORIZONTAL
        background = shape(color(R.color.surface), 24f); lift()
        setPadding(dp(24), dp(32), dp(24), dp(32))
        add(iconTile(R.drawable.ic_clock, R.color.text, color(R.color.surface2), 64, 28, 32f), width = 64, height = 64)
        add(text("No checks yet", 18f, weight = Ui.Weight.MEDIUM, center = true))
        add(note("Every time you check your car, it's saved here. You'll see what changed between checks, and any warning that comes back after it was cleared.")
            .apply { gravity = android.view.Gravity.CENTER })
        if (hiddenDemoChecks) add(note("Checks made with the demo car only show while demo mode is on.").apply { gravity = android.view.Gravity.CENTER })
    }

    /** Warnings that were cleared and came back: the headline of the tab when there are any. */
    private fun Ui.comebackCard(comebacks: List<Comeback>, checks: List<CheckRecord>): View = card(gap = 6) {
        add(hbox(12) {
            add(iconTile(R.drawable.ic_warning, R.color.red_text, color(R.color.red_bg), 40, 20, 12f))
            add(vbox(2) {
                add(text("Came back after clearing", 16f, weight = Ui.Weight.MEDIUM))
                add(note("Switched off, but the problem wasn't fixed. Worth showing a mechanic."))
            }, weight = 1f)
        })
        val byTime = checks.associateBy { it.timeMs }
        comebacks.forEach { cb ->
            val sub = listOf("Cleared ${shortDate(cb.clearedAtMs)}", "back ${shortDate(cb.backAtMs)}", cb.module)
                .filter { it.isNotEmpty() }.joinToString(" · ")
            val check = byTime[cb.backAtMs]
            add(row(describe(cb.code, check?.vin), sub, leading = codeChip(cb.code, R.color.red_text, R.color.red_bg),
                onClick = check?.let { r -> { a.push(CheckDetailScreen(a, r)) } }))
        }
    }

    private fun Ui.checkRow(r: CheckRecord): View {
        val tone = checkTone(r)
        return row(checkTime(r.timeMs), checkSummary(r, a.ctl.checkDiff(r)),
            leading = iconTile(tone.iconRes, tone.fg, color(tone.bg), 40, 20, 12f)) { a.push(CheckDetailScreen(a, r)) }
    }

    private fun confirmDeleteAll() = a.sheet { dismiss ->
        vbox(14) {
            add(title("Delete all history?", 22f))
            add(body("Every saved check is removed from this phone, including ones made with the demo car. " +
                "The app also forgets which warnings were cleared, so it can't tell you if one comes back.", R.color.text_secondary))
            add(hbox(12) {
                add(button("Keep it", Ui.Btn.QUIET) { dismiss() }, weight = 1f)
                add(button("Delete all", Ui.Btn.DANGER) { dismiss(); a.ctl.clearHistory() }, weight = 1f)
            })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.HISTORY, Ev.CODES, Ev.STATE)

    private companion object {
        const val PAGE = 30
    }
}

/** One saved check: its codes, what changed since the check before, and the readings saved with it. */
class CheckDetailScreen(a: MainActivity, private val r: CheckRecord) : Screen(a) {
    override fun build(): View = with(ui) {
        val diff = a.ctl.checkDiff(r)
        val tone = checkTone(r)
        val cameBack = a.ctl.comebacks(r.demo).filter { it.backAtMs == r.timeMs }.map { it.code }.toSet()
        vbox(12) {
            add(header(checkTime(r.timeMs), { a.back() }))
            add(page {
                add(card {
                    add(hbox(12) {
                        add(iconTile(tone.iconRes, tone.fg, color(tone.bg), 48, 22, 14f))
                        add(vbox(2) {
                            add(text(checkHeadline(r), 20f, weight = Ui.Weight.MEDIUM))
                            add(note(when (r.milOn) {
                                true -> "Check-engine light was on"
                                false -> "Check-engine light was off"
                                null -> "Check-engine light wasn't read"
                            }))
                        }, weight = 1f)
                    })
                    if (r.demo) add(hbox { add(chip("Demo car", R.color.blue_text, R.color.blue_bg)) })
                })
                add(codesCard(diff, cameBack))
                readingsCard()?.let { add(it) }
                add(button("Delete this check", Ui.Btn.DANGER_TEXT, R.drawable.ic_trash) { confirmDelete() })
            })
        }
    }

    private fun Ui.codesCard(diff: CheckDiff?, cameBack: Set<String>): View = card(gap = 4) {
        add(label("Warning codes"))
        if (r.dtcs.isEmpty()) add(note("Your car reported no warning codes."))
        r.dtcs.forEach { d ->
            val (fg, bg) = kindColors(d.kind)
            val change = when {
                d.code in cameBack -> "came back after clearing"
                diff == null || d.kind == Dtc.Kind.PERMANENT -> null
                d.code in diff.newCodes -> "new"
                else -> "still there"
            }
            val sub = listOfNotNull(kindLabel(d.kind), d.module.ifEmpty { null }, change).joinToString(" · ")
            add(row(describe(d.code, r.vin), sub, leading = codeChip(d.code, fg, bg)))
        }
        if (diff == null) add(note("This is the first check saved for this car, so there's nothing to compare with yet.")
            .apply { setPadding(0, dp(8), 0, 0) })
        else if (diff.goneCodes.isNotEmpty()) {
            add(label("Gone since the check before").apply { setPadding(0, dp(12), 0, 0) })
            diff.goneCodes.forEach { code ->
                add(row(describe(code, r.vin), leading = codeChip(code, R.color.green_text, R.color.green_bg)))
            }
        }
    }

    /** Only the readings this check actually saved; null when there are none. */
    private fun Ui.readingsCard(): View? {
        val rows = buildList {
            r.batteryV?.let { add(kv("Battery", "%.1f V".format(it))) }
            r.coolantC?.let { c -> add(kv("Engine temperature", Units.temperature(c).text, levelText(CarStatus.coolantLevel(c)))) }
            if (r.readinessComplete != null && r.readinessTotal != null) {
                if (r.readinessTotal == 0) add(kv("Emissions self-checks", "Not reported"))
                else {
                    val done = r.readinessComplete >= r.readinessTotal
                    add(kv("Emissions self-checks", "${r.readinessComplete} of ${r.readinessTotal} done",
                        if (done) R.color.green_text else R.color.amber_text))
                }
            }
            r.misfire?.let { add(kv("Misfires", misfireText(it), misfireColor(it))) }
            r.testsFailed?.let { n -> add(kv("Self-tests outside limits", if (n == 0) "None" else n.toString(),
                if (n == 0) R.color.green_text else R.color.red_text)) }
            r.vin?.let { add(kv("Chassis number (VIN)", it)) }
            r.adapter?.let { add(kv("Adapter", it)) }
        }
        if (rows.isEmpty()) return null
        return card(gap = 0) {
            add(label("Readings at the time").apply { setPadding(0, 0, 0, dp(6)) })
            rows.forEach { add(it) }
        }
    }

    private fun misfireText(v: MisfireSummary.Verdict): String {
        val where = r.misfireCylinder?.let { " (cylinder $it)" }.orEmpty()
        return when (v) {
            MisfireSummary.Verdict.OK -> "Looked normal"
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

    private fun confirmDelete() = a.sheet { dismiss ->
        vbox(14) {
            add(title("Delete this check?", 22f))
            add(body("It will be removed from your phone for good.", R.color.text_secondary))
            add(hbox(12) {
                add(button("Keep it", Ui.Btn.QUIET) { dismiss() }, weight = 1f)
                add(button("Delete", Ui.Btn.DANGER) { dismiss(); a.ctl.deleteCheck(r.id); a.back() }, weight = 1f)
            })
        }
    }

    override fun refreshesOn(e: Ev) = e == Ev.HISTORY
}
