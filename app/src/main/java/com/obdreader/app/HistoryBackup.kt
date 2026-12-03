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
) {
    /** One or two plain sentences for the user. */
    fun summary(): String {
        val parts = mutableListOf(
            when (added) { 0 -> "No new checks to import"; 1 -> "Imported 1 check"; else -> "Imported $added checks" } +
                if (alreadyThere > 0) " ($alreadyThere already on this phone)." else ".")
        if (skipped > 0) parts += if (skipped == 1) "1 damaged entry was left out." else "$skipped damaged entries were left out."
        if (droppedOldest > 0) parts += "The oldest $droppedOldest were removed to stay within ${HistoryBackup.MAX_CHECKS}."
        return parts.joinToString(" ")
    }
}

/**
 * The history file format, used both for the app's own storage (checks.json) and for backups
 * shared to another phone. Pure (org.json only, no Android), so it can be checked on a computer.
 *
 * The format is versioned. A file from a newer app version is refused rather than half-read.
 * Every entry is checked when reading, because an imported file can contain anything.
 */
object HistoryBackup {
    const val FORMAT = "obd-reader-history"
    const val VERSION = 1
    /** The history keeps at most this many checks (and clears), newest first. */
    const val MAX_CHECKS = 500
    /** Bigger than any real backup (500 checks is about 300 KB); refuse anything larger. */
    const val MAX_FILE_BYTES = 5L * 1024 * 1024

    private val CODE = Regex("[PCBU][0-9A-F]{4}")
    /** 17 characters, no I, O or Q (ISO 3779). Anything else is dropped as "VIN not read". */
    private val VIN = Regex("[A-HJ-NPR-Z0-9]{17}")
    private const val MAX_TEXT = 100
    private const val MAX_CODES_PER_ENTRY = 200
    /** Checks dated more than a day ahead of this phone's clock are treated as damaged. */
    private const val FUTURE_SLACK_MS = 24 * 60 * 60 * 1000L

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
     * @throws BackupFormatException when the file as a whole isn't a history file this version understands.
     */
    fun decode(text: String, nowMs: Long): Decoded {
        val root = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw BackupFormatException("This file isn't an OBD Reader history backup.")
        } catch (e: StackOverflowError) {
            // deliberately nested JSON overflows the parser; that must not crash the app
            throw BackupFormatException("This file isn't an OBD Reader history backup.")
        }
        val format = root.optString("format")
        // the app's own checks.json from before backups existed has no "format"; accept it by its shape
        if (format.isNotEmpty() && format != FORMAT || format.isEmpty() && !root.has("checks")) {
            throw BackupFormatException("This file isn't an OBD Reader history backup.")
        }
        val version = root.optInt("version", 1)
        if (version > VERSION) {
            throw BackupFormatException("This backup was made by a newer version of the app. Update the app, then import it again.")
        }
        var skipped = 0
        val checks = mutableListOf<CheckRecord>()
        root.optJSONArray("checks")?.let { a ->
            for (i in 0 until a.length()) {
                val r = a.optJSONObject(i)?.let { checkFromJson(it, nowMs) }
                if (r == null) skipped++ else checks += r
            }
        }
        val clears = mutableListOf<CodeClear>()
        root.optJSONArray("clears")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i)?.let { clearFromJson(it, nowMs) }
                if (c == null) skipped++ else clears += c
            }
        }
        return Decoded(HistoryData(checks, clears), skipped)
    }

    // ------------------------------------------------------------------ merging

    /** Result of [merge]: the new history to save, and what happened (with [Decoded.skipped] from the caller). */
    data class Merged(val history: HistoryData, val added: Int, val alreadyThere: Int, val droppedOldest: Int)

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
        val clears = (current.clears + incoming.clears.filter { (it.timeMs to it.demo) !in clearKeys }.distinctBy { it.timeMs to it.demo })
            .sortedBy { it.timeMs }.takeLast(max)
        val keptIds = kept.mapTo(HashSet()) { it.id }
        return Merged(
            HistoryData(kept, clears),
            added = fresh.count { it.id in keptIds },
            alreadyThere = incoming.checks.distinctBy { it.id }.size - fresh.size,
            droppedOldest = all.size - kept.size,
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

    /** One check, or null if it's damaged (wrong types, impossible values, unknown codes). */
    private fun checkFromJson(o: JSONObject, nowMs: Long): CheckRecord? = try {
        val id = o.getLong("id")
        val time = o.getLong("time")
        require(id > 0 && time > 0 && time <= nowMs + FUTURE_SLACK_MS)
        val dtcArray = o.optJSONArray("dtcs") ?: JSONArray()
        require(dtcArray.length() <= MAX_CODES_PER_ENTRY)
        val dtcs = List(dtcArray.length()) { i ->
            val d = dtcArray.getJSONObject(i)
            val code = d.getString("code")
            require(CODE.matches(code))
            Dtc(code, Dtc.Kind.valueOf(d.getString("kind")), d.optString("module").take(MAX_TEXT))
        }
        val ready = optInt(o, "ready")
        val readyOf = optInt(o, "readyOf")
        require((ready == null || ready >= 0) && (readyOf == null || readyOf >= 0))
        require(ready == null || readyOf == null || ready <= readyOf)
        CheckRecord(
            id = id, timeMs = time, demo = o.optBoolean("demo"),
            vin = o.optString("vin").takeIf { VIN.matches(it) },
            adapter = o.optString("adapter").ifEmpty { null }?.take(MAX_TEXT),
            milOn = if (o.has("mil")) o.getBoolean("mil") else null, dtcs = dtcs,
            readinessComplete = ready, readinessTotal = readyOf,
            batteryV = optFinite(o, "battery"), coolantC = optFinite(o, "coolant"),
            misfire = o.optString("misfire").ifEmpty { null }?.let { MisfireSummary.Verdict.valueOf(it) },
            misfireCylinder = optInt(o, "misfireCyl")?.takeIf { it > 0 },
            testsFailed = optInt(o, "testsFailed")?.takeIf { it >= 0 },
        )
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) { // require() and unknown enum names
        null
    }

    private fun clearFromJson(o: JSONObject, nowMs: Long): CodeClear? = try {
        val time = o.getLong("time")
        require(time > 0 && time <= nowMs + FUTURE_SLACK_MS)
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

    private fun optInt(o: JSONObject, k: String): Int? = if (o.has(k)) o.getInt(k) else null

    private fun optFinite(o: JSONObject, k: String): Double? =
        if (o.has(k)) o.getDouble(k).takeIf { it.isFinite() } else null

    /** Quote a cell when needed. A leading = + - @ is neutralised so spreadsheets don't run it as a formula. */
    private fun csvCell(raw: String): String {
        val c = if (raw.isNotEmpty() && raw[0] in "=+@" || raw.startsWith("-") && raw.toDoubleOrNull() == null) "'$raw" else raw
        return if (c.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + c.replace("\"", "\"\"") + "\"" else c
    }
}
