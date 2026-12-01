package com.obdreader.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One saved scan ("check") of the car. */
data class CheckRecord(
    val id: Long,                 // = time in ms; unique per check
    val timeMs: Long,
    val demo: Boolean,            // made with the demo car (UI may hide these)
    val vin: String?,             // null if not read
    val adapter: String?,
    val milOn: Boolean?,          // check-engine light; null = unknown
    val dtcs: List<Dtc>,          // every code with kind and module
    val readinessComplete: Int?,  // emissions self-checks complete…
    val readinessTotal: Int?,     // …out of this many (null = not read)
    val batteryV: Double?,
    val coolantC: Double?,
    val misfire: MisfireSummary.Verdict?,  // from self-test results, if read during this connection
    val misfireCylinder: Int?,
    val testsFailed: Int?,        // self-tests outside limits (null = not read)
) {
    val codes: List<String> get() = dtcs.filter { it.kind != Dtc.Kind.PERMANENT }.map { it.code }.distinct()
}

/** A code that was cleared and then came back: the problem wasn't fixed. */
data class Comeback(val code: String, val clearedAtMs: Long, val backAtMs: Long, val module: String)

/** What changed from one check to the next. */
data class CheckDiff(val newCodes: List<String>, val goneCodes: List<String>, val stillThere: List<String>)

/**
 * Saved checks and code clears, stored as JSON in the app's private files (checks.json).
 * Thread-safe. Kept to the most recent [MAX] entries.
 */
object CheckHistory {
    private const val MAX = 500
    private const val FILE = "checks.json"

    /** A clear: time + the codes that were showing just before it. */
    private data class ClearEvent(val timeMs: Long, val codes: List<String>, val demo: Boolean)

    private var loaded = false
    private val checks = mutableListOf<CheckRecord>()  // oldest first
    private val clears = mutableListOf<ClearEvent>()

    // ------------------------------------------------------------------ public API

    /** All checks, newest first. */
    fun all(ctx: Context): List<CheckRecord> = synchronized(this) { load(ctx); checks.reversed() }

    fun add(ctx: Context, r: CheckRecord) = synchronized(this) {
        load(ctx); checks += r
        while (checks.size > MAX) checks.removeAt(0)
        save(ctx)
    }

    /** Remember that codes were cleared (with the codes that were showing). */
    fun addClear(ctx: Context, codesBefore: List<String>, demo: Boolean) = synchronized(this) {
        load(ctx); clears += ClearEvent(System.currentTimeMillis(), codesBefore, demo)
        while (clears.size > MAX) clears.removeAt(0)
        save(ctx)
    }

    fun delete(ctx: Context, id: Long) = synchronized(this) {
        load(ctx); checks.removeAll { it.id == id }; save(ctx)
    }

    fun clearAll(ctx: Context) = synchronized(this) {
        load(ctx); checks.clear(); clears.clear(); save(ctx)
    }

    /** Changes between a check and the one before it (same car / demo-ness), or null if it's the first. */
    fun diff(ctx: Context, r: CheckRecord): CheckDiff? = synchronized(this) {
        load(ctx)
        val prev = checks.lastOrNull { it.timeMs < r.timeMs && it.demo == r.demo && sameCar(it, r) } ?: return null
        val now = r.codes.toSet(); val before = prev.codes.toSet()
        CheckDiff((now - before).sorted(), (before - now).sorted(), (now intersect before).sorted())
    }

    /**
     * Codes that were cleared and showed up again in a later check: "switched off but never fixed".
     * Newest first; one entry per code (its latest return).
     */
    fun comebacks(ctx: Context, demo: Boolean = false): List<Comeback> = synchronized(this) {
        load(ctx)
        val out = mutableMapOf<String, Comeback>()
        for (clear in clears.filter { it.demo == demo }) {
            for (code in clear.codes) {
                val back = checks.firstOrNull { c -> c.demo == demo && c.timeMs > clear.timeMs && code in c.codes } ?: continue
                val module = back.dtcs.firstOrNull { it.code == code }?.module ?: ""
                val prev = out[code]
                if (prev == null || back.timeMs > prev.backAtMs) out[code] = Comeback(code, clear.timeMs, back.timeMs, module)
            }
        }
        out.values.sortedByDescending { it.backAtMs }
    }

    // ------------------------------------------------------------------ storage

    private fun sameCar(a: CheckRecord, b: CheckRecord) = a.vin == null || b.vin == null || a.vin == b.vin

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = file(ctx)
        if (!f.exists()) return
        try {
            val root = JSONObject(f.readText())
            root.optJSONArray("checks")?.let { a -> for (i in 0 until a.length()) checks += fromJson(a.getJSONObject(i)) }
            root.optJSONArray("clears")?.let { a ->
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    val codes = o.getJSONArray("codes").let { c -> List(c.length()) { c.getString(it) } }
                    clears += ClearEvent(o.getLong("time"), codes, o.optBoolean("demo"))
                }
            }
        } catch (e: Exception) {
            // corrupt file: keep a copy for inspection and start fresh
            f.renameTo(File(ctx.filesDir, "$FILE.bad"))
            checks.clear(); clears.clear()
        }
    }

    private fun save(ctx: Context) {
        val root = JSONObject()
        root.put("version", 1)
        root.put("checks", JSONArray().apply { checks.forEach { put(toJson(it)) } })
        root.put("clears", JSONArray().apply {
            clears.forEach { c -> put(JSONObject().put("time", c.timeMs).put("demo", c.demo).put("codes", JSONArray(c.codes))) }
        })
        val tmp = File(ctx.filesDir, "$FILE.tmp")
        tmp.writeText(root.toString())
        tmp.renameTo(file(ctx)) // atomic replace
    }

    private fun toJson(r: CheckRecord) = JSONObject().apply {
        put("id", r.id); put("time", r.timeMs); put("demo", r.demo)
        r.vin?.let { put("vin", it) }; r.adapter?.let { put("adapter", it) }
        r.milOn?.let { put("mil", it) }
        put("dtcs", JSONArray().apply { r.dtcs.forEach { d -> put(JSONObject().put("code", d.code).put("kind", d.kind.name).put("module", d.module)) } })
        r.readinessComplete?.let { put("ready", it) }; r.readinessTotal?.let { put("readyOf", it) }
        r.batteryV?.let { put("battery", it) }; r.coolantC?.let { put("coolant", it) }
        r.misfire?.let { put("misfire", it.name) }; r.misfireCylinder?.let { put("misfireCyl", it) }
        r.testsFailed?.let { put("testsFailed", it) }
    }

    private fun fromJson(o: JSONObject): CheckRecord {
        fun optInt(k: String) = if (o.has(k)) o.getInt(k) else null
        fun optDouble(k: String) = if (o.has(k)) o.getDouble(k) else null
        val dtcs = o.optJSONArray("dtcs")?.let { a ->
            List(a.length()) { i ->
                val d = a.getJSONObject(i)
                Dtc(d.getString("code"), Dtc.Kind.valueOf(d.getString("kind")), d.optString("module"))
            }
        } ?: emptyList()
        return CheckRecord(
            id = o.getLong("id"), timeMs = o.getLong("time"), demo = o.optBoolean("demo"),
            vin = o.optString("vin").ifEmpty { null }, adapter = o.optString("adapter").ifEmpty { null },
            milOn = if (o.has("mil")) o.getBoolean("mil") else null, dtcs = dtcs,
            readinessComplete = optInt("ready"), readinessTotal = optInt("readyOf"),
            batteryV = optDouble("battery"), coolantC = optDouble("coolant"),
            misfire = o.optString("misfire").ifEmpty { null }?.let { MisfireSummary.Verdict.valueOf(it) },
            misfireCylinder = optInt("misfireCyl"), testsFailed = optInt("testsFailed"),
        )
    }
}
