package com.obdreader.app

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A code clear: when, the codes that were showing just before it, and the saved car it was on ([Car.id], null = none). */
data class CodeClear(val timeMs: Long, val codes: List<String>, val demo: Boolean, val carId: String? = null)

/**
 * The saved history: every check, every code clear, the saved cars they belong to, the 12V battery checks and the
 * main-battery estimates.
 */
data class HistoryData(
    val checks: List<CheckRecord>, val clears: List<CodeClear>, val cars: List<Car> = emptyList(),
    val battery12V: List<Battery12VCheck> = emptyList(), val estimates: List<CapacityEstimate> = emptyList(),
)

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
    /** Saved cars that weren't on this phone yet. */
    val carsAdded: Int = 0,
    /** Battery checks and estimates that weren't on this phone yet. */
    val batteryAdded: Int = 0,
) {
    /** One or two plain sentences for the user. */
    fun summary(): String {
        val parts = mutableListOf(
            when (added) { 0 -> "No new checks to import"; 1 -> "Imported 1 check"; else -> "Imported $added checks" } +
                if (alreadyThere > 0) " ($alreadyThere already on this phone)." else ".")
        if (skipped > 0) parts += if (skipped == 1) "1 entry was left out (damaged, or dated in the future)."
            else "$skipped entries were left out (damaged, or dated in the future)."
        if (clearsAdded > 0) parts += if (clearsAdded == 1) "Added 1 code clear." else "Added $clearsAdded code clears."
        if (batteryAdded > 0) parts += if (batteryAdded == 1) "Added 1 battery result." else "Added $batteryAdded battery results."
        if (carsAdded > 0) parts += if (carsAdded == 1) "Added 1 car." else "Added $carsAdded cars."
        if (droppedOldest > 0) parts += "The oldest $droppedOldest were removed to stay within ${HistoryBackup.MAX_CHECKS}."
        return parts.joinToString(" ")
    }
}

/**
 * The history file format, used both for the app's own storage (checks.json) and for backups
 * shared to another phone. Pure (org.json only, no Android), so it can be checked on a computer.
 *
 * The format is versioned. A file from a newer app version is refused rather than half-read.
 * Version 2 added saved cars ("cars", and "car" on checks and clears); version 1 files still read,
 * with no cars. Optional fields added since then (a car's "tank", "power" and "battery12v"; the lists "battery12v"
 * and "estimates") keep version 2: a file without them reads with none, and an older app reading a newer file just ignores them, where a
 * version 3 would make it refuse the whole backup.
 * Every entry is checked when reading. Imports get the strict rules, because a shared file can
 * contain anything; the app's own file only has to be well formed, so a wrong phone clock or an
 * unusual VIN never makes the app throw away its own history.
 *
 * Note for the checks in tools/history_check: they run on the desktop org.json, not Android's.
 * The two differ (for example on JSON null), so this code never relies on those differences.
 */
object HistoryBackup {
    const val FORMAT = "obd-reader-history"
    const val VERSION = 2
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
    /** Car ids are UUIDs (36); anything much longer isn't one of ours. */
    private const val MAX_ID = 64
    private const val MAX_CODES_PER_ENTRY = 200
    /** More entries than the history could ever hold: refused as a whole, before reading them. */
    private const val MAX_ENTRIES = 2 * MAX_CHECKS
    private const val MAX_CAR_ENTRIES = 2 * Cars.MAX_CARS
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
            h.clears.forEach { c ->
                put(JSONObject().put("time", c.timeMs).put("demo", c.demo).put("codes", JSONArray(c.codes)).apply { c.carId?.let { put("car", it) } })
            }
        })
        root.put("cars", JSONArray().apply { h.cars.forEach { put(carToJson(it)) } })
        if (h.battery12V.isNotEmpty()) root.put("battery12v", JSONArray().apply { h.battery12V.forEach { put(battery12VToJson(it)) } })
        if (h.estimates.isNotEmpty()) root.put("estimates", JSONArray().apply { h.estimates.forEach { put(estimateToJson(it)) } })
        return root.toString()
    }

    /**
     * A spreadsheet-friendly copy: one row per check, oldest first. For reading only; import uses
     * the JSON backup. Times are written with their offset from UTC, in [zone]. The last column is
     * the saved car's name (from [cars]; empty when the check isn't under a car).
     */
    fun csv(checks: List<CheckRecord>, zone: TimeZone = TimeZone.getDefault(), cars: List<Car> = emptyList()): String {
        val carNames = cars.associate { it.id to it.name }
        val time = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { timeZone = zone }
        fun num(v: Double?, decimals: Int) = v?.let { String.format(Locale.US, "%.${decimals}f", it) } ?: ""
        fun codes(r: CheckRecord, k: Dtc.Kind) = r.dtcs.filter { it.kind == k }.map { it.code }.distinct().joinToString(" ")
        val rows = mutableListOf(listOf("time", "demo", "vin", "check_engine_light", "stored_codes", "pending_codes",
            "permanent_codes", "readiness_complete", "readiness_total", "battery_v", "coolant_c", "misfire",
            "misfire_cylinder", "self_tests_failed", "car"))
        for (r in checks.sortedBy { it.timeMs }) {
            rows += listOf(
                time.format(Date(r.timeMs)), if (r.demo) "yes" else "no", r.vin.orEmpty(),
                when (r.milOn) { true -> "on"; false -> "off"; null -> "" },
                codes(r, Dtc.Kind.STORED), codes(r, Dtc.Kind.PENDING), codes(r, Dtc.Kind.PERMANENT),
                r.readinessComplete?.toString().orEmpty(), r.readinessTotal?.toString().orEmpty(),
                num(r.batteryV, 1), num(r.coolantC, 0), r.misfire?.name?.lowercase().orEmpty(),
                r.misfireCylinder?.toString().orEmpty(), r.testsFailed?.toString().orEmpty(),
                r.carId?.let { carNames[it] }.orEmpty(),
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
        val notBackup = "This file isn't a mobilemek history backup."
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
        if (listOf("checks", "clears", "battery12v", "estimates").any { (root.optJSONArray(it)?.length() ?: 0) > MAX_ENTRIES } ||
            (root.optJSONArray("cars")?.length() ?: 0) > MAX_CAR_ENTRIES) {
            throw BackupFormatException("This file has more entries than a history backup can hold.")
        }
        val strict = source == Source.IMPORT
        val version = root.optInt("version", 1)
        if (version > VERSION) {
            throw BackupFormatException("This backup was made by a newer version of the app. Update the app, then import it again.")
        }
        var skipped = 0
        val cars = mutableListOf<Car>()
        root.optJSONArray("cars")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i)?.let { carFromJson(it, nowMs, strict) }
                if (c == null) skipped++ else cars += c
            }
        }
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
        fun <T> list(key: String, read: (JSONObject) -> T?): List<T> {
            val a = root.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(read).also { if (it == null) skipped++ } }
        }
        val battery12V = list("battery12v") { battery12VFromJson(it, nowMs, strict) }
        val estimates = list("estimates") { estimateFromJson(it, nowMs, strict) }
        return Decoded(withKnownCars(HistoryData(checks, clears, uniqueCars(cars), battery12V, estimates)), skipped)
    }

    /** One car per id and per VIN (the first wins; a later car with the same VIN keeps its checks but loses the VIN). */
    private fun uniqueCars(cars: List<Car>): List<Car> {
        val vins = HashSet<String>()
        return cars.distinctBy { it.id }.map { c -> if (c.vin == null || vins.add(c.vin)) c else c.copy(vin = null) }
    }

    /** Entries pointing at a car that isn't in [h] are left unassigned. */
    private fun withKnownCars(h: HistoryData): HistoryData {
        val ids = h.cars.mapTo(HashSet()) { it.id }
        return h.copy(
            checks = h.checks.map { if (it.carId == null || it.carId in ids) it else it.copy(carId = null) },
            clears = h.clears.map { if (it.carId == null || it.carId in ids) it else it.copy(carId = null) },
            battery12V = h.battery12V.map { if (it.carId == null || it.carId in ids) it else it.copy(carId = null) },
            estimates = h.estimates.map { if (it.carId == null || it.carId in ids) it else it.copy(carId = null) },
        )
    }

    // ------------------------------------------------------------------ merging

    /** Result of [merge]: the new history to save, and what happened (with [Decoded.skipped] from the caller). */
    data class Merged(val history: HistoryData, val added: Int, val alreadyThere: Int, val droppedOldest: Int, val clearsAdded: Int,
        val carsAdded: Int = 0, val batteryAdded: Int = 0)

    /**
     * Add [fromFile] to [current]. A check is the same check when its id matches; the one on this
     * phone is kept. The result is oldest first and trimmed to the newest [max] checks and clears.
     *
     * Cars: one with the same id, or the same VIN, as a car on this phone is that car (the phone's
     * copy is kept, and the incoming checks follow it). Others are added up to [Cars.MAX_CARS]; the
     * checks of any beyond that are left unassigned. Finally, unassigned checks with a saved car's VIN
     * go under that car (so a version-1 backup, which has no cars, is sorted by VIN).
     */
    fun merge(current: HistoryData, fromFile: HistoryData, max: Int = MAX_CHECKS): Merged {
        val carMerge = mergeCars(current.cars, fromFile.cars)
        val cars = carMerge.cars
        // the file's checks and clears, pointing at this phone's copy of each car
        val incoming = fromFile.copy(
            checks = fromFile.checks.map { it.copy(carId = it.carId?.let(carMerge::idOnThisPhone)) },
            clears = fromFile.clears.map { it.copy(carId = it.carId?.let(carMerge::idOnThisPhone)) },
        )
        val ids = current.checks.mapTo(HashSet()) { it.id }
        val fresh = incoming.checks.distinctBy { it.id }.filter { it.id !in ids }
        val all = assignByVin((current.checks + fresh).sortedBy { it.timeMs }, cars)
        val kept = all.takeLast(max)
        val clearKeys = current.clears.mapTo(HashSet()) { it.timeMs to it.demo }
        val freshClears = incoming.clears.filter { (it.timeMs to it.demo) !in clearKeys }.distinctBy { it.timeMs to it.demo }
        val clears = (current.clears + freshClears).sortedBy { it.timeMs }.takeLast(max)
        val keptIds = kept.mapTo(HashSet()) { it.id }
        // battery results follow their car the same way; the phone's own copy wins, the newest [max] stay
        fun <T> mergeBattery(mine: List<T>, theirs: List<T>, id: (T) -> Long): List<T> {
            val have = mine.mapTo(HashSet(), id)
            return (mine + theirs.distinctBy(id).filter { id(it) !in have }).sortedBy(id).takeLast(max)
        }
        val battery12V = mergeBattery(current.battery12V, fromFile.battery12V.map { it.copy(carId = it.carId?.let(carMerge::idOnThisPhone)) }) { it.id }
        val estimates = mergeBattery(current.estimates, fromFile.estimates.map { it.copy(carId = it.carId?.let(carMerge::idOnThisPhone)) }) { it.id }
        val myBattery = current.battery12V.mapTo(HashSet()) { it.id }
        val myEstimates = current.estimates.mapTo(HashSet()) { it.id }
        return Merged(
            HistoryData(kept, clears, cars, battery12V, estimates),
            added = fresh.count { it.id in keptIds },
            alreadyThere = incoming.checks.distinctBy { it.id }.size - fresh.size,
            droppedOldest = all.size - kept.size,
            clearsAdded = freshClears.count { it in clears },
            carsAdded = cars.size - current.cars.size,
            batteryAdded = battery12V.count { it.id !in myBattery } + estimates.count { it.id !in myEstimates },
        )
    }

    /** The merged car list, and what each car id from the file becomes on this phone. */
    private class CarMerge(val cars: List<Car>, private val idFor: Map<String, String?>) {
        /** The car on this phone a file's car id stands for; null = not kept (over the limit) or unknown. */
        fun idOnThisPhone(fileId: String): String? = if (fileId in idFor) idFor[fileId] else fileId.takeIf { id -> cars.any { it.id == id } }
    }

    private fun mergeCars(current: List<Car>, incoming: List<Car>): CarMerge {
        val cars = current.toMutableList()
        val idFor = HashMap<String, String?>()
        for (c in incoming) {
            if (c.id in idFor) continue
            val same = cars.firstOrNull { it.id == c.id } ?: c.vin?.let { v -> cars.firstOrNull { it.vin == v } }
            idFor[c.id] = when {
                same != null -> same.id
                cars.size < Cars.MAX_CARS -> { cars += c; c.id }
                else -> null
            }
        }
        return CarMerge(cars, idFor)
    }

    /** Unassigned real checks whose VIN belongs to a saved car go under that car. */
    internal fun assignByVin(checks: List<CheckRecord>, cars: List<Car>): List<CheckRecord> {
        val byVin = cars.filter { it.vin != null }.associateBy { it.vin }
        if (byVin.isEmpty()) return checks
        return checks.map { r -> if (r.carId == null && !r.demo && r.vin != null) byVin[r.vin]?.let { r.copy(carId = it.id) } ?: r else r }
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
        r.carId?.let { put("car", it) }
    }

    private fun carToJson(c: Car) = JSONObject().apply {
        put("id", c.id); put("name", c.name)
        c.vin?.let { put("vin", it) }; c.make?.let { put("make", it) }; c.model?.let { put("model", it) }
        c.year?.let { put("year", it) }; c.adapterKey?.let { put("adapter", it) }
        put("lastUsed", c.lastUsedMs)
        if (c.reportsNoVin) put("noVin", true)
        c.tankLitres?.let { put("tank", it) }
        c.powerType?.let { put("power", it.name) }
        c.battery12V?.let { put("battery12v", it.name) }
    }

    private fun battery12VToJson(b: Battery12VCheck) = JSONObject().apply {
        put("id", b.id); put("time", b.timeMs); put("demo", b.demo)
        put("kind", b.kind.name); put("outcome", b.outcome.name)
        b.volts?.let { put("volts", it) }; b.lowest?.let { put("lowest", it) }
        b.carId?.let { put("car", it) }
    }

    private fun estimateToJson(e: CapacityEstimate) = JSONObject().apply {
        put("id", e.id); put("time", e.timeMs); put("demo", e.demo)
        put("originalKwh", e.input.originalKwh); put("start", e.input.startPercent); put("end", e.input.endPercent)
        put("addedKwh", e.input.addedKwh); put("meter", e.input.meter.name)
        e.input.chargeType?.let { put("charge", it.name) }
        e.carId?.let { put("car", it) }
    }

    /** A stored power type; null for a name this version doesn't know (or "UNKNOWN", which is never stored). */
    private fun powerTypeOf(name: String): PowerType? =
        PowerType.entries.firstOrNull { it.name == name }?.takeIf { it != PowerType.UNKNOWN }

    /**
     * One car, or null if it's damaged (no id or name). An unknown power type is dropped (the car is
     * kept). [strict] (imports) also drops an implausible VIN, year or tank size, and treats a last use in the future as now (it would always win the adapter match).
     */
    private fun carFromJson(o: JSONObject, nowMs: Long, strict: Boolean): Car? {
        val id = optText(o, "id")?.takeIf { it.isNotBlank() && it.length <= MAX_ID } ?: return null
        val name = optText(o, "name")?.trim()?.takeIf { it.isNotEmpty() }?.take(Cars.MAX_TEXT) ?: return null
        val vin = optText(o, "vin")
        val year = try { optInt(o, "year") } catch (e: JSONException) { null }
        return Car(
            id = id, name = name,
            vin = if (strict) vin?.takeIf { VIN.matches(it) } else vin?.ifEmpty { null },
            make = optText(o, "make")?.trim()?.ifEmpty { null }?.take(Cars.MAX_TEXT),
            model = optText(o, "model")?.trim()?.ifEmpty { null }?.take(Cars.MAX_TEXT),
            year = year?.takeIf { !strict || it in Cars.YEARS },
            adapterKey = optText(o, "adapter")?.ifEmpty { null }?.take(MAX_TEXT),
            lastUsedMs = o.optLong("lastUsed", 0L).coerceAtLeast(0L).let { if (strict) it.coerceAtMost(nowMs) else it },
            reportsNoVin = o.optBoolean("noVin"),
            tankLitres = o.optDouble("tank", Double.NaN).takeIf { it.isFinite() && (!strict || it in Cars.TANK_LITRES) },
            powerType = optText(o, "power")?.let(::powerTypeOf),
            battery12V = optText(o, "battery12v")?.let { name -> Battery12VType.entries.firstOrNull { it.name == name } },
        )
    }

    /** One 12V battery check, or null if it's damaged or of a kind this version doesn't know. */
    private fun battery12VFromJson(o: JSONObject, nowMs: Long, strict: Boolean): Battery12VCheck? = try {
        val (id, time) = idAndTime(o, nowMs, strict)
        fun volts(k: String) = optFinite(o, k)?.takeIf { !strict || it in BATTERY_RANGE }
        Battery12VCheck(id, time, o.optBoolean("demo"), Battery12VCheckKind.valueOf(o.getString("kind")),
            Battery12VOutcome.valueOf(o.getString("outcome")), volts("volts"), volts("lowest"), carRef(o))
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /** One main-battery estimate, or null if it's damaged or its figures couldn't have been accepted ([ChargeEstimate.problem]). */
    private fun estimateFromJson(o: JSONObject, nowMs: Long, strict: Boolean): CapacityEstimate? = try {
        val (id, time) = idAndTime(o, nowMs, strict)
        val input = ChargeInput(o.getDouble("originalKwh"), o.getDouble("start"), o.getDouble("end"), o.getDouble("addedKwh"),
            EnergyMeter.valueOf(o.getString("meter")), optText(o, "charge")?.let { ChargeType.valueOf(it) })
        require(ChargeEstimate.problem(input) == null)
        CapacityEstimate(id, time, o.optBoolean("demo"), input, carRef(o))
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun idAndTime(o: JSONObject, nowMs: Long, strict: Boolean): Pair<Long, Long> {
        val id = o.getLong("id"); val time = o.getLong("time")
        require(id > 0 && time > 0)
        require(!strict || time <= nowMs + FUTURE_SLACK_MS)
        return id to time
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
            carId = carRef(o),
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
        CodeClear(time, codes, o.optBoolean("demo"), carRef(o))
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /** The saved car an entry is under; never for a demo entry (the demo car is never saved). */
    private fun carRef(o: JSONObject): String? =
        if (o.optBoolean("demo")) null else optText(o, "car")?.takeIf { it.isNotEmpty() && it.length <= MAX_ID }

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
