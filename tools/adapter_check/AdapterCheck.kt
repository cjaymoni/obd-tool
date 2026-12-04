// Checks for adapter connections: Wi-Fi addresses, the auto-connect decision, and the ELM327
// conversation over a real TCP socket to a small fake adapter on this computer.
// The project has no unit-test setup yet; run with tools/adapter_check/run.sh.

import com.obdreader.app.AutoConnect
import com.obdreader.app.AutoConnect.Adapter
import com.obdreader.app.AutoConnect.Decision
import com.obdreader.app.AutoConnect.Skip
import com.obdreader.app.WifiAddress
import com.obdreader.app.WifiElm327Connection
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

/** A fake ELM327 on a free local port: answers like a real one, or with [carAnswer] to 0100. */
private class FakeAdapter(private val carAnswer: String = "4100BE3EB813") : AutoCloseable {
    private val server = ServerSocket(0)
    val port: Int get() = server.localPort
    val commands = mutableListOf<String>()

    init {
        thread(isDaemon = true) {
            try {
                server.accept().use { serve(it) }
            } catch (e: IOException) {
                // the check closed the server: nothing more to answer
            }
        }
    }

    private fun serve(s: Socket) {
        val inp = s.getInputStream(); val out = s.getOutputStream()
        val line = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c < 0) return
            if (c.toChar() != '\r') { line.append(c.toChar()); continue }
            val cmd = line.toString(); line.clear()
            synchronized(commands) { commands += cmd }
            val reply = when (cmd) {
                "ATZ" -> "\r\rELM327 v1.5"
                "0100" -> carAnswer
                "ATDPN" -> "A6"
                "010C" -> "410C1AF8"
                else -> "OK"
            }
            out.write("$reply\r\r>".toByteArray()); out.flush()
        }
    }

    override fun close() = server.close()
}

private fun wifiChecks() {
    check("plain address gets the usual port", WifiAddress.parse("192.168.0.10") == WifiAddress("192.168.0.10", 35000))
    check("address with port", WifiAddress.parse(" 192.168.4.1:23 ") == WifiAddress("192.168.4.1", 23))
    check("host name", WifiAddress.parse("OBD.local:35000") == WifiAddress("obd.local", 35000))
    check("default", WifiAddress.DEFAULT.toString() == "192.168.0.10:35000")
    val bad = listOf(null, "", "   ", ":35000", "192.168.0.10:", "192.168.0.10:0", "192.168.0.10:65536", "192.168.0.10:abc",
        "192.168.0.256", "1.2.3", "a b", "host;rm -rf /", "http://192.168.0.10", "..", ".host", "host.", "-host", "a..b",
        "[::1]:35000", "x".repeat(254), "١٩٢.١٦٨.٠.١٠")
    for (t in bad) check("rejected: ${t?.take(20)}", WifiAddress.parse(t) == null)
    check("longest name allowed", WifiAddress.parse("a".repeat(253)) != null)
    check("key round trip", WifiAddress.fromKey(WifiAddress("192.168.0.10", 35000).key) == WifiAddress("192.168.0.10", 35000))
    check("a Bluetooth address isn't a Wi-Fi key", WifiAddress.fromKey("00:1D:A5:68:98:8B") == null && WifiAddress.fromKey(null) == null)
    check("a damaged key isn't one", WifiAddress.fromKey("wifi://nonsense:port") == null)
}

private fun autoConnectChecks() {
    val bt = Adapter("00:1D:A5:68:98:8B", "OBDII")
    val wifi = Adapter(WifiAddress.DEFAULT.key, "Wi-Fi adapter 192.168.0.10:35000")
    fun decide(saved: Adapter?, enabled: Boolean = true, permission: Boolean = true, btOn: Boolean = true,
               paired: Set<String> = setOf("00:1d:a5:68:98:8b"), offline: Boolean = true, onWifi: Boolean = true) =
        AutoConnect.decide(enabled, saved, permission, btOn, paired, offline, onWifi)
    check("Bluetooth: connects when paired", decide(bt) == Decision.Connect(bt.address))
    check("Bluetooth: not paired", decide(bt, paired = emptySet()) == Decision.Wait(Skip.NOT_PAIRED))
    check("Bluetooth: off", decide(bt, btOn = false) == Decision.Wait(Skip.BLUETOOTH_OFF))
    check("Bluetooth: Wi-Fi doesn't matter", decide(bt, onWifi = false) == Decision.Connect(bt.address))
    check("Wi-Fi: connects when on Wi-Fi", decide(wifi) == Decision.Connect(wifi.address))
    check("Wi-Fi: not on Wi-Fi", decide(wifi, onWifi = false) == Decision.Wait(Skip.NO_WIFI))
    check("Wi-Fi: Bluetooth off or not permitted doesn't matter",
        decide(wifi, btOn = false, permission = false, paired = emptySet()) == Decision.Connect(wifi.address))
    check("turned off", decide(wifi, enabled = false) == Decision.Wait(Skip.DISABLED))
    check("busy", decide(wifi, offline = false) == Decision.Wait(Skip.BUSY))
    check("nothing remembered", decide(null) == Decision.Wait(Skip.NO_SAVED_ADAPTER))
    check("adapter knows it's Wi-Fi", wifi.wifi == WifiAddress.DEFAULT && bt.wifi == null)
}

private fun connectionChecks() {
    val log = { _: String -> }
    FakeAdapter().use { fake ->
        val link = WifiElm327Connection(log)
        link.connect(WifiAddress("127.0.0.1", fake.port))
        check("connects and sets the adapter up", link.isConnected && link.protocol == "6" && link.isCan && link.elmVersion == "ELM327 v1.5")
        check("set-up commands in order", synchronized(fake.commands) { fake.commands.take(3) } == listOf("ATZ", "ATE0", "ATL0"))
        check("a request gets its reply", link.send("010C") == "410C1AF8")
        link.close()
        check("closed", !link.isConnected && link.protocol == "?")
        check("sending after close fails", try { link.send("010C"); false } catch (e: IOException) { true })
    }

    FakeAdapter(carAnswer = "NO DATA").use { fake ->
        val link = WifiElm327Connection(log)
        val error = try { link.connect(WifiAddress("127.0.0.1", fake.port)); null } catch (e: IOException) { e.message }
        check("car not answering: clear error", error?.contains("car did not answer") == true)
        check("car not answering: socket released", !link.isConnected)
    }

    val closedPort = ServerSocket(0).use { it.localPort } // nothing listens there now
    val refused = try { WifiElm327Connection(log).connect(WifiAddress("127.0.0.1", closedPort)); null } catch (e: IOException) { e.message }
    check("nothing listening: says where and what to check", refused?.contains("127.0.0.1:$closedPort") == true && refused.contains("adapter's Wi-Fi"))

    // a connect that would wait for the full timeout (an address nothing answers) is cancelled at once
    val link = WifiElm327Connection(log)
    val started = System.currentTimeMillis()
    thread { Thread.sleep(300); link.abort() }
    val cancelled = try { link.connect(WifiAddress("10.255.255.1", 35000)); null } catch (e: IOException) { e.message }
    val took = System.currentTimeMillis() - started
    check("cancel stops a waiting connect", cancelled == "Connection cancelled" && took < 3000)
}

fun main() {
    wifiChecks()
    autoConnectChecks()
    connectionChecks()
    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
