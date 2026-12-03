// Checks for the check-history backup format (app/src/main/java/com/obdreader/app/HistoryBackup.kt).
// The project has no unit-test setup yet; run with tools/history_check/run.sh.
// Once JUnit is approved this moves to app/src/test.

import com.obdreader.app.*
import java.util.TimeZone

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}
private inline fun refuses(text: String, now: Long = NOW, expect: String? = null): Boolean = try {
    HistoryBackup.decode(text, now); false
} catch (e: BackupFormatException) {
    expect == null || e.message.orEmpty().contains(expect)
}

private const val NOW = 1_780_000_000_000L // a fixed "now" (2026)
private const val VIN = "1HGCM82633A004352"

private fun record(id: Long, vararg codes: String, demo: Boolean = false, vin: String? = VIN) = CheckRecord(
    id = id, timeMs = id, demo = demo, vin = vin, adapter = "ELM327 v1.5", milOn = codes.isNotEmpty(),
    dtcs = codes.map { Dtc(it, Dtc.Kind.STORED, "Engine (ECM)") },
    readinessComplete = 5, readinessTotal = 7, batteryV = 13.6, coolantC = 88.0,
    misfire = MisfireSummary.Verdict.WATCH, misfireCylinder = 2, testsFailed = 1,
)

private fun checksJson(vararg entries: String) = """{"format":"obd-reader-history","version":1,"checks":[${entries.joinToString(",")}],"clears":[]}"""
private fun entry(extra: String = "", id: Long = 1_000, time: Long = 1_000) =
    """{"id":$id,"time":$time,"dtcs":[{"code":"P0301","kind":"STORED","module":"Engine"}]$extra}"""

fun main() {
    val empty = HistoryData(emptyList(), emptyList())

    // ---- round trip
    run {
        val h = HistoryData(
            listOf(record(1_000, "P0301", "P0420"), record(2_000, demo = true, vin = null),
                record(3_000).copy(milOn = null, readinessComplete = null, readinessTotal = null, batteryV = null,
                    coolantC = null, misfire = null, misfireCylinder = null, testsFailed = null, adapter = null)),
            listOf(CodeClear(1_500, listOf("P0301"), false)))
        val back = HistoryBackup.decode(HistoryBackup.encode(h), NOW)
        check("round trip: everything comes back unchanged", back.history == h && back.skipped == 0)
        check("round trip: empty history", HistoryBackup.decode(HistoryBackup.encode(empty), NOW).history == empty)
        check("round trip: pending and permanent kinds survive", HistoryBackup.decode(HistoryBackup.encode(HistoryData(
            listOf(record(1_000).copy(dtcs = listOf(Dtc("P0171", Dtc.Kind.PENDING, "Engine"), Dtc("U0100", Dtc.Kind.PERMANENT, "")))),
            emptyList())), NOW).history.checks.single().dtcs.map { it.kind } == listOf(Dtc.Kind.PENDING, Dtc.Kind.PERMANENT))
    }

    // ---- files that aren't backups
    check("refuses: not JSON", refuses("hello", expect = "isn't an OBD Reader history backup"))
    check("refuses: an empty file", refuses(""))
    check("refuses: a JSON list", refuses("[1,2,3]"))
    check("refuses: another app's JSON", refuses("""{"format":"something-else","checks":[]}"""))
    check("refuses: JSON without checks or format", refuses("""{"name":"x"}"""))
    check("refuses: a newer version, saying so", refuses("""{"format":"obd-reader-history","version":2,"checks":[]}""", expect = "newer version"))
    check("refuses: deeply nested JSON without crashing", refuses("""{"checks":""" + "[".repeat(200_000) + "]".repeat(200_000) + "}"))
    check("accepts: the app's own checks.json from before backups (no format field)",
        HistoryBackup.decode("""{"version":1,"checks":[${entry()}],"clears":[]}""", NOW).history.checks.size == 1)

    // ---- damaged entries are left out and counted
    run {
        val d = HistoryBackup.decode(checksJson(
            entry(),                                                        // fine
            """{"id":2,"time":2,"dtcs":[{"code":"X1234","kind":"STORED"}]}""",  // not a code
            """{"id":3,"time":3,"dtcs":[{"code":"P0301","kind":"BROKEN"}]}""",  // unknown kind
            """{"id":4,"time":${NOW + 2 * 86_400_000L}}""",                     // two days in the future
            """{"id":-5,"time":5}""",                                           // impossible id
            """{"id":6}""",                                                     // no time
            """{"id":7,"time":7,"ready":9,"readyOf":7}""",                      // more complete than exist
            """{"id":8,"time":8,"misfire":"TERRIBLE"}""",                       // unknown verdict
            "42",                                                               // not an object
            """{"id":"nine","time":9}""",                                       // wrong type
        ), NOW)
        check("damaged: only the good entry is kept", d.history.checks.map { it.id } == listOf(1_000L))
        check("damaged: the rest are counted", d.skipped == 9)
    }
    run {
        val d = HistoryBackup.decode(checksJson(entry(""","vin":"NOT-A-VIN","module":"x"""")), NOW)
        check("damaged: a bad VIN is dropped but the check kept", d.history.checks.single().vin == null && d.skipped == 0)
        val long = HistoryBackup.decode(checksJson("""{"id":1,"time":1,"adapter":"${"a".repeat(5_000)}","dtcs":[{"code":"P0301","kind":"STORED","module":"${"m".repeat(5_000)}"}]}"""), NOW)
        check("damaged: very long text is cut short", long.history.checks.single().adapter!!.length == 100 &&
            long.history.checks.single().dtcs.single().module.length == 100)
        val clears = HistoryBackup.decode("""{"format":"obd-reader-history","checks":[],"clears":[{"time":5,"codes":["P0301"]},{"time":6,"codes":["zzz"]},{"codes":[]}]}""", NOW)
        check("damaged: bad clears are left out and counted", clears.history.clears.size == 1 && clears.skipped == 2)
    }

    // ---- merging
    run {
        val mine = HistoryData(listOf(record(1_000, "P0301"), record(3_000)), listOf(CodeClear(2_000, listOf("P0301"), false)))
        val theirs = HistoryData(
            listOf(record(1_000, "P0420"), record(2_000), record(4_000), record(4_000)),  // 1000 clashes, 4000 twice
            listOf(CodeClear(2_000, listOf("P0301"), false), CodeClear(2_500, listOf("P0171"), true)))
        val m = HistoryBackup.merge(mine, theirs)
        check("merge: new checks added, oldest first", m.history.checks.map { it.id } == listOf(1_000L, 2_000L, 3_000L, 4_000L))
        check("merge: the phone's own copy wins on the same check", m.history.checks.first().codes == listOf("P0301"))
        check("merge: counts added and already there", m.added == 2 && m.alreadyThere == 1 && m.droppedOldest == 0)
        check("merge: clears merged without duplicates", m.history.clears.map { it.timeMs } == listOf(2_000L, 2_500L))
        val again = HistoryBackup.merge(m.history, theirs)
        check("merge: importing the same file twice adds nothing", again.added == 0 && again.history == m.history)
    }
    run {
        val mine = HistoryData((1..4).map { record(it * 1_000L) }, emptyList())
        val theirs = HistoryData((5..6).map { record(it * 1_000L) } + record(500), emptyList())
        val m = HistoryBackup.merge(mine, theirs, max = 5)
        check("merge: trimmed to the newest", m.history.checks.map { it.id } == listOf(2_000L, 3_000L, 4_000L, 5_000L, 6_000L))
        check("merge: a too-old import isn't counted as added", m.added == 2 && m.droppedOldest == 2)
    }

    // ---- the message the user sees
    check("summary: plain import", ImportResult(12, 0, 0, 0).summary() == "Imported 12 checks.")
    check("summary: one, with some already there", ImportResult(1, 3, 0, 0).summary() == "Imported 1 check (3 already on this phone).")
    check("summary: nothing new", ImportResult(0, 5, 0, 0).summary() == "No new checks to import (5 already on this phone).")
    check("summary: damaged and trimmed", ImportResult(4, 0, 1, 2).summary() ==
        "Imported 4 checks. 1 damaged entry was left out. The oldest 2 were removed to stay within 500.")

    // ---- spreadsheet copy
    run {
        val utc = TimeZone.getTimeZone("UTC")
        val r = record(1_700_000_000_000L, "P0301").copy(
            dtcs = listOf(Dtc("P0301", Dtc.Kind.STORED, "E"), Dtc("P0420", Dtc.Kind.STORED, "E"), Dtc("P0171", Dtc.Kind.PENDING, "E")),
            coolantC = -5.0)
        val lines = HistoryBackup.csv(listOf(record(1_800_000_000_000L), r), utc).split("\r\n")
        check("csv: header first", lines[0].startsWith("time,demo,vin,check_engine_light,stored_codes"))
        check("csv: oldest first, time with offset", lines[1].startsWith("2023-11-14T22:13:20Z,no,$VIN,on,P0301 P0420,P0171,"))
        check("csv: numbers with a dot, negatives left alone", ",13.6,-5,watch,2,1" in lines[1])
        check("csv: one row per check plus header", lines.filter { it.isNotEmpty() }.size == 3)
        check("csv: empty history is just the header", HistoryBackup.csv(emptyList(), utc).trimEnd().lines().size == 1)
    }

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
