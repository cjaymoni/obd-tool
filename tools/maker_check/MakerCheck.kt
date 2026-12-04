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
private class FakeLink(private val failAfter: Int = Int.MAX_VALUE, private val reply: (String, String) -> String) : ObdLink {
    val sent = mutableListOf<String>()
    private var to = "7DF"
    override val isConnected = true
    override val isCan = true
    override val protocol = "6"
    override val elmVersion = "fake"
    override fun send(cmd: String, timeoutMs: Long): String {
        if (sent.size >= failAfter) throw IOException("Connection closed")
        sent += cmd
        if (cmd.startsWith("ATSH")) to = cmd.substring(4)
        return if (cmd.startsWith("AT")) "OK" else reply(to, cmd)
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
    check("reply: only 'busy' is no answer", a.outcome == Outcome.NO_ANSWER)
    a = MakerProbe.answer("2101", single("7E9", "610155"), ENGINE)
    check("reply: another computer's answer doesn't count", a.outcome == Outcome.NO_ANSWER)
    a = MakerProbe.answer("2101", single("7E8", "610255"), ENGINE)
    check("reply: an answer to another identifier doesn't count", a.outcome == Outcome.NO_ANSWER)
    check("reply: NO DATA", MakerProbe.answer("2101", "NO DATA", ENGINE).outcome == Outcome.NO_ANSWER &&
        MakerProbe.answer("2101", "CAN ERROR", ENGINE).outcome == Outcome.NO_ANSWER)
    check("reply: a refusal of another service doesn't count", MakerProbe.answer("2101", single("7E8", "7F2231"), ENGINE).outcome == Outcome.NO_ANSWER)
    check("refusal: unknown code shows its number", MakerProbe.refusalText(0x99) == "code 99" && MakerProbe.refusalText(null) == "no reason given")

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
        check("demo: 3 sampling rounds", r.samples.size == 3 && r.sampled.size == 4)
        val s = r.samples.last()
        check("demo: standard readings beside them", s.reference[Pids.RPM] != null && s.reference[0x05] != null && s.batteryV != null)
        val gear = s.bytes["7E1 2101"]
        check("demo: gearbox bytes sampled (fluid temp in range)", gear != null && gear[4] - 40 in 25..85)
        val sentObd = lines.filter { it.startsWith("> ") }.map { it.removePrefix("> ") }.filter { !it.startsWith("AT") }
        check("demo: everything sent was a read or a standard request", sentObd.all { MakerProbe.isReadOnly(it) || it.matches(Regex("01[0-9A-F]{2}")) })
        val ats = lines.filter { it.startsWith("> AT") }
        check("demo: adapter put back to every computer", ats.takeLast(2) == listOf("> ATAR", "> ATSH7DF"))
        check("demo: progress said what it was doing", log.any { it.contains("gearbox") } && log.any { it.startsWith("Sampling 4") })

        val report = MakerProbe.report(r, listOf("Probe test"))
        check("report: lists answers with bytes", report.contains("2101  ") && report.contains("text: 1HGCM82633A004352"))
        check("report: skipped service and refusals in words", report.contains("Service 22: not supported") &&
            report.contains("Refused (out of range): 2102–2103, 220101"))
        val csv = MakerProbe.samplesCsv(r).trim().lines()
        val cols = csv.first().split(",").size
        check("csv: header and 3 rows, same width", csv.size == 4 && csv.all { it.split(",").size == cols })
        check("csv: probed columns named by computer and request", csv.first().endsWith("7E0 2101,7E0 2102,7E1 2101,7E1 22F190"))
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

    // ---- sampling is capped
    run {
        val link = FakeLink { to, cmd -> if (to == "7E0" && cmd.startsWith("21")) single("7E8", "61" + cmd.substring(2) + "01") else "NO DATA" }
        val ids = (1..30).map { "21%02X".format(it) }
        val r = MakerProbe.run(link, {}, localIds = ids, ids = emptyList(), rounds = 1)
        check("cap: all found, ${MakerProbe.MAX_SAMPLED} sampled", r.found.size == 30 && r.sampled.size == MakerProbe.MAX_SAMPLED)
    }

    // ---- the adapter going away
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
