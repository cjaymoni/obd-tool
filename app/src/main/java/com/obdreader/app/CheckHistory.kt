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
    val carId: String? = null,    // the saved car it belongs to (Car.id); null = not under a car
) {
    val codes: List<String> get() = dtcs.filter { it.kind != Dtc.Kind.PERMANENT }.map { it.code }.distinct()
}

/** A code that was cleared and then came back: the problem wasn't fixed. */
data class Comeback(val code: String, val clearedAtMs: Long, val backAtMs: Long, val module: String)

/** What changed from one check to the next. */
data class CheckDiff(val newCodes: List<String>, val goneCodes: List<String>, val stillThere: List<String>)

/**
 * Saved checks, code clears and saved cars, stored as JSON in the app's private files (checks.json, in the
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
    private val cars = mutableListOf<Car>()
    private val battery12V = mutableListOf<Battery12VCheck>()
    private val estimates = mutableListOf<CapacityEstimate>()

    /**
     * The saved car new checks and clears go under (null = none: offline, demo, or an unsaved car).
     * Changed only under this object's lock together with the checks it moves ([apply], [deleteCar]),
     * so a check saved meanwhile can't end up under the car it was just moved away from.
     */
    @Volatile var carForNewChecks: String? = null
        private set

    // ------------------------------------------------------------------ public API

    /** All checks, newest first. */
    fun all(ctx: Context): List<CheckRecord> = synchronized(this) { load(ctx); checks.reversed() }

    // add / addClear / delete / clearAll return false when the change couldn't be written to storage
    // (it stays in memory and is written with the next successful save).

    /** Save a check. It goes under [carForNewChecks] (demo checks under none); [CheckRecord.carId] is ignored. */
    fun add(ctx: Context, r: CheckRecord): Boolean = synchronized(this) {
        load(ctx); checks += r.copy(carId = if (r.demo) null else carForNewChecks)
        while (checks.size > MAX) checks.removeAt(0)
        save(ctx)
    }

    /** Remember that codes were cleared (with the codes that were showing), under [carForNewChecks] unless [demo]. */
    fun addClear(ctx: Context, codesBefore: List<String>, demo: Boolean): Boolean = synchronized(this) {
        load(ctx)
        clears += CodeClear(System.currentTimeMillis(), codesBefore, demo, if (demo) null else carForNewChecks)
        while (clears.size > MAX) clears.removeAt(0)
        save(ctx)
    }

    fun delete(ctx: Context, id: Long): Boolean = synchronized(this) {
        load(ctx); checks.removeAll { it.id == id }; save(ctx)
    }

    /** Removes every check, code clear and battery result. The saved cars stay. */
    fun clearAll(ctx: Context): Boolean = synchronized(this) {
        load(ctx); checks.clear(); clears.clear(); battery12V.clear(); estimates.clear(); save(ctx)
    }

    // ------------------------------------------------------------------ battery results

    /** 12V battery checks, newest first. */
    fun battery12V(ctx: Context): List<Battery12VCheck> = synchronized(this) { load(ctx); battery12V.reversed() }

    /** Main-battery estimates, newest first. */
    fun estimates(ctx: Context): List<CapacityEstimate> = synchronized(this) { load(ctx); estimates.reversed() }

    /** Save a 12V battery check. Like [add], it goes under [carForNewChecks] (demo ones under none). */
    fun addBattery12V(ctx: Context, b: Battery12VCheck): Boolean = synchronized(this) {
        load(ctx); battery12V += b.copy(carId = if (b.demo) null else carForNewChecks)
        while (battery12V.size > MAX) battery12V.removeAt(0)
        save(ctx)
    }

    /** Save an estimate under its own [CapacityEstimate.carId]: it needs no connection, so it goes by the car on screen. */
    fun addEstimate(ctx: Context, e: CapacityEstimate): Boolean = synchronized(this) {
        load(ctx); estimates += e.copy(carId = e.carId?.takeIf { id -> !e.demo && cars.any { it.id == id } })
        while (estimates.size > MAX) estimates.removeAt(0)
        save(ctx)
    }

    /** Delete one battery result, a 12V check or an estimate, by its id. */
    fun deleteBatteryResult(ctx: Context, id: Long): Boolean = synchronized(this) {
        load(ctx); battery12V.removeAll { it.id == id }; estimates.removeAll { it.id == id }; save(ctx)
    }

    // ------------------------------------------------------------------ saved cars

    /** Saved cars, most recently used first. */
    fun cars(ctx: Context): List<Car> = synchronized(this) { load(ctx); cars.sortedByDescending { it.lastUsedMs } }

    /**
     * Add [car], or replace the saved car with its id; then the checks it claims go under it (see
     * [HistoryRules.withCar]). The caller checks [Cars.MAX_CARS] and VIN uniqueness ([Cars.refusalToConnect]).
     */
    fun saveCar(ctx: Context, car: Car, claimSinceMs: Long? = null): Boolean = change(ctx) { HistoryRules.withCar(it, car, claimSinceMs) }

    /**
     * Carry out a decision about the connected car ([Cars.matched], [Cars.confirmed], [Cars.Outcome.NONE]):
     * save and move as it says ([HistoryRules.applied], for this drive since [sinceMs]) and make its car
     * the one for new checks, in one step under the lock.
     */
    fun apply(ctx: Context, o: Cars.Outcome, sinceMs: Long): Boolean = synchronized(this) {
        val saved = change(ctx) { HistoryRules.applied(it, o, sinceMs) }
        carForNewChecks = o.checkCarId
        saved
    }

    /**
     * Delete a saved car. Its checks and clears are deleted too when [deleteChecks], or else kept without a car.
     * If new checks were going under it, they go under none.
     */
    fun deleteCar(ctx: Context, id: String, deleteChecks: Boolean): Boolean = synchronized(this) {
        val saved = change(ctx) { HistoryRules.withoutCar(it, id, deleteChecks) }
        if (carForNewChecks == id) carForNewChecks = null
        saved
    }

    /**
     * Put a check under a saved car by hand ([carId] null = under none).
     * @throws IllegalArgumentException as [HistoryRules.withCheckUnder] does.
     */
    fun assignCheck(ctx: Context, checkId: Long, carId: String?): Boolean = change(ctx) { HistoryRules.withCheckUnder(it, checkId, carId) }

    // ------------------------------------------------------------------ backups

    /** The whole history as a backup file (JSON), for another phone. */
    fun exportJson(ctx: Context): String = synchronized(this) { load(ctx); HistoryBackup.encode(snapshot()) }

    /** The checks as a spreadsheet (CSV), for reading only. */
    fun exportCsv(ctx: Context): String = synchronized(this) { load(ctx); HistoryBackup.csv(checks.toList(), cars = cars.toList()) }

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
            val before = snapshot()
            val merged = HistoryBackup.merge(before, decoded.history)
            replace(merged.history)
            if (!save(ctx)) {
                replace(before)
                throw HistorySaveException("Couldn't save the imported checks. The phone's storage may be full.")
            }
            ImportResult(merged.added, merged.alreadyThere, decoded.skipped, merged.droppedOldest, merged.clearsAdded, merged.carsAdded,
                merged.batteryAdded)
        }
    }

    /** Changes between a check and the one before it of the same car (or demo car), or null if it's the first. */
    fun diff(ctx: Context, r: CheckRecord): CheckDiff? = synchronized(this) {
        load(ctx); HistoryRules.diff(checks, r)
    }

    /**
     * Codes that were cleared and showed up again in a later check of the same car: "switched off but
     * never fixed". Only [carId]'s when given. Newest first; one entry per code (its latest return).
     */
    fun comebacks(ctx: Context, demo: Boolean = false, carId: String? = null): List<Comeback> = synchronized(this) {
        load(ctx); HistoryRules.comebacks(checks, clears, demo, carId)
    }

    // ------------------------------------------------------------------ storage

    /** Apply [op] to the whole history and save, unless it changed nothing. */
    private fun change(ctx: Context, op: (HistoryData) -> HistoryData): Boolean = synchronized(this) {
        load(ctx)
        val before = snapshot()
        val after = op(before)
        if (after == before) return@synchronized true
        replace(after)
        save(ctx)
    }

    private fun snapshot() = HistoryData(checks.toList(), clears.toList(), cars.toList(), battery12V.toList(), estimates.toList())

    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, FILE))

    private fun replace(h: HistoryData) {
        checks.clear(); checks += h.checks
        clears.clear(); clears += h.clears
        cars.clear(); cars += h.cars
        battery12V.clear(); battery12V += h.battery12V
        estimates.clear(); estimates += h.estimates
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
        replace(HistoryData(emptyList(), emptyList()))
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
            HistoryBackup.encode(snapshot()).toByteArray(Charsets.UTF_8) // before touching the file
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

/**
 * The rules for reading and changing the history as a whole: what changed between checks, codes that
 * came back, and moving checks between saved cars. Pure, so they can be checked on a computer
 * (tools/history_check); [CheckHistory] holds the lock and does the saving.
 */
internal object HistoryRules {
    /** Changes between [r] and the check before it of the same car (or demo car) in [checks] (oldest first), or null if it's the first. */
    fun diff(checks: List<CheckRecord>, r: CheckRecord): CheckDiff? {
        val prev = checks.lastOrNull { it.timeMs < r.timeMs && it.demo == r.demo && sameCar(it, r) } ?: return null
        val now = r.codes.toSet(); val before = prev.codes.toSet()
        return CheckDiff((now - before).sorted(), (before - now).sorted(), (now intersect before).sorted())
    }

    /**
     * Codes that were cleared and showed up again in a later check of the same car: "switched off but
     * never fixed". With [carId], only that car's: codes back in its checks after its clears, or after
     * clears from before cars were saved (those have no car). Newest first; one entry per code (its
     * latest return). [checks] oldest first.
     */
    fun comebacks(checks: List<CheckRecord>, clears: List<CodeClear>, demo: Boolean, carId: String?): List<Comeback> {
        val out = mutableMapOf<String, Comeback>()
        for (clear in clears.filter { it.demo == demo && (carId == null || it.carId == carId || it.carId == null) }) {
            for (code in clear.codes) {
                val back = checks.firstOrNull { c ->
                    c.demo == demo && c.timeMs > clear.timeMs && code in c.codes && sameCar(c.carId, clear.carId) &&
                        (carId == null || c.carId == carId)
                } ?: continue
                val module = back.dtcs.firstOrNull { it.code == code }?.module ?: ""
                val prev = out[code]
                if (prev == null || back.timeMs > prev.backAtMs) out[code] = Comeback(code, clear.timeMs, back.timeMs, module)
            }
        }
        return out.values.sortedByDescending { it.backAtMs }
    }

    /**
     * [h] with [car] added, or replacing the saved car with its id. Then unassigned checks it
     * [Cars.claims] (by VIN, and since [claimSinceMs] when that's the connection it was just saved
     * from) go under it, with the real code clears made since [claimSinceMs].
     */
    fun withCar(h: HistoryData, car: Car, claimSinceMs: Long?): HistoryData = h.copy(
        cars = if (h.cars.any { it.id == car.id }) h.cars.map { if (it.id == car.id) car else it } else h.cars + car,
        checks = h.checks.map { if (Cars.claims(car, it, claimSinceMs)) it.copy(carId = car.id) else it },
        clears = h.clears.map {
            if (claimSinceMs != null && it.carId == null && !it.demo && it.timeMs >= claimSinceMs) it.copy(carId = car.id) else it
        },
        battery12V = h.battery12V.map {
            if (claimSinceMs != null && it.carId == null && !it.demo && it.timeMs >= claimSinceMs) it.copy(carId = car.id) else it
        },
        estimates = h.estimates.map {
            if (claimSinceMs != null && it.carId == null && !it.demo && it.timeMs >= claimSinceMs) it.copy(carId = car.id) else it
        },
    )

    /**
     * [h] after a decision about the connected car: this drive's checks and clears (since [sinceMs])
     * under [Cars.Outcome.moveFrom] move to its car, then [Cars.Outcome.save] is stored and claims
     * what has no car.
     */
    fun applied(h: HistoryData, o: Cars.Outcome, sinceMs: Long): HistoryData {
        val moved = o.moveFrom?.takeIf { it != o.checkCarId }?.let { movedSince(h, sinceMs, it, o.checkCarId) } ?: h
        return o.save?.let { withCar(moved, it, sinceMs) } ?: moved
    }

    /**
     * The car connected since [sinceMs] turned out not to be [from] (its VIN was read, or the user
     * picked another): the checks and clears made since then move from [from] to [to] (null = no car).
     */
    fun movedSince(h: HistoryData, sinceMs: Long, from: String, to: String?): HistoryData = h.copy(
        checks = h.checks.map { if (it.carId == from && it.timeMs >= sinceMs) it.copy(carId = to) else it },
        clears = h.clears.map { if (it.carId == from && it.timeMs >= sinceMs) it.copy(carId = to) else it },
        battery12V = h.battery12V.map { if (it.carId == from && it.timeMs >= sinceMs) it.copy(carId = to) else it },
        estimates = h.estimates.map { if (it.carId == from && it.timeMs >= sinceMs) it.copy(carId = to) else it },
    )

    /** [h] without the car [id]: its checks and clears go too when [deleteChecks], or else stay without a car. */
    fun withoutCar(h: HistoryData, id: String, deleteChecks: Boolean): HistoryData {
        if (h.cars.none { it.id == id }) return h
        return HistoryData(
            checks = if (deleteChecks) h.checks.filter { it.carId != id } else h.checks.map { if (it.carId == id) it.copy(carId = null) else it },
            clears = if (deleteChecks) h.clears.filter { it.carId != id } else h.clears.map { if (it.carId == id) it.copy(carId = null) else it },
            cars = h.cars.filter { it.id != id },
            battery12V = if (deleteChecks) h.battery12V.filter { it.carId != id } else h.battery12V.map { if (it.carId == id) it.copy(carId = null) else it },
            estimates = if (deleteChecks) h.estimates.filter { it.carId != id } else h.estimates.map { if (it.carId == id) it.copy(carId = null) else it },
        )
    }

    /**
     * [h] with check [checkId] put under the saved car [carId] (null = under none).
     * @throws IllegalArgumentException with a sentence for the user when the check or car is gone, or
     * the check can't belong to that car ([Cars.canHold]).
     */
    fun withCheckUnder(h: HistoryData, checkId: Long, carId: String?): HistoryData {
        val check = requireNotNull(h.checks.firstOrNull { it.id == checkId }) { "That check isn't in the history any more." }
        if (carId != null) {
            val car = requireNotNull(h.cars.firstOrNull { it.id == carId }) { "That car isn't saved any more." }
            require(Cars.canHold(car, check)) {
                if (check.demo) "A check of the demo car can't go under a saved car." else "That check was made on a car with another VIN."
            }
        }
        return h.copy(checks = h.checks.map { if (it.id == checkId) it.copy(carId = carId) else it })
    }

    /** Saved cars decide when both checks have one; otherwise VINs, where both are known. */
    private fun sameCar(a: CheckRecord, b: CheckRecord) =
        if (a.carId != null && b.carId != null) a.carId == b.carId else a.vin == null || b.vin == null || a.vin == b.vin

    /** A clear and a check: when both are under a saved car, it must be the same one. */
    private fun sameCar(a: String?, b: String?) = a == null || b == null || a == b
}
