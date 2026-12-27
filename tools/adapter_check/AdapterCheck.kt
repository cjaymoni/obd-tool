// Checks for adapter connections: Wi-Fi addresses, the auto-connect decision, and the ELM327
// conversation over a real TCP socket to a small fake adapter on this computer.
// The project has no unit-test setup yet; run with tools/adapter_check/run.sh.

import com.obdreader.app.AutoConnect
import com.obdreader.app.AutoConnect.Adapter
import com.obdreader.app.AutoConnect.Decision
import com.obdreader.app.AutoConnect.Skip
import com.obdreader.app.WifiAddress
import com.obdreader.app.UsbAdapter
import com.obdreader.app.BaudProbe
import com.obdreader.app.BleUart
import com.obdreader.app.Elm327Link
import com.obdreader.app.ObdOnUds
import com.obdreader.app.ObdParser
import com.obdreader.app.ConnectFailedException
import com.obdreader.app.ConnectFailure
import com.obdreader.app.WifiElm327Connection
import com.obdreader.app.WifiNetworks
import com.obdreader.app.WifiNetworks.Candidate
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.concurrent.thread

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

/**
 * How a fake adapter's chip behaves: what it says after a reset and to ATI ([reset]), to STI/STDI/ATAMC
 * (null = what a chip without them says: "?", or "OK" with [okToAll]), the commands it answers "?" to
 * ([refuses]), its protocol, and whether the car stops answering once ATAT2 is on ([carSlowForFastTiming]).
 * Trouble on the line: commands it never answers ([silentTo]); commands that, the first time, arrive while
 * it's still busy ([stoppedOnce]): it prints STOPPED, doesn't run them, and its "?" for the rest of the
 * command lands on the next one; and a command after which it never answers again ([deafAfter]).
 * [secondComputer]: a second computer answers 0100 too, too late for ATAT2 if [secondLateWithFastTiming].
 * A slow clone: [lateBanner] prints its reset banner only after the app has given up waiting for it (when
 * the next command arrives), and [latencyMs] delays every reply, like a Bluetooth link, so a reply that came
 * late keeps arriving after the app's next command unless the app pauses to catch up.
 */
class FakeChip(
    val reset: String = "ELM327 v1.5",
    val firmware: String? = null,
    val device: String? = null,
    val activityCount: String? = null,
    val refuses: Set<String> = emptySet(),
    val okToAll: Boolean = false,
    val protocol: String = "A6",
    val carSlowForFastTiming: Boolean = false,
    val silentTo: Set<String> = emptySet(),
    val stoppedOnce: Set<String> = emptySet(),
    val deafAfter: String? = null,
    val secondComputer: Boolean = false,
    val secondLateWithFastTiming: Boolean = false,
    val lateBanner: Boolean = false,
    val latencyMs: Long = 0,
)

/**
 * A fake ELM327 on a free local port: answers like a real one (or like [chip]), or with [carAnswer] to
 * 0100, or never answers at all ([silent]). [clientGone] opens when the app's side closes the connection.
 * It keeps the request header and receive filter it was given, to check none is left switched.
 * [udsProtocol]: the car answers OBD on UDS (22 F400) on that ELM327 protocol number, or on the one the
 * automatic search found ("0", when [carAnswer] isn't an error); null = it doesn't.
 */
class FakeAdapter(
    private val carAnswer: String = "4100BE3EB813",
    private val silent: Boolean = false,
    private val chip: FakeChip = FakeChip(),
    private val udsProtocol: String? = null,
) : AutoCloseable {
    /** The protocol set with ATSP ("0" = automatic search). */
    @Volatile var selectedProtocol = "0"
    private val server = ServerSocket(0)
    val port: Int get() = server.localPort
    val commands = mutableListOf<String>()
    val clientGone = CountDownLatch(1)
    /** The app's socket reached the adapter (counted when accepted). */
    val clientCame = CountDownLatch(1)
    /** Where requests go (the last ATSH taken; "7DF" = every computer), and the ATCRA filter (null = none). */
    @Volatile var header = "7DF"
    @Volatile var filter: String? = null
    @Volatile private var fastTiming = false
    /** Echo is on after power-up and ATZ, like a real ELM327, until ATE0. */
    @Volatile private var echo = true
    /** Answers nothing while true; a check can switch it at any time (an adapter that hangs, then recovers). */
    @Volatile var deaf = false
    /** Headers on (ATH1) or off (ATH0). */
    @Volatile var headersOn = false
    /** What an interrupted command left to print, sent before the next reply. */
    private var leftover = ""
    private val stoppedAlready = mutableSetOf<String>()
    /** Like [FakeChip.silentTo] and [FakeChip.stoppedOnce], but set by a check after connecting. */
    val silentNow: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    val stoppedOnceNow: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Commands answered "?" while in here, like [FakeChip.refuses] but set by a check after connecting. */
    val refusesNow: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** A [FakeChip.lateBanner] reset whose banner hasn't been printed yet. */
    private var bannerPending = false

    /** The commands received so far, copied. */
    fun sent(): List<String> = synchronized(commands) { commands.toList() }

    init {
        thread(isDaemon = true) {
            try {
                // no delay: Linux would otherwise hold a second small write back until the first is acknowledged,
                // which makes the slow-adapter checks fail there (each reply arrives later than latencyMs says)
                server.accept().apply { tcpNoDelay = true }.use { clientCame.countDown(); serve(it) }
            } catch (e: IOException) {
                // the check closed the server, or the app reset the connection: nothing more to answer
                clientGone.countDown()
            }
        }
    }

    private fun serve(s: Socket) {
        val inp = s.getInputStream(); val out = s.getOutputStream()
        val line = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c < 0) { clientGone.countDown(); return }
            if (silent) continue
            if (c.toChar() != '\r') { line.append(c.toChar()); continue }
            val cmd = line.toString(); line.clear()
            synchronized(commands) { commands += cmd }
            if (deaf || cmd in chip.silentTo || cmd in silentNow) continue
            if (cmd == chip.deafAfter) { deaf = true; continue }
            if (chip.latencyMs > 0) Thread.sleep(chip.latencyMs)
            if (bannerPending) {
                out.write("\r\r${chip.reset}\r\r>".toByteArray()); out.flush()
                bannerPending = false
                if (chip.latencyMs > 0) Thread.sleep(chip.latencyMs)
            }
            if (cmd == "ATZ" && chip.lateBanner) {
                reply(cmd) // resets the settings; the banner comes with the next command
                out.write("$cmd\r".toByteArray()); out.flush()
                bannerPending = true
                continue
            }
            val echoed = if (echo) "$cmd\r" else ""
            if ((cmd in chip.stoppedOnce && stoppedAlready.add(cmd)) || stoppedOnceNow.remove(cmd)) {
                // the first character stopped what it was doing; the rest of the command is read as "?"
                out.write("${echoed}STOPPED\r\r>".toByteArray()); out.flush()
                leftover = "?\r\r>"
                continue
            }
            out.write("$leftover$echoed${reply(cmd)}\r\r>".toByteArray()); out.flush()
            leftover = ""
        }
    }

    private fun reply(cmd: String): String {
        val unknown = if (chip.okToAll) "OK" else "?"
        if (cmd in chip.refuses || cmd in refusesNow) return "?"
        return when {
            cmd == "ATZ" -> "\r\r${chip.reset}".also { header = "7DF"; filter = null; fastTiming = false; echo = true }
            cmd == "ATE0" -> "OK".also { echo = false }
            cmd == "ATE1" -> "OK".also { echo = true }
            cmd == "ATH0" -> "OK".also { headersOn = false }
            cmd == "ATH1" -> "OK".also { headersOn = true }
            cmd == "ATI" -> chip.reset
            cmd == "STI" -> chip.firmware ?: unknown
            cmd == "STDI" -> chip.device ?: unknown
            cmd == "ATAMC" -> chip.activityCount ?: unknown
            cmd == "0100" -> when {
                fastTiming && chip.carSlowForFastTiming -> "NO DATA"
                // the gearbox answers after the engine; ATAT2 stops listening before it does
                chip.secondComputer && !(fastTiming && chip.secondLateWithFastTiming) -> "$carAnswer\r4100${SECOND_COMPUTER_PIDS}"
                else -> carAnswer
            }
            cmd == "ATDPN" -> if (selectedProtocol != "0") selectedProtocol else chip.protocol
            cmd.startsWith("ATSP") -> "OK".also { selectedProtocol = cmd.removePrefix("ATSP") }
            cmd == ObdOnUds.SUPPORT_REQUEST -> when {
                udsProtocol == null -> "NO DATA"
                selectedProtocol == udsProtocol || (selectedProtocol == "0" && !ObdParser.isError(carAnswer)) -> "62F400BE1FA813"
                selectedProtocol == "0" -> "NO DATA"
                else -> "CAN ERROR"
            }
            cmd == "010C" -> "410C1AF8"
            cmd.startsWith("ATSH") -> "OK".also { header = cmd.removePrefix("ATSH") }
            cmd == "ATAR" || cmd == "ATCRA" -> "OK".also { filter = null }
            cmd.startsWith("ATCRA") -> "OK".also { filter = cmd.removePrefix("ATCRA") }
            cmd == "ATAT2" -> "OK".also { fastTiming = true }
            cmd.startsWith("ATAT") -> "OK".also { fastTiming = false }
            cmd.startsWith("AT") -> "OK"
            cmd.startsWith("ST") -> unknown
            else -> "NO DATA"
        }
    }

    override fun close() = server.close()

    private companion object {
        const val SECOND_COMPUTER_PIDS = "98180001"
    }
}

private fun wifiChecks() {
    check("plain address gets the usual port", WifiAddress.parse("192.168.0.10") == WifiAddress("192.168.0.10", 35000))
    check("address with port", WifiAddress.parse(" 192.168.4.1:23 ") == WifiAddress("192.168.4.1", 23))
    check("leading zeros dropped", WifiAddress.parse("192.168.000.010") == WifiAddress("192.168.0.10", 35000))
    check("host names aren't taken (looked up over mobile data)", WifiAddress.parse("obd.local:35000") == null)
    check("default", WifiAddress.DEFAULT.toString() == "192.168.0.10:35000")
    val bad = listOf(null, "", "   ", ":35000", "192.168.0.10:", "192.168.0.10:0", "192.168.0.10:65536", "192.168.0.10:abc",
        "192.168.0.256", "1.2.3", "a b", "host;rm -rf /", "http://192.168.0.10", "..", ".host", "host.", "-host", "a..b",
        "[::1]:35000", "x".repeat(254), "١٩٢.١٦٨.٠.١٠", "1.2.3.4.5", "1234.1.1.1")
    for (t in bad) check("rejected: ${t?.take(20)}", WifiAddress.parse(t) == null)
    check("key round trip", WifiAddress.fromKey(WifiAddress("192.168.0.10", 35000).key) == WifiAddress("192.168.0.10", 35000))
    check("a Bluetooth address isn't a Wi-Fi key", WifiAddress.fromKey("00:1D:A5:68:98:8B") == null && WifiAddress.fromKey(null) == null)
    check("a damaged key isn't one", WifiAddress.fromKey("wifi://nonsense:port") == null)
}

private fun networkChecks() {
    val adapter = WifiAddress.DEFAULT
    fun net(name: String, wifi: Boolean = true, vpn: Boolean = false, internet: Boolean = false, vararg subnets: Pair<String, Int>) =
        Candidate(name, wifi, vpn, internet, subnets.toList())
    val home = net("home", internet = true, subnets = arrayOf("10.0.0.7" to 24))
    val obd = net("obd", subnets = arrayOf("192.168.0.2" to 24))
    val vpnOverWifi = net("vpn", vpn = true, subnets = arrayOf("192.168.0.2" to 24))
    val mobile = net("mobile", wifi = false, internet = true)
    check("the adapter's subnet wins", WifiNetworks.pick(listOf(home, mobile, obd), adapter) == "obd")
    check("never a VPN, even one that looks like Wi-Fi", WifiNetworks.pick(listOf(vpnOverWifi, obd), adapter) == "obd" &&
        WifiNetworks.pick(listOf(vpnOverWifi, mobile), adapter) == null)
    val noSubnet = net("other-no-internet")
    val adapterNetChecked = net("adapter-net", internet = true, subnets = arrayOf("192.168.0.2" to 24))
    val elsewhere = net("no-internet-elsewhere", subnets = arrayOf("172.16.5.9" to 24))
    check("the subnet beats having no internet", WifiNetworks.pick(listOf(elsewhere, adapterNetChecked), adapter) == "adapter-net")
    check("then a Wi-Fi without internet", WifiNetworks.pick(listOf(home, noSubnet), adapter) == "other-no-internet")
    check("then any Wi-Fi", WifiNetworks.pick(listOf(mobile, home), adapter) == "home")
    check("no Wi-Fi: none", WifiNetworks.pick(listOf(mobile), adapter) == null && WifiNetworks.pick(emptyList<Candidate<String>>(), adapter) == null)
    check("subnet maths", WifiNetworks.sameSubnet("192.168.0.2", "192.168.0.10", 24) && !WifiNetworks.sameSubnet("192.168.1.2", "192.168.0.10", 24) &&
        WifiNetworks.sameSubnet("192.168.1.2", "192.168.0.10", 16) && WifiNetworks.sameSubnet("192.168.0.10", "192.168.0.10", 32) &&
        !WifiNetworks.sameSubnet("192.168.0.2", "192.168.0.10", 0) && !WifiNetworks.sameSubnet("fe80::1", "192.168.0.10", 24))
    check("auto-connect on the adapter's kind of Wi-Fi", WifiNetworks.onAdapterLikeWifi(listOf(obd), adapter))
    check("not on Wi-Fi with internet", !WifiNetworks.onAdapterLikeWifi(listOf(home, mobile), adapter) &&
        !WifiNetworks.onAdapterLikeWifi(listOf(adapterNetChecked), adapter))
    check("not through a VPN", !WifiNetworks.onAdapterLikeWifi(listOf(vpnOverWifi), adapter))
    check("not on a Wi-Fi without internet that can't hold the adapter",
        !WifiNetworks.onAdapterLikeWifi(listOf(noSubnet, net("guest", subnets = arrayOf("172.16.5.9" to 24))), adapter))
}

/** A socket whose connect() waits until it's closed, like one to an address nothing answers. */
private class HangingSocket : Socket() {
    private val closed = CountDownLatch(1)
    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        if (!closed.await(10, TimeUnit.SECONDS)) throw IOException("connect timed out")
        throw IOException("Socket closed")
    }
    override fun close() { closed.countDown(); super.close() }
}

private object HangingFactory : SocketFactory() {
    override fun createSocket(): Socket = HangingSocket()
    override fun createSocket(host: String?, port: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress?, port: Int) = throw UnsupportedOperationException()
    override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int) = throw UnsupportedOperationException()
}

private fun autoConnectChecks() {
    val bt = Adapter("00:1D:A5:68:98:8B", "OBDII")
    val wifi = Adapter(WifiAddress.DEFAULT.key, "Wi-Fi adapter 192.168.0.10:35000")
    val usb = Adapter(UsbAdapter.keyFor(0x0403, 0x6015), "OBDLink SX (USB)")
    fun decide(saved: Adapter?, enabled: Boolean = true, permission: Boolean = true, btOn: Boolean = true,
               paired: Set<String> = setOf("00:1d:a5:68:98:8b"), offline: Boolean = true, onWifi: Boolean = true,
               plugged: Set<String> = setOf(usb.address)) =
        AutoConnect.decide(enabled, saved, permission, btOn, paired, offline, onAdapterWifi = onWifi, usbPlugged = plugged)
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
    check("USB: connects when plugged in", decide(usb) == Decision.Connect(usb.address) && (decide(usb) as Decision.Connect).usb)
    check("USB: not plugged in", decide(usb, plugged = emptySet()) == Decision.Wait(Skip.USB_NOT_PLUGGED_IN))
    check("USB: another USB cable plugged in doesn't count",
        decide(usb, plugged = setOf(UsbAdapter.keyFor(0x1A86, 0x7523))) == Decision.Wait(Skip.USB_NOT_PLUGGED_IN))
    check("USB: Bluetooth and Wi-Fi don't matter",
        decide(usb, btOn = false, permission = false, paired = emptySet(), onWifi = false) == Decision.Connect(usb.address))
    check("USB: still waits while busy or turned off",
        decide(usb, offline = false) == Decision.Wait(Skip.BUSY) && decide(usb, enabled = false) == Decision.Wait(Skip.DISABLED))
    check("USB: a plugged-in cable doesn't make a Bluetooth adapter connect", decide(bt, btOn = false) == Decision.Wait(Skip.BLUETOOTH_OFF))
    check("adapter knows it's USB", usb.usb && !bt.usb && !wifi.usb && wifi.wifi != null && usb.wifi == null && usb.ble == null)
}

/** Auto-connect with several saved cars: which adapters, in what order, how many, and forgetting. */
private fun multiCarChecks() {
    val a = "00:1D:A5:68:98:8B" // car A's Bluetooth adapter
    val b = "00:1D:A5:11:22:33" // car B's
    val c = "00:1D:A5:44:55:66" // car C's
    val wifiKey = WifiAddress.DEFAULT.key
    val usbKey = UsbAdapter.keyFor(0x0403, 0x6015)
    val bleKey = BleUart.keyFor("C0:FF:EE:00:00:01")
    val names = mapOf(a to "OBDII", b to "Vgate", c to "Veepeak", wifiKey to "Wi-Fi adapter 192.168.0.10:35000",
        usbKey to "OBDLink SX (USB)", bleKey to "IOS-Vlink (Bluetooth LE)")
    fun nameOf(key: String) = names[key] ?: "?"
    fun car(key: String?, used: Long) = AutoConnect.CarAdapter(key, used)
    fun keys(list: List<Adapter>) = list.map { it.address }
    fun candidates(current: AutoConnect.CarAdapter?, last: Adapter?, cars: List<AutoConnect.CarAdapter>, forgotten: Set<String> = emptySet()) =
        AutoConnect.candidates(current, last, cars, forgotten, ::nameOf)
    val carA = car(a, 300); val carB = car(b, 200); val carC = car(c, 100)
    val lastA = Adapter(a, "OBDII")

    // ordering
    check("multi: current car's adapter first, then the last one, then the rest by use",
        keys(candidates(carB, lastA, listOf(carC, carA, carB))) == listOf(b, a, c))
    check("multi: choosing a car offline makes its adapter the first try",
        keys(candidates(carA, lastA, listOf(carA, carB, carC))).first() == a &&
            keys(candidates(carC, lastA, listOf(carA, carB, carC))).first() == c)
    check("multi: other cars most recently used first, whatever order they come in",
        keys(candidates(null, null, listOf(carC, carA, carB))) == listOf(a, b, c))
    check("multi: the last adapter keeps its own name, the others are named by nameOf",
        candidates(carB, Adapter(a, "OBDII old name"), listOf(carA, carB)).map { it.name } == listOf("Vgate", "OBDII old name"))

    // edge cases
    check("multi: no cars, no adapter: nothing to try", candidates(null, null, emptyList()).isEmpty())
    check("multi: no cars: just the last adapter, as before", keys(candidates(null, lastA, emptyList())) == listOf(a))
    check("multi: cars without an adapter add nothing",
        keys(candidates(car(null, 900), lastA, listOf(car(null, 900), car(null, 5)))) == listOf(a) &&
            candidates(car(null, 1), null, listOf(car(null, 1))).isEmpty())
    check("multi: two cars sharing an adapter: tried once",
        keys(candidates(car(a, 300), lastA, listOf(car(a, 300), car(a, 200), carB))) == listOf(a, b))
    check("multi: the same Bluetooth address in other letters counts once (as the last adapter, with its name)",
        candidates(car(a.lowercase(), 300), lastA, listOf(car(a.lowercase(), 300))) == listOf(lastA))
    check("multi: a blank key isn't an adapter", candidates(car("", 1), null, listOf(car(" ", 2))).isEmpty())

    // forgetting
    val forgotten = AutoConnect.afterForget(emptySet(), a, listOf(a, b, null))
    check("forget: the last adapter and every car's are forgotten", forgotten == setOf(a, b))
    check("forget: auto-connect then has nothing to try", candidates(carA, null, listOf(carA, carB), forgotten).isEmpty())
    check("forget: an adapter that connects again comes back, the others stay forgotten",
        keys(candidates(carA, lastA, listOf(carA, carB), AutoConnect.afterRemember(forgotten, a))) == listOf(a))
    check("forget: remembering ignores letter case", AutoConnect.afterRemember(setOf(a.lowercase(), b), a) == setOf(b))
    check("forget: a car's new adapter isn't forgotten", keys(candidates(car(c, 400), null, listOf(car(c, 400), carB), forgotten)) == listOf(c))
    check("forget: nothing remembered, no cars: still a valid (empty) set", AutoConnect.afterForget(emptySet(), null, emptyList()).isEmpty())
    check("forget: matched in any letter case", candidates(carA, null, listOf(carA), setOf(a.lowercase())).isEmpty())

    // the plan: availability, the try cap and the reasons
    val all = listOf(Adapter(a, "OBDII"), Adapter(b, "Vgate"), Adapter(wifiKey, "Wi-Fi"), Adapter(usbKey, "USB"), Adapter(c, "Veepeak"))
    fun plan(candidates: List<Adapter>, enabled: Boolean = true, permission: Boolean = true, btOn: Boolean = true,
             paired: Set<String> = setOf(a, b, c), offline: Boolean = true, onWifi: Boolean = true,
             plugged: Set<String> = setOf(usbKey), maxTries: Int = AutoConnect.MAX_TRIES) =
        AutoConnect.plan(enabled, candidates, permission, btOn, paired, offline, { onWifi }, plugged, maxTries)
    check("plan: tries at most ${AutoConnect.MAX_TRIES}, in order",
        plan(all).tries.map { it.address } == listOf(a, b, wifiKey) && plan(all).wait == null)
    check("plan: a cap of 1 tries only the first", keys(plan(all, maxTries = 1).tries) == listOf(a))
    check("plan: an adapter no longer paired is skipped, without costing a try",
        plan(all, paired = setOf(b, c)).let { p -> keys(p.tries) == listOf(b, wifiKey, usbKey) && p.skipped == listOf(all[0] to Skip.NOT_PAIRED) })
    check("plan: Wi-Fi and USB follow today's rules",
        plan(all, onWifi = false, plugged = emptySet()).let { p ->
            keys(p.tries) == listOf(a, b, c) && p.skipped.map { it.second } == listOf(Skip.NO_WIFI, Skip.USB_NOT_PLUGGED_IN) })
    check("plan: the Wi-Fi rule is asked for that adapter's address",
        AutoConnect.plan(true, listOf(Adapter(wifiKey, "Wi-Fi")), true, true, emptySet(), true, { it == WifiAddress.DEFAULT }).tries.size == 1)
    check("plan: Bluetooth off: only Wi-Fi and USB",
        keys(plan(all, btOn = false).tries) == listOf(wifiKey, usbKey))
    check("plan: a Bluetooth LE adapter is tried without pairing",
        keys(plan(listOf(Adapter(bleKey, "Vlink")), paired = emptySet()).tries) == listOf(bleKey))
    check("plan: nothing reachable: waits, with the first adapter's reason",
        plan(all.take(2), paired = emptySet()).let { p -> p.tries.isEmpty() && p.wait == Skip.NOT_PAIRED && p.skipped.size == 2 })
    check("plan: turned off, busy, or no adapters: waits",
        plan(all, enabled = false).wait == Skip.DISABLED && plan(all, offline = false).wait == Skip.BUSY &&
            plan(emptyList()).wait == Skip.NO_SAVED_ADAPTER && plan(all, offline = false).tries.isEmpty())
    check("plan: a cap below 1 is refused",
        try { plan(all, maxTries = 0); false } catch (e: IllegalArgumentException) { true })

    check("plan: candidates past the cap are listed as not tried",
        keys(plan(all).beyondCap) == listOf(usbKey, c) && plan(all.take(2)).beyondCap.isEmpty())

    // one run, from adapter to adapter
    val three = all.take(3)
    val cutoff = AutoConnect.NEW_TRY_CUTOFF_MS
    AutoConnect.Run(three, 0).let { run ->
        check("run: starts with the first adapter", run.next() == three[0])
        check("run: a failure moves to the next", run.failed("timeout", 1_000) == AutoConnect.Run.Step.TryNext(three[1]))
        check("run: then the third", run.failed("timeout", 2_000) == AutoConnect.Run.Step.TryNext(three[2]))
        check("run: all three failed: one detail naming them, the last reason",
            run.failed("socket closed", 3_000) == AutoConnect.Run.Step.GiveUp(
                "Couldn't connect automatically: socket closed. Tried OBDII, Vgate and Wi-Fi.", emptyList()))
    }
    AutoConnect.Run(three, 0).let { run ->
        run.next()
        check("run: out of time with tries left: gives up, the rest not tried",
            run.failed("timeout", cutoff) == AutoConnect.Run.Step.GiveUp("Couldn't connect automatically: timeout.", three.drop(1)))
    }
    AutoConnect.Run(three, 0).let { run ->
        run.next()
        check("run: just inside the time: the next one", run.failed("timeout", cutoff - 1) == AutoConnect.Run.Step.TryNext(three[1]))
        check("run: an adapter gone since the plan counts as a try",
            run.failed("Vgate isn't paired or Bluetooth is off", cutoff - 1) == AutoConnect.Run.Step.TryNext(three[2]))
    }
    AutoConnect.Run(emptyList(), 0).let { run ->
        check("run: nothing to try: no first adapter, and a failure gives up plainly",
            run.next() == null && run.failed("x", 0) == AutoConnect.Run.Step.GiveUp("Couldn't connect automatically: x.", emptyList()))
    }
    AutoConnect.Run(listOf(Adapter(a, "OBDII")), 0).let { run ->
        run.next()
        check("run: a single adapter says what it always said",
            run.failed("read failed", 10) == AutoConnect.Run.Step.GiveUp("Couldn't connect automatically: read failed.", emptyList()))
    }

    // time, failure text and names
    check("failure: two adapters with the same name are named once",
        AutoConnect.failureDetail("timeout", listOf("OBDII", "OBDII")) == "Couldn't connect automatically: timeout. Tried OBDII.")
    check("time: another try within the cut-off, none after",
        AutoConnect.mayTryAnother(1_000, 1_000 + AutoConnect.NEW_TRY_CUTOFF_MS - 1) &&
            !AutoConnect.mayTryAnother(1_000, 1_000 + AutoConnect.NEW_TRY_CUTOFF_MS))
    check("failure: one adapter says what it always said",
        AutoConnect.failureDetail("read failed", listOf("OBDII")) == "Couldn't connect automatically: read failed." &&
            AutoConnect.failureDetail("read failed", emptyList()) == "Couldn't connect automatically: read failed.")
    check("failure: several adapters are named",
        AutoConnect.failureDetail("timeout", listOf("OBDII", "Vgate")) == "Couldn't connect automatically: timeout. Tried OBDII and Vgate." &&
            AutoConnect.failureDetail("timeout", listOf("OBDII", "Vgate", "IOS-Vlink (Bluetooth LE)")) ==
            "Couldn't connect automatically: timeout. Tried OBDII, Vgate and IOS-Vlink (Bluetooth LE).")
    check("failure: a plain reason is shown as it is, after the prefix",
        AutoConnect.failureDetail(ConnectFailure.CAR_SILENT, listOf("OBDII")) == "${AutoConnect.FAILURE_PREFIX} ${ConnectFailure.CAR_SILENT}" &&
            AutoConnect.FAILURE_PREFIX == "Couldn't connect automatically:")
    check("name: from the kind when none was kept",
        AutoConnect.fallbackName(wifiKey) == "Wi-Fi adapter 192.168.0.10:35000" && AutoConnect.fallbackName(usbKey) == "USB adapter" &&
            AutoConnect.fallbackName(bleKey) == "Adapter (Bluetooth LE)")
    check("name: a paired Bluetooth adapter's name, else its address",
        AutoConnect.fallbackName(a, "OBDII") == "OBDII" && AutoConnect.fallbackName(a, null) == "Bluetooth adapter $a" &&
            AutoConnect.fallbackName(a, " ") == "Bluetooth adapter $a")
}

private fun usbChecks() {
    check("USB key: vendor and product in hex", UsbAdapter.keyFor(0x0403, 0x6015) == "usb:0403:6015")
    check("USB key: recognised, and not confused with other kinds",
        UsbAdapter.isKey("usb:0403:6015") && !UsbAdapter.isKey("00:1D:A5:68:98:8B") && !UsbAdapter.isKey(WifiAddress.DEFAULT.key) &&
            !UsbAdapter.isKey(null) && !UsbAdapter.isKey(BleUart.keyFor("00:1D:A5:68:98:8B")))
    check("USB name: the cable's own name", UsbAdapter.displayName(" OBDLink SX ", "FTDI") == "OBDLink SX (USB)")
    check("USB name: the chip when the cable gives none", UsbAdapter.displayName(null, "CH340") == "USB adapter (CH340)" &&
        UsbAdapter.displayName("  ", "CH340") == UsbAdapter.displayName(null, "CH340"))
    check("USB chip names", UsbAdapter.chipName("FtdiSerialDriver") == "FTDI" && UsbAdapter.chipName("Ch34xSerialDriver") == "CH340" &&
        UsbAdapter.chipName("Cp21xxSerialDriver") == "CP210x" && UsbAdapter.chipName("ProlificSerialDriver") == "PL2303" &&
        UsbAdapter.chipName("CdcAcmSerialDriver") == "USB serial")
    check("USB speed: ELM327 and OBDLink answers count", UsbAdapter.answersAsAdapter("ATI\rELM327 v1.5\r\r>") &&
        UsbAdapter.answersAsAdapter("STN1110 r4.2.0"))
    check("USB speed: garbage or nothing doesn't", !UsbAdapter.answersAsAdapter("\u0000\u00F8x~?") && !UsbAdapter.answersAsAdapter(""))
    check("USB speeds: the ELM327 default first, no repeats", UsbAdapter.BAUD_RATES.first() == 38_400 &&
        UsbAdapter.BAUD_RATES.distinct() == UsbAdapter.BAUD_RATES && 115_200 in UsbAdapter.BAUD_RATES)
}

/**
 * A USB cable's adapter for [BaudProbe], on a pretend clock. At its own [rate] it answers like an ELM327:
 * "ATI" gets its name, a bare CR repeats [lastCommand] (a cable keeps it between sessions), anything else
 * "?". At another speed what it receives is junk left in its line, and what it sends is garbage.
 */
private class SimCable(
    val rate: Int,
    var lastCommand: String = "",
    val silent: Boolean = false,
    val chatty: Boolean = false,
    val name: String = "ELM327 v1.5",
    /** Puts a NUL byte before each reply, as some clones do. */
    val nul: Boolean = false,
    /** Echo on (the power-up default): sends each command back before its reply. */
    val echo: Boolean = false,
    /** Left searching for a protocol by the last session: the first command interrupts it ("STOPPED"). */
    var searching: Boolean = false,
) : BaudProbe.Port {
    var clockNs = 0L
    var current = 0
    val sentAt = mutableListOf<Int>()
    private val out = ArrayDeque<Byte>()
    private val line = StringBuilder()

    override fun setRate(rate: Int) { current = rate }
    override fun write(bytes: ByteArray) {
        sentAt += current
        if (silent) return
        if (current != rate) {
            line.append("\u00ff") // what it heard was junk, and it stays in its line
            "\u00f8\u00e0\u0000~".forEach { out.addLast(it.code.toByte()) }
            return
        }
        for (b in bytes) {
            val c = b.toInt().toChar()
            if (echo) out.addLast(b) // each character goes back as it arrives
            if (c != '\r') { line.append(c); continue }
            val cmd = line.toString().ifEmpty { lastCommand }
            line.clear()
            val reply = when {
                searching -> "STOPPED".also { searching = false }
                cmd == "ATI" -> name
                cmd.isEmpty() -> "?"
                cmd == lastCommand && cmd.startsWith("01") -> "410C1AF8"
                else -> "?"
            }
            if (cmd.isNotEmpty()) lastCommand = cmd
            val text = (if (nul) "\u0000" else "") + "$reply\r\r>"
            text.forEach { out.addLast(it.code.toByte()) }
        }
    }
    override fun read(buf: ByteArray, timeoutMs: Int): Int {
        if (chatty && current == rate) "410C1AF8\r".forEach { out.addLast(it.code.toByte()) }
        if (out.isEmpty()) { clockNs += timeoutMs * 1_000_000L; return 0 }
        var n = 0
        while (n < buf.size && out.isNotEmpty()) buf[n++] = out.removeFirst()
        clockNs += 1_000_000L
        return n
    }
}

private fun probeChecks() {
    fun probe(cable: SimCable, aborted: () -> Boolean = { false }) = BaudProbe(cable, aborted, {}, { cable.clockNs })
    SimCable(38_400).let { c ->
        check("USB speed: found at the ELM327 default", probe(c).find() == 38_400 && c.sentAt == listOf(38_400))
    }
    SimCable(115_200).let { c ->
        val found = probe(c).find()
        check("USB speed: an OBDLink cable is found at 115200 after garbage at 38400", found == 115_200)
        check("USB speed: garbage isn't asked twice", c.sentAt.count { it == 38_400 } == 1)
    }
    SimCable(38_400, lastCommand = "010C").let { c ->
        check("USB speed: a cable used before (it repeats its last command on a bare CR) is still found",
            probe(c).find() == 38_400)
    }
    SimCable(9_600).let { c ->
        check("USB speed: leftovers from wrong speeds get a second ATI", probe(c).find() == 9_600)
    }
    SimCable(115_200, name = "STN1110 r4.2.0").let { c ->
        check("USB speed: an STN chip counts", probe(c).find() == 115_200)
    }
    SimCable(38_400, silent = true).let { c ->
        check("USB speed: a silent device gives none, every speed tried once",
            probe(c).find() == null && c.sentAt == UsbAdapter.BAUD_RATES)
        check("USB speed: giving up on a silent device takes under 6 s", c.clockNs < 6_000_000_000L)
    }
    SimCable(38_400, chatty = true).let { c ->
        val start = c.clockNs
        probe(c).find()
        check("USB speed: an adapter that never stops sending can't hold the probe up", c.clockNs - start < 10_000_000_000L)
    }
    SimCable(115_200).let { c ->
        var calls = 0
        val error = try { probe(c) { ++calls > 3 }.find(); null } catch (e: java.io.IOException) { e.message }
        check("USB speed: an abort part-way stops it", error == "Connection cancelled" && 500_000 !in c.sentAt)
    }
    SimCable(9_600, nul = true).let { c ->
        check("USB speed: a clone that sends NUL bytes is still found after leftovers", probe(c).find() == 9_600)
    }
    SimCable(115_200, echo = true).let { c ->
        check("USB speed: echo on (the power-up default) is still found", probe(c).find() == 115_200)
    }
    SimCable(38_400, searching = true).let { c ->
        check("USB speed: an adapter still searching from the last session (STOPPED) is found", probe(c).find() == 38_400)
    }
    check("USB reply: complete once the name and a prompt after it have come",
        BaudProbe.isComplete("ELM327 v1.5\r\r>") && !BaudProbe.isComplete(">ELM327 v1.5") && !BaudProbe.isComplete("?\r\r>"))
    check("USB reply: readable means plain text with a prompt",
        BaudProbe.isReadable("?\r\r>") && !BaudProbe.isReadable("\u00f8\u00e0>") && !BaudProbe.isReadable(""))
}

private fun connectionChecks() {
    val log = { _: String -> }
    FakeAdapter().use { fake ->
        val link = WifiElm327Connection(log)
        link.connect(WifiAddress("127.0.0.1", fake.port))
        check("connects and sets the adapter up", link.isConnected && link.protocol == "6" && link.isCan && link.elmVersion == "ELM327 v1.5")
        check("set-up starts with a reset and echo off", fake.sent().take(2) == listOf("ATZ", "ATE0"))
        check("a request gets its reply", link.send("010C") == "410C1AF8")
        link.close()
        check("closed", !link.isConnected && link.protocol == "?")
        check("sending after close fails", try { link.send("010C"); false } catch (e: IOException) { true })
    }

    FakeAdapter(carAnswer = "NO DATA").use { fake ->
        val logged = java.util.Collections.synchronizedList(mutableListOf<String>())
        val link = WifiElm327Connection({ logged += it })
        val started = System.currentTimeMillis()
        val error = try { link.connect(WifiAddress("127.0.0.1", fake.port)); null } catch (e: IOException) { e.message }
        check("car not answering: says the adapter answered but the car didn't", error == ConnectFailure.CAR_SILENT)
        check("car not answering: the raw reply is in the log, not the message",
            error?.contains("NO DATA") == false && logged.any { it.contains("0100") && it.contains("NO DATA") })
        val released = !link.isConnected && fake.clientGone.await(5, TimeUnit.SECONDS)
        check("car not answering: socket released", released)
        if (error != ConnectFailure.CAR_SILENT || !released)
            println("      got: $error after ${System.currentTimeMillis() - started} ms; connected ${link.isConnected}; " +
                "sent ${fake.sent()}; protocol ${link.protocol}, ${link.elmVersion}")
    }

    FakeAdapter(silent = true).use { fake ->
        // the adapter accepted but never answers ATZ: a cancel during set-up stops it and lets go
        val link = WifiElm327Connection(log)
        // only once the adapter has the connection: a fixed delay could cancel before it's made (cold JVM)
        thread { if (fake.clientCame.await(5, TimeUnit.SECONDS)) Thread.sleep(200); link.abort() }
        val started = System.currentTimeMillis()
        val error = try { link.connect(WifiAddress("127.0.0.1", fake.port)); null } catch (e: IOException) { e.message }
        check("cancel during set-up", error == "Connection cancelled" && System.currentTimeMillis() - started < 2000)
        check("cancel during set-up: socket released", fake.clientGone.await(2, TimeUnit.SECONDS))
    }

    val closedPort = ServerSocket(0).use { it.localPort } // nothing listens there now
    val refusedLog = mutableListOf<String>()
    val refused = try { WifiElm327Connection({ refusedLog += it }).connect(WifiAddress("127.0.0.1", closedPort)); null } catch (e: IOException) { e.message }
    check("nothing listening: says where and what to check", refused?.contains("127.0.0.1:$closedPort") == true && refused.contains("adapter's Wi-Fi"))
    check("nothing listening: the phone couldn't reach the adapter, with Java's own words only in the log",
        refused == WifiElm327Connection.unreachable(WifiAddress("127.0.0.1", closedPort)) && refusedLog.any { it.contains("failed:") })

    // a connect that would wait (an address nothing answers) is cancelled at once; no network needed
    val link = WifiElm327Connection(log, HangingFactory)
    val started = System.currentTimeMillis()
    thread { Thread.sleep(300); link.abort() }
    val cancelled = try { link.connect(WifiAddress.DEFAULT); null } catch (e: IOException) { e.message }
    val took = System.currentTimeMillis() - started
    check("cancel stops a waiting connect", cancelled == "Connection cancelled" && took < 3000)

    // a factory that can't make a socket (the Wi-Fi went away): the helpful message, not the raw one
    val noSocket = object : SocketFactory() {
        override fun createSocket(): Socket = throw IOException("Binding socket to network 100 failed: ENONET")
        override fun createSocket(host: String?, port: Int) = throw UnsupportedOperationException()
        override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int) = throw UnsupportedOperationException()
        override fun createSocket(host: InetAddress?, port: Int) = throw UnsupportedOperationException()
        override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int) = throw UnsupportedOperationException()
    }
    val goneLog = mutableListOf<String>()
    val gone = try { WifiElm327Connection({ goneLog += it }, noSocket).connect(WifiAddress.DEFAULT); null } catch (e: IOException) { e.message }
    check("Wi-Fi gone while connecting: says what to check", gone?.contains("adapter's Wi-Fi") == true)
    check("Wi-Fi gone while connecting: Android's message goes to the log, not the reason",
        gone?.contains("ENONET") == false && goneLog.any { it.contains("ENONET") })
    setupStepChecks()
    obdOnUdsConnectionChecks()
}

/** Connecting to a car on OBD on UDS (SAE J1979-2), and that a classic car's connection is as before. */
private fun obdOnUdsConnectionChecks() {
    val log = { _: String -> }
    FakeAdapter().use { fake ->
        val link = WifiElm327Connection(log)
        link.connect(WifiAddress("127.0.0.1", fake.port))
        check("classic car: only 0100 between ATSP0 and ATDPN, nothing asked in UDS",
            fake.sent().dropWhile { it != "ATSP0" }.takeWhile { it != "ATDPN" } == listOf("ATSP0", "0100") &&
                ObdOnUds.SUPPORT_REQUEST !in fake.sent() && !link.usesObdOnUds)
        link.close()
    }
    FakeAdapter(carAnswer = "SEARCHING...\rUNABLE TO CONNECT", udsProtocol = "6").use { fake ->
        val link = WifiElm327Connection(log)
        link.connect(WifiAddress("127.0.0.1", fake.port))
        check("OBD on UDS: the search finds nothing, 22 F400 answers on protocol 6: connected",
            link.isConnected && link.usesObdOnUds && link.protocol == "6" && link.isCan)
        check("OBD on UDS: left on that protocol, not put back on automatic search",
            fake.sent().dropWhile { it != "0100" }.takeWhile { it != "ATDPN" } == listOf("0100", "ATSP6", ObdOnUds.SUPPORT_REQUEST))
        check("OBD on UDS: classic requests then go out as UDS through the app's link",
            ObdOnUds.linkFor(link, log).send("0100") == "4100BE1FA813" && fake.sent().last() == ObdOnUds.SUPPORT_REQUEST)
        link.close()
    }
    FakeAdapter(carAnswer = "7F0111", udsProtocol = "0").use { fake ->
        val link = WifiElm327Connection(log)
        link.connect(WifiAddress("127.0.0.1", fake.port))
        check("OBD on UDS: 0100 refused on the protocol found, 22 F400 answered there",
            link.usesObdOnUds && "ATSP6" !in fake.sent() && fake.sent().count { it == ObdOnUds.SUPPORT_REQUEST } == 1)
        link.close()
    }
    FakeAdapter(carAnswer = "NO DATA", udsProtocol = "6", chip = FakeChip(silentTo = setOf("ATDPN"))).use { fake ->
        val link = WifiElm327Connection(log)
        link.timing = Elm327Link.Timing(settingMs = 250, settlePauseMs = 20, resetMs = 300, protocolMs = 400)
        val error = try { link.connect(WifiAddress("127.0.0.1", fake.port)); null } catch (e: IOException) { e.message }
        check("OBD on UDS found but ATDPN unanswered: the adapter stopped (the car did answer), not a connection that reads nothing",
            error == ConnectFailure.ADAPTER_STOPPED && !link.isConnected)
    }
    FakeAdapter(chip = FakeChip(deafAfter = "ATZ")).use { fake ->
        // accepts the connection but never answers anything: set-up runs on timeouts down to 0100
        val link = WifiElm327Connection(log)
        link.timing = Elm327Link.Timing(settingMs = 150, settlePauseMs = 20, resetMs = 200, protocolMs = 200, searchMs = 300)
        val error = try { link.connect(WifiAddress("127.0.0.1", fake.port)); null } catch (e: IOException) { e.message }
        check("a mute adapter: says the adapter didn't answer, without trying the OBD on UDS probes",
            error == ConnectFailure.ADAPTER_SILENT && "0100" in fake.sent() && "ATSP6" !in fake.sent() &&
                ObdOnUds.SUPPORT_REQUEST !in fake.sent())
    }
    FakeAdapter(carAnswer = "NO DATA").use { fake ->
        val link = WifiElm327Connection(log)
        val error = try { link.connect(WifiAddress("127.0.0.1", fake.port)); null } catch (e: IOException) { e.message }
        check("no car at all: still the clear error, after trying the CAN protocols, back on automatic search",
            error == ConnectFailure.CAR_SILENT && fake.sent().filter { it.startsWith("ATSP") } ==
                listOf("ATSP0", "ATSP6", "ATSP7", "ATSP8", "ATSP9", "ATSP0"))
    }
}

fun main() {
    wifiChecks()
    networkChecks()
    autoConnectChecks()
    multiCarChecks()
    usbChecks()
    probeChecks()
    connectionChecks()
    bleChecks(::check)
    chipRuleChecks(::check)
    formatGuardChecks(::check)
    chipConnectionChecks(::check)
    slowAdapterChecks(::check)
    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}

/**
 * A minimal adapter on a local socket that answers each command with [answer]; null hangs up instead
 * (an adapter that drops out, or reboots, at that command).
 */
private class ScriptedAdapter(private val answer: (String) -> String?) : AutoCloseable {
    private val server = ServerSocket(0)
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true) {
            try {
                server.accept().use { s ->
                    val inp = s.getInputStream(); val out = s.getOutputStream()
                    val line = StringBuilder()
                    while (true) {
                        val c = inp.read()
                        if (c < 0) return@thread
                        if (c.toChar() != '\r') { line.append(c.toChar()); continue }
                        val reply = answer(line.toString()) ?: return@thread
                        line.clear()
                        out.write("$reply\r\r>".toByteArray()); out.flush()
                    }
                }
            } catch (e: IOException) {
                // the check closed the server: nothing more to answer
            }
        }
    }

    override fun close() = server.close()
}

/** A plain reason for each step of connecting (#66): which one failed, never a raw reply or exception text. */
private fun setupStepChecks() {
    /** The connect's error message (marked when it isn't a plain one) and the log, connecting to [adapter]. */
    fun connect(adapter: ScriptedAdapter): Pair<String?, List<String>> {
        val logged = java.util.Collections.synchronizedList(mutableListOf<String>())
        val link = WifiElm327Connection({ logged += it })
        val error = try { link.connect(WifiAddress("127.0.0.1", adapter.port)); null } catch (e: IOException) {
            (if (e is ConnectFailedException) "" else "not plain: ") + e.message
        }
        link.close()
        return error to logged.toList()
    }
    fun answerOrHangUp(cmd: String, hangUpAt: String) = when {
        cmd == hangUpAt -> null
        cmd == "ATZ" || cmd == "ATI" -> "ELM327 v1.5"
        cmd == "0100" -> "4100BE3EB813"
        cmd == "ATDPN" -> "A6"
        cmd.startsWith("AT") -> "OK"
        else -> "?"
    }

    ScriptedAdapter { answerOrHangUp(it, hangUpAt = "ATDPN") }.use { a ->
        val (error, logged) = connect(a)
        check("set-up: the car answered, then the adapter dropped out: says so", error == ConnectFailure.ADAPTER_DROPPED)
        check("set-up: the raw error is in the log", logged.any { it.startsWith("Set-up stopped:") })
    }
    ScriptedAdapter { answerOrHangUp(it, hangUpAt = "ATL0") }.use { a ->
        check("set-up: the adapter answered, then stopped before the car was asked: says so",
            connect(a).first == ConnectFailure.ADAPTER_STOPPED)
    }
    ScriptedAdapter { if (it == "ATE0") "?" else answerOrHangUp(it, hangUpAt = "") }.use { a ->
        val (error, logged) = connect(a)
        check("set-up: a device that won't turn echo off isn't an OBD adapter, without the command in the message",
            error == ConnectFailure.NOT_AN_ADAPTER && logged.any { it.contains("ATE0") })
    }
    ScriptedAdapter { if (it == "0100") "SEARCHING...\rUNABLE TO CONNECT" else answerOrHangUp(it, hangUpAt = "") }.use { a ->
        val (error, logged) = connect(a)
        check("set-up: UNABLE TO CONNECT says the car didn't answer; the reply is only in the log",
            error == ConnectFailure.CAR_SILENT && logged.any { it.contains("UNABLE TO CONNECT") })
    }

    ScriptedAdapter { null }.use { a ->
        check("set-up: an adapter that hangs up before any reply didn't answer", connect(a).first == ConnectFailure.ADAPTER_SILENT)
    }
    // a cancel while the adapter is being set up is a cancel, not a failure step
    val released = CountDownLatch(1)
    ScriptedAdapter { cmd -> if (cmd == "ATZ") { released.await(5, TimeUnit.SECONDS); null } else "OK" }.use { a ->
        val link = WifiElm327Connection({})
        thread { Thread.sleep(300); link.abort(); released.countDown() }
        val error = try { link.connect(WifiAddress("127.0.0.1", a.port)); null } catch (e: IOException) { e }
        check("set-up: a cancel during set-up stays a cancel", error != null && error !is ConnectFailedException &&
            error.message == "Connection cancelled")
    }

    // the steps in words, and what the controller shows for each kind of failure
    check("steps: nothing from the adapter, the adapter only, the car too",
        ConnectFailure.duringSetup(adapterAnswered = false, carAnswered = false) == ConnectFailure.ADAPTER_SILENT &&
            ConnectFailure.duringSetup(adapterAnswered = true, carAnswered = false) == ConnectFailure.ADAPTER_STOPPED &&
            ConnectFailure.duringSetup(adapterAnswered = true, carAnswered = true) == ConnectFailure.ADAPTER_DROPPED)
    check("steps: no answer to 0100 from a silent adapter blames the adapter, not the car",
        ConnectFailure.carSilent(adapterAnswered = false) == ConnectFailure.ADAPTER_SILENT &&
            ConnectFailure.carSilent(adapterAnswered = true) == ConnectFailure.CAR_SILENT)
    check("reason: a plain failure keeps its sentence",
        ConnectFailure.reasonFor(ConnectFailedException("The USB adapter isn't plugged in."), linkOpened = false) ==
            "The USB adapter isn't plugged in.")
    check("reason: an I/O error once the link was open says the adapter dropped out, never the raw text",
        ConnectFailure.reasonFor(IOException("read failed, socket might closed or timeout, read ret: -1"), linkOpened = true) ==
            ConnectFailure.ADAPTER_DROPPED)
    check("reason: an unexpected error points to the log, before or after the link was open",
        ConnectFailure.reasonFor(IllegalStateException("boom"), linkOpened = false) == ConnectFailure.UNKNOWN &&
            ConnectFailure.reasonFor(IllegalStateException("boom"), linkOpened = true) == ConnectFailure.UNKNOWN &&
            ConnectFailure.reasonFor(IOException("read failed"), linkOpened = false) == ConnectFailure.UNKNOWN)
    val all = listOf(ConnectFailure.BLUETOOTH_UNREACHABLE, ConnectFailure.ADAPTER_SILENT, ConnectFailure.ADAPTER_STOPPED,
        ConnectFailure.NOT_AN_ADAPTER, ConnectFailure.CAR_SILENT, ConnectFailure.ADAPTER_DROPPED, ConnectFailure.UNKNOWN,
        WifiElm327Connection.unreachable(WifiAddress.DEFAULT))
    val raw = Regex("""Reply was|\bAT[A-Z]|NO DATA|Exception|socket|ret:""")
    check("wording: every reason is a sentence without commands, replies or exception text",
        all.all { it.first().isUpperCase() && it.last() in ".?!" && !raw.containsMatchIn(it) })
    check("sentence: a full stop, nothing added to one that has it, and a name keeps its small letter",
        ConnectFailure.sentence(" The USB adapter isn't plugged in ") == "The USB adapter isn't plugged in." &&
            ConnectFailure.sentence("vLinker MC+ isn't paired") == "vLinker MC+ isn't paired." &&
            ConnectFailure.sentence("Is it on?") == "Is it on?" && ConnectFailure.sentence("") == "")
}
