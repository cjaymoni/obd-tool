// Checks for telling adapter chips apart (OBDLink/STN, genuine ELM327, clones) and for the fallbacks
// when a clone refuses a command or its replies get out of step: the pure rules in AdapterChip, then whole
// connections to FakeAdapter playing each kind of chip. Run with tools/adapter_check/run.sh.

import com.obdreader.app.AdapterChip
import com.obdreader.app.AdapterChip.Answer
import com.obdreader.app.AdapterChip.Findings
import com.obdreader.app.AdapterChip.Version
import com.obdreader.app.AdapterInfo
import com.obdreader.app.AdapterKind
import com.obdreader.app.ConnectFailure
import com.obdreader.app.Elm327Link
import com.obdreader.app.FormatGuard
import com.obdreader.app.ObdLink
import com.obdreader.app.WifiAddress
import com.obdreader.app.WifiElm327Connection
import java.io.IOException

private const val STN_RESET = "ELM327 v1.4b"
private const val STN_FIRMWARE = "STN2120 v5.6.19"
private const val STN_DEVICE = "OBDLink MX+ r1.2"
/** Short waits so the checks with silent commands run quickly: the fake answers in well under this. */
private val CHECK_TIMING = Elm327Link.Timing(settingMs = 250, settlePauseMs = 20, resetMs = 300, protocolMs = 400,
    restoreStepsWithinMs = 1_000)
/** The bridge waits 15 s for restoreFormat; scaled down the way the check's AT timeout is (250 ms for 1 s). */
private const val BRIDGE_BUDGET_SCALED_MS = 15_000L * 250 / 1_000
/** A request the fake leaves unanswered gets this long. */
private const val SHORT_REQUEST_MS = 200L
/**
 * A v1.5 clone refusing two settings connects within this (with the check's short waits): a refusal is a clean
 * "?", so it costs a resend, not a wait for late replies. Each such wait would add up to the AT timeout (250 ms).
 */
private const val REFUSING_CLONE_CONNECT_MS = 400L
/** An engine-only read whose filter is refused: the same, one refusal. */
private const val REFUSED_FILTER_READ_MS = 150L
/** How long the last [withChip] took to connect. */
private var lastConnectMs = 0L
/** Requests to every computer: 11-bit and 29-bit CAN. */
private val BROADCAST_HEADERS = setOf("7DF", "DB33F1")

fun chipRuleChecks(check: (String, Boolean) -> Unit) {
    check("answer: exactly ? is refused", AdapterChip.answer("?", "ATS0") == Answer.REFUSED &&
        AdapterChip.answer("\r?\r", "ATS0") == Answer.REFUSED)
    check("answer: exactly OK is accepted, echo skipped", AdapterChip.answer("OK", "ATS0") == Answer.ACCEPTED &&
        AdapterChip.answer("ATE0\rOK", "ATE0") == Answer.ACCEPTED)
    check("answer: nothing or a timeout proves nothing", AdapterChip.answer("", "ATS0") == Answer.NO_ANSWER &&
        AdapterChip.answer("  \r ", "ATS0") == Answer.NO_ANSWER && AdapterChip.answer("\nNO DATA", "ATS0") == Answer.NO_ANSWER)
    check("answer: STOPPED and the adapter's error words prove nothing", listOf("STOPPED", "ERROR", "BUFFER FULL", "CAN ERROR",
        "BUS BUSY", "DATA ERROR", "FB ERROR", "LV RESET", "STOPPED\r?", "?\rSTOPPED", "UNABLE TO CONNECT")
        .all { AdapterChip.answer(it, "ATAR") == Answer.NO_ANSWER })
    check("answer: a mix (a leftover with a reply) or other text proves nothing", AdapterChip.answer("?\rOK", "ATAR") == Answer.NO_ANSWER &&
        AdapterChip.answer("OK\rOK", "ATAR") == Answer.NO_ANSWER && AdapterChip.answer("ELM327 v1.5", "ATAR") == Answer.NO_ANSWER)
    check("ATAMC: a hex count is a yes, ? a no, anything else unclear", AdapterChip.activityAnswer("00") == Answer.ACCEPTED &&
        AdapterChip.activityAnswer("ATAMC\r1F") == Answer.ACCEPTED && AdapterChip.activityAnswer("?") == Answer.REFUSED &&
        AdapterChip.activityAnswer("OK") == Answer.NO_ANSWER && AdapterChip.activityAnswer("STOPPED") == Answer.NO_ANSWER &&
        AdapterChip.activityAnswer("123") == Answer.NO_ANSWER)

    check("name: from ATI, echo skipped", AdapterChip.adapterName("ELM327 v1.5") == "ELM327 v1.5" &&
        AdapterChip.adapterName("ATI\rELM327 v2.1") == "ELM327 v2.1" && AdapterChip.adapterName("OBDII v1.5") == "OBDII v1.5")
    check("name: none from a refusal, OK, an error or a timeout",
        listOf("", "?", "OK", "STOPPED", "\nNO DATA", "ab").all { AdapterChip.adapterName(it) == null })
    check("in step: the adapter's name comes back", AdapterChip.isSettled("ELM327 v1.5", "ELM327 v1.5") &&
        !AdapterChip.isSettled("?", "ELM327 v1.5") && !AdapterChip.isSettled("STOPPED", "ELM327 v1.5") &&
        !AdapterChip.isSettled("ELM327 v1.5\nNO DATA", "ELM327 v1.5") && !AdapterChip.isSettled("OK", "ELM327 v1.5"))
    check("in step, no known name: only clean replies are compared", AdapterChip.cleanIdentify("OK") == listOf("OK") &&
        AdapterChip.cleanIdentify("ATI\rELM327 v1.5") == listOf("ELM327 v1.5") && AdapterChip.cleanIdentify("?") == null &&
        AdapterChip.cleanIdentify("") == null && AdapterChip.cleanIdentify("?\rOK") == null && AdapterChip.cleanIdentify("STOPPED") == null)
    check("reset banner: the name in it", AdapterChip.resetName("ATZ\r\r\rELM327 v1.5") == "ELM327 v1.5" &&
        AdapterChip.resetName("\r\rELM327 v2.1") == "ELM327 v2.1")
    check("reset banner: none when it didn't come", AdapterChip.resetName("ATZ") == null && AdapterChip.resetName("ATZ\nNO DATA") == null &&
        AdapterChip.resetName("OK") == null && AdapterChip.resetName("") == null)
    check("ATDPN: the protocol number", AdapterChip.protocolNumber("A6") == "6" && AdapterChip.protocolNumber("7") == "7" &&
        AdapterChip.protocolNumber("ATDPN\rA8") == "8" && AdapterChip.protocolNumber("AA") == "A" && AdapterChip.protocolNumber("C") == "C")
    check("ATDPN: no number from a timeout, ? or a muddle", listOf("", "?", "\nNO DATA", "OK", "STOPPED", "A6\rOK", "AD", "A12", "41 00")
        .all { AdapterChip.protocolNumber(it) == null })

    check("computers answering 0100", AdapterChip.answeringComputers("4100BE3EB813") == 1 &&
        AdapterChip.answeringComputers("41 00 BE 3E B8 13\r41 00 98 18 00 01") == 2 &&
        AdapterChip.answeringComputers("SEARCHING...\r4100BE3EB813") == 1 && AdapterChip.answeringComputers("NO DATA") == 0 &&
        AdapterChip.answeringComputers("410C1AF8") == 0)

    check("version: from a reset reply", AdapterChip.claimedVersion("\r\rELM327 v1.5") == Version(1, 5) &&
        AdapterChip.claimedVersion("ATZ\r\rELM327 v2.1") == Version(2, 1))
    check("version: with a letter, any case, no space", AdapterChip.claimedVersion("elm327 V1.4B") == Version(1, 4, 'b') &&
        AdapterChip.claimedVersion("ELM327v1.3a") == Version(1, 3, 'a'))
    check("version: none", AdapterChip.claimedVersion("OK") == null && AdapterChip.claimedVersion("") == null &&
        AdapterChip.claimedVersion("ELM327") == null && AdapterChip.claimedVersion("OBDII v1.5") == null)
    check("version order", Version(1, 4) < Version(1, 4, 'b') && Version(1, 4, 'b') < Version(1, 5) &&
        Version(1, 5) < Version(2, 0) && Version(2, 0) < Version(2, 1) && Version(1, 10) > Version(1, 9))

    check("STI: STN chips", AdapterChip.stnFirmware("STN1110 v4.2.0") == "STN1110 v4.2.0" &&
        AdapterChip.stnFirmware("\rSTN2120 r5.6.19\r") == "STN2120 r5.6.19" && AdapterChip.stnFirmware("stn1170 v3.3.1") == "stn1170 v3.3.1")
    check("STI: anything else isn't one", listOf(null, "", "?", "OK", "STN", "STNX", "ELM327 v1.5", "NO DATA", "STN12")
        .all { AdapterChip.stnFirmware(it) == null })
    check("STI: a plain answer, or one that may be out of step", AdapterChip.isClearFirmwareReply("?") &&
        AdapterChip.isClearFirmwareReply("OK") && AdapterChip.isClearFirmwareReply(STN_FIRMWARE) &&
        !AdapterChip.isClearFirmwareReply("SEARCHING...\rUNABLE TO CONNECT") && !AdapterChip.isClearFirmwareReply("\nNO DATA"))
    check("STDI: a device name", AdapterChip.stnDevice(STN_DEVICE) == STN_DEVICE && AdapterChip.stnDevice("\rOBDLink r1.7\r") == "OBDLink r1.7")
    check("STDI: none", listOf(null, "", "?", "OK", "\nNO DATA", "STOPPED").all { AdapterChip.stnDevice(it) == null })

    check("activity monitor asked only of a claimed v2.x that isn't STN",
        AdapterChip.shouldCheckActivityMonitor("ELM327 v2.1", "?") && AdapterChip.shouldCheckActivityMonitor("ELM327 v2.0", null) &&
            !AdapterChip.shouldCheckActivityMonitor("ELM327 v1.5", "?") && !AdapterChip.shouldCheckActivityMonitor("OK", "OK") &&
            !AdapterChip.shouldCheckActivityMonitor("ELM327 v2.1", STN_FIRMWARE))
    check("fast timing only on STN chips", AdapterChip.timingFor(STN_FIRMWARE) == AdapterChip.TIMING_FAST &&
        AdapterChip.timingFor("?") == AdapterChip.TIMING_NORMAL && AdapterChip.timingFor("OK") == AdapterChip.TIMING_NORMAL &&
        AdapterChip.timingFor(null) == AdapterChip.TIMING_NORMAL)

    val stn = AdapterChip.identify(Findings(STN_RESET, STN_FIRMWARE, STN_DEVICE, fastTiming = true))
    check("identify: STN chip with its device name", stn.kind == AdapterKind.STN && stn.name == "OBDLink MX+" &&
        stn.chip == STN_FIRMWARE && stn.device == STN_DEVICE && stn.claimedVersion == "1.4b" && stn.cloneSigns.isEmpty())
    check("identify: STN chip without a device name is named by its chip",
        AdapterChip.identify(Findings(STN_RESET, "STN1110 v4.2.0", "?")).name == "STN1110")
    val genuine = AdapterChip.identify(Findings("ELM327 v1.4b", "?"))
    check("identify: an ELM327 with no clone signs", genuine.kind == AdapterKind.ELM327 && genuine.name == "ELM327 v1.4b" &&
        genuine.cloneSigns.isEmpty() && genuine.chip == null)
    val v15 = AdapterChip.identify(Findings("ELM327 v1.5", "?"))
    check("identify: v1.5 was never made, so it's a clone", v15.kind == AdapterKind.CLONE && v15.name == "ELM327 v1.5 (clone)" &&
        v15.cloneSigns.size == 1)
    check("identify: v1.4a too", AdapterChip.identify(Findings("ELM327 v1.4a", "?")).kind == AdapterKind.CLONE)
    val v21 = AdapterChip.identify(Findings("ELM327 v2.1", "?", refusedAtStart = listOf("ATS0", "ATAMC")))
    check("identify: a v2.1 that lacks v1.3 and v2.0 commands is a clone", v21.kind == AdapterKind.CLONE &&
        v21.cloneSigns.size == 2 && v21.cloneSigns.any { "ATS0" in it } && v21.cloneSigns.any { "ATAMC" in it })
    check("identify: a claimed v1.1 may honestly lack adaptive timing",
        AdapterChip.identify(Findings("ELM327 v1.1", "?", refusedAtStart = listOf("ATAT1"))).kind == AdapterKind.ELM327)
    check("identify: a refusal while connecting counts, one found later is only worked around",
        AdapterChip.identify(Findings("ELM327 v1.4", "?", refusedAtStart = listOf("ATS0"))).kind == AdapterKind.CLONE &&
            AdapterChip.identify(Findings("ELM327 v1.4", "?", refusedLater = listOf("ATS0"))).let {
                it.kind == AdapterKind.ELM327 && it.refused == listOf("ATS0")
            })
    check("identify: a command newer than the claimed version may honestly be missing",
        AdapterChip.identify(Findings("ELM327 v1.2", "?", refusedAtStart = listOf("ATS0"))).kind == AdapterKind.ELM327 &&
            AdapterChip.identify(Findings("ELM327 v1.2", "?", refusedAtStart = listOf("ATAT1"))).kind == AdapterKind.CLONE)
    check("identify: commands with no known version aren't judged",
        AdapterChip.identify(Findings("ELM327 v1.4b", "?", refusedAtStart = listOf("ATPPS"))).kind == AdapterKind.ELM327)
    val okAll = AdapterChip.identify(Findings("OK", "OK"))
    check("identify: OK to STI means it says OK to anything", okAll.kind == AdapterKind.CLONE && okAll.name == "ELM327 clone" &&
        okAll.claimedVersion == null && okAll.cloneSigns.single().contains("STI"))
    check("identify: no version and nothing odd", AdapterChip.identify(Findings("", "?")).name == "ELM327-compatible adapter")

    check("summary: STN", stn.summary.startsWith("Adapter: OBDLink MX+ ($STN_FIRMWARE)") && "1.4b" in stn.summary &&
        "ATAT2" in stn.summary)
    check("summary: a clone with its signs and refusals", v21.summary.startsWith("Adapter: ELM327 v2.1 (clone)") &&
        v21.cloneSigns.all { it in v21.summary } && "ATS0, ATAMC" in v21.summary)

    val can11 = AdapterChip.engineTarget(is29bit = false)
    val can29 = AdapterChip.engineTarget(is29bit = true)
    check("engine target: 11-bit", can11.header == "ATSH7E0" && can11.filter == "ATCRA7E8" && can11.broadcast == "ATSH7DF")
    check("engine target: 29-bit", can29.header == "ATSHDA10F1" && can29.filter == "ATCRA18DAF110" && can29.broadcast == "ATSHDB33F1")
    check("other computer: 11-bit, any case", AdapterChip.canTarget("7d1", "7D9") == AdapterChip.CanTarget("ATSH7D1", "ATCRA7D9", "ATSH7DF"))
    check("other computer: only 11-bit ids, nothing else in the command", listOf("7B" to "7B8", "800" to "808", "7B0\r" to "7B8",
        "7B0" to "7B8;ATZ", "G00" to "7B8").all { (r, f) -> runCatching { AdapterChip.canTarget(r, f) }.isFailure })
}

/** A link with the check's short waits. */
private fun checkLink(log: (String) -> Unit) = WifiElm327Connection(log).also { it.timing = CHECK_TIMING }

/** Connects to a fake adapter playing [chip]; the link, its log and the fake go to [body]. */
private fun withChip(chip: FakeChip, body: (WifiElm327Connection, List<String>, FakeAdapter) -> Unit) {
    val logLines = mutableListOf<String>()
    FakeAdapter(chip = chip).use { fake ->
        val link = checkLink { synchronized(logLines) { logLines += it } }
        try {
            val started = System.nanoTime()
            link.connect(WifiAddress("127.0.0.1", fake.port))
            lastConnectMs = (System.nanoTime() - started) / 1_000_000
            body(link, synchronized(logLines) { logLines }, fake)
        } finally {
            link.close()
        }
    }
}

private fun AdapterInfo?.kindIs(kind: AdapterKind) = this?.kind == kind

/** Runs an engine-only request and returns what the fake had set while it ran: (header, filter). */
private fun WifiElm327Connection.engineRead(fake: FakeAdapter): Pair<String, String?> =
    engineOnly { send("0902"); fake.header to fake.filter }

/** No engine-only setting left on: requests go to every computer and replies from all are taken. */
private fun FakeAdapter.backToAll() = header in BROADCAST_HEADERS && filter == null

/** Commands the fake received after the first [from]. */
private fun FakeAdapter.sentSince(from: Int) = sent().drop(from)

/** A log line about [cmd] that says what the words in [meaning] say (any case, any order). */
private fun List<String>.mentions(cmd: String, vararg meaning: String) =
    any { line -> cmd in line && meaning.all { line.contains(it, ignoreCase = true) } }

/** Only what [FormatGuard] looks at: whether the bridge's restore was left unfinished. */
private class RestoreStateLink(override val formatRestorePending: Boolean) : ObdLink {
    override val isConnected = true
    override val isCan = true
    override val protocol = "6"
    override val elmVersion = STN_RESET
    override fun send(cmd: String, timeoutMs: Long): String = throw IOException("FormatGuard must not send")
    override fun close() = Unit
}

fun formatGuardChecks(check: (String, Boolean) -> Unit) {
    val told = mutableListOf<String>()
    check("guard: an adapter put back goes ahead, nothing said",
        FormatGuard.ready(RestoreStateLink(false)) { told += it } && told.isEmpty())
    check("guard: half put back, a user action is skipped and told why",
        !FormatGuard.ready(RestoreStateLink(true)) { told += it } && told == listOf(FormatGuard.NOT_READY_MESSAGE))
    check("guard: half put back, automatic work is skipped quietly", !FormatGuard.ready(RestoreStateLink(true), null))
    check("guard: a restore left unfinished ends the connection, with the reason",
        FormatGuard.restoreFailure(RestoreStateLink(true))?.message == FormatGuard.RESTORE_FAILED &&
            FormatGuard.restoreFailure(RestoreStateLink(false)) == null)
}

fun chipConnectionChecks(check: (String, Boolean) -> Unit) {
    detectionChecks(check)
    cloneChecks(check)
    outOfStepChecks(check)
    switchBackChecks(check)
    oneComputerChecks(check)
}

/** Requests to one computer other than the engine ([Elm327Link.toComputer]), as reading every computer's codes does. */
private fun oneComputerChecks(check: (String, Boolean) -> Unit) {
    val abs = AdapterChip.canTarget("7B0", "7B8")
    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, _, fake ->
        val during = link.toComputer(abs) { addressed -> Triple(addressed, fake.header, fake.filter) }
        check("one computer: requests to it and only its replies while the block runs", during == Triple(true, "7B0", "7B8"))
        check("one computer: back to every computer afterwards", fake.backToAll())
        val error = try { link.toComputer<Unit>(abs) { throw IOException("boom") }; null } catch (e: IOException) { e.message }
        check("one computer: a failing read still switches back, and its error comes through", error == "boom" && fake.backToAll())
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", refuses = setOf("ATSH7B0"))) { link, log, fake ->
        val addressed = link.toComputer(abs) { it }
        check("one computer: a refused header says it isn't addressed, and no filter is set",
            !addressed && "ATCRA7B8" !in fake.sent() && fake.backToAll())
        check("one computer: logged as not asked", log.mentions("ATSH7B0", "refused", "isn't asked"))
        check("one computer: the refusal isn't remembered (no clone sign, not skipped later)",
            link.adapterInfo?.refused?.isEmpty() == true && link.adapterInfo.kindIs(AdapterKind.ELM327))
    }

    // a refused engine header while reading every computer mustn't switch off the engine-only VIN read
    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, _, fake ->
        fake.refusesNow += "ATSH7E0" // refused for a while (a busy moment)…
        val addressed = link.toComputer(AdapterChip.canTarget("7E0", "7E8")) { it }
        fake.refusesNow.clear() // …then taken again
        check("one computer: the engine header refused there isn't used", !addressed)
        check("one computer: a header it didn't take there is still used for the engine-only read",
            link.adapterInfo?.refused?.isEmpty() == true && link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", refuses = setOf("ATCRA7B8"))) { link, _, fake ->
        val during = link.toComputer(abs) { addressed -> addressed to fake.filter }
        check("one computer: a refused filter still asks it (replies told apart by header)", during == (true to null) && fake.backToAll())
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", protocol = "A7")) { link, _, fake ->
        val mark = fake.sent().size
        check("one computer: not on 29-bit CAN, nothing switched", !link.toComputer(abs) { it } && fake.sentSince(mark).isEmpty())
    }
}

private fun detectionChecks(check: (String, Boolean) -> Unit) {
    withChip(FakeChip(reset = STN_RESET, firmware = STN_FIRMWARE, device = STN_DEVICE)) { link, log, fake ->
        val info = link.adapterInfo
        check("STN: connects", link.isConnected && link.protocol == "6")
        check("STN: detected with its name", info.kindIs(AdapterKind.STN) && info?.name == "OBDLink MX+" && info.chip == STN_FIRMWARE)
        check("STN: fast timing after the car answered, then checked", info?.fastTiming == true &&
            fake.sent().dropWhile { it != "ATDPN" }.take(3) == listOf("ATDPN", "ATAT2", "0100"))
        check("STN: not asked the ELM327 v2 check", "ATAMC" !in fake.sent())
        check("STN: everything clear, so ATI only once (to learn the name)", fake.sent().count { it == "ATI" } == 1)
        check("STN: one plain log line", log.count { it.startsWith("Adapter:") && "OBDLink MX+" in it } == 1)
        check("STN: engine-only switches and comes back", link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
        val mark = fake.sent().size
        link.restoreFormat()
        check("STN: after the bridge, fast timing goes back on", "ATAT2" in fake.sentSince(mark))
    }

    withChip(FakeChip(reset = STN_RESET, firmware = STN_FIRMWARE, device = STN_DEVICE, carSlowForFastTiming = true)) { link, log, fake ->
        check("STN, car too slow for ATAT2: back to ATAT1 and still connected", link.isConnected &&
            link.adapterInfo?.fastTiming == false && fake.sent().last { it.startsWith("ATAT") } == "ATAT1" &&
            log.mentions("ATAT1", "back"))
    }

    withChip(FakeChip(reset = STN_RESET, firmware = STN_FIRMWARE, secondComputer = true, secondLateWithFastTiming = true)) { link, log, fake ->
        check("STN, a second computer too slow for ATAT2: back to ATAT1", link.isConnected && link.adapterInfo?.fastTiming == false &&
            fake.sent().last { it.startsWith("ATAT") } == "ATAT1" && log.mentions("ATAT1", "back"))
    }

    withChip(FakeChip(reset = STN_RESET, firmware = STN_FIRMWARE, secondComputer = true)) { link, _, _ ->
        check("STN, both computers answer with ATAT2: fast timing kept", link.adapterInfo?.fastTiming == true)
    }

    withChip(FakeChip(reset = STN_RESET, firmware = STN_FIRMWARE, silentTo = setOf("ATAT2"))) { link, log, fake ->
        check("STN, no answer to ATAT2: ATAT1 put back, not counted as refused, still connected", link.isConnected &&
            link.adapterInfo?.fastTiming == false && fake.sent().last { it.startsWith("ATAT") } == "ATAT1" &&
            link.adapterInfo?.refused?.isEmpty() == true && log.mentions("ATAT2", "no clear answer"))
    }

    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, _, fake ->
        val info = link.adapterInfo
        check("genuine v1.4b: connects as an ELM327 with no clone signs", link.isConnected && info.kindIs(AdapterKind.ELM327) &&
            info?.name == "ELM327 v1.4b" && info.refused.isEmpty())
        check("genuine v1.4b: everything clear, so ATI only once", fake.sent().count { it == "ATI" } == 1)
        check("genuine v1.4b: no STN commands beyond STI, normal timing", "STDI" !in fake.sent() && "ATAT2" !in fake.sent() &&
            info?.fastTiming == false)
        check("genuine v1.4b: engine-only switches and comes back", link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
    }

    withChip(FakeChip(reset = "ELM327 v2.1", activityCount = "00")) { link, _, fake ->
        check("genuine v2.1: asked ATAMC, answers, no clone signs", "ATAMC" in fake.sent() && link.adapterInfo.kindIs(AdapterKind.ELM327))
    }

    withChip(FakeChip(reset = "OK", okToAll = true)) { link, log, fake ->
        val info = link.adapterInfo
        check("OK to everything: connects", link.isConnected && link.elmVersion == "ELM327")
        check("OK to everything: detected", info.kindIs(AdapterKind.CLONE) && info?.cloneSigns?.single()?.contains("STI") == true &&
            "STDI" !in fake.sent())
        check("OK to everything: engine-only switches and comes back", link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
        check("OK to everything: logged", log.any { it.startsWith("Adapter:") && "clone" in it && "STI" in it })
    }

    FakeAdapter(chip = FakeChip(refuses = setOf("ATE0"))).use { fake ->
        val link = checkLink {}
        val error = try { link.connect(WifiAddress("127.0.0.1", fake.port)); null } catch (e: IOException) { e.message }
        check("echo can't be turned off: a clear error, connection released",
            error == ConnectFailure.NOT_AN_ADAPTER && !link.isConnected && link.adapterInfo == null)
    }
}

private fun cloneChecks(check: (String, Boolean) -> Unit) {
    withChip(FakeChip(reset = "ELM327 v1.5")) { link, _, fake ->
        val info = link.adapterInfo
        check("v1.5 that does everything right: connects, a clone only by its version", link.isConnected &&
            info.kindIs(AdapterKind.CLONE) && info?.refused?.isEmpty() == true && info.cloneSigns.size == 1)
        check("v1.5 that does everything right: engine-only as usual", link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
    }

    withChip(FakeChip(reset = "ELM327 v1.5", refuses = setOf("ATCRA7E8", "ATAT1", "ATS0"))) { link, log, fake ->
        val info = link.adapterInfo
        val connectMs = lastConnectMs
        check("v1.5 clone refusing ATCRA, ATAT1, ATS0: connects", link.isConnected && link.send("010C") == "410C1AF8")
        check("v1.5 clone: refusals don't wait for late replies, so connecting stays quick", connectMs < REFUSING_CLONE_CONNECT_MS)
        if (connectMs >= REFUSING_CLONE_CONNECT_MS) println("      took $connectMs ms")
        check("v1.5 clone: detected, refusals listed", info.kindIs(AdapterKind.CLONE) && info?.refused == listOf("ATS0", "ATAT1") &&
            info.cloneSigns.size == 3)
        check("v1.5 clone: each refusal logged", log.mentions("ATAT1", "refused") && log.mentions("ATS0", "refused"))
        val readStarted = System.nanoTime()
        check("v1.5 clone: engine-only falls back to the header alone", link.engineRead(fake) == ("7E0" to null))
        val readMs = (System.nanoTime() - readStarted) / 1_000_000
        check("v1.5 clone: the refused filter doesn't slow the read", readMs < REFUSED_FILTER_READ_MS)
        if (readMs >= REFUSED_FILTER_READ_MS) println("      took $readMs ms")
        check("v1.5 clone: back to every computer", fake.backToAll())
        check("v1.5 clone: the refusal is remembered, without a new clone sign",
            link.adapterInfo?.refused?.contains("ATCRA7E8") == true && link.adapterInfo?.cloneSigns?.size == 3 &&
                log.mentions("ATCRA7E8", "refused"))
        val mark = fake.sent().size
        check("v1.5 clone: the next engine-only read doesn't ask again",
            link.engineRead(fake) == ("7E0" to null) && "ATCRA7E8" !in fake.sentSince(mark) && fake.backToAll())
        val beforeBridge = fake.sent().size
        link.restoreFormat()
        check("v1.5 clone: after the bridge, refused settings aren't sent again",
            fake.sentSince(beforeBridge).none { it == "ATS0" || it == "ATAT1" })
    }

    withChip(FakeChip(reset = "ELM327 v2.1", protocol = "A7", refuses = setOf("ATSHDA10F1", "ATAMC", "ATS0"))) { link, log, fake ->
        val info = link.adapterInfo
        check("v2.1 clone on 29-bit CAN: connects", link.isConnected && link.is29bit)
        check("v2.1 clone: detected by the commands it lacks", info.kindIs(AdapterKind.CLONE) &&
            info?.cloneSigns?.any { "ATAMC" in it } == true && info.cloneSigns.any { "ATS0" in it })
        check("v2.1 clone refusing the 29-bit header: engine-only asks every computer, no filter",
            link.engineRead(fake) == ("7DF" to null) && fake.backToAll() && "ATCRA18DAF110" !in fake.sent())
        check("v2.1 clone: logged", log.mentions("ATSHDA10F1", "refused"))
        val mark = fake.sent().size
        check("v2.1 clone: the refused header isn't sent again, nothing to undo",
            link.engineRead(fake).let { (h, f) -> h in BROADCAST_HEADERS && f == null } && fake.sentSince(mark).none { it.startsWith("ATSH") })
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", refuses = setOf("ATCRA7E8"))) { link, _, fake ->
        link.engineRead(fake)
        val info = link.adapterInfo
        check("a refusal found after connecting doesn't make a clone", info.kindIs(AdapterKind.ELM327) &&
            info?.cloneSigns?.isEmpty() == true && info.refused == listOf("ATCRA7E8"))
    }
}

private fun outOfStepChecks(check: (String, Boolean) -> Unit) {
    // the review's case: a request runs out of time on a busy adapter, ATAR interrupts it (STOPPED, not run),
    // and the "?" for the rest of "ATAR" would land on the next command
    withChip(FakeChip(reset = "ELM327 v1.4b", silentTo = setOf("0902"), stoppedOnce = setOf("ATAR"))) { link, _, fake ->
        val during = link.engineOnly { link.send("0902", SHORT_REQUEST_MS); fake.header to fake.filter }
        val info = link.adapterInfo
        check("STOPPED while switching back: back in step, ATAR asked again and taken", during == ("7E0" to "7E8") &&
            fake.backToAll() && fake.sent().count { it == "ATAR" } == 2 && "ATCRA" !in fake.sent())
        check("STOPPED while switching back: nothing taken for refused, no clone sign", info?.refused?.isEmpty() == true &&
            info.kindIs(AdapterKind.ELM327))
        check("STOPPED while switching back: the next engine-only read works as usual",
            link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", stoppedOnce = setOf("ATS0"))) { link, _, fake ->
        check("STOPPED on a setting while connecting: asked again, not refused, no clone sign", link.isConnected &&
            link.adapterInfo?.refused?.isEmpty() == true && link.adapterInfo.kindIs(AdapterKind.ELM327) &&
            fake.sent().count { it == "ATS0" } == 2)
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", silentTo = setOf("ATSH7E0"))) { link, log, fake ->
        val during = link.engineRead(fake)
        check("no answer to the header: no filter, every computer asked, header undone anyway",
            during == ("7DF" to null) && "ATCRA7E8" !in fake.sent() && "ATSH7DF" in fake.sent() && fake.backToAll())
        check("no answer to the header: not remembered as refused", link.adapterInfo?.refused?.isEmpty() == true &&
            log.mentions("ATSH7E0", "no clear answer"))
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", silentTo = setOf("ATCRA7E8"))) { link, _, fake ->
        val during = link.engineRead(fake)
        check("no answer to the filter: engine header only, and the filter undone anyway",
            during == ("7E0" to null) && "ATAR" in fake.sent() && fake.backToAll() && link.adapterInfo?.refused?.isEmpty() == true)
    }
}

private fun switchBackChecks(check: (String, Boolean) -> Unit) {
    withChip(FakeChip(reset = "ELM327 v1.4b", silentTo = setOf("ATAR"))) { link, _, fake ->
        link.engineRead(fake)
        check("ATAR unanswered: asked once more after getting back in step, then ATCRA instead",
            fake.sent().count { it == "ATAR" } == 2 && "ATCRA" in fake.sent() && fake.backToAll())
        check("ATAR unanswered: never remembered, so the next read tries it again", link.adapterInfo?.refused?.isEmpty() == true)
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", refuses = setOf("ATAR"))) { link, _, fake ->
        link.engineRead(fake)
        check("ATAR refused: the filter is cleared with ATCRA instead", fake.backToAll() && "ATCRA" in fake.sent())
        val mark = fake.sent().size
        link.engineRead(fake)
        check("ATAR refused: still tried next time (the way back is never remembered as refused)", "ATAR" in fake.sentSince(mark))
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", deafAfter = "0902")) { link, log, _ ->
        val started = System.nanoTime()
        link.engineOnly { link.send("0902", SHORT_REQUEST_MS) }
        val tookMs = (System.nanoTime() - started) / 1_000_000
        check("adapter gone during an engine-only read: switching back stops instead of trying everything",
            log.any { it.contains("stopped switching back", ignoreCase = true) } && tookMs < 3_000)
        if (tookMs >= 3_000) println("      took $tookMs ms")
    }

    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, log, fake ->
        val error = try { link.engineOnly<Unit> { throw IOException("boom") }; null } catch (e: IOException) { e.message }
        check("a failing engine-only read still switches back, and its error comes through", error == "boom" && fake.backToAll())
        val lost = try { link.engineOnly<Unit> { link.close(); throw IOException("read failed") }; null } catch (e: IOException) { e.message }
        check("connection gone while switching back: logged, and the read's own error comes through",
            lost == "read failed" && log.any { it.contains("Couldn't switch", ignoreCase = true) })
        check("a closed link has no adapter info", link.adapterInfo == null)
    }

    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, _, fake ->
        // a laptop on the bridge pointed requests at the gearbox and filtered its replies
        link.send("ATSH7E1"); link.send("ATCRA7E9")
        link.restoreFormat()
        check("after the bridge on CAN: every reply address and broadcast requests again", fake.backToAll())
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", deafAfter = "0902")) { link, log, _ ->
        link.send("0902", SHORT_REQUEST_MS)
        val started = System.nanoTime()
        link.restoreFormat()
        val tookMs = (System.nanoTime() - started) / 1_000_000
        check("after the bridge, an adapter that stopped answering: stops within the bridge's wait and says so",
            tookMs < BRIDGE_BUDGET_SCALED_MS && log.mentions("ATE0", "stopped", "reconnects"))
        check("after the bridge, an adapter that stopped answering: the controller ends the connection",
            link.formatRestorePending && FormatGuard.restoreFailure(link)?.message == FormatGuard.RESTORE_FAILED)
        val told = mutableListOf<String>()
        check("after the bridge, an adapter that stopped answering: adapter work is skipped and the user told why",
            !FormatGuard.ready(link) { told += it } && told == listOf(FormatGuard.NOT_READY_MESSAGE))
        if (tookMs >= BRIDGE_BUDGET_SCALED_MS) println("      took $tookMs ms")
    }

    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, _, fake ->
        // the laptop turned headers on and filtered; the adapter's reply to ATH0 comes muddled once
        link.send("ATH1"); link.send("ATCRA7E9")
        fake.stoppedOnceNow += "ATH0"
        link.restoreFormat()
        check("after the bridge, ATH0 muddled once: asked again, headers end off and the filter is cleared",
            !fake.headersOn && fake.backToAll() && !link.formatRestorePending)
    }

    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, log, fake ->
        link.send("ATH1"); link.send("ATCRA7E9")
        fake.silentNow += "ATE0"
        val mark = fake.sent().size
        link.restoreFormat()
        val after = fake.sentSince(mark)
        check("after the bridge, no answer to ATE0 only: the rest of the restore still happens",
            listOf("ATL0", "ATS0", "ATH0", "ATAT1", "ATDPN", "ATAR").all { it in after } && !fake.headersOn &&
                fake.backToAll() && !link.formatRestorePending)
        check("after the bridge, no answer to ATE0 only: logged and gone on from", log.mentions("ATE0", "no clear answer", "going on"))
    }

    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, log, fake ->
        link.send("ATCRA7E9")
        fake.silentNow += "ATAR" // costs two AT timeouts, so the deadline passes before ATCRA
        link.timing = CHECK_TIMING.copy(restoreStepsWithinMs = 400)
        val mark = fake.sent().size
        link.restoreFormat()
        val after = fake.sentSince(mark)
        check("after the bridge, out of time between ATAR and ATCRA: stops there instead of overrunning",
            "ATAR" in after && "ATCRA" !in after && link.formatRestorePending && log.mentions("ATCRA", "out of time"))
    }

    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, _, _ ->
        link.restoreFormat()
        val told = mutableListOf<String>()
        check("after a restore that finished: adapter work goes ahead, nothing said",
            FormatGuard.restoreFailure(link) == null && FormatGuard.ready(link) { told += it } && told.isEmpty())
    }
}

/** Slow clones: replies that come late, and answers muddled once. */
fun slowAdapterChecks(check: (String, Boolean) -> Unit) {
    // the reset banner comes after the app stopped waiting, and every reply takes a moment (like Bluetooth):
    // without care every later command would read the previous one's reply
    withChip(FakeChip(reset = "ELM327 v1.4b", lateBanner = true, latencyMs = 10)) { link, log, fake ->
        val info = link.adapterInfo
        check("late reset banner: connects, back in step", link.isConnected && link.protocol == "6" && link.send("010C") == "410C1AF8")
        check("late reset banner: nothing taken for refused, no clone sign", info?.refused?.isEmpty() == true &&
            info.kindIs(AdapterKind.ELM327))
        check("late reset banner: back in step before the settings, so each is answered clearly and the name is known",
            info?.name == "ELM327 v1.4b" && link.elmVersion == "ELM327 v1.4b" && log.none { it.contains("no clear answer", ignoreCase = true) })
        check("late reset banner: engine-only switches and comes back", link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
    }

    // replies slower than the settle pause: a reply that looks settled may have one more still on its way
    withChip(FakeChip(reset = "ELM327 v1.4b", lateBanner = true, latencyMs = 60)) { link, log, fake ->
        val info = link.adapterInfo
        check("late reset banner, replies slower than the pause: connects, back in step", link.isConnected &&
            link.protocol == "6" && link.send("010C") == "410C1AF8")
        check("late reset banner, replies slower than the pause: name and version right, nothing refused",
            info?.name == "ELM327 v1.4b" && link.elmVersion == "ELM327 v1.4b" && info.refused.isEmpty() &&
                info.kindIs(AdapterKind.ELM327) && log.none { it.contains("no clear answer", ignoreCase = true) })
        check("late reset banner, replies slower than the pause: engine-only switches and comes back",
            link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
    }

    withChip(FakeChip(reset = STN_RESET, firmware = STN_FIRMWARE, device = STN_DEVICE, stoppedOnce = setOf("STI"))) { link, _, _ ->
        check("muddled STI on an STN chip: asked again after getting back in step", link.adapterInfo.kindIs(AdapterKind.STN) &&
            link.adapterInfo?.name == "OBDLink MX+")
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", stoppedOnce = setOf("ATDPN"))) { link, _, _ ->
        check("muddled ATDPN: asked again, the protocol is right", link.protocol == "6" && link.isCan)
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", silentTo = setOf("ATDPN"))) { link, log, _ ->
        check("no answer to ATDPN: still connects, protocol unknown and said so", link.isConnected && link.protocol == "?" &&
            !link.isCan && log.mentions("ATDPN", "protocol"))
    }
}
