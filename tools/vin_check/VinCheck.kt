// Checks for reading the VIN by itself after connecting (app/src/main/java/com/obdreader/app/VinAutoRead.kt).
// The project has no unit-test setup yet; run with tools/vin_check/run.sh.
// Once JUnit is approved this moves to app/src/test.

import com.obdreader.app.ObdParser
import com.obdreader.app.Session
import com.obdreader.app.VinAutoRead
import com.obdreader.app.VinAutoRead.Restart

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

private const val CAN_VIN = "014\r0:490201314847\r1:434D3832363333\r2:41303034333532"
private const val ADDR = "00:1D:A5:68:98:8B"

fun main() {
    val v = VinAutoRead

    check("reads when the VIN isn't known", v.shouldRead(vinKnown = false, adapterSkipped = false))
    check("not when it's known (same-car reconnect)", !v.shouldRead(vinKnown = true, adapterSkipped = false))
    check("not on a skipped adapter", !v.shouldRead(vinKnown = false, adapterSkipped = true))

    // what a restart looks like
    check("restart banner = overflow", v.restartIn("\r\rELM327 v1.5") == Restart.OVERFLOW)
    check("lower-case banner too", v.restartIn("elm327 v2.1") == Restart.OVERFLOW)
    check("low-voltage reset isn't blamed on the read", v.restartIn("LV RESET") == Restart.LOW_VOLTAGE)
    check("a normal VIN reply isn't a restart", v.restartIn(CAN_VIN) == null)
    check("NO DATA isn't a restart", v.restartIn("NO DATA") == null)

    // which PIDs to ask
    val sup = ObdParser.supportedPids("4900 54 40 00 00", 0x00, "49")
    check("asks for the VIN when the car lists it", 0x02 in sup && v.shouldAskVin(sup))
    check("asks when the car lists nothing (no answer to 0900)", v.shouldAskVin(emptySet()))
    check("doesn't ask when the car lists other PIDs only", !v.shouldAskVin(setOf(0x04, 0x0A)))

    // what to keep from the reply
    check("VIN from a CAN reply", v.vinFrom(CAN_VIN) == "1HGCM82633A004352")
    check("timeout: stays unknown, not 'not reported'", v.vinFrom("NO DATA") == null)
    check("reply cut off by a timeout: stays unknown", v.vinFrom("014\r0:490201314847\nNO DATA") == null)
    check("bus error: stays unknown", v.vinFrom("CAN ERROR") == null)
    check("empty reply: stays unknown", v.vinFrom("") == null)
    check("CAN reply missing its last frame (no error printed): stays unknown",
        v.vinFrom("014\r0:490201314847\r1:434D3832363333") == null)
    check("CAN reply with only its first frame: stays unknown", v.vinFrom("014\r0:490201314847") == null)
    check("legacy reply with 2 of its 5 lines: stays unknown", v.vinFrom("49020100000031\r490202484743") == null)
    check("padded first frame, real VIN after, last frame lost: stays unknown",
        v.vinFrom("014\r0:490201000000\r1:31484743434D38") == null)
    check("FF first frame only, the rest lost: stays unknown", v.vinFrom("014\r0:490201FFFFFF") == null)
    check("bare header with no data: stays unknown", v.vinFrom("490201") == null && v.vinFrom("4902") == null)
    check("car answered with FF padding only: not reported", v.vinFrom("014\r0:490201FFFFFF\r1:FFFFFFFFFFFFFF\r2:FFFFFFFFFFFFFF") == Session.VIN_NOT_REPORTED)
    check("car answered with an empty VIN: not reported", v.vinFrom("490201000000000000000000000000000000000000") == Session.VIN_NOT_REPORTED)

    // strikes: two in a row before an adapter is skipped
    val (s1, k1) = v.afterStrike(emptySet(), emptySet(), ADDR)
    check("first strike: noted, not skipped", s1 == setOf(ADDR) && k1.isEmpty())
    val (s2, k2) = v.afterStrike(s1, k1, ADDR.lowercase())
    check("second strike (any case): skipped, strike cleared", s2.isEmpty() && k2 == setOf(ADDR))
    val (s3, k3) = v.afterStrike(setOf("AA:BB:CC:DD:EE:FF"), emptySet(), ADDR)
    check("another adapter's strike doesn't count", s3 == setOf("AA:BB:CC:DD:EE:FF", ADDR) && k3.isEmpty())

    // blaming a lost link on the read
    val linkA = Any(); val linkB = Any()
    run {
        val b = VinAutoRead.LossBlame()
        b.started(linkA, ADDR)
        check("loss during the read is blamed", b.onLoss(linkA, 5_000) == ADDR)
        check("and only once", b.onLoss(linkA, 5_001) == null)
    }
    run {
        val b = VinAutoRead.LossBlame()
        b.started(linkA, ADDR); b.returned(10_000)
        check("loss within the grace period after it returned is blamed", b.onLoss(linkA, 10_000 + VinAutoRead.GRACE_MS) == ADDR)
    }
    run {
        val b = VinAutoRead.LossBlame()
        b.started(linkA, ADDR); b.returned(10_000)
        check("loss later (engine started 5 s on) isn't blamed", b.onLoss(linkA, 15_000) == null)
    }
    run {
        val b = VinAutoRead.LossBlame()
        b.started(linkA, ADDR)
        check("loss of another link isn't blamed", b.onLoss(linkB, 5_000) == null)
        check("nor anything after that", b.onLoss(linkA, 5_001) == null)
    }
    run {
        val b = VinAutoRead.LossBlame()
        b.started(linkA, null)
        check("demo car (no address): nothing to mark", b.onLoss(linkA, 5_000) == null)
    }
    run {
        val b = VinAutoRead.LossBlame()
        b.started(linkA, ADDR); b.clear()
        check("after clear (low-voltage reset) nothing is blamed", b.onLoss(linkA, 5_000) == null)
    }
    check("no read, no blame", VinAutoRead.LossBlame().onLoss(linkA, 1) == null)

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
