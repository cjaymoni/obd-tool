// Checks for telling adapter chips apart (OBDLink/STN, genuine ELM327, clones) and for the fallbacks
// when a clone refuses a command: the pure rules in AdapterChip, then whole connections to FakeAdapter
// playing each kind of chip. Run with tools/adapter_check/run.sh.

import com.obdreader.app.AdapterChip
import com.obdreader.app.AdapterChip.Answer
import com.obdreader.app.AdapterChip.Findings
import com.obdreader.app.AdapterChip.Version
import com.obdreader.app.AdapterInfo
import com.obdreader.app.AdapterKind
import com.obdreader.app.WifiAddress
import com.obdreader.app.WifiElm327Connection
import java.io.IOException

private const val STN_RESET = "ELM327 v1.4b"
private const val STN_FIRMWARE = "STN2120 v5.6.19"
private const val STN_DEVICE = "OBDLink MX+ r1.2"

fun chipRuleChecks(check: (String, Boolean) -> Unit) {
    check("answer: ? is refused", AdapterChip.answer("?") == Answer.REFUSED && AdapterChip.answer("\r?\r") == Answer.REFUSED)
    check("answer: OK, or text such as a count, is accepted", AdapterChip.answer("OK") == Answer.ACCEPTED &&
        AdapterChip.answer("00") == Answer.ACCEPTED && AdapterChip.answer(STN_FIRMWARE) == Answer.ACCEPTED)
    check("answer: nothing, or a timeout, is no answer", AdapterChip.answer("") == Answer.NO_ANSWER &&
        AdapterChip.answer("  \r ") == Answer.NO_ANSWER && AdapterChip.answer("\nNO DATA") == Answer.NO_ANSWER)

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
    check("STDI: a device name", AdapterChip.stnDevice(STN_DEVICE) == STN_DEVICE && AdapterChip.stnDevice("\rOBDLink r1.7\r") == "OBDLink r1.7")
    check("STDI: none", listOf(null, "", "?", "OK", "\nNO DATA").all { AdapterChip.stnDevice(it) == null })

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
    check("identify: a genuine v2.1 that has the activity monitor",
        AdapterChip.identify(Findings("ELM327 v2.1", "?", activityCount = "00")).kind == AdapterKind.ELM327)
    val v15 = AdapterChip.identify(Findings("ELM327 v1.5", "?"))
    check("identify: v1.5 was never made, so it's a clone", v15.kind == AdapterKind.CLONE && v15.name == "ELM327 v1.5 (clone)" &&
        v15.cloneSigns.single().contains("never released"))
    check("identify: v1.4a too", AdapterChip.identify(Findings("ELM327 v1.4a", "?")).kind == AdapterKind.CLONE)
    val v21 = AdapterChip.identify(Findings("ELM327 v2.1", "?", refused = listOf("ATS0", "ATAMC")))
    check("identify: a v2.1 that lacks v1.3 and v2.0 commands is a clone", v21.kind == AdapterKind.CLONE &&
        v21.cloneSigns.size == 2 && v21.cloneSigns.any { it.contains("ATS0") } && v21.cloneSigns.any { it.contains("ATAMC") })
    check("identify: a claimed v1.1 may honestly lack adaptive timing",
        AdapterChip.identify(Findings("ELM327 v1.1", "?", refused = listOf("ATAT1"))).kind == AdapterKind.ELM327)
    check("identify: refusing ATCRA with an address gives away a v1.3+, the bare ATCRA (v1.4b) not a v1.4",
        AdapterChip.identify(Findings("ELM327 v1.4", "?", refused = listOf("ATCRA7E8"))).kind == AdapterKind.CLONE &&
            AdapterChip.identify(Findings("ELM327 v1.4", "?", refused = listOf("ATCRA"))).kind == AdapterKind.ELM327)
    check("identify: commands with no known version aren't judged",
        AdapterChip.identify(Findings("ELM327 v1.4b", "?", refused = listOf("ATSHDA10F1"))).kind == AdapterKind.ELM327)
    val okAll = AdapterChip.identify(Findings("OK", "OK"))
    check("identify: OK to STI means it says OK to anything", okAll.kind == AdapterKind.CLONE && okAll.name == "ELM327 clone" &&
        okAll.claimedVersion == null && okAll.cloneSigns.single().contains("STI"))
    check("identify: no version and nothing odd", AdapterChip.identify(Findings("", "?")).name == "ELM327-compatible adapter")

    check("summary: STN", stn.summary == "Adapter: OBDLink MX+ ($STN_FIRMWARE), answers as ELM327 v1.4b; refused: nothing; timing ATAT2 (fast)")
    check("summary: clone with its signs and refusals", v21.summary.startsWith("Adapter: ELM327 v2.1 (clone); clone: ") &&
        v21.summary.contains("refused: ATS0, ATAMC; timing ATAT1"))
    check("summary: no clone signs said", genuine.summary.contains("no clone signs found"))

    val can11 = AdapterChip.engineTarget(is29bit = false)
    val can29 = AdapterChip.engineTarget(is29bit = true)
    check("engine target: 11-bit", can11.header == "ATSH7E0" && can11.filter == "ATCRA7E8" && can11.broadcast == "ATSH7DF")
    check("engine target: 29-bit", can29.header == "ATSHDA10F1" && can29.filter == "ATCRA18DAF110" && can29.broadcast == "ATSHDB33F1")
}

/** Connects to a fake adapter playing [chip]; the link, its log and the fake go to [body]. */
private fun withChip(chip: FakeChip, body: (WifiElm327Connection, List<String>, FakeAdapter) -> Unit) {
    val logLines = mutableListOf<String>()
    FakeAdapter(chip = chip).use { fake ->
        val link = WifiElm327Connection({ synchronized(logLines) { logLines += it } })
        try {
            link.connect(WifiAddress("127.0.0.1", fake.port))
            body(link, logLines, fake)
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
private fun FakeAdapter.backToAll() = header == "7DF" && filter == null

fun chipConnectionChecks(check: (String, Boolean) -> Unit) {
    withChip(FakeChip(reset = STN_RESET, firmware = STN_FIRMWARE, device = STN_DEVICE)) { link, log, fake ->
        val info = link.adapterInfo
        check("STN: connects", link.isConnected && link.protocol == "6")
        check("STN: detected with its name", info.kindIs(AdapterKind.STN) && info?.name == "OBDLink MX+" && info.chip == STN_FIRMWARE)
        check("STN: fast timing after the car answered, then checked", info?.fastTiming == true &&
            fake.sent().dropWhile { it != "ATDPN" }.take(3) == listOf("ATDPN", "ATAT2", "0100"))
        check("STN: not asked the ELM327 v2 check", "ATAMC" !in fake.sent())
        check("STN: one plain log line", log.count { it.startsWith("Adapter: OBDLink MX+") } == 1)
        check("STN: engine-only switches and comes back", link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
        link.restoreFormat()
        check("STN: after the bridge, fast timing goes back on", fake.sent().takeLast(6).contains("ATAT2"))
    }

    withChip(FakeChip(reset = STN_RESET, firmware = STN_FIRMWARE, device = STN_DEVICE, carSlowForFastTiming = true)) { link, log, fake ->
        check("STN, car too slow for ATAT2: back to ATAT1 and still connected", link.isConnected &&
            link.adapterInfo?.fastTiming == false && fake.sent().last { it.startsWith("ATAT") } == "ATAT1" &&
            log.any { it.contains("back to ATAT1") })
    }

    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, _, fake ->
        val info = link.adapterInfo
        check("genuine v1.4b: connects as an ELM327 with no clone signs", link.isConnected && info.kindIs(AdapterKind.ELM327) &&
            info?.name == "ELM327 v1.4b" && info.refused.isEmpty())
        check("genuine v1.4b: no STN commands beyond STI, normal timing", "STDI" !in fake.sent() && "ATAT2" !in fake.sent() &&
            info?.fastTiming == false)
        check("genuine v1.4b: engine-only switches and comes back", link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
    }

    withChip(FakeChip(reset = "ELM327 v2.1", activityCount = "00")) { link, _, fake ->
        check("genuine v2.1: asked ATAMC, answers, no clone signs", "ATAMC" in fake.sent() && link.adapterInfo.kindIs(AdapterKind.ELM327))
    }

    withChip(FakeChip(reset = "ELM327 v1.5")) { link, _, fake ->
        val info = link.adapterInfo
        check("v1.5 that does everything right: connects, a clone only by its version", link.isConnected &&
            info.kindIs(AdapterKind.CLONE) && info?.refused?.isEmpty() == true && info.cloneSigns.size == 1)
        check("v1.5 that does everything right: engine-only as usual", link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
    }

    withChip(FakeChip(reset = "ELM327 v1.5", refuses = setOf("ATCRA7E8", "ATAT1", "ATS0"))) { link, log, fake ->
        val info = link.adapterInfo
        check("v1.5 clone refusing ATCRA, ATAT1, ATS0: connects", link.isConnected && link.send("010C") == "410C1AF8")
        check("v1.5 clone: detected, refusals listed", info.kindIs(AdapterKind.CLONE) && info?.refused == listOf("ATS0", "ATAT1") &&
            info.cloneSigns.size == 3)
        check("v1.5 clone: each refusal logged", log.any { it.startsWith("Adapter refused ATAT1") } &&
            log.any { it.startsWith("Adapter refused ATS0") })
        check("v1.5 clone: engine-only falls back to the header alone", link.engineRead(fake) == ("7E0" to null))
        check("v1.5 clone: header back to every computer, no ATAR for a filter never set", fake.backToAll() && "ATAR" !in fake.sent())
        check("v1.5 clone: the refusal is remembered", link.adapterInfo?.refused?.contains("ATCRA7E8") == true &&
            log.any { it.startsWith("Adapter refused ATCRA7E8") })
        val before = fake.sent().count { it == "ATCRA7E8" }
        check("v1.5 clone: the next engine-only read doesn't ask again",
            link.engineRead(fake) == ("7E0" to null) && fake.sent().count { it == "ATCRA7E8" } == before && fake.backToAll())
        link.restoreFormat()
        check("v1.5 clone: after the bridge, refused settings aren't sent again",
            fake.sent().count { it == "ATS0" } == 1 && fake.sent().count { it == "ATAT1" } == 1)
    }

    withChip(FakeChip(reset = "ELM327 v2.1", protocol = "A7", refuses = setOf("ATSHDA10F1", "ATAMC", "ATS0"))) { link, log, fake ->
        val info = link.adapterInfo
        check("v2.1 clone on 29-bit CAN: connects", link.isConnected && link.is29bit)
        check("v2.1 clone: detected by the commands it lacks", info.kindIs(AdapterKind.CLONE) &&
            info?.cloneSigns?.any { it.contains("ATAMC") } == true && info.cloneSigns.any { it.contains("ATS0") })
        check("v2.1 clone refusing the 29-bit header: engine-only asks every computer, nothing half-set",
            link.engineRead(fake) == ("7DF" to null) && fake.backToAll() && "ATCRA18DAF110" !in fake.sent() && "ATSHDB33F1" !in fake.sent())
        check("v2.1 clone: logged", log.any { it.startsWith("Adapter refused ATSHDA10F1") })
    }

    withChip(FakeChip(reset = "OK", okToAll = true)) { link, log, fake ->
        val info = link.adapterInfo
        check("OK to everything: connects", link.isConnected && link.elmVersion == "ELM327")
        check("OK to everything: detected", info.kindIs(AdapterKind.CLONE) && info?.cloneSigns?.single()?.contains("STI") == true &&
            "STDI" !in fake.sent())
        check("OK to everything: engine-only switches and comes back", link.engineRead(fake) == ("7E0" to "7E8") && fake.backToAll())
        check("OK to everything: logged", log.any { it.startsWith("Adapter: ELM327 clone; clone: it answered OK to STI") })
    }

    withChip(FakeChip(reset = "ELM327 v1.4b", refuses = setOf("ATAR"))) { link, _, fake ->
        link.engineRead(fake)
        check("ATAR refused: the filter is cleared with ATCRA instead", fake.backToAll() && fake.sent().contains("ATCRA"))
    }

    withChip(FakeChip(reset = "ELM327 v1.4b")) { link, _, fake ->
        val error = try { link.engineOnly<Unit> { throw IOException("boom") }; null } catch (e: IOException) { e.message }
        check("a failing engine-only read still switches back, and its error comes through", error == "boom" && fake.backToAll())
    }

    FakeAdapter(chip = FakeChip(refuses = setOf("ATE0"))).use { fake ->
        val link = WifiElm327Connection({})
        val error = try { link.connect(WifiAddress("127.0.0.1", fake.port)); null } catch (e: IOException) { e.message }
        check("echo can't be turned off: a clear error, connection released",
            error?.contains("echo off") == true && !link.isConnected && link.adapterInfo == null)
    }
}
