package com.obdreader.app

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** The history couldn't be written to the phone's storage (e.g. it's full). */
class HistorySaveException(message: String) : Exception(message)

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
    /** False when the file on the phone couldn't be read or moved aside: saving would destroy it. */
    private var writable = true
    private val checks = mutableListOf<CheckRecord>()  // oldest first
    private val clears = mutableListOf<CodeClear>()

    // ------------------------------------------------------------------ public API

    /** All checks, newest first. */
    fun all(ctx: Context): List<CheckRecord> = synchronized(this) { load(ctx); checks.reversed() }

    // add / addClear / delete / clearAll return false when the change couldn't be written to storage
    // (it stays in memory and is written with the next successful save).

    fun add(ctx: Context, r: CheckRecord): Boolean = synchronized(this) {
        load(ctx); checks += r
        while (checks.size > MAX) checks.removeAt(0)
        save(ctx)
    }

    /** Remember that codes were cleared (with the codes that were showing). */
    fun addClear(ctx: Context, codesBefore: List<String>, demo: Boolean): Boolean = synchronized(this) {
        load(ctx); clears += CodeClear(System.currentTimeMillis(), codesBefore, demo)
        while (clears.size > MAX) clears.removeAt(0)
        save(ctx)
    }

    fun delete(ctx: Context, id: Long): Boolean = synchronized(this) {
        load(ctx); checks.removeAll { it.id == id }; save(ctx)
    }

    fun clearAll(ctx: Context): Boolean = synchronized(this) {
        load(ctx); checks.clear(); clears.clear(); save(ctx)
    }

    /** The whole history as a backup file (JSON), for another phone. */
    fun exportJson(ctx: Context): String = synchronized(this) { load(ctx); HistoryBackup.encode(HistoryData(checks.toList(), clears.toList())) }

    /** The checks as a spreadsheet (CSV), for reading only. */
    fun exportCsv(ctx: Context): String = synchronized(this) { load(ctx); HistoryBackup.csv(checks.toList()) }

    /**
     * Add the checks and clears in a backup file to this phone's history. Checks already here stay
     * as they are (only the oldest go if the total passes [HistoryBackup.MAX_CHECKS]). Saved
     * before returning; if saving fails, the history is left exactly as it was.
     * @throws BackupFormatException if [text] isn't a history backup this version can read.
     * @throws HistorySaveException if the merged history couldn't be written.
     */
    fun import(ctx: Context, text: String): ImportResult {
        // parse outside the lock: a big file mustn't hold up the screen or a scan saving its check
        val decoded = HistoryBackup.decode(text, System.currentTimeMillis())
        return synchronized(this) {
            load(ctx)
            val before = HistoryData(checks.toList(), clears.toList())
            val merged = HistoryBackup.merge(before, decoded.history)
            replace(merged.history)
            if (!save(ctx)) {
                replace(before)
                throw HistorySaveException("Couldn't save the imported checks. The phone's storage may be full.")
            }
            ImportResult(merged.added, merged.alreadyThere, decoded.skipped, merged.droppedOldest, merged.clearsAdded)
        }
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

    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, FILE))

    private fun replace(h: HistoryData) {
        checks.clear(); checks += h.checks
        clears.clear(); clears += h.clears
    }

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        File(ctx.filesDir, "$FILE.tmp").delete() // left by the version before AtomicFile
        val f = file(ctx)
        val bytes = try {
            // readFully also restores checks.json.bak if a write was interrupted (Android 10 and older):
            // checking baseFile.exists() first would skip that and lose the history
            f.readFully()
        } catch (e: FileNotFoundException) {
            return // no history yet
        } catch (e: IOException) {
            setAside(ctx, f.baseFile, "unreadable (${e.message})")
            return
        }
        try {
            // the app's own file: trusted mode, so a wrong clock or an unusual VIN never drops a check
            val decoded = HistoryBackup.decode(String(bytes, Charsets.UTF_8), System.currentTimeMillis(),
                HistoryBackup.Source.STORAGE)
            // sorts oldest first and drops duplicate ids
            replace(HistoryBackup.merge(HistoryData(emptyList(), emptyList()), decoded.history).history)
            if (decoded.skipped > 0) {
                // the next save would lose those entries for good: keep the file as it was
                val copy = File(ctx.filesDir, "$FILE.bad-${System.currentTimeMillis()}")
                try {
                    copy.writeBytes(bytes)
                    Session.log("Check history: ${decoded.skipped} damaged entries left out (original kept as ${copy.name})")
                } catch (e: IOException) {
                    writable = false
                    Session.log("Check history: ${decoded.skipped} damaged entries, and no copy could be kept: not saving over it")
                }
            }
        } catch (e: Exception) {
            setAside(ctx, f.baseFile, "not readable as history (${e.message})")
        }
    }

    /**
     * The file can't be used: rename it out of the way (no read needed) and start a new history.
     * If even that fails, never save over it.
     */
    private fun setAside(ctx: Context, f: File, why: String) {
        checks.clear(); clears.clear()
        val bad = File(ctx.filesDir, "$FILE.bad-${System.currentTimeMillis()}")
        if (f.renameTo(bad)) {
            Session.log("Check history $why; kept as ${bad.name}, starting a new one")
        } else {
            writable = false
            Session.log("Check history $why and couldn't be moved aside: not saving, so it isn't overwritten")
        }
    }

    /**
     * Write the history (synced, and recoverable if the phone loses power mid-write).
     * @return false if it couldn't be written; never throws, because callers on the adapter thread
     * treat an IOException as a lost link. AtomicFile logs (but doesn't report) a failed final
     * rename on Android 11+, so true means "written as far as we can tell".
     */
    private fun save(ctx: Context): Boolean {
        if (!writable) {
            Session.log("Check history not saved: the file on the phone couldn't be read or moved aside")
            return false
        }
        val bytes = try {
            HistoryBackup.encode(HistoryData(checks, clears)).toByteArray(Charsets.UTF_8) // before touching the file
        } catch (e: Exception) {
            Session.log("Couldn't save check history: ${e.message}"); return false
        }
        val f = file(ctx)
        val out = try { f.startWrite() } catch (e: IOException) {
            Session.log("Couldn't save check history: ${e.message}"); return false
        }
        return try {
            out.write(bytes)
            f.finishWrite(out)
            true
        } catch (e: IOException) {
            f.failWrite(out)
            Session.log("Couldn't save check history: ${e.message}")
            false
        }
    }
}
