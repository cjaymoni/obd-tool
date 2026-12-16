// Checks for reading codes from every computer with UDS service 19 (app/src/main/java/com/obdreader/app/AllComputers.kt):
// reading answers, status and code mapping, which computers are asked, and whole reads against the demo car and
// fake links. Called from DtcCheck.kt (tools/dtc_check/run.sh).

import com.obdreader.app.AdapterChip
import com.obdreader.app.AllComputers
import com.obdreader.app.AllComputers.Outcome
import com.obdreader.app.DemoLink
import com.obdreader.app.Dtc
import com.obdreader.app.DtcDescriptions.Make
import com.obdreader.app.ObdLink
import java.io.IOException

private val ABS = AllComputers.Computer("Brakes (ABS)", Dtc.System.BRAKES, "7B0", "7B8")
private val ENGINE = AllComputers.STANDARD.first()

/** [hex] (no PCI) as the ELM327 prints it from [head] with headers on: one single frame, or first + consecutive frames. */
private fun frames(head: String, hex: String): String {
    val b = hex.chunked(2)
    if (b.size <= 7) return head + "%02X".format(b.size) + hex + "00".repeat(7 - b.size)
    val lines = mutableListOf(head + "10" + "%02X".format(b.size) + b.take(6).joinToString(""))
    b.drop(6).chunked(7).forEachIndexed { i, chunk ->
        lines += head + "%02X".format(0x20 + (i + 1) % 16) + chunk.joinToString("") + "00".repeat(7 - chunk.size)
    }
    return lines.joinToString("\r")
}

/** A link that answers AT commands with OK (or [at]) and requests with [reply]; [addressed] is what toComputer passes. */
private class FakeLink(
    private val addressed: Boolean = true,
    override val isCan: Boolean = true,
    override val protocol: String = "6",
    private val at: (String) -> String = { "OK" },
    private val reply: (to: String, cmd: String) -> String,
) : ObdLink {
    val sent = mutableListOf<String>()
    private var to = "7DF"
    override val isConnected = true
    override val elmVersion = "fake"
    override fun send(cmd: String, timeoutMs: Long): String {
        sent += cmd
        return if (cmd.startsWith("AT")) at(cmd) else reply(to, cmd)
    }
    override fun <T> toComputer(target: AdapterChip.CanTarget, block: (addressed: Boolean) -> T): T {
        if (!addressed) return block(false)
        to = target.header.removePrefix("ATSH")
        try { return block(true) } finally { to = "7DF" }
    }
    override fun close() {}
}

fun allComputersChecks(check: (String, Boolean) -> Unit) {
    requestChecks(check)
    answerChecks(check)
    statusChecks(check)
    computerListChecks(check)
    tyreChecks(check)
    listKeepingChecks(check)
    demoChecks(check)
    runChecks(check)
}

private fun requestChecks(check: (String, Boolean) -> Unit) {
    check("UDS: the request is 19 02 with the failing / pending / confirmed mask", AllComputers.REQUEST == "19020F")
    check("UDS: only that request counts as read-only", AllComputers.isReadOnly("19020F") && AllComputers.isReadOnly(" 19020f "))
    check("UDS: clear, session, reset, write, routine and other masks are not read-only",
        listOf("14FFFFFF", "04", "1003", "1101", "2E0101", "3101FF00", "2701", "1902FF", "1902", "190A", "", "ATZ")
            .none(AllComputers::isReadOnly))
}

private fun answerChecks(check: (String, Boolean) -> Unit) {
    var a = AllComputers.answer(frames("7B8", "5902FF40351C09"), ABS)
    val c0035 = a.codes.singleOrNull()
    check("UDS answer: single frame with one code", a.report.outcome == Outcome.ANSWERED && c0035 != null &&
        c0035.code == "C0035" && c0035.kind == Dtc.Kind.STORED && c0035.failureType == 0x1C && c0035.status == 0x09)
    check("UDS answer: the code says where it came from", c0035 != null && c0035.module == "Brakes (ABS)" &&
        c0035.system == Dtc.System.BRAKES && c0035.source == Dtc.Source.UDS && c0035.address == "7B8")

    // all four letters, and the highest digits: P0171, C0040, B1001, U0100, B3FFF
    a = AllComputers.answer(frames("7B8", "5902FF" + "01710004" + "40402908" + "90010008" + "C1008708" + "BFFF0008"), ABS)
    check("UDS answer: multi-frame put together", a.report.outcome == Outcome.ANSWERED && a.codes.size == 5)
    check("UDS answer: P, C, B and U codes", a.codes.map { it.code } == listOf("P0171", "C0040", "B1001", "U0100", "B3FFF"))
    check("UDS answer: kinds per status", a.codes.map { it.kind } ==
        listOf(Dtc.Kind.PENDING, Dtc.Kind.STORED, Dtc.Kind.STORED, Dtc.Kind.STORED, Dtc.Kind.STORED))

    a = AllComputers.answer(frames("7B8", "5902FF"), ABS)
    check("UDS answer: no codes", a.report.outcome == Outcome.ANSWERED && a.codes.isEmpty())
    a = AllComputers.answer(frames("7B8", "5902FF" + "00000009" + "40350020" + "40360050"), ABS)
    check("UDS answer: code 0000 and records that aren't a current fault are left out",
        a.report.outcome == Outcome.ANSWERED && a.codes.isEmpty())
    a = AllComputers.answer(frames("7B8", "5902FF40351C09" + "40351C09"), ABS)
    check("UDS answer: the same record twice is one code", a.codes.size == 1)
    a = AllComputers.answer(frames("7B8", "5902FF40351C09" + "40352909"), ABS)
    check("UDS answer: the same code with two failure types is kept twice", a.codes.map { it.failureType } == listOf(0x1C, 0x29))

    val long = frames("7B8", "5902FF" + "40351C09".repeat(4)).split("\r")
    a = AllComputers.answer((long.take(1) + long.drop(2)).joinToString("\r"), ABS)
    check("UDS answer: a frame missing is unreadable, no codes", a.report.outcome == Outcome.UNREADABLE && a.codes.isEmpty())
    a = AllComputers.answer(long.dropLast(1).joinToString("\r"), ABS)
    check("UDS answer: cut short is unreadable, no codes", a.report.outcome == Outcome.UNREADABLE && a.codes.isEmpty())
    a = AllComputers.answer(frames("7B8", "5902FF40351C"), ABS)
    check("UDS answer: a record cut in the middle is unreadable", a.report.outcome == Outcome.UNREADABLE && a.codes.isEmpty())
    a = AllComputers.answer(frames("7B8", "5902"), ABS)
    check("UDS answer: no availability mask is unreadable", a.report.outcome == Outcome.UNREADABLE)

    a = AllComputers.answer(frames("7B8", "7F1911"), ABS)
    check("UDS refusal: with its reason", a.report.outcome == Outcome.REFUSED && a.report.nrc == 0x11 &&
        a.report.text(0) == "refused (service not supported)" && a.codes.isEmpty())
    a = AllComputers.answer(frames("7B8", "7F197F"), ABS)
    check("UDS refusal: needs another session", a.report.outcome == Outcome.REFUSED &&
        a.report.text(0) == "refused (service not supported in this session)")
    a = AllComputers.answer(frames("7B8", "7F1978"), ABS)
    check("UDS busy: only 'busy, the answer follows' is busy", a.report.outcome == Outcome.BUSY)
    a = AllComputers.answer(frames("7B8", "7F1978") + "\r" + frames("7B8", "5902FF40351C09"), ABS)
    check("UDS busy: then the answer is the answer", a.report.outcome == Outcome.ANSWERED && a.codes.size == 1)
    a = AllComputers.answer(frames("7B8", "7F1978") + "\r" + frames("7B8", "7F1922"), ABS)
    check("UDS busy: then a refusal is the refusal", a.report.outcome == Outcome.REFUSED && a.report.nrc == 0x22)
    a = AllComputers.answer(frames("7B8", "7F2211"), ABS)
    check("UDS refusal of another service isn't this one's", a.report.outcome == Outcome.NO_ANSWER)

    check("UDS no answer: NO DATA", AllComputers.answer("NO DATA", ABS).report.outcome == Outcome.NO_ANSWER)
    check("UDS no answer: empty, junk", AllComputers.answer("", ABS).report.outcome == Outcome.NO_ANSWER &&
        AllComputers.answer("?\rCAN ERROR", ABS).report.outcome == Outcome.NO_ANSWER)
    a = AllComputers.answer(frames("7E8", "5902FF40351C09"), ABS)
    check("UDS no answer: another computer's reply isn't taken", a.report.outcome == Outcome.NO_ANSWER && a.codes.isEmpty())
}

private fun statusChecks(check: (String, Boolean) -> Unit) {
    check("status: confirmed is stored", AllComputers.kindOf(0x08) == Dtc.Kind.STORED && AllComputers.kindOf(0x09) == Dtc.Kind.STORED)
    check("status: confirmed and pending is stored", AllComputers.kindOf(0x0C) == Dtc.Kind.STORED && AllComputers.kindOf(0xFF) == Dtc.Kind.STORED)
    check("status: pending is pending", AllComputers.kindOf(0x04) == Dtc.Kind.PENDING && AllComputers.kindOf(0x06) == Dtc.Kind.PENDING)
    check("status: failed now or this drive only is pending", AllComputers.kindOf(0x01) == Dtc.Kind.PENDING &&
        AllComputers.kindOf(0x02) == Dtc.Kind.PENDING && AllComputers.kindOf(0x03) == Dtc.Kind.PENDING)
    check("status: history, not-completed or light bits only are not a current fault",
        listOf(0x00, 0x10, 0x20, 0x40, 0x50, 0x80, 0xF0).all { AllComputers.kindOf(it) == null })
    check("status: never permanent", (0..0xFF).none { AllComputers.kindOf(it) == Dtc.Kind.PERMANENT })
    check("status: warning light from bit 7", Dtc("C0035", Dtc.Kind.STORED, "x", status = 0x89).warningLightOn == true &&
        Dtc("C0035", Dtc.Kind.STORED, "x", status = 0x09).warningLightOn == false)

    val old = Dtc("P0300", Dtc.Kind.STORED, "Engine (ECM)")
    check("Dtc: the three-field form still works, as an emissions code", old.source == Dtc.Source.OBD && old.address == null &&
        old.failureType == null && old.status == null && old.warningLightOn == null)
    check("Dtc: system from the module name", old.system == Dtc.System.ENGINE &&
        Dtc("P0700", Dtc.Kind.STORED, "Transmission (TCM)").system == Dtc.System.TRANSMISSION &&
        Dtc("C0035", Dtc.Kind.STORED, "Brakes (ABS)").system == Dtc.System.BRAKES &&
        Dtc("P0300", Dtc.Kind.STORED, "Unknown module").system == Dtc.System.OTHER &&
        Dtc("P0300", Dtc.Kind.STORED, "").system == Dtc.System.OTHER)
}

private fun computerListChecks(check: (String, Boolean) -> Unit) {
    val standard = AllComputers.computersFor(null)
    check("computers: unknown make asks the standard range 7E0–7E7", standard.map { it.request } ==
        listOf("7E0", "7E1", "7E2", "7E3", "7E4", "7E5", "7E6", "7E7") && standard.map { it.reply }.last() == "7EF")
    check("computers: engine and gearbox named like the emissions scan", standard[0].name == "Engine (ECM)" &&
        standard[0].system == Dtc.System.ENGINE && standard[1].name == "Transmission (TCM)" && standard[2].system == Dtc.System.OTHER)
    val toyota = AllComputers.computersFor(Make.TOYOTA)
    check("computers: a Toyota adds ABS 7B0, airbag 780, meter 7C0", toyota.size == 11 &&
        toyota.drop(8).map { it.request } == listOf("7B0", "780", "7C0"))
    val all = AllComputers.MAKER_COMPUTERS.values.flatten() + AllComputers.STANDARD
    check("computers: every one replies at its request + 8 (the ELM327's own flow control)",
        all.all { it.reply.toInt(16) == it.request.toInt(16) + 8 })
    check("computers: every address is a usable 11-bit id", all.all {
        runCatching { AdapterChip.canTarget(it.request, it.reply) }.isSuccess
    })
    check("computers: none asked twice", Make.entries.all { m -> AllComputers.computersFor(m).let { l -> l.size == l.distinctBy { it.request }.size } })
    check("computers: a make with no list asks the standard range only", AllComputers.computersFor(Make.HONDA) == standard)

    check("CAN target: 11-bit request and reply", AdapterChip.canTarget("7b0", "7B8") == AdapterChip.CanTarget("ATSH7B0", "ATCRA7B8", "ATSH7DF"))
    check("CAN target: anything else is refused", listOf("7B" to "7B8", "800" to "808", "7B0;" to "7B8", "ZZ0" to "7B8", "" to "",
        "7B0" to "18DAF128", "٧B0" to "7B8").all { (r, f) -> runCatching { AdapterChip.canTarget(r, f) }.isFailure })

    check("make: from the VIN first", AllComputers.makeOf("JTDBR32E720123456", "Kia") == Make.TOYOTA)
    check("make: from the saved car's make, word for word", AllComputers.makeOf(null, "Kia") == Make.HYUNDAI_KIA &&
        AllComputers.makeOf("—", "lexus rx 350") == Make.TOYOTA && AllComputers.makeOf(null, "Ford") == Make.FORD &&
        AllComputers.makeOf(null, "GMC Sierra") == Make.GM)
    check("make: none", AllComputers.makeOf(null, null) == null && AllComputers.makeOf(null, "") == null &&
        AllComputers.makeOf(null, "Volvo") == null && AllComputers.makeOf(null, "Fordson") == null)
    check("make: from a name the lists added", AllComputers.makeOf(null, "Mercedes-Benz") == Make.MERCEDES)
    check("a make with no computers listed counts as unknown for the summary", !AllComputers.knowsComputersOf(Make.MERCEDES) &&
        !AllComputers.knowsComputersOf(Make.HONDA) && !AllComputers.knowsComputersOf(null) && AllComputers.knowsComputersOf(Make.TOYOTA))

    check("older car: only the engine, said plainly", AllComputers.unavailableReason(isCan = false, is29bit = false) == AllComputers.ENGINE_ONLY &&
        AllComputers.ENGINE_ONLY.contains("only the engine"))
    check("29-bit CAN: not yet, said plainly", AllComputers.unavailableReason(isCan = true, is29bit = true) == AllComputers.NO_29BIT)
    check("11-bit CAN: can be read", AllComputers.unavailableReason(isCan = true, is29bit = false) == null)
}

private fun tyreChecks(check: (String, Boolean) -> Unit) {
    val tyre = Dtc.System::isTyreCode
    check("tyres: the sensor codes C0750, C0755, C0760, C0765, C0775", listOf("C0750", "C0755", "C0760", "C0765", "C0775").all(tyre))
    check("tyres: the numbers between and around them no source names aren't",
        listOf("C074F", "C0749", "C0751", "C0754", "C076A", "C0770", "C0774", "C0776", "C0780", "C0850", "C1750", "C0050").none(tyre))
    check("tyres: the single standard codes", listOf("C0077", "C0083", "U0127", "U0430").all(tyre))
    check("tyres: their neighbours aren't", listOf("C0076", "C0078", "C0082", "C0084", "U0126", "U0128", "U0429", "U0431").none(tyre))
    check("tyres: a maker's own tyre codes stay with their computer (C1xxx, C2xxx mean other things on other makes)",
        listOf("C1501", "C2121", "B1182").none(tyre))
    check("tyres: other letters with the same digits aren't", listOf("P0750", "B0750", "U0750", "P0077", "B0127").none(tyre))
    check("tyres: case and spaces aside", tyre(" c0750 ") && tyre("u0127"))
    check("tyres: anything that isn't a code isn't", listOf("", "C", "C075", "C07500", "C+750", "C-750", "C0 75", "C٠٧٥٠", "—").none(tyre))

    check("tyres: a tyre code from the ABS goes under tyres", Dtc.System.forCode("C0750", Dtc.System.BRAKES) == Dtc.System.TYRES)
    check("tyres: other codes keep their computer's system", Dtc.System.forCode("C0035", Dtc.System.BRAKES) == Dtc.System.BRAKES &&
        Dtc.System.forCode("B1001", Dtc.System.BODY) == Dtc.System.BODY)
    val fromBody = AllComputers.answer(frames("72E", "5902FF" + "47500009" + "90010008"),
        AllComputers.Computer("Body (BCM)", Dtc.System.BODY, "726", "72E"))
    check("tyres: a body computer's answer puts its tyre code under tyres and the rest under body",
        fromBody.codes.map { it.code to it.system } == listOf("C0750" to Dtc.System.TYRES, "B1001" to Dtc.System.BODY) &&
            fromBody.codes.all { it.module == "Body (BCM)" && it.address == "72E" })
    check("tyres: an emissions code from the three-field form isn't moved", Dtc("U0127", Dtc.Kind.STORED, "Engine (ECM)").system == Dtc.System.ENGINE)
    val fromGearbox = AllComputers.answer(frames("7E9", "5902FF" + "C1270009"), AllComputers.STANDARD[1])
    check("tyres: a tyre code from the engine range stays with that computer (gearbox)",
        fromGearbox.codes.single().let { it.code == "U0127" && it.system == Dtc.System.TRANSMISSION })
    check("tyres: labelled for a list", Dtc.System.TYRES.label == "Tyres (TPMS)")

    check("tyres: no make asks a tyre computer of its own yet (Hyundai/Kia 7D6 unconfirmed)", Make.entries.none { m ->
        AllComputers.computersFor(m).any { it.system == Dtc.System.TYRES || it.request == "7D6" }
    })
    check("tyres: Ford's and Hyundai/Kia's tyre data is in the body computer, which is already asked",
        AllComputers.computersFor(Make.FORD).any { it.request == "726" && it.reply == "72E" } &&
            AllComputers.computersFor(Make.HYUNDAI_KIA).any { it.request == "7A0" && it.reply == "7A8" })
    check("tyres: Toyota's tyre computer (750, extended addressing) isn't asked",
        AllComputers.computersFor(Make.TOYOTA).none { it.request == "750" })
}

private fun listKeepingChecks(check: (String, Boolean) -> Unit) {
    val engine = AllComputers.STANDARD[0]
    val hybrid = AllComputers.STANDARD[2]
    val engineUds = Dtc("P0420", Dtc.Kind.STORED, "Engine (ECM)", Dtc.System.ENGINE, Dtc.Source.UDS, "7E8", 0, 0x09)
    val hybridUds = Dtc("P0A80", Dtc.Kind.STORED, hybrid.name, Dtc.System.OTHER, Dtc.Source.UDS, "7EA", 0, 0x09)
    val abs = Dtc("C0035", Dtc.Kind.STORED, "Brakes (ABS)", Dtc.System.BRAKES, Dtc.Source.UDS, "7B8", 0x1C, 0x09)
    val read = AllComputers.Scan(
        listOf(AllComputers.Report(engine, Outcome.ANSWERED), AllComputers.Report(hybrid, Outcome.ANSWERED),
            AllComputers.Report(ABS, Outcome.ANSWERED), AllComputers.Report(AllComputers.STANDARD[1], Outcome.REFUSED, 0x11)),
        listOf(engineUds, hybridUds, abs), knowsMake = true)
    val after = read.afterEmissionsScan()
    check("after an emissions scan or clear: the engine range's reports and codes are dropped (newer word from that scan)",
        after.reports.map { it.computer.request } == listOf("7B0") && after.codes == listOf(abs))
    check("after an emissions scan or clear: the other computers' stay as read", after.knowsMake && after.restored &&
        after.reports.single().outcome == Outcome.ANSWERED)
    check("after an emissions scan twice: nothing more changes", after.afterEmissionsScan() == after)
    val onlyEngine = AllComputers.Scan(listOf(AllComputers.Report(engine, Outcome.ANSWERED)), listOf(engineUds), knowsMake = false)
    check("after an emissions scan: a read of the engine range only is left empty",
        onlyEngine.afterEmissionsScan().let { it.reports.isEmpty() && it.codes.isEmpty() })
    check("after an emissions scan: the summary keeps the read's counts and says the engine range was replaced",
        after.summary == read.summary + AllComputers.REPLACED &&
            read.summary.startsWith("Asked 4 computers: 3 answered, 3 with codes (3 codes). 1 refused."))
    check("after an emissions scan with no engine-range results: nothing changes, summary included",
        after.afterEmissionsScan().summary == after.summary)
}

private fun demoChecks(check: (String, Boolean) -> Unit) {
    var now = 1_000_000L
    val sent = mutableListOf<String>()
    val demo = DemoLink(clock = { now }, pause = {}, log = { if (it.startsWith("> ")) sent += it.removePrefix("> ") })
    var pauses = 0
    val scan = AllComputers.run(demo, AllComputers.computersFor(AllComputers.DEMO_MAKE), knowsMake = true, log = {}, pause = { pauses++ })
    fun report(request: String) = scan.reports.first { it.computer.request == request }
    val absCodes = scan.codes.filter { it.address == "7B8" }
    check("demo: every computer asked", scan.reports.size == 11 && !scan.stoppedEarly && scan.restored)
    check("demo ABS: answers with C codes and a U code", report("7B0").outcome == Outcome.ANSWERED &&
        absCodes.map { it.code to it.kind } == listOf("C0035" to Dtc.Kind.STORED, "C0040" to Dtc.Kind.PENDING,
            "U0100" to Dtc.Kind.STORED, "C0077" to Dtc.Kind.PENDING))
    check("demo ABS: brakes, with the warning light on C0035", absCodes.take(3).all { it.system == Dtc.System.BRAKES } &&
        absCodes.first().warningLightOn == true && absCodes.first().failureType == 0x1C)
    check("demo ABS: low tyre pressure C0077 under tyres, from the ABS", absCodes.last().let {
        it.system == Dtc.System.TYRES && it.module == "Brakes (ABS)" && it.warningLightOn == false
    } && scan.codes.single { it.system == Dtc.System.TYRES }.code == "C0077")
    check("demo gearbox: refuses (service not supported)", report("7E1").outcome == Outcome.REFUSED && report("7E1").nrc == 0x11)
    check("demo airbag: busy at first, then no codes", report("780").outcome == Outcome.ANSWERED &&
        scan.codes.none { it.address == "788" } && pauses == 1)
    check("demo instruments and empty engine-range addresses: no answer",
        listOf("7C0", "7E2", "7E3", "7E4", "7E5", "7E6", "7E7").all { report(it).outcome == Outcome.NO_ANSWER })
    check("demo engine: its emissions codes again, with status", scan.codes.filter { it.address == "7E8" }.map { it.code to it.kind } ==
        listOf("P0301" to Dtc.Kind.STORED, "P0420" to Dtc.Kind.STORED, "P0171" to Dtc.Kind.PENDING))
    check("demo: only the read-only request reached a computer", sent.filter { !it.startsWith("AT") }.all(AllComputers::isReadOnly) &&
        sent.count(AllComputers::isReadOnly) == 12)
    check("demo: headers off and requests back to every computer at the end",
        sent.last { it.startsWith("ATH") } == "ATH0" && sent.last { it.startsWith("ATSH") } == "ATSH7DF")
    check("demo: the summary counts them", scan.summary.startsWith("Asked 11 computers: 3 answered, 2 with codes (7 codes).") &&
        scan.summary.contains("1 refused."))

    now += 95_000 // past the new pending code
    demo.send("04") // clear: the engine's codes go, the ABS's stay
    val after = AllComputers.run(demo, AllComputers.computersFor(AllComputers.DEMO_MAKE), knowsMake = true, log = {}, pause = {})
    check("demo after a clear: the engine has only the new pending code, the ABS keeps its codes",
        after.codes.filter { it.address == "7E8" }.map { it.code } == listOf("P0302") && after.codes.count { it.address == "7B8" } == 4)

    val older = DemoLink(bus = DemoLink.Bus.ISO_9141, clock = { now }, pause = {}, log = {})
    check("older demo car: engine only", AllComputers.unavailableReason(older.isCan, older.is29bit) == AllComputers.ENGINE_ONLY)
    val olderSent = mutableListOf<String>()
    val olderLogged = DemoLink(bus = DemoLink.Bus.KWP_FAST, clock = { now }, pause = {}, log = { if (it.startsWith("> ")) olderSent += it })
    val olderScan = AllComputers.run(olderLogged, AllComputers.computersFor(Make.TOYOTA), knowsMake = true, log = {}, pause = {})
    check("older demo car: nothing sent, every computer not asked", olderScan.reports.all { it.outcome == Outcome.NOT_ASKED } &&
        olderSent.isEmpty() && olderScan.codes.isEmpty())
    check("older demo car: answers no UDS request", older.send(AllComputers.REQUEST).contains("NO DATA"))
}

private fun runChecks(check: (String, Boolean) -> Unit) {
    // the adapter won't switch to a computer: nothing sent to it
    var link = FakeLink(addressed = false) { _, _ -> error("nothing should be asked") }
    var scan = AllComputers.run(link, listOf(ENGINE, ABS), knowsMake = false, log = {}, pause = {})
    check("run: a computer the adapter won't switch to isn't asked", scan.reports.all { it.outcome == Outcome.NOT_ASKED } &&
        link.sent.none(AllComputers::isReadOnly))
    check("run: an unknown make says only the standard addresses were asked", scan.summary.contains("Only the standard addresses"))

    // headers refused: nothing asked, and still put back off
    link = FakeLink(at = { if (it == "ATH1") "?" else "OK" }) { _, _ -> error("nothing should be asked") }
    scan = AllComputers.run(link, listOf(ENGINE, ABS), knowsMake = true, log = {}, pause = {})
    check("run: no headers, nothing asked", scan.reports.all { it.outcome == Outcome.NOT_ASKED } && link.sent.none(AllComputers::isReadOnly) &&
        link.sent.count { it == "ATH1" } == 2 && link.sent.last() == "ATH0")

    // headers off not confirmed: the caller resets the connection
    link = FakeLink(at = { if (it == "ATH0") "?" else "OK" }) { _, _ -> "NO DATA" }
    scan = AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = {})
    check("run: headers not confirmed off is reported", !scan.restored)

    // the end puts every reply address, broadcast requests and headers off back, each confirmed
    link = FakeLink { _, _ -> "NO DATA" }
    scan = AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = {})
    check("run: ends back to every computer, broadcast, headers off", scan.restored &&
        link.sent.takeLast(3) == listOf("ATAR", "ATSH7DF", "ATH0"))

    // the switch back to broadcast isn't confirmed: requests may still go to the last computer
    link = FakeLink(at = { if (it == "ATSH7DF") "?" else "OK" }) { _, _ -> "NO DATA" }
    scan = AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = {})
    check("run: broadcast not confirmed is reported (the caller resets), headers still put off",
        !scan.restored && link.sent.count { it == "ATSH7DF" } == 2 && link.sent.last() == "ATH0")

    // the filter isn't cleared
    link = FakeLink(at = { if (it == "ATAR" || it == "ATCRA") "?" else "OK" }) { _, _ -> "NO DATA" }
    scan = AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = {})
    check("run: reply filter not cleared is reported", !scan.restored && "ATSH7DF" in link.sent && link.sent.last() == "ATH0")

    // ATAR refused, the older way works
    link = FakeLink(at = { if (it == "ATAR") "?" else "OK" }) { _, _ -> "NO DATA" }
    scan = AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = {})
    check("run: ATCRA clears the filter when ATAR is refused", scan.restored && "ATCRA" in link.sent)

    // a bug while reading: put back first, and the caller is told whether that worked
    link = FakeLink { _, _ -> throw IllegalStateException("bug") }
    var failed = try { AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = {}); null } catch (e: AllComputers.Failed) { e }
    check("run: another error comes through, put back confirmed", failed?.cause?.message == "bug" && failed.restored &&
        link.sent.takeLast(3) == listOf("ATAR", "ATSH7DF", "ATH0"))
    link = FakeLink(at = { if (it == "ATSH7DF") "?" else "OK" }) { _, _ -> throw IllegalStateException("bug") }
    failed = try { AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = {}); null } catch (e: AllComputers.Failed) { e }
    check("run: another error with the put-back unconfirmed says so", failed != null && !failed.restored)

    // interrupted (the app is closing): nothing more sent, and the caller is told it wasn't put back
    link = FakeLink { _, _ -> throw InterruptedException() }
    failed = try { AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = {}); null } catch (e: AllComputers.Failed) { e }
    val stillInterrupted = Thread.interrupted() // clears the flag for the checks that follow
    check("run: an interrupt comes through as not put back, flag kept, nothing more sent",
        failed?.cause is InterruptedException && !failed.restored && stillInterrupted && link.sent.last() == AllComputers.REQUEST)

    // not 11-bit CAN: nothing at all is sent (ATH1 or ATSH7DF would change an older car's or 29-bit header)
    for ((name, l) in listOf("29-bit CAN" to FakeLink(protocol = "7") { _, _ -> error("nothing should be asked") },
        "older car" to FakeLink(isCan = false, protocol = "3") { _, _ -> error("nothing should be asked") })) {
        scan = AllComputers.run(l, listOf(ENGINE, ABS), knowsMake = true, log = {}, pause = {})
        check("run on $name: nothing sent, every computer not asked", l.sent.isEmpty() &&
            scan.reports.all { it.outcome == Outcome.NOT_ASKED } && scan.codes.isEmpty())
    }

    // told to stop while a computer is busy: not asked again
    var busyPauses = 0
    val busyLink = FakeLink { _, _ -> frames("7B8", "7F1978") }
    scan = AllComputers.run(busyLink, listOf(ABS), knowsMake = true, log = {},
        stop = { busyLink.sent.count(AllComputers::isReadOnly) >= 1 }, pause = { busyPauses++ })
    check("run: a stop while busy isn't asked again", scan.reports.single().outcome == Outcome.BUSY &&
        busyLink.sent.count(AllComputers::isReadOnly) == 1 && busyPauses == 0)

    // busy for good: asked again, then reported busy
    var pauses = 0
    link = FakeLink { to, _ -> if (to == "7B0") frames("7B8", "7F1978") else "NO DATA" }
    scan = AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = { pauses++ })
    check("run: always busy is asked ${1 + AllComputers.BUSY_RETRIES} times, then busy",
        scan.reports.single().outcome == Outcome.BUSY && link.sent.count(AllComputers::isReadOnly) == 1 + AllComputers.BUSY_RETRIES &&
            pauses == AllComputers.BUSY_RETRIES)

    // stopped part-way (the user left, a laptop took the adapter)
    var asked = 0
    link = FakeLink { _, _ -> asked++; "NO DATA" }
    scan = AllComputers.run(link, AllComputers.STANDARD, knowsMake = false, log = {}, stop = { asked >= 2 }, pause = {})
    check("run: stops before the next computer when told", scan.stoppedEarly && scan.reports.size == 2 && link.sent.last() == "ATH0" &&
        scan.summary.contains("Stopped before the last one"))

    // the link breaks: the error comes through, headers off is still tried
    link = FakeLink { _, _ -> throw IOException("Connection closed") }
    val error = try { AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = {}); null } catch (e: IOException) { e.message }
    check("run: a broken link's error comes through, headers off tried", error == "Connection closed" && link.sent.last() == "ATH0")

    // the link breaks while putting headers back: the read's own error still comes through
    link = FakeLink(at = { if (it == "ATH0") throw IOException("gone") else "OK" }) { _, _ -> throw IOException("Connection closed") }
    val first = try { AllComputers.run(link, listOf(ABS), knowsMake = true, log = {}, pause = {}); null } catch (e: IOException) { e.message }
    check("run: a failure putting headers back doesn't hide the read's error", first == "Connection closed")

    // one computer's answer, another's silence, a refusal
    link = FakeLink { to, _ ->
        when (to) {
            "7E0" -> frames("7E8", "5902FF01710004")
            "7B0" -> frames("7B8", "7F1922")
            else -> "NO DATA"
        }
    }
    scan = AllComputers.run(link, listOf(ENGINE, AllComputers.STANDARD[1], ABS), knowsMake = true, log = {}, pause = {})
    check("run: answers, silence and refusals per computer", scan.reports.map { it.outcome } ==
        listOf(Outcome.ANSWERED, Outcome.NO_ANSWER, Outcome.REFUSED) && scan.codes.single().code == "P0171")
    check("run: lines say how each answered", scan.lines() == listOf("Engine (ECM) (7E0 → 7E8): 1 code(s)",
        "Transmission (TCM) (7E1 → 7E9): no answer", "Brakes (ABS) (7B0 → 7B8): refused (conditions not correct)"))
}
