package com.obdreader.app

import android.content.Context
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
 * Saved checks and code clears, stored as JSON in the app's private files (checks.json, in the
 * [HistoryBackup] format, which is also the backup format). Thread-safe. Kept to the most recent
 * [HistoryBackup.MAX_CHECKS] entries.
 */
object CheckHistory {
    private const val MAX = HistoryBackup.MAX_CHECKS
    private const val FILE = "checks.json"

    private var loaded = false
    private val checks = mutableListOf<CheckRecord>()  // oldest first
    private val clears = mutableListOf<CodeClear>()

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
        load(ctx); clears += CodeClear(System.currentTimeMillis(), codesBefore, demo)
        while (clears.size > MAX) clears.removeAt(0)
        save(ctx)
    }

    fun delete(ctx: Context, id: Long) = synchronized(this) {
        load(ctx); checks.removeAll { it.id == id }; save(ctx)
    }

    fun clearAll(ctx: Context) = synchronized(this) {
        load(ctx); checks.clear(); clears.clear(); save(ctx)
    }

    /** The whole history as a backup file (JSON), for another phone. */
    fun exportJson(ctx: Context): String = synchronized(this) { load(ctx); HistoryBackup.encode(HistoryData(checks.toList(), clears.toList())) }

    /** The checks as a spreadsheet (CSV), for reading only. */
    fun exportCsv(ctx: Context): String = synchronized(this) { load(ctx); HistoryBackup.csv(checks.toList()) }

    /**
     * Add the checks and clears in a backup file to this phone's history. Checks already here stay
     * as they are. Saved before returning.
     * @throws BackupFormatException if [text] isn't a history backup this version can read.
     */
    fun import(ctx: Context, text: String): ImportResult = synchronized(this) {
        load(ctx)
        val decoded = HistoryBackup.decode(text, System.currentTimeMillis())
        val merged = HistoryBackup.merge(HistoryData(checks.toList(), clears.toList()), decoded.history)
        checks.clear(); checks += merged.history.checks
        clears.clear(); clears += merged.history.clears
        save(ctx)
        ImportResult(merged.added, merged.alreadyThere, decoded.skipped, merged.droppedOldest)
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
            val decoded = HistoryBackup.decode(f.readText(), System.currentTimeMillis())
            // sorts oldest first and drops duplicate ids
            val h = HistoryBackup.merge(HistoryData(emptyList(), emptyList()), decoded.history).history
            checks += h.checks; clears += h.clears
            if (decoded.skipped > 0) Session.log("Check history: ${decoded.skipped} damaged entries left out")
        } catch (e: Exception) {
            // unreadable file: keep a copy for inspection and start fresh
            Session.log("Check history unreadable (${e.message}); starting a new one")
            f.renameTo(File(ctx.filesDir, "$FILE.bad"))
            checks.clear(); clears.clear()
        }
    }

    private fun save(ctx: Context) {
        val tmp = File(ctx.filesDir, "$FILE.tmp")
        tmp.writeText(HistoryBackup.encode(HistoryData(checks, clears)))
        // atomic replace. Not an IOException: callers on the adapter thread treat those as a lost link.
        if (!tmp.renameTo(file(ctx))) Session.log("Couldn't save check history ($FILE)")
    }
}
