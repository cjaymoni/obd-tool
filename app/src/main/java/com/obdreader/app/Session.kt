package com.obdreader.app

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/**
 * Connection state that must outlive the screen. When the theme changes (or the phone
 * switches light/dark), Android rebuilds the Activity; keeping the link here means the
 * adapter connection, codes and log are not lost.
 */
object Session {
    /** One background thread: every adapter command goes through it, so commands never overlap. */
    val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()

    @Volatile var link: ObdLink? = null
    @Volatile var isDemo = false
    @Volatile var supported: Set<Int> = emptySet()
    @Volatile var activePids: List<Pid> = emptyList()
    @Volatile var liveOn = false

    /** Wi-Fi bridge (null when never started). bridgeBusy = a laptop is connected right now. */
    @Volatile var bridge: BridgeServer? = null
    @Volatile var bridgeBusy = false
    @Volatile var onBridge: (() -> Unit)? = null

    fun stopBridge() { bridge?.stop() }

    /** [vin] before it has been read, and when the car has none. */
    const val VIN_UNKNOWN = "—"
    const val VIN_NOT_REPORTED = "Not reported by this car"
    @Volatile var vin = VIN_UNKNOWN
    var battery = "—"
    var tab = 0
    /** Check-engine light: (on?, stored count, pending count); on = null when unknown */
    var mil: Triple<Boolean?, Int, Int> = Triple(null, 0, 0)
    /** Last scan result (stored, pending), or null if never scanned this connection */
    var codes: Pair<List<String>, List<String>>? = null

    /** Vehicle tab: (label, value) rows from status PIDs */
    var info: List<Pair<String, String>> = emptyList()
    /** Readiness monitors (diesel?, monitors), null until read */
    var readiness: Pair<Boolean, List<Readiness.Monitor>>? = null
    /** Freeze frame as read: the code that caused it and metric numbers; null until read. */
    @Volatile var freezeFrame: FreezeFrame? = null
    /**
     * Freeze frame for display: (code that caused it, (label, value) rows), null until read. The values
     * are formatted in the chosen [Units] each time this is read, so they follow a change of units.
     */
    val freeze: Pair<String?, List<Pair<String, String>>>?
        get() = freezeFrame?.let { f -> f.code to f.values.map { (p, v) -> p.label to Units.live(p, v).text } }
    /** Mode 09 results: (label, value) */
    var ecu: List<Pair<String, String>> = emptyList()
    /** Permanent codes (mode 0A) from the last scan */
    var permanent: List<String> = emptyList()
    /** Every code from the last emissions scan (Mode 03 / 07 / 0A) with its kind and the module it came from */
    @Volatile var dtcList: List<Dtc> = emptyList()
    /**
     * The last read of every computer ([ObdController.scanAllComputers]): how each answered and its codes
     * ([Dtc.Source.UDS]), as of that read (an emissions scan or clear since then drops the engine range's, see
     * [AllComputers.Scan.afterEmissionsScan]); null = not read. Kept apart from [dtcList] on purpose.
     */
    @Volatile var computerScan: AllComputers.Scan? = null
    /** Modules (ECUs) that answer OBD requests, found when connecting */
    var modules: List<Module> = emptyList()
    /** Mode 06 test results (null = not read yet) */
    var tests: List<TestResult>? = null
    /** The app's own misfire judgement from [tests] (null = not read / car doesn't report misfires) */
    var misfire: MisfireSummary? = null
    /** Driving alerts in force right now, newest first (see [AlertMonitor]); empty when none. */
    @Volatile var alerts: List<Alert> = emptyList()
    /** Fuel type code from PID 51 (1 = petrol, 4 = diesel …), null if the car doesn't say */
    @Volatile var fuelType: Int? = null
    /** When we last reconnected automatically (to avoid reconnect loops) */
    @Volatile var lastAutoReconnect = 0L

    /** Last real adapter (Bluetooth or Wi-Fi), for automatic reconnection after the adapter drops out */
    @Volatile var lastAdapter: AdapterTarget? = null

    private val logLines = ArrayDeque<String>()
    @Volatile var onLog: (() -> Unit)? = null

    fun log(line: String) {
        synchronized(logLines) {
            logLines.addLast(line)
            while (logLines.size > 200) logLines.removeFirst()
        }
        onLog?.invoke()
    }

    fun logText(): String = synchronized(logLines) { logLines.joinToString("\n") }

    /** keepIds = keep VIN / computer IDs (used when reconnecting to the same car) */
    fun resetVehicle(keepIds: Boolean = false) {
        // a same-car reconnect keeps alerts: a fault that made the adapter drop out must still show
        // and the last read of every computer: resetting the adapter after that read mustn't lose it
        if (!keepIds) { vin = VIN_UNKNOWN; ecu = emptyList(); alerts = emptyList(); computerScan = null }
        battery = "—"; mil = Triple(null, 0, 0); codes = null; permanent = emptyList()
        dtcList = emptyList(); modules = emptyList(); tests = null; misfire = null; fuelType = null
        info = emptyList(); readiness = null; freezeFrame = null
        supported = emptySet(); activePids = emptyList(); liveOn = false
    }
}

/** A freeze frame: the [code] that triggered it (null if the car didn't say) and each value, metric. */
data class FreezeFrame(val code: String?, val values: List<Pair<Pid, Double>>)

/** A real adapter the app connects to: how to reach it again, and its [key] for what's remembered about it. */
sealed class AdapterTarget {
    /**
     * The Bluetooth address, a BLE adapter's [BleUart.keyFor], a USB cable's [UsbAdapter.keyFor], or the Wi-Fi adapter's [WifiAddress.key]. Almost every Wi-Fi adapter is
     * at 192.168.0.10:35000, so they share a key: an automatic-VIN-read skip earned by one applies to
     * the next (until [ObdController.forgetAdapter]). Telling them apart needs the Wi-Fi's name, which
     * needs the location permission.
     */
    abstract val key: String
    /** What to call it in the app, e.g. "OBDII", "IOS-Vlink (Bluetooth LE)" or "Wi-Fi adapter 192.168.0.10:35000". */
    abstract val displayName: String

    class Bluetooth(val device: android.bluetooth.BluetoothDevice) : AdapterTarget() {
        override val key: String get() = device.address
        @get:android.annotation.SuppressLint("MissingPermission") // only made after the permission check
        override val displayName: String get() = device.name ?: "Unknown"
    }

    /**
     * [name] = the name it was found or remembered under: after a reboot Android often doesn't know a
     * BLE device's name until it's seen again, and the remembered one shouldn't be lost.
     */
    class Ble(val device: android.bluetooth.BluetoothDevice, val name: String? = null) : AdapterTarget() {
        override val key: String get() = BleUart.keyFor(device.address)
        @get:android.annotation.SuppressLint("MissingPermission") // only made after the permission check
        override val displayName: String get() = BleUart.displayName(name?.takeIf { it.isNotBlank() } ?: device.name)
    }

    class Wifi(val address: WifiAddress) : AdapterTarget() {
        override val key: String get() = address.key
        override val displayName: String get() = "Wi-Fi adapter $address"
    }

    /** A USB cable (see [UsbAdapter]); [chip] = the kind of USB-serial chip inside, for its name. */
    class Usb(val device: android.hardware.usb.UsbDevice, val chip: String) : AdapterTarget() {
        override val key: String get() = UsbAdapter.keyFor(device.vendorId, device.productId)
        override val displayName: String get() = UsbAdapter.displayName(device.productName, chip)
    }
}
