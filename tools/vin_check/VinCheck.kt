// Checks for reading the VIN by itself after connecting (app/src/main/java/com/obdreader/app/VinAutoRead.kt).
// The project has no unit-test setup yet; run with tools/vin_check/run.sh.
// Once JUnit is approved this moves to app/src/test.

import com.obdreader.app.ObdParser
import com.obdreader.app.Session
import com.obdreader.app.VinAutoRead

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

fun main() {
    val v = VinAutoRead

    check("reads when the VIN isn't known", v.shouldRead(vinKnown = false, adapterSkipped = false, bridgeBusy = false))
    check("not when it's known (same-car reconnect)", !v.shouldRead(vinKnown = true, adapterSkipped = false, bridgeBusy = false))
    check("not on an adapter that dropped out doing it", !v.shouldRead(vinKnown = false, adapterSkipped = true, bridgeBusy = false))
    check("not while a laptop uses the adapter", !v.shouldRead(vinKnown = false, adapterSkipped = false, bridgeBusy = true))

    check("restart banner is noticed", v.adapterRestarted("\r\rELM327 v1.5"))
    check("lower-case banner too", v.adapterRestarted("elm327 v2.1"))
    check("low-voltage reset is noticed", v.adapterRestarted("LV RESET"))
    check("a normal VIN reply isn't a restart", !v.adapterRestarted("014\r0:490201314847\r1:434D3832363333\r2:41303034333532"))
    check("NO DATA isn't a restart", !v.adapterRestarted("NO DATA"))

    check("a drop-out 3 s after the read started is blamed on it", v.lossCausedByRead(10_000, 13_000))
    check("at the edge of the window too", v.lossCausedByRead(10_000, 10_000 + VinAutoRead.RISK_WINDOW_MS))
    check("not after the window", !v.lossCausedByRead(10_000, 10_001 + VinAutoRead.RISK_WINDOW_MS))
    check("not without a read", !v.lossCausedByRead(0, 5_000))
    check("not for a clock that went backwards", !v.lossCausedByRead(10_000, 9_000))

    val sup = ObdParser.supportedPids("4900 54 40 00 00", 0x00, "49")
    check("asks for the VIN when the car lists it", 0x02 in sup && v.shouldAskVin(sup))
    check("asks when the car lists nothing (no answer to 0900)", v.shouldAskVin(emptySet()))
    check("doesn't ask when the car lists other PIDs only", !v.shouldAskVin(setOf(0x04, 0x0A)))

    val canReply = "014\r0:490201314847\r1:434D3832363333\r2:41303034333532"
    check("VIN from a CAN reply", v.vinFrom(canReply) == "1HGCM82633A004352")
    check("no reply: not reported", v.vinFrom(null) == Session.VIN_NOT_REPORTED)
    check("unreadable reply: not reported", v.vinFrom("NO DATA") == Session.VIN_NOT_REPORTED)

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
