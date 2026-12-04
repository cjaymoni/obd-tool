// Checks for the manufacturer-specific data probe (app/src/main/java/com/obdreader/app/MakerProbe.kt).
// The project has no unit-test setup yet; run with tools/maker_check/run.sh.

import com.obdreader.app.*
import com.obdreader.app.MakerProbe.Outcome
import java.io.IOException

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

private val ENGINE = MakerProbe.ENGINE
private val GEARBOX = MakerProbe.GEARBOX

/** A link that records what was sent and answers with [reply] (request target, command) → raw text. */
private class FakeLink(
    private val failAfter: Int = Int.MAX_VALUE,
    private val at: (String) -> String = { if (it == "ATI") "ELM327 v1.5" else "OK" },
    private val reply: (String, String) -> String,
) : ObdLink {
    val sent = mutableListOf<String>()
    private var to = "7DF"
    private var cra: String? = null
    override val isConnected = true
    override val isCan = true
    override val protocol = "6"
    override val elmVersion = "fake"
    override fun send(cmd: String, timeoutMs: Long): String {
        if (sent.size >= failAfter) throw IOException("Connection closed")
        sent += cmd
        if (!cmd.startsWith("AT")) return filtered(reply(to, cmd))
        val r = at(cmd)
        if (r.contains("OK")) when { // a refused or swallowed setting changes nothing, like on an ELM327
            cmd.startsWith("ATSH") -> to = cmd.substring(4)
            cmd == "ATCRA" || cmd == "ATAR" -> cra = null
            cmd.startsWith("ATCRA") -> cra = cmd.substring(5)
        }
        return r
    }

    /** Like the adapter's reply filter: frames from other computers are dropped. */
    private fun filtered(raw: String): String {
        val f = cra ?: return raw
        val kept = raw.split("\r").filter { line -> !line.matches(Regex("[0-9A-F]{3}.*")) || line.startsWith(f) }
        return kept.joinToString("\r").ifEmpty { "NO DATA" }
    }
    override fun close() {}
}

private fun single(head: String, hex: String): String {
    val b = hex.chunked(2)
    return head + "%02X".format(b.size) + hex + "00".repeat(7 - b.size)
}

fun main() {
    // ---- only read requests
    check("read-only: Mode 21 and 22 reads", MakerProbe.isReadOnly("2101") && MakerProbe.isReadOnly("220101") && MakerProbe.isReadOnly("22f190"))
    check("read-only: wrong length refused", !MakerProbe.isReadOnly("2201") && !MakerProbe.isReadOnly("210") && !MakerProbe.isReadOnly("21010"))
    check("read-only: other services refused (reset, write, clear codes, session)",
        listOf("1101", "2E0101", "04", "14FFFFFF", "1003", "3101FF00", "2701").none(MakerProbe::isReadOnly))
    check("read-only: junk refused", listOf("", "21G1", "21 01", "ATZ").none(MakerProbe::isReadOnly))
    check("every probed identifier is a read", (MakerProbe.LOCAL_IDS + MakerProbe.IDS).all(MakerProbe::isReadOnly))

    // ---- reading replies
    var a = MakerProbe.answer("2101", single("7E8", "6101AABBCC"), ENGINE)
    check("reply: single frame data", a.outcome == Outcome.DATA && a.data.toList() == listOf(0xAA, 0xBB, 0xCC))
    a = MakerProbe.answer("2101", "7E81016610101020304\r7E82105060708091011\r7E82212131415161718\r7E8231920212223AAAA", ENGINE)
    check("reply: multi-frame put together", a.outcome == Outcome.DATA && a.data.size == 20 && a.data[0] == 0x01 && a.data[19] == 0x20)
    a = MakerProbe.answer("220101", single("7E9", "620101FF"), GEARBOX)
    check("reply: Mode 22 echo is two bytes", a.outcome == Outcome.DATA && a.data.toList() == listOf(0xFF))
    a = MakerProbe.answer("2105", single("7E8", "7F2131"), ENGINE)
    check("reply: refusal with its reason", a.outcome == Outcome.REFUSED && a.nrc == 0x31 && MakerProbe.refusalText(a.nrc) == "out of range")
    a = MakerProbe.answer("2101", single("7E8", "7F2178") + "\r" + single("7E8", "610155"), ENGINE)
    check("reply: 'busy' then the answer is data", a.outcome == Outcome.DATA && a.data.toList() == listOf(0x55))
    a = MakerProbe.answer("2101", single("7E8", "7F2178"), ENGINE)
    check("reply: only 'busy' is busy, not silence", a.outcome == Outcome.BUSY)
    a = MakerProbe.answer("2101", single("7E8", "7F2178") + "\r" + single("7E8", "7F2131"), ENGINE)
    check("reply: 'busy' then a refusal is the refusal", a.outcome == Outcome.REFUSED && a.nrc == 0x31)
    a = MakerProbe.answer("2101", single("7E9", "610155"), ENGINE)
    check("reply: another computer's answer doesn't count", a.outcome == Outcome.NO_ANSWER)
    a = MakerProbe.answer("2101", single("7E8", "610255"), ENGINE)
    check("reply: an answer to another identifier doesn't count", a.outcome == Outcome.NO_ANSWER)
    check("reply: NO DATA", MakerProbe.answer("2101", "NO DATA", ENGINE).outcome == Outcome.NO_ANSWER &&
        MakerProbe.answer("2101", "CAN ERROR", ENGINE).outcome == Outcome.NO_ANSWER)
    check("reply: a refusal of another service doesn't count", MakerProbe.answer("2101", single("7E8", "7F2231"), ENGINE).outcome == Outcome.NO_ANSWER)
    check("refusal: unknown code shows its number", MakerProbe.refusalText(0x99) == "code 99" && MakerProbe.refusalText(null) == "no reason given")

    // ---- long answers that came cut short or with a frame missing
    run {
        val whole = "7E81016610101020304\r7E82105060708091011\r7E82212131415161718\r7E8231920212223AAAA"
        check("frames: in order is complete", Diagnostics.messages(whole, true, false).single().complete)
        val cut = "7E81016610101020304\r7E82105060708091011"
        check("frames: cut short is marked", Diagnostics.messages(cut, true, false).single().let { !it.complete && it.data.size == 13 })
        val gap = "7E81016610101020304\r7E82105060708091011\r7E8231920212223AAAA\r7E82424252627282930"
        check("frames: a missing frame is marked", Diagnostics.messages(gap, true, false).single().complete.not())
        val single = Diagnostics.messages(single("7E8", "6101AA"), true, false).single()
        check("frames: a single frame is complete", single.complete)
        a = MakerProbe.answer("2101", cut, ENGINE)
        check("reply: cut-short data is kept but marked", a.outcome == Outcome.DATA && !a.complete)
        // 20 consecutive frames: the counter goes 1..F, 0, 1..4
        val long = (1..20).joinToString("\r") { i -> "7E8%02X".format(0x20 + i % 16) + "%02X".format(i).repeat(7) }
        val wrapped = Diagnostics.messages("7E8108E6101AABBCCDD\r$long", true, false).single()
        check("frames: a long reply wraps the counter and stays complete", wrapped.complete && wrapped.data.size == 0x8E)
        // engine and gearbox interleaved; the gearbox loses a frame
        // first frames carry 6 data bytes: "7E8 10 14 | 61 01 01 02 03 04"
        val mixed = "7E81014610101020304" + "\r7E9101461010A0B0C0D\r7E82105060708091011\r" +
            "7E9221314151617181A\r7E8221213141516171800"
        val both = Diagnostics.messages(mixed, true, false).associateBy { it.header }
        check("frames: interleaved computers tracked apart", both["7E8"]?.complete == true && both["7E9"]?.complete == false)
    }

    // ---- helpers
    check("ranges", MakerProbe.ranges(listOf("2103", "2101", "2102", "2105", "220101", "220102", "22F190")) == "2101–2103, 2105, 220101–220102, 22F190")
    check("ranges: empty and one", MakerProbe.ranges(emptyList()) == "" && MakerProbe.ranges(listOf("21FF")) == "21FF")
    check("text: a VIN is text, a few bytes aren't", MakerProbe.looksLikeText(intArrayOf(0x31, 0x48, 0x47, 0x43, 0x4D)) &&
        !MakerProbe.looksLikeText(intArrayOf(0x1A, 0x2B, 0x3C)) && !MakerProbe.looksLikeText(intArrayOf(0x31, 0x00, 0x00, 0x48)))
    check("ascii", MakerProbe.ascii(intArrayOf(0x4B, 0x49, 0x41, 0x00)) == "KIA.")
    check("battery volts", MakerProbe.volts("12.6V") == 12.6 && MakerProbe.volts("14V") == 14.0 && MakerProbe.volts("?") == null)

    // ---- the whole probe against the demo car
    run {
        val lines = mutableListOf<String>()
        val demo = DemoLink { lines += it }
        demo.send("ATH1")
        val log = mutableListOf<String>()
        val r = MakerProbe.run(demo, { log += it }, localIds = listOf("2101", "2102", "2103"), ids = listOf("220101", "22F190"), rounds = 3)
        val engine = r.found.filter { it.target == ENGINE }.map { it.answer.command }
        val gearbox = r.found.filter { it.target == GEARBOX }.map { it.answer.command }
        check("demo: engine answers 2101 and 2102", engine == listOf("2101", "2102"))
        check("demo: gearbox answers 2101 and 22F190", gearbox == listOf("2101", "22F190"))
        check("demo: engine refuses 2103 (not supported)", r.refused[ENGINE]?.get(0x12) == listOf("2103"))
        check("demo: engine's Mode 22 skipped after 'service not supported'", r.skipped[ENGINE] == listOf(0x22) &&
            r.refused[ENGINE]?.get(0x11) == null)
        check("demo: gearbox refusals", r.refused[GEARBOX]?.get(0x31) == listOf("2102", "2103", "220101"))
        check("demo: no computer missing", r.absent.isEmpty())
        check("demo: VIN text found", r.found.first { it.answer.command == "22F190" }.answer.data.let(MakerProbe::ascii) == "1HGCM82633A004352")
        check("demo: 3 sampling rounds, the VIN not sampled", r.samples.size == 3 &&
            r.sampled.map(MakerProbe::key) == listOf("7E0 2101", "7E0 2102", "7E1 2101"))
        check("demo: adapter confirmed back to normal", r.restored)
        val s = r.samples.last()
        check("demo: standard readings beside them", s.reference[Pids.RPM] != null && s.reference[0x05] != null && s.batteryV != null)
        val gear = s.bytes["7E1 2101"]
        check("demo: gearbox bytes sampled (fluid temp in range)", gear != null && gear[4] - 40 in 25..85)
        val sentObd = lines.filter { it.startsWith("> ") }.map { it.removePrefix("> ") }.filter { !it.startsWith("AT") }
        check("demo: everything sent was a read or a standard request", sentObd.all { MakerProbe.isReadOnly(it) || it.matches(Regex("01[0-9A-F]{2}")) })
        val ats = lines.filter { it.startsWith("> AT") }
        check("demo: adapter put back to every computer", ats.takeLast(3) == listOf("> ATAR", "> ATSH7DF", "> ATH0"))
        check("demo: progress said what it was doing", log.any { it.contains("gearbox") } && log.any { it.startsWith("Sampling 3") })

        val report = MakerProbe.report(r, listOf("Probe test"))
        check("report: a complete answer has no warning", !report.contains("cut short"))
        check("report: lists answers with bytes", report.contains("2101  ") && report.contains("text: 1HGCM82633A004352"))
        check("report: skipped service and refusals in words", report.contains("Service 22: not supported") &&
            report.contains("Refused (out of range): 2102–2103, 220101"))
        val csv = MakerProbe.samplesCsv(r).trim().lines()
        val cols = csv.first().split(",").size
        check("csv: header and 3 rows, same width", csv.size == 4 && csv.all { it.split(",").size == cols })
        check("csv: probed columns named by computer and request", csv.first().endsWith("7E0 2101,7E0 2102,7E1 2101"))
    }

    // ---- a car without a gearbox computer
    run {
        val link = FakeLink { to, cmd -> if (to == "7E0" && cmd == "2101") single("7E8", "610111") else if (to == "7E0") single("7E8", "7F${cmd.take(2)}31") else "NO DATA" }
        link.send("ATH1")
        val r = MakerProbe.run(link, {}, localIds = listOf("2101", "2102", "2103", "2104", "2105"), ids = listOf("220101"), rounds = 1)
        check("no gearbox: found silent after 3, then left alone", r.absent == listOf(GEARBOX) &&
            link.sent.count { it == "2104" } == 1) // the engine's only
        check("no gearbox: report says so", MakerProbe.report(r, emptyList()).contains("Didn't answer"))
    }

    // ---- sampling is capped, and shared between the computers
    run {
        val link = FakeLink { to, cmd ->
            val n = cmd.substring(2).toInt(16)
            when {
                cmd == "0100" -> single("7E8", "410080000000")
                to == "7E0" && cmd.startsWith("21") -> single("7E8", "61" + cmd.substring(2) + "01")
                to == "7E1" && cmd.startsWith("21") && n <= 5 -> single("7E9", "61" + cmd.substring(2) + "02")
                to == "7E1" -> single("7E9", "7F2131")
                else -> "NO DATA"
            }
        }
        val ids = (1..30).map { "21%02X".format(it) }
        val r = MakerProbe.run(link, {}, localIds = ids, ids = emptyList(), rounds = 1)
        val gearbox = r.sampled.count { it.target == GEARBOX }
        check("cap: all found, ${MakerProbe.MAX_SAMPLED} sampled", r.found.size == 35 && r.sampled.size == MakerProbe.MAX_SAMPLED)
        check("cap: the gearbox gets its turn though the engine answers more", gearbox == 5)
    }

    // ---- live bytes that look like text are still sampled, after the rest
    run {
        val link = FakeLink { to, cmd ->
            when {
                to == "7E0" && cmd == "2101" -> single("7E8", "61015A003C41") // live, printable-looking
                to == "7E0" && cmd == "2102" -> single("7E8", "610200")
                to == "7E0" && cmd == "22F190" -> single("7E8", "62F190313233")
                else -> single(if (to == "7E0") "7E8" else "7E9", "7F${cmd.take(2)}31")
            }
        }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101", "2102"), ids = listOf("22F190"), rounds = 1)
        check("text-looking live answer sampled, after the others", r.sampled.map { it.answer.command } == listOf("2102", "2101"))
        check("identification ids not sampled", r.sampled.none { it.answer.command.startsWith("22F1") })
    }

    // ---- spare slots go to the computer that has more
    run {
        val link = FakeLink { to, cmd ->
            when {
                cmd == "0100" -> single("7E8", "410080000000")
                to == "7E0" && cmd.substring(2).toInt(16) <= 3 -> single("7E8", "61" + cmd.substring(2) + "01")
                to == "7E1" -> single("7E9", "61" + cmd.substring(2) + "02")
                else -> single("7E8", "7F2131")
            }
        }
        val r = MakerProbe.run(link, {}, localIds = (1..30).map { "21%02X".format(it) }, ids = emptyList(), rounds = 1)
        check("cap: the engine's unused slots go to the gearbox", r.sampled.count { it.target == ENGINE } == 3 &&
            r.sampled.count { it.target == GEARBOX } == MakerProbe.MAX_SAMPLED - 3)
    }

    // ---- nothing answered: no sampling
    run {
        val log = mutableListOf<String>()
        val link = FakeLink { to, cmd -> single(if (to == "7E0") "7E8" else "7E9", "7F${cmd.take(2)}31") }
        val r = MakerProbe.run(link, { log += it }, localIds = listOf("2101"), ids = emptyList())
        check("nothing found: no sampling and no 'rev now'", r.samples.isEmpty() && log.none { it.startsWith("Sampling") } &&
            "0105" !in link.sent)
    }

    // ---- silent ids are listed once, as the service
    run {
        val link = FakeLink { _, _ -> "NO DATA" }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101", "2102", "2103", "2104"), ids = emptyList(), rounds = 0)
        check("silent service: ids not listed again", r.silent[ENGINE].isNullOrEmpty())
    }

    // ---- report files
    run {
        val p = "obd-probe-"
        fun run(stamp: String) = MakerProbe.fileNames(p, stamp)
        val names = run("20261204-100000") + run("20261204-110000") + run("20261204-120000") + run("20261204-130000") +
            run("20261204-140000") + listOf("$p" + "20261204-090000.txt", "obd-history-1.json", "${p}notes.md", "${p}notes.txt",
                "${p}20261204-140000 (1).txt")
        val runs = MakerProbe.runs(names, p)
        check("files: report and samples grouped, newest first", runs.size == 6 && runs.first() == run("20261204-140000") &&
            runs.last() == listOf("${p}20261204-090000.txt"))
        val gone = MakerProbe.toDelete(names, p, keep = 4, justWritten = "${p}20261204-140000")
        check("files: keeps the 4 newest runs, deletes the rest (a lone report too)",
            gone.sorted() == (run("20261204-100000") + "${p}20261204-090000.txt").sorted())
        check("files: never other files", gone.none { !it.startsWith(p) || it.contains("notes") || it.contains("(1)") })
        val clockBack = MakerProbe.toDelete(names, p, keep = 4, justWritten = "${p}20261204-090000")
        check("files: the run just written stays even if the clock went back", clockBack.none { it.contains("090000") } &&
            clockBack.size == 4) // 140000 kept with 3 others: 100000 and 110000 go
        check("files: nothing to delete", MakerProbe.toDelete(run("20261204-100000"), p, 4, "${p}20261204-100000").isEmpty())
    }

    // ---- a computer that ignores Mode 21 but answers Mode 22
    run {
        val link = FakeLink { to, cmd ->
            when {
                to == "7E0" -> single("7E8", "7F${cmd.take(2)}31")
                to == "7E1" && cmd == "220101" -> single("7E9", "620101AA")
                to == "7E1" && cmd.startsWith("22") -> single("7E9", "7F2231")
                else -> "NO DATA"
            }
        }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101", "2102", "2103", "2104"), ids = listOf("220100", "220101"), rounds = 1)
        check("per service: silence on 21 doesn't write the gearbox off", r.absent.isEmpty() &&
            r.found.map { it.answer.command } == listOf("220101") && r.silentServices[GEARBOX] == listOf(0x21))
        check("per service: and the rest of 21 isn't asked", link.sent.count { it == "2104" } == 1) // the engine's only
        check("per service: the report says so", MakerProbe.report(r, emptyList()).contains("Service 21: no answer to the first 3"))
    }

    // ---- 'busy' proves the computer is there
    run {
        val link = FakeLink { to, cmd -> if (to == "7E1") single("7E9", "7F${cmd.take(2)}78") else single("7E8", "7F${cmd.take(2)}31") }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101", "2102", "2103"), ids = emptyList(), rounds = 0)
        check("busy: not taken for a missing computer", r.absent.isEmpty() && r.refused[GEARBOX]?.get(0x78)?.size == 3)
    }

    // ---- stopping
    run {
        var calls = 0
        val link = FakeLink { _, _ -> single("7E8", "7F2131") }
        val stopped = try {
            MakerProbe.run(link, {}, localIds = (1..20).map { "21%02X".format(it) }, ids = emptyList(), stop = { ++calls > 10 }); null
        } catch (e: MakerProbe.Stopped) { e }
        check("stop: ends at the next request", stopped?.message == MakerProbe.STOPPED && link.sent.count { it.startsWith("21") } < 10)
        check("stop: says the adapter wasn't put back", stopped?.restored == false)
        check("stop: the adapter being let go isn't kept busy putting it back", "ATAR" !in link.sent)
    }
    run {
        // ignition off after the first answer: nothing answers, not even a standard request
        var on = true
        val link = FakeLink { _, cmd -> if (on) { on = false; single("7E8", "610101") } else "NO DATA" }
        val ids = (1..0xFF).map { "21%02X".format(it) }
        val stopped = try { MakerProbe.run(link, {}, localIds = ids, ids = emptyList()); null } catch (e: MakerProbe.Stopped) { e }
        check("quiet car: stops after ${MakerProbe.STALL_AFTER} silent answers", stopped?.message == MakerProbe.QUIET &&
            link.sent.count { it.startsWith("21") } <= MakerProbe.STALL_AFTER + 1)
        check("quiet car: adapter put back, and it says so", link.sent.takeLast(3) == listOf("ATAR", "ATSH7DF", "ATH0") && stopped?.restored == true)
    }
    run {
        var on = true
        val link = FakeLink(at = { if (it == "ATAR") "?" else "OK" }) { _, _ -> if (on) { on = false; single("7E8", "610101") } else "NO DATA" }
        val stopped = try {
            MakerProbe.run(link, {}, localIds = (1..0xFF).map { "21%02X".format(it) }, ids = emptyList()); null
        } catch (e: MakerProbe.Stopped) { e }
        check("quiet car, adapter doesn't confirm: says so (the app reconnects)", stopped?.message == MakerProbe.QUIET && stopped.restored == false)
    }
    run {
        // a gearbox that ignores identifiers it doesn't have, while the engine is fine
        val link = FakeLink { to, cmd ->
            when {
                cmd == "0100" && to == "7E0" -> single("7E8", "410080000000")
                to == "7E0" -> single("7E8", "7F${cmd.take(2)}11")
                cmd == "2101" -> single("7E9", "610155")
                else -> "NO DATA"
            }
        }
        val ids = (1..0x40).map { "21%02X".format(it) }
        val r = MakerProbe.run(link, {}, localIds = ids, ids = emptyList(), rounds = 1)
        check("quiet computer, car fine: keeps going", r.found.size == 1 && r.silent[GEARBOX]?.size == 0x3F)
        check("quiet computer: back to the gearbox after checking the engine", link.sent.indexOf("0100").let { i ->
            i > 0 && link.sent.subList(i, link.sent.size).contains("ATSH7E1") })
    }

    // ---- asking again when the adapter wasn't settled
    run {
        var first = true
        val link = FakeLink { to, cmd ->
            when {
                to != "7E0" -> "NO DATA"
                cmd == "2101" && first -> { first = false; single("7E8", "7F2178") }
                cmd == "2101" -> single("7E8", "610155")
                cmd == "2102" -> "STOPPED"
                else -> single("7E8", "7F2131")
            }
        }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101", "2102", "2103"), ids = emptyList(), rounds = 0)
        val toEngine = link.sent.subList(0, link.sent.indexOf("ATSH7E1"))
        check("busy: asked again, and the answer counts", r.found.map { it.answer.command } == listOf("2101") &&
            toEngine.count { it == "2101" } == 2)
        check("STOPPED: asked again once, recorded as itself", toEngine.count { it == "2102" } == 2 &&
            r.silent[ENGINE] == listOf("2102") && r.refused[ENGINE]?.get(0x31) == listOf("2103"))
    }

    // ---- after a request that ran out of time
    run {
        var now = 0L
        val link = FakeLink { to, cmd ->
            if (to == "7E0" && cmd == "2102") { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" } else single("7E8", "7F${cmd.take(2)}31")
        }
        MakerProbe.run(link, {}, localIds = listOf("2101", "2102", "2103"), ids = emptyList(), rounds = 0, clock = { now })
        val i = link.sent.indexOf("2102")
        check("timeout: a throw-away command goes first, then the next id", link.sent.subList(i + 1, i + 3) == listOf("ATI", "2103"))
        check("timeout: only after a timeout (and once at the start)", link.sent.count { it == "ATI" } == 2)
    }
    run {
        // the last engine request times out: the settle comes before switching to the gearbox
        var now = 0L
        val link = FakeLink { to, cmd ->
            if (to == "7E0" && cmd == "2102") { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" } else single("7E8", "7F${cmd.take(2)}31")
        }
        MakerProbe.run(link, {}, localIds = listOf("2101", "2102"), ids = emptyList(), rounds = 0, clock = { now })
        val i = link.sent.indexOf("2102")
        check("timeout: settled before a computer switch", link.sent.subList(i + 1, i + 3) == listOf("ATI", "ATSH7E1"))
    }
    run {
        // the settle itself is cut off ("STOPPED"), then the adapter prints "?" for the rest of it
        var now = 0L
        val replies = ArrayDeque(listOf("ELM327 v1.5", "STOPPED", "?", "ELM327 v1.5"))
        val link = FakeLink(at = { if (it == "ATI") replies.removeFirstOrNull() ?: "ELM327 v1.5" else "OK" }) { to, cmd ->
            when {
                to == "7E0" && cmd == "2101" -> { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" }
                to == "7E0" && cmd == "2102" -> single("7E8", "610277")
                else -> single("7E8", "7F2131")
            }
        }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101", "2102"), ids = emptyList(), rounds = 0, clock = { now }, pause = {})
        check("settle: repeated until the adapter answers like itself", link.sent.count { it == "ATI" } == 4 &&
            r.found.map { it.answer.command } == listOf("2102"))
        val stuck = FakeLink(at = { if (it == "ATI") "STOPPED" else "OK" }) { to, cmd ->
            if (cmd == "2101") { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" } else single("7E8", "7F2131") }
        val e = try { MakerProbe.run(stuck, {}, localIds = listOf("2101", "2102"), ids = emptyList(), clock = { now }, pause = {}); null } catch (e: MakerProbe.Stopped) { e }
        check("settle: an adapter that stays busy stops the probe", e?.message == MakerProbe.NO_SETTLE && stuck.sent.none { it == "2102" })
        check("settle: and isn't trusted to confirm being put back", e?.restored == false && "ATAR" !in stuck.sent)
    }
    run {
        // a clone with its own name: settling recognises it
        var now = 0L
        val link = FakeLink(at = { if (it == "ATI") "OBDII v1.5" else "OK" }) { to, cmd ->
            if (to == "7E0" && cmd == "2101") { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" }
            else if (to == "7E0" && cmd == "2102") single("7E8", "610209") else single("7E8", "7F2131")
        }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101", "2102"), ids = emptyList(), rounds = 0, clock = { now }, pause = {})
        check("settle: an adapter not called ELM is recognised by its own name", r.found.map { it.answer.command } == listOf("2102"))
    }
    run {
        // the last request of the run times out: settled before putting the adapter back
        var now = 0L
        val link = FakeLink { to, cmd ->
            if (to == "7E1" && cmd == "2101") { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" } else single("7E8", "7F2131") }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 0, clock = { now }, pause = {})
        val i = link.sent.lastIndexOf("2101")
        check("restore: settled first after a last request that timed out", link.sent.subList(i + 1, i + 3) == listOf("ATI", "ATAR") && r.restored)
    }
    run {
        var calls = 0
        var now = 0L
        val link = FakeLink(at = { if (it == "ATI") "STOPPED" else "OK" }) { _, cmd ->
            if (cmd == "2101") { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" } else single("7E8", "7F2131") }
        // the user leaves while it's settling
        val e = try {
            MakerProbe.run(link, {}, localIds = listOf("2101", "2102"), ids = emptyList(), clock = { now }, pause = {},
                stop = { link.sent.lastOrNull() == "ATI" && ++calls > 1 }); null
        } catch (e: MakerProbe.Stopped) { e }
        check("settle: stops when the user leaves", e?.message == MakerProbe.STOPPED && link.sent.count { it == "ATI" } <= 3)
    }
    run {
        // the adapter was still busy: the gearbox header is swallowed ("STOPPED") the first time
        var swallowed = false
        val link = FakeLink(at = { if (it == "ATSH7E1" && !swallowed) { swallowed = true; "STOPPED" } else "OK" }) { to, cmd ->
            if (to == "7E1" && cmd == "2101") single("7E9", "610142") else single(if (to == "7E1") "7E9" else "7E8", "7F2131")
        }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101", "2102"), ids = emptyList(), rounds = 0)
        check("address: a swallowed setting is sent again", link.sent.count { it == "ATSH7E1" } == 2 &&
            r.found.map { "${it.target.request} ${it.answer.command}" } == listOf("7E1 2101"))
        // the gearbox filter is refused after the engine's was taken: the engine's would drop the gearbox's replies
        val lenient = FakeLink(at = { if (it == "ATCRA7E9") "?" else if (it == "ATI") "ELM327 v1.5" else "OK" }) { to, cmd ->
            if (to == "7E1" && cmd == "2101") single("7E9", "610142") else single(if (to == "7E1") "7E9" else "7E8", "7F2131") }
        val lr = MakerProbe.run(lenient, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 0)
        check("address: the engine's filter is cleared (ATAR), and the gearbox still heard", lr.found.map { it.target } == listOf(GEARBOX) &&
            lenient.sent.getOrNull(lenient.sent.lastIndexOf("ATCRA7E9") + 1) == "ATAR")
        check("address: the report says so, once", MakerProbe.report(lr, emptyList()).lines().count { it.contains("ATCRA7E9") } == 1)
        val stuckFilter = FakeLink(at = { if ((it.startsWith("ATCRA") && it != "ATCRA7E8") || it == "ATAR") "?" else if (it == "ATI") "ELM327" else "OK" }) { _, _ -> single("7E8", "7F2131") }
        val nf = try { MakerProbe.run(stuckFilter, {}, localIds = listOf("2101"), ids = emptyList()); null } catch (e: MakerProbe.Stopped) { e }
        check("address: a filter that was set and can't be cleared stops the probe", nf?.message == MakerProbe.NO_ADDRESS)
        // a clone with no ATCRA at all: no filter was ever set, so nothing needs clearing
        val noCra = FakeLink(at = { if (it.startsWith("ATCRA")) "?" else if (it == "ATI") "ELM327 v1.5" else "OK" }) { to, cmd ->
            if (to == "7E1" && cmd == "2101") single("7E9", "610142") else single(if (to == "7E1") "7E9" else "7E8", "7F2131") }
        val nr = MakerProbe.run(noCra, {}, localIds = listOf("2101", "2102"), ids = emptyList(), rounds = 2)
        check("address: an adapter without ATCRA still runs", nr.found.map { it.target } == listOf(GEARBOX) && nr.samples.size == 2)
        check("address: and a refused filter is asked once, not every round", noCra.sent.count { it == "ATCRA7E9" } == 2)
        val never = FakeLink(at = { if (it == "ATSH7E1") "?" else "OK" }) { _, _ -> single("7E8", "7F2131") }
        val e = try { MakerProbe.run(never, {}, localIds = listOf("2101"), ids = emptyList()); null } catch (e: MakerProbe.Stopped) { e }
        check("address: an adapter that won't switch stops the probe, put back", e?.message == MakerProbe.NO_ADDRESS &&
            never.sent.takeLast(3) == listOf("ATAR", "ATSH7DF", "ATH0") && e.restored)
    }

    run {
        // the adapter stops taking computer switches in the 2nd round (discovery + 2 per round): round 1 is kept
        var switches = 0
        val link = FakeLink(at = { if (it == "ATSH7E0" && ++switches > 3) "?" else if (it == "ATI") "ELM327" else "OK" }) { to, cmd ->
            if (to == "7E0" && cmd == "2101") single("7E8", "610111") else single(if (to == "7E1") "7E9" else "7E8", "7F2131")
        }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 5)
        check("sampling: a refused switch keeps the rounds so far", r.found.size == 1 && r.samples.size == 1 &&
            r.samplingEnded == MakerProbe.NO_ADDRESS.removeSuffix(MakerProbe.STOPPED_SUFFIX))
        check("sampling: the report says it ended early", MakerProbe.report(r, emptyList()).contains("Sampling ended early after 1 rounds"))
    }
    run {
        // the car goes quiet during sampling: discovery and the rounds so far are kept
        var quiet = false
        var rounds = 0
        val link = FakeLink { to, cmd ->
            when {
                quiet -> "NO DATA"
                cmd == "010C" && ++rounds == 3 -> { quiet = true; "NO DATA" }
                to == "7E0" && cmd.startsWith("21") -> single("7E8", "61" + cmd.substring(2) + "01")
                cmd.startsWith("01") -> single("7E8", "41" + cmd.substring(2) + "1010")
                else -> single("7E9", "7F2131")
            }
        }
        val r = MakerProbe.run(link, {}, localIds = (1..40).map { "21%02X".format(it) }, ids = emptyList(), rounds = 20)
        // round 3 is the first quiet one; 30 silent answers in a row are reached during round 4, so 3 are kept
        check("sampling: a car that goes quiet keeps what was found", r.found.size == 40 && r.samples.size == 3 &&
            r.samplingEnded == MakerProbe.QUIET.removeSuffix(MakerProbe.STOPPED_SUFFIX))
    }

    run {
        // the last request times out, then the link dies while settling: the finished results are kept
        var now = 0L
        var dead = false
        val link = FakeLink(at = { if (dead) throw IOException("Connection closed") else if (it == "ATI") "ELM327 v1.5" else "OK" }) { to, cmd ->
            when {
                to == "7E0" && cmd == "2101" -> single("7E8", "610101")
                to == "7E1" && cmd == "2103" -> { now += MakerProbe.REQUEST_TIMEOUT_MS; dead = true; "NO DATA" }
                else -> single(if (to == "7E1") "7E9" else "7E8", "7F2131")
            }
        }
        val log = mutableListOf<String>()
        val r = try { MakerProbe.run(link, { log += it }, localIds = listOf("2101", "2102", "2103"), ids = emptyList(), rounds = 0,
            clock = { now }, pause = {}) } catch (e: Exception) { println("      threw ${e.javaClass.simpleName}: ${e.message}"); null }
        check("restore: results kept when the link dies while settling at the end", r != null && !r.restored && r.found.size == 1 &&
            log.any { it.startsWith("Couldn't settle") })
    }
    run {
        // echo on: the adapter repeats each command first; its name is still learned, and "ATI ?" isn't taken for it
        var now = 0L
        val replies = ArrayDeque(listOf("ATI\rOBDII v1.5", "ATI\r?", "ATI\rOBDII v1.5"))
        val link = FakeLink(at = { if (it == "ATI") replies.removeFirstOrNull() ?: "ATI\rOBDII v1.5" else "OK" }) { to, cmd ->
            if (to == "7E0" && cmd == "2101") { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" } else single("7E8", "7F2131") }
        val er = MakerProbe.run(link, {}, localIds = listOf("2101", "2102"), ids = emptyList(), rounds = 0, clock = { now }, pause = {})
        // taking "ATI" for the name would let the echoed "ATI\r?" pass as settled, and 2102 would go out too soon
        val before2102 = link.sent.takeWhile { it != "2102" }
        check("echo: after a timeout, the next request waits for the adapter's own name", before2102.count { it == "ATI" } == 3 &&
            er.restored && er.notes.isEmpty())
        val unknown = FakeLink(at = { if (it == "ATI") "OK" else "OK" }) { _, _ -> single("7E8", "7F2131") }
        val ur = MakerProbe.run(unknown, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 0)
        check("name: an unrecognised ATI answer is noted in the report", MakerProbe.report(ur, emptyList()).contains("answer to ATI"))
    }
    run {
        // the first ATI answer is slow: asked again, and a name that isn't ELM is still learned
        var now = 0L
        var asked = 0
        val link = FakeLink(at = { if (it == "ATI") { if (++asked == 1) now += MakerProbe.REQUEST_TIMEOUT_MS; "OBDII v1.5" } else "OK" }) { to, cmd ->
            if (to == "7E0" && cmd == "2101") { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" } else single("7E8", "7F2131") }
        val r = try { MakerProbe.run(link, {}, localIds = listOf("2101", "2102"), ids = emptyList(), rounds = 0, clock = { now }, pause = {}) }
            catch (e: MakerProbe.Stopped) { println("      stopped: ${e.message}"); null }
        check("name: a slow first answer is asked again and learned", r != null && r.restored && r.notes.isEmpty() && link.sent.contains("2102"))
    }
    run {
        // always slow: the probe stops as busy rather than asking computers with replies landing on the wrong request
        var now = 0L
        val link = FakeLink(at = { if (it == "ATI") { now += MakerProbe.REQUEST_TIMEOUT_MS; "OBDII v1.5" } else "OK" }) { _, _ -> "NO DATA" }
        val e = try { MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 0, clock = { now }, pause = {}); null }
            catch (e: MakerProbe.Stopped) { e }
        check("name: an adapter that's always slow to answer stops the probe as busy", e?.message == MakerProbe.NO_SETTLE &&
            link.sent.none { it.startsWith("21") })
        // asked SETTLE_TRIES times to learn it, then as many times trying to settle it: bounded
        // retried to learn it, then again trying to settle it, but not without end
        check("name: asked again, a bounded number of times", link.sent.count { it == "ATI" } in (MakerProbe.SETTLE_TRIES + 1)..(2 * MakerProbe.SETTLE_TRIES))
    }
    run {
        // slow, then what's left of it ("?"), then the name: the leftover isn't taken as the final answer
        var now = 0L
        val answers = ArrayDeque(listOf("OBDII v1.5", "?", "OBDII v1.5"))
        var first = true
        val link = FakeLink(at = { if (it == "ATI") { if (first) { first = false; now += MakerProbe.REQUEST_TIMEOUT_MS }
            answers.removeFirstOrNull() ?: "OBDII v1.5" } else "OK" }) { to, cmd ->
            // a timeout later on: settling it needs the learned name (the ELM fallback wouldn't match)
            if (to == "7E0" && cmd == "2101") { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" } else "NO DATA" }
        val r = try { MakerProbe.run(link, {}, localIds = listOf("2101", "2102"), ids = emptyList(), rounds = 0, clock = { now }, pause = {}) }
            catch (e: MakerProbe.Stopped) { println("      stopped: ${e.message}"); null }
        check("name: a leftover after a slow answer is asked past, and the name used", r != null && r.notes.isEmpty() && r.restored &&
            link.sent.contains("2102"))
    }
    run {
        // slow, then only leftovers: no note quoting a leftover as the adapter's answer
        var now = 0L
        var first = true
        val link = FakeLink(at = { if (it == "ATI") { if (first) { first = false; now += MakerProbe.REQUEST_TIMEOUT_MS; "ELM" } else "?" } else "OK" }) { _, _ -> "NO DATA" }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 0, clock = { now }, pause = {})
        check("name: leftovers after a slow answer aren't quoted in the report", r.notes.none { it.contains("\"?\"") })
    }
    run {
        // the user leaves while the name is being asked again: stopped, nothing put back
        var now = 0L
        var left = false
        val link = FakeLink(at = { if (it == "ATI") { now += MakerProbe.REQUEST_TIMEOUT_MS; left = true; "ELM327 v1.5" } else "OK" }) { _, _ -> "NO DATA" }
        val e = try { MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), clock = { now }, stop = { left }, pause = {}); null }
            catch (e: MakerProbe.Stopped) { e }
        check("name: leaving while it's asked stops at once", e?.message == MakerProbe.STOPPED && !e.restored && link.sent == listOf("ATI"))
    }
    run {
        // an ELM327 slow at the start needs no note: the fallback name recognises it
        var now = 0L
        var asked = 0
        val link = FakeLink(at = { if (it == "ATI") { if (++asked <= MakerProbe.SETTLE_TRIES) now += MakerProbe.REQUEST_TIMEOUT_MS; "ELM327 v2.1" } else "OK" }) { _, _ -> "NO DATA" }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 0, clock = { now }, pause = {})
        check("name: a slow ELM327 is recognised without a note", r.notes.isEmpty() && r.restored)
    }
    run {
        // only the 'rev now' line goes to the screen
        val shown = mutableListOf<String>()
        val demo = DemoLink {}
        MakerProbe.run(demo, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 1, screen = { shown += it })
        check("screen: only the moment to act", shown.size == 1 && shown[0].startsWith("Sampling"))
    }

    // ---- headers
    run {
        val link = FakeLink { _, _ -> "NO DATA" }
        MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 0)
        check("headers: on first (after asking the adapter's name), off last", link.sent.take(2) == listOf("ATI", "ATH1") &&
            link.sent.last() == "ATH0")
        val refusing = FakeLink(at = { if (it == "ATH1") "?" else "OK" }) { _, _ -> "NO DATA" }
        val e = try { MakerProbe.run(refusing, {}, localIds = listOf("2101"), ids = emptyList()); null } catch (e: MakerProbe.Stopped) { e }
        check("headers: an adapter that won't turn them on stops the probe", e?.message == MakerProbe.NO_HEADERS &&
            refusing.sent.none { it.startsWith("21") } && refusing.sent.count { it == "ATH1" } == 2)
        // a stray late answer lands on the first ATH1: the second try turns headers on and the probe runs
        var tries = 0
        val stray = FakeLink(at = { if (it == "ATH1" && ++tries == 1) "ELM327 v1.5" else if (it == "ATI") "ELM327 v1.5" else "OK" }) { _, _ -> "NO DATA" }
        val sr = try { MakerProbe.run(stray, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 0) } catch (e: MakerProbe.Stopped) {
            println("      stopped: ${e.message}"); null }
        check("headers: a stray reply on the first try isn't the end", sr != null && sr.restored && stray.sent.count { it == "ATH1" } == 2 &&
            stray.sent.contains("2101"))
    }
    run {
        // the adapter goes away while being put back: the finished results are kept
        val link = FakeLink(at = { if (it == "ATH0") throw IOException("Connection closed") else "OK" }) { to, cmd ->
            if (to == "7E0" && cmd == "2101") single("7E8", "610101") else single("7E8", "7F2131") }
        val r = try { MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 1) } catch (e: Exception) {
            println("      threw ${e.javaClass.simpleName}: ${e.message}"); null }
        check("restore: results kept when the link dies on the last step", r != null && !r.restored && r.found.size == 1)
    }

    // ---- putting the adapter back
    run {
        val link = FakeLink(at = { if (it == "ATAR") "?" else "OK" }) { _, _ -> "NO DATA" }
        val r = MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 0)
        check("restore: an adapter that doesn't confirm is reported", !r.restored && link.sent.count { it == "ATAR" } == 2)
        check("restore: headers go off even so", link.sent.last() == "ATH0")
    }
    run {
        val link = FakeLink(at = { if (it == "ATAR") throw IllegalStateException("adapter bug") else "OK" }) { _, cmd ->
            if (cmd == "2101") single("7E8", "610101") else single("7E8", "7F2131") }
        val r = try { MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 1) } catch (e: Exception) {
            println("      threw ${e.javaClass.simpleName}: ${e.message}"); null }
        check("restore: a failure putting it back doesn't throw the results away", r != null && !r.restored && r.found.size == 1)
    }
    run {
        val link = FakeLink { _, cmd -> if (cmd == "2102") throw IllegalStateException("surprise") else "NO DATA" }
        val threw = try { MakerProbe.run(link, {}, localIds = listOf("2101", "2102"), ids = emptyList()); false } catch (e: IllegalStateException) { true }
        check("restore: also after a failure that isn't the link", threw && link.sent.takeLast(3) == listOf("ATAR", "ATSH7DF", "ATH0"))
    }

    // ---- the adapter going away
    run {
        // the link dies in the 2nd sampling round: the discovery and round 1 are kept, and the caller is told
        var rounds = 0
        val link = FakeLink { to, cmd ->
            when {
                cmd == "010C" && ++rounds == 2 -> throw IOException("Connection closed")
                to == "7E0" && cmd == "2101" -> single("7E8", "610101")
                cmd.startsWith("01") -> single("7E8", "41" + cmd.substring(2) + "1010")
                else -> single(if (to == "7E1") "7E9" else "7E8", "7F2131")
            }
        }
        val r = try { MakerProbe.run(link, {}, localIds = listOf("2101"), ids = emptyList(), rounds = 5) } catch (e: Exception) {
            println("      threw ${e.javaClass.simpleName}: ${e.message}"); null }
        check("link lost while sampling: the discovery is kept", r != null && r.found.size == 1 && r.samples.size == 1)
        check("link lost while sampling: the caller gets the error and the reason", r?.linkError != null &&
            r.samplingEnded == MakerProbe.LINK_LOST && !r.restored)
        check("link lost while sampling: nothing more is sent over it", link.sent.last() == "010C")
    }
    run {
        // the user leaves while the adapter is being settled at the end: not logged as an adapter problem
        var now = 0L
        var names = 0
        var left = false
        val link = FakeLink(at = { if (it == "ATI") { if (++names == 1) "ELM327 v1.5" else { left = true; "?" } } else "OK" }) { to, cmd ->
            if (to == "7E1" && cmd == "2101") { now += MakerProbe.REQUEST_TIMEOUT_MS; "NO DATA" } else single(if (to == "7E1") "7E9" else "7E8", "7F2131")
        }
        val log = mutableListOf<String>()
        val r = MakerProbe.run(link, { log += it }, localIds = listOf("2101"), ids = emptyList(), rounds = 0,
            clock = { now }, stop = { left }, pause = {})
        check("user left while settling: quiet, not out of step", !r.restored && log.none { it.contains("out of step") })
    }
    run {
        val link = FakeLink(failAfter = 6) { _, _ -> "NO DATA" }
        val log = mutableListOf<String>()
        val failed = try { MakerProbe.run(link, { log += it }, localIds = listOf("2101", "2102"), ids = emptyList()); false } catch (e: IOException) { true }
        check("link lost: the error is passed on", failed)
        check("link lost: putting the adapter back is tried and logged", log.any { it.startsWith("Couldn't put the adapter back") })
    }

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
