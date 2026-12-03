package com.obdreader.app

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A code clear: when, and the codes that were showing just before it. */
data class CodeClear(val timeMs: Long, val codes: List<String>, val demo: Boolean)

/** The saved history: every check and every code clear. */
data class HistoryData(val checks: List<CheckRecord>, val clears: List<CodeClear>)

/** A file that isn't a usable history backup. [message] is a plain sentence for the user. */
class BackupFormatException(message: String) : Exception(message)

/** What an import did. */
data class ImportResult(
    /** Checks that weren't on this phone yet. */
    val added: Int,
    /** Checks already on this phone (same check), left as they were. */
    val alreadyThere: Int,
    /** Entries in the file that were damaged or not understood, and left out. */
    val skipped: Int,
    /** Older checks dropped because the history keeps only the newest [HistoryBackup.MAX_CHECKS]. */
    val droppedOldest: Int,
    /** Code clears that weren't on this phone yet (they feed "came back after clearing"). */
    val clearsAdded: Int = 0,
) {
    /** One or two plain sentences for the user. */
    fun summary(): String {
        val parts = mutableListOf(
            when (added) { 0 -> "No new checks to import"; 1 -> "Imported 1 check"; else -> "Imported $added checks" } +
                if (alreadyThere > 0) " ($alreadyThere already on this phone)." else ".")
        if (skipped > 0) parts += if (skipped == 1) "1 entry was left out (damaged, or dated in the future)."
            else "$skipped entries were left out (damaged, or dated in the future)."
        if (clearsAdded > 0) parts += if (clearsAdded == 1) "Added 1 code clear." else "Added $clearsAdded code clears."
        if (droppedOldest > 0) parts += "The oldest $droppedOldest were removed to stay within ${HistoryBackup.MAX_CHECKS}."
        return parts.joinToString(" ")
    }
}

/**
 * The history file format, used both for the app's own storage (checks.json) and for backups
 * shared to another phone. Pure (org.json only, no Android), so it can be checked on a computer.
 *
 * The format is versioned. A file from a newer app version is refused rather than half-read.
 * Every entry is checked when reading. Imports get the strict rules, because a shared file can
 * contain anything; the app's own file only has to be well formed, so a wrong phone clock or an
 * unusual VIN never makes the app throw away its own history.
 *
 * Note for the checks in tools/history_check: they run on the desktop org.json, not Android's.
 * The two differ (for example on JSON null), so this code never relies on those differences.
 */
object HistoryBackup {
    const val FORMAT = "obd-reader-history"
    const val VERSION = 1
    /** The history keeps at most this many checks (and clears), newest first. */
    const val MAX_CHECKS = 500
    /** Several times any real backup (500 checks is about 300 KB); refuse anything larger. */
    const val MAX_FILE_BYTES = 2L * 1024 * 1024

    /** Where a file comes from: the app's own storage (trusted) or an import (checked strictly). */
    enum class Source { STORAGE, IMPORT }

    private val CODE = Regex("[PCBU][0-9A-F]{4}")
    /** Imports: 17 letters/digits, as the app's own VIN reader accepts. Anything else becomes "not read". */
    private val VIN = Regex("[A-Z0-9]{17}")
    private const val MAX_TEXT = 100
    private const val MAX_CODES_PER_ENTRY = 200
    /** More entries than the history could ever hold: refused as a whole, before reading them. */
    private const val MAX_ENTRIES = 2 * MAX_CHECKS
    /** A history file is 5 levels deep; anything much deeper is refused before parsing (no parser recursion). */
    private const val MAX_DEPTH = 16
    /** Imports: checks dated more than a day ahead of this phone's clock are treated as damaged. */
    private const val FUTURE_SLACK_MS = 24 * 60 * 60 * 1000L
    // Imports: plausible ranges. A value outside is dropped (the check is kept).
    private val READINESS_RANGE = 0..32
    private val CYLINDER_RANGE = 1..16
    private val TESTS_FAILED_RANGE = 0..1000
    private val BATTERY_RANGE = 0.0..40.0
    private val COOLANT_RANGE = -60.0..250.0

    // ------------------------------------------------------------------ writing

    fun encode(h: HistoryData): String {
        val root = JSONObject()
        root.put("format", FORMAT)
        root.put("version", VERSION)
        root.put("checks", JSONArray().apply { h.checks.forEach { put(checkToJson(it)) } })
        root.put("clears", JSONArray().apply {
            h.clears.forEach { c -> put(JSONObject().put("time", c.timeMs).put("demo", c.demo).put("codes", JSONArray(c.codes))) }
        })
        return root.toString()
    }

    /**
     * A spreadsheet-friendly copy: one row per check, oldest first. For reading only; import uses
     * the JSON backup. Times are written with their offset from UTC, in [zone].
     */
    fun csv(checks: List<CheckRecord>, zone: TimeZone = TimeZone.getDefault()): String {
        val time = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { timeZone = zone }
        fun num(v: Double?, decimals: Int) = v?.let { String.format(Locale.US, "%.${decimals}f", it) } ?: ""
        fun codes(r: CheckRecord, k: Dtc.Kind) = r.dtcs.filter { it.kind == k }.map { it.code }.distinct().joinToString(" ")
        val rows = mutableListOf(listOf("time", "demo", "vin", "check_engine_light", "stored_codes", "pending_codes",
            "permanent_codes", "readiness_complete", "readiness_total", "battery_v", "coolant_c", "misfire",
            "misfire_cylinder", "self_tests_failed"))
        for (r in checks.sortedBy { it.timeMs }) {
            rows += listOf(
                time.format(Date(r.timeMs)), if (r.demo) "yes" else "no", r.vin.orEmpty(),
                when (r.milOn) { true -> "on"; false -> "off"; null -> "" },
                codes(r, Dtc.Kind.STORED), codes(r, Dtc.Kind.PENDING), codes(r, Dtc.Kind.PERMANENT),
                r.readinessComplete?.toString().orEmpty(), r.readinessTotal?.toString().orEmpty(),
                num(r.batteryV, 1), num(r.coolantC, 0), r.misfire?.name?.lowercase().orEmpty(),
                r.misfireCylinder?.toString().orEmpty(), r.testsFailed?.toString().orEmpty(),
            )
        }
        return rows.joinToString("") { row -> row.joinToString(",") { csvCell(it) } + "\r\n" }
    }

    // ------------------------------------------------------------------ reading

    /** Result of [decode]: the usable entries and how many were left out. */
    data class Decoded(val history: HistoryData, val skipped: Int)

    /**
     * Read a history file. Damaged entries are left out and counted, not fatal.
     * [nowMs] is only used for [Source.IMPORT] (entries from the future).
     * @throws BackupFormatException when the file as a whole isn't a history file this version understands.
     */
    fun decode(text: String, nowMs: Long, source: Source = Source.IMPORT): Decoded {
        val notBackup = "This file isn't an OBD Reader history backup."
        if (nestingDepth(text) > MAX_DEPTH) throw BackupFormatException(notBackup)
        val root = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw BackupFormatException(notBackup)
        } catch (e: StackOverflowError) {
            // the real guard against deep nesting: the lenient parsers accept tricks (comments,
            // unquoted words) that the cheap scan above can't follow, and Android's has no depth limit
            throw BackupFormatException(notBackup)
        }
        if (root.has("format") && root.opt("format") !is String) throw BackupFormatException(notBackup)
        val format = optText(root, "format").orEmpty()
        // the app's own checks.json from before backups existed has no "format"; accept it by its shape
        if (format.isNotEmpty() && format != FORMAT || format.isEmpty() && !root.has("checks")) {
            throw BackupFormatException(notBackup)
        }
        if ((root.optJSONArray("checks")?.length() ?: 0) > MAX_ENTRIES || (root.optJSONArray("clears")?.length() ?: 0) > MAX_ENTRIES) {
            throw BackupFormatException("This file has more entries than a history backup can hold.")
        }
        val strict = source == Source.IMPORT
        val version = root.optInt("version", 1)
        if (version > VERSION) {
            throw BackupFormatException("This backup was made by a newer version of the app. Update the app, then import it again.")
        }
        var skipped = 0
        val checks = mutableListOf<CheckRecord>()
        root.optJSONArray("checks")?.let { a ->
            for (i in 0 until a.length()) {
                val r = a.optJSONObject(i)?.let { checkFromJson(it, nowMs, strict) }
                if (r == null) skipped++ else checks += r
            }
        }
        val clears = mutableListOf<CodeClear>()
        root.optJSONArray("clears")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i)?.let { clearFromJson(it, nowMs, strict) }
                if (c == null) skipped++ else clears += c
            }
        }
        return Decoded(HistoryData(checks, clears), skipped)
    }

    // ------------------------------------------------------------------ merging

    /** Result of [merge]: the new history to save, and what happened (with [Decoded.skipped] from the caller). */
    data class Merged(val history: HistoryData, val added: Int, val alreadyThere: Int, val droppedOldest: Int, val clearsAdded: Int)

    /**
     * Add [incoming] to [current]. A check is the same check when its id matches; the one on this
     * phone is kept. The result is oldest first and trimmed to the newest [max] checks and clears.
     */
    fun merge(current: HistoryData, incoming: HistoryData, max: Int = MAX_CHECKS): Merged {
        val ids = current.checks.mapTo(HashSet()) { it.id }
        val fresh = incoming.checks.distinctBy { it.id }.filter { it.id !in ids }
        val all = (current.checks + fresh).sortedBy { it.timeMs }
        val kept = all.takeLast(max)
        val clearKeys = current.clears.mapTo(HashSet()) { it.timeMs to it.demo }
        val freshClears = incoming.clears.filter { (it.timeMs to it.demo) !in clearKeys }.distinctBy { it.timeMs to it.demo }
        val clears = (current.clears + freshClears).sortedBy { it.timeMs }.takeLast(max)
        val keptIds = kept.mapTo(HashSet()) { it.id }
        return Merged(
            HistoryData(kept, clears),
            added = fresh.count { it.id in keptIds },
            alreadyThere = incoming.checks.distinctBy { it.id }.size - fresh.size,
            droppedOldest = all.size - kept.size,
            clearsAdded = freshClears.count { it in clears },
        )
    }

    // ------------------------------------------------------------------ JSON for one entry

    private fun checkToJson(r: CheckRecord) = JSONObject().apply {
        put("id", r.id); put("time", r.timeMs); put("demo", r.demo)
        r.vin?.let { put("vin", it) }; r.adapter?.let { put("adapter", it) }
        r.milOn?.let { put("mil", it) }
        put("dtcs", JSONArray().apply { r.dtcs.forEach { d -> put(JSONObject().put("code", d.code).put("kind", d.kind.name).put("module", d.module)) } })
        r.readinessComplete?.let { put("ready", it) }; r.readinessTotal?.let { put("readyOf", it) }
        r.batteryV?.let { put("battery", it) }; r.coolantC?.let { put("coolant", it) }
        r.misfire?.let { put("misfire", it.name) }; r.misfireCylinder?.let { put("misfireCyl", it) }
        r.testsFailed?.let { put("testsFailed", it) }
    }

    /**
     * One check, or null if it's damaged (wrong types, impossible values, unknown codes).
     * [strict] (imports) also refuses future dates and drops implausible values and VINs.
     */
    private fun checkFromJson(o: JSONObject, nowMs: Long, strict: Boolean): CheckRecord? = try {
        val id = o.getLong("id")
        val time = o.getLong("time")
        require(id > 0 && time > 0)
        require(!strict || time <= nowMs + FUTURE_SLACK_MS)
        val dtcArray = o.optJSONArray("dtcs") ?: JSONArray()
        require(dtcArray.length() <= MAX_CODES_PER_ENTRY)
        val dtcs = List(dtcArray.length()) { i ->
            val d = dtcArray.getJSONObject(i)
            val code = d.getString("code")
            require(CODE.matches(code))
            Dtc(code, Dtc.Kind.valueOf(d.getString("kind")), optText(d, "module").orEmpty().take(MAX_TEXT))
        }
        // imports: an implausible number is dropped; the app's own file is taken as written
        fun <T : Comparable<T>> T?.within(range: ClosedRange<T>) = this?.takeIf { !strict || it in range }
        val ready = optInt(o, "ready").within(READINESS_RANGE)
        val readyOf = optInt(o, "readyOf").within(READINESS_RANGE)
        val bothReadiness = ready != null && readyOf != null && ready <= readyOf
        val vin = optText(o, "vin")
        CheckRecord(
            id = id, timeMs = time, demo = o.optBoolean("demo"),
            vin = if (strict) vin?.takeIf { VIN.matches(it) } else vin?.ifEmpty { null },
            adapter = optText(o, "adapter")?.ifEmpty { null }?.take(MAX_TEXT),
            milOn = if (o.has("mil") && !o.isNull("mil")) o.getBoolean("mil") else null, dtcs = dtcs,
            readinessComplete = ready.takeIf { bothReadiness || readyOf == null },
            readinessTotal = readyOf.takeIf { bothReadiness || ready == null },
            batteryV = optFinite(o, "battery").within(BATTERY_RANGE),
            coolantC = optFinite(o, "coolant").within(COOLANT_RANGE),
            misfire = optText(o, "misfire")?.ifEmpty { null }?.let { MisfireSummary.Verdict.valueOf(it) },
            misfireCylinder = optInt(o, "misfireCyl").within(CYLINDER_RANGE),
            testsFailed = optInt(o, "testsFailed").within(TESTS_FAILED_RANGE),
        )
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) { // require() and unknown enum names
        null
    }

    private fun clearFromJson(o: JSONObject, nowMs: Long, strict: Boolean): CodeClear? = try {
        val time = o.getLong("time")
        require(time > 0)
        require(!strict || time <= nowMs + FUTURE_SLACK_MS)
        val a = o.getJSONArray("codes")
        require(a.length() <= MAX_CODES_PER_ENTRY)
        val codes = List(a.length()) { a.getString(it) }
        require(codes.all { CODE.matches(it) })
        CodeClear(time, codes, o.optBoolean("demo"))
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    // Explicit null handling: desktop and Android org.json disagree on optString for JSON null.
    // A non-text value counts as missing; Android's getString would turn a number into text, desktop's throws.
    private fun optText(o: JSONObject, k: String): String? = o.opt(k) as? String

    private fun optInt(o: JSONObject, k: String): Int? = if (!o.has(k) || o.isNull(k)) null else o.getInt(k)

    private fun optFinite(o: JSONObject, k: String): Double? =
        if (!o.has(k) || o.isNull(k)) null else o.getDouble(k).takeIf { it.isFinite() }

    /**
     * Deepest nesting of { and [ outside "…" and '…' strings (org.json accepts both). A cheap first
     * refusal, not the only guard: see the StackOverflowError catch in [decode].
     */
    internal fun nestingDepth(text: String): Int {
        var depth = 0; var max = 0; var quote: Char? = null; var escaped = false
        for (c in text) {
            when {
                escaped -> escaped = false
                quote != null && c == '\\' -> escaped = true
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '{' || c == '[' -> { depth++; if (depth > max) max = depth }
                c == '}' || c == ']' -> depth--
            }
        }
        return max
    }

    /** Quote a cell when needed. A leading = + - @ is neutralised so spreadsheets don't run it as a formula. */
    private fun csvCell(raw: String): String {
        val c = if (raw.isNotEmpty() && raw[0] in "=+@" || raw.startsWith("-") && raw.toDoubleOrNull() == null) "'$raw" else raw
        return if (c.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + c.replace("\"", "\"\"") + "\"" else c
    }
}
