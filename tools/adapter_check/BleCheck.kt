// Bluetooth LE parts of the adapter checks: picking the serial line, packets, stored keys, and the
// ELM327 conversation over a ByteQueueInputStream fed in 20-byte notifications like a BLE adapter.

import com.obdreader.app.AutoConnect
import com.obdreader.app.AutoConnect.Adapter
import com.obdreader.app.AutoConnect.Decision
import com.obdreader.app.AutoConnect.Skip
import com.obdreader.app.BleUart
import com.obdreader.app.BleUart.Characteristic
import com.obdreader.app.BleUart.Service
import com.obdreader.app.ByteQueueInputStream
import com.obdreader.app.Elm327Link
import com.obdreader.app.GattSteps
import com.obdreader.app.GattSteps.Op
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private fun ch(uuid: String, notify: Boolean = false, indicate: Boolean = false, write: Boolean = false, noResponse: Boolean = false) =
    Characteristic(uuid, notify, indicate, write, noResponse)

private val GENERIC = Service("1800", listOf(ch("2a00", write = true), ch("2a01", notify = true)))

fun bleChecks(check: (String, Boolean) -> Unit) {
    // the serial line
    val fff0 = Service("FFF0", listOf(ch("FFF1", notify = true), ch("FFF2", write = true, noResponse = true)))
    val line = BleUart.pick(listOf(GENERIC, fff0))
    check("BLE: the usual FFF0 adapter", line?.service == BleUart.full("fff0") && line.notify == BleUart.full("fff1") &&
        line.write == BleUart.full("fff2") && line.writeNoResponse && line.writeWithResponse && !line.indicate)
    val hm10 = Service("ffe0", listOf(ch("ffe1", notify = true, write = true)))
    check("BLE: one characteristic both ways", BleUart.pick(listOf(hm10))?.let { it.notify == it.write && !it.writeNoResponse } == true)
    val vlinker = Service("E7810A71-73AE-499D-8C15-FAA9AEF0C3F2", listOf(ch("BEF8D6C9-9C21-4C9E-B632-BD58C1009F9F", notify = true, write = true)))
    check("BLE: full UUIDs in capitals", BleUart.pick(listOf(vlinker))?.service == "e7810a71-73ae-499d-8c15-faa9aef0c3f2")
    val unknown = Service("abcd", listOf(ch("ab01", notify = true), ch("ab02", write = true)))
    check("BLE: a known family beats an unknown one listed first", BleUart.pick(listOf(unknown, fff0))?.service == BleUart.full("fff0"))
    check("BLE: an unknown adapter: a notify and a separate write", BleUart.pick(listOf(GENERIC, unknown))?.let {
        it.notify == BleUart.full("ab01") && it.write == BleUart.full("ab02") } == true)
    check("BLE: indicate-only replies", BleUart.pick(listOf(Service("abcd", listOf(ch("ab01", indicate = true, write = true)))))?.indicate == true)
    check("BLE: standard services aren't the serial line", BleUart.pick(listOf(GENERIC)) == null)
    check("BLE: no notify, no line", BleUart.pick(listOf(Service("abcd", listOf(ch("ab02", write = true))))) == null)
    check("BLE: a known service missing its characteristic falls back",
        BleUart.pick(listOf(Service("fff0", listOf(ch("fff9", notify = true, write = true)))))?.notify == BleUart.full("fff9"))
    check("BLE: nothing at all", BleUart.pick(emptyList()) == null)

    // packets
    val bytes = ByteArray(45) { it.toByte() }
    val packets = BleUart.packets(bytes, 20)
    check("BLE: packets of 20", packets.map { it.size } == listOf(20, 20, 5) && packets.flatMap { it.toList() } == bytes.toList())
    check("BLE: a short command is one packet", BleUart.packets("010C\r".toByteArray(), 20).size == 1)
    check("BLE: nothing to send", BleUart.packets(ByteArray(0), 20).isEmpty())
    check("BLE: bad packet size refused", try { BleUart.packets(bytes, 0); false } catch (e: IllegalArgumentException) { true })
    check("BLE: payload from MTU", BleUart.payloadFor(23) == 20 && BleUart.payloadFor(247) == 244 && BleUart.payloadFor(0) == 20)

    // stored keys and names
    val key = BleUart.keyFor("aa:bb:cc:dd:ee:ff")
    check("BLE: key round trip", key == "ble://AA:BB:CC:DD:EE:FF" && BleUart.addressFromKey(key) == "AA:BB:CC:DD:EE:FF")
    check("BLE: other keys aren't BLE", BleUart.addressFromKey("AA:BB:CC:DD:EE:FF") == null &&
        BleUart.addressFromKey("wifi://192.168.0.10:35000") == null && BleUart.addressFromKey("ble://nonsense") == null && BleUart.addressFromKey(null) == null)
    check("BLE: adapter names", BleUart.looksLikeObd("IOS-Vlink") && BleUart.looksLikeObd("OBDII") && BleUart.looksLikeObd("Veepeak BLE+") &&
        !BleUart.looksLikeObd("Galaxy Buds") && !BleUart.looksLikeObd(null))

    // auto-connect: BLE adapters aren't paired
    val ble = Adapter(key, "IOS-Vlink (Bluetooth LE)")
    fun decide(permission: Boolean = true, btOn: Boolean = true) =
        AutoConnect.decide(true, ble, permission, btOn, pairedAddresses = emptySet(), offline = true)
    check("BLE auto-connect: not paired is fine", decide() == Decision.Connect(key) && Decision.Connect(key).ble == "AA:BB:CC:DD:EE:FF")
    check("BLE auto-connect: needs Bluetooth and its permission",
        decide(btOn = false) == Decision.Wait(Skip.BLUETOOTH_OFF) && decide(permission = false) == Decision.Wait(Skip.NO_PERMISSION))
    check("BLE adapter knows its kind", ble.ble == "AA:BB:CC:DD:EE:FF" && ble.wifi == null)

    // names, scan limit, status text
    check("BLE: names", BleUart.displayName("IOS-Vlink") == "IOS-Vlink (Bluetooth LE)" && BleUart.displayName(null) == "Adapter (Bluetooth LE)" &&
        BleUart.displayName(" ") == "Adapter (Bluetooth LE)")
    check("BLE: remembered name back", BleUart.nameFromDisplay("IOS-Vlink (Bluetooth LE)") == "IOS-Vlink" &&
        BleUart.nameFromDisplay("OBDII") == null && BleUart.nameFromDisplay(null) == null)
    check("BLE: the placeholder isn't remembered as a name", BleUart.nameFromDisplay(BleUart.displayName(null)) == null)
    val now = 100_000L
    check("BLE: 5 scans in 30 s, then wait", BleUart.admitScan(MutableList(4) { now - it * 1000L }, now) &&
        !BleUart.admitScan(MutableList(5) { now - it * 1000L }, now))
    val old = MutableList(5) { now - 31_000L - it }
    check("BLE: old scans stop counting and are dropped", BleUart.admitScan(old, now) && old.isEmpty())
    check("BLE: a start in the future (clock jumped) doesn't count", BleUart.admitScan(MutableList(5) { now + 1000L }, now))
    check("BLE: GATT statuses in plain words, the number only in the log", BleUart.connectProblem(133).startsWith("Couldn't reach the Bluetooth LE adapter") &&
        "133" !in BleUart.connectProblem(133) && "999" !in BleUart.connectProblem(999))

    check("BLE: one retry after 133", BleUart.retryAfter(133, attempt = 1, attempts = 2) &&
        !BleUart.retryAfter(133, attempt = 2, attempts = 2))
    check("BLE: no retry for other errors", !BleUart.retryAfter(8, 1, 2) && !BleUart.retryAfter(null, 1, 2))
    check("BLE: set-up wording", BleUart.setupProblem(connecting = true, dropped = false, status = 133) == BleUart.connectProblem(133) &&
        BleUart.setupProblem(connecting = false, dropped = true, status = null).contains("disconnected") &&
        BleUart.setupProblem(connecting = false, dropped = true, status = 8) == BleUart.connectProblem(8) &&
        BleUart.setupProblem(connecting = false, dropped = false, status = 5).contains("didn't accept") &&
        BleUart.setupProblem(connecting = true, dropped = false, status = null) == BleUart.connectProblem(BleUart.STATUS_TIMEOUT))
    check("BLE: set-up wording has no status numbers", listOf(null, 5, 133).all { "133" !in BleUart.setupProblem(false, false, it) &&
        " 5" !in BleUart.setupProblem(false, false, it) })

    gattStepChecks(check)
    queueChecks(check)
    conversationChecks(check)
}

private fun queueChecks(check: (String, Boolean) -> Unit) {
    val q = ByteQueueInputStream()
    check("queue: empty", q.available() == 0)
    q.offer(byteArrayOf(0x41, 0xFF.toByte()))
    check("queue: bytes in order, unsigned", q.available() == 2 && q.read() == 0x41 && q.read() == 0xFF)
    thread { Thread.sleep(100); q.offer(byteArrayOf(0x3E)) }
    check("queue: read waits for the next notification", q.read() == 0x3E)
    q.offer(byteArrayOf(1, 2))
    q.close()
    check("queue: what's left after close can be read", q.available() == 2 && q.read() == 1 && q.read() == 2)
    check("queue: then it reports closed", try { q.available(); false } catch (e: IOException) { true } && q.read() == -1)
    q.offer(byteArrayOf(9))
    check("queue: nothing added after close", q.read() == -1)
    val waiting = ByteQueueInputStream()
    var got = 0
    val t = thread { got = waiting.read() }
    Thread.sleep(100); waiting.close(); t.join(2000)
    check("queue: a waiting read ends when closed", !t.isAlive && got == -1)
}

/**
 * The ELM327 conversation over a BLE-style stream: each command is answered in 20-byte notifications,
 * a little apart, from another thread, like a real adapter.
 */
private class FakeBleLink(private val answers: (String) -> String) : Elm327Link({}) {
    val input = ByteQueueInputStream()
    override val isConnected get() = true
    override fun closeTransport() = input.close()
    fun open() = start(input, object : OutputStream() {
        private val buf = ByteArrayOutputStream()
        override fun write(b: Int) = buf.write(b)
        override fun flush() {
            val cmd = buf.toString().trim(); buf.reset()
            val reply = (answers(cmd) + "\r\r>").toByteArray()
            thread { for (p in BleUart.packets(reply, 20)) { input.offer(p); Thread.sleep(3) } }
        }
    })
}

private fun conversationChecks(check: (String, Boolean) -> Unit) {
    val vin = "0140:4902014A4D311:5A4B4E383633302:3934303734313"
    val link = FakeBleLink { cmd ->
        when (cmd) {
            "ATZ" -> "\r\rELM327 v1.5"
            "0100" -> "4100BE3EB813"
            "ATDPN" -> "A6"
            "0902" -> vin
            else -> "OK"
        }
    }
    link.open()
    check("BLE conversation: set up over notifications", link.protocol == "6" && link.elmVersion == "ELM327 v1.5")
    check("BLE conversation: a long reply split over packets comes back whole", link.send("0902") == vin)
    link.input.close()
    check("BLE conversation: the adapter going away is an error, not a timeout",
        try { link.send("010C", 2000); false } catch (e: IOException) { true })
}

/**
 * Run [op] on a thread and wait until it has started (its operation began, so a callback from now on
 * is for it). Returns a function giving its error message (null = OK) once it's done.
 */
private fun startStep(steps: GattSteps, op: Op, key: String? = null, timeoutMs: Long = 2000, begin: () -> Boolean = { true }): () -> String? {
    var error: String? = "still running"
    val began = CountDownLatch(1)
    val t = thread {
        error = try {
            steps.run(op, op.name.lowercase(), timeoutMs, key) { began.countDown(); begin() }
            null
        } catch (e: GattSteps.Disconnected) {
            "dropped: ${e.message}"
        } catch (e: IOException) {
            e.message
        }
        began.countDown() // a step that never began (cancelled) still lets the caller go on
    }
    began.await(2, TimeUnit.SECONDS)
    return { t.join(5000); error }
}

private fun gattStepChecks(check: (String, Boolean) -> Unit) {
    var steps = GattSteps()
    var result = startStep(steps, Op.DISCOVER)
    steps.finish(Op.MTU, ok = true) // late or unasked MTU change: not this step's
    steps.finish(Op.DISCOVER, ok = true)
    check("GATT: another operation's callback doesn't end a step", result() == null)

    steps = GattSteps()
    result = startStep(steps, Op.WRITE, key = "FFF2", timeoutMs = 300)
    steps.finish(Op.WRITE, ok = true, key = "fff9") // a write on another characteristic
    check("GATT: a callback for another characteristic doesn't either", result()?.contains("no answer") == true)

    steps = GattSteps()
    result = startStep(steps, Op.WRITE, key = "FFF2", timeoutMs = 300)
    steps.finish(Op.WRITE, ok = true) // no characteristic named
    check("GATT: a callback without a key doesn't end a keyed step", result()?.contains("no answer") == true)

    steps = GattSteps()
    result = startStep(steps, Op.MTU, timeoutMs = 300)
    steps.finish(Op.MTU, ok = true, key = "fff2")
    check("GATT: a keyed callback doesn't end a step without one", result()?.contains("no answer") == true)

    steps = GattSteps()
    result = startStep(steps, Op.WRITE, key = "fff2")
    steps.finish(Op.WRITE, ok = true, key = "FFF2")
    check("GATT: the right callback ends it (case doesn't matter)", result() == null)

    steps = GattSteps()
    result = startStep(steps, Op.DESCRIPTOR)
    steps.finish(Op.DESCRIPTOR, ok = false, status = 5, detail = "status 5")
    check("GATT: a failed operation says so", result()?.contains("failed (status 5)") == true)

    steps = GattSteps()
    result = startStep(steps, Op.MTU)
    steps.disconnected(133)
    check("GATT: a drop is told apart from a refusal", result()?.startsWith("dropped:") == true && result()!!.contains("133"))

    steps = GattSteps()
    result = startStep(steps, Op.MTU)
    steps.finish(Op.MTU, ok = false, status = 6)
    check("GATT: a refusal isn't a drop", result()?.startsWith("dropped:") == false)

    steps = GattSteps()
    val started = System.currentTimeMillis()
    result = startStep(steps, Op.CONNECT, timeoutMs = 10_000)
    steps.abort()
    check("GATT: cancel during a step, at once", result() == GattSteps.CANCELLED && System.currentTimeMillis() - started < 2000)

    steps = GattSteps()
    steps.abort()
    var begun = false
    result = startStep(steps, Op.MTU) { begun = true; true }
    check("GATT: after a cancel nothing more starts", result() == GattSteps.CANCELLED)
    check("GATT: (and its operation isn't begun)", !begun)

    steps = GattSteps()
    result = startStep(steps, Op.MTU, timeoutMs = 200)
    check("GATT: no answer is a timeout", result() == "Bluetooth LE: no answer to mtu")

    steps = GattSteps()
    result = startStep(steps, Op.WRITE) { false }
    check("GATT: Android refusing to start it", result()?.contains("couldn't start") == true)

    steps = GattSteps()
    steps.finish(Op.MTU, ok = true) // nothing waiting: ignored, and the next step isn't pre-finished
    result = startStep(steps, Op.MTU, timeoutMs = 200)
    check("GATT: a callback with nothing waiting is dropped", result()?.contains("no answer") == true)

    steps = GattSteps()
    steps.newAttempt(1)
    steps.disconnected(8) // between two steps
    begun = false
    result = startStep(steps, Op.DISCOVER) { begun = true; true }
    check("GATT: a drop between steps fails the next one as a drop", result()?.startsWith("dropped:") == true && result()!!.contains("8"))
    check("GATT: (without starting it)", !begun)
    result = startStep(steps, Op.DESCRIPTOR)
    check("GATT: and every later one in that attempt", result()?.startsWith("dropped:") == true)

    steps.newAttempt(2)
    result = startStep(steps, Op.CONNECT)
    steps.finish(Op.CONNECT, ok = true, from = 2)
    check("GATT: a new attempt starts clean", result() == null)

    steps = GattSteps()
    steps.newAttempt(2)
    result = startStep(steps, Op.CONNECT, timeoutMs = 300)
    steps.disconnected(133, from = 1) // the first attempt's late drop
    steps.finish(Op.CONNECT, ok = true, from = 1)
    check("GATT: an earlier attempt's late callbacks are ignored", result()?.contains("no answer") == true)
    result = startStep(steps, Op.DISCOVER)
    steps.finish(Op.DISCOVER, ok = true, from = 2)
    check("GATT: (and its drop doesn't stick)", result() == null)
}
