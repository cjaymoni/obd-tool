package com.obdreader.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.hoho.android.usbserial.driver.UsbSerialProber
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.content.Intent
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import javax.net.SocketFactory
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.io.File
import java.io.IOException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Everything the app *does*: connecting, live polling, fault codes, freeze frame, vehicle info,
 * VIN/computer IDs, the Wi-Fi bridge and automatic reconnection.
 *
 * Owned by the functionality side. It never touches views: it updates [Session] and tells the
 * attached [ObdView] what changed. It is a process-wide singleton, so the connection and polling
 * keep running while the screen is rebuilt (e.g. on a theme change).
 *
 * Threading: all adapter I/O runs on [Session.worker]. Public methods are called from the main
 * thread; callbacks to the view are posted back to the main thread.
 */
object ObdController {

    enum class State { OFFLINE, CONNECTING, CONNECTED }

    /** Current connection state (read it on the main thread). */
    @Volatile var state = State.OFFLINE
        private set

    private val main = Handler(Looper.getMainLooper())
    private val worker get() = Session.worker
    @Volatile private var view: ObdView? = null
    /** Application context (for the background service and recordings), taken from the first attached screen. */
    @Volatile private var appContext: Context? = null
    private var lastTripEmit = 0L
    /** True once the launch auto-connect has been considered (once per app process). Main thread only. */
    private var launchChecked = false
    /**
     * Bumped by every connect, disconnect and shutdown (on the main thread). A connect attempt that
     * is no longer the current one gives up instead of overwriting what the user did since.
     */
    @Volatile private var connectGen = 0
    /** Cancels the connect in progress (closes its socket so a blocking connect fails at once). */
    @Volatile private var cancelPending: (() -> Unit)? = null
    @Volatile private var pollTask: ScheduledFuture<*>? = null
    /** Unanswered live values, to hide the ones the car listed but never answers (worker thread only). */
    private val misses = MissTracker(MAX_MISSES, MISS_HIDE_MS)
    private val alertPidMisses = MissTracker(ALERT_PID_MAX_MISSES, ALERT_PID_MISS_HIDE_MS)
    /** Which live value to ask for next (worker thread only; replaced on each connect). */
    private var scheduler = PollScheduler.forLiveData(emptySet())
    /** The PID list the scheduler was last given (identity check: the list is replaced when it changes). */
    private var scheduledPids: List<Pid>? = null
    /** True when the last tick sent a live-value request, so an alert check may take the next one. */
    private var lastTickWasValue = false
    /** The link a request last failed on; polling skips it until the reconnect replaces it (worker thread). */
    private var lostLink: ObdLink? = null
    /** The tick the running polling task was started with ([PollScheduler.tickMsFor]). Main thread. */
    private var pollTickMs = PollScheduler.FOREGROUND_TICK_MS
    /**
     * True while one of the app's screens is showing (see [screens]). Set on the main thread, read by the
     * poller to pick [PollScheduler.Mode] (#77).
     */
    @Volatile private var appVisible = true
    /** Which of the app's screens are started, and when the app went out of sight (main thread). */
    private val screens = ScreenVisibility()
    /** Follows the app's screens, so polling gets lighter when none is on screen (#77). Registered once. */
    private val screenWatcher = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            if (screens.started(SystemClock.uptimeMillis())) onVisibilityChanged()
        }
        override fun onActivityStopped(activity: Activity) {
            // out of sight only if no screen starts within the delay (a theme change rebuilds the screen)
            val delay = screens.stopped(SystemClock.uptimeMillis()) ?: return
            main.postDelayed({ if (screens.hideIfDue(SystemClock.uptimeMillis())) onVisibilityChanged() }, delay)
        }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
    /** How long a Bluetooth LE scan runs: adapters advertise several times a second. */
    private const val BLE_SCAN_MS = 10_000L
    private val timing = LiveTiming { Session.log(it); Recorder.event("live timing", it) }

    /** Driving alert rules for this connection. Worker thread only (replaced on each connect). */
    private var alertMonitor = newAlertMonitor()
    /** When the alert checks last ran (worker thread only); 0 = due now. */
    private var lastVoltageCheck = 0L
    /** How often to read the adapter's own voltage when the car doesn't report one (PID 42). */
    private const val VOLTAGE_CHECK_MS = 5_000L
    /** RPM older than this doesn't count when judging whether the engine is running. */
    private const val RPM_MAX_AGE_MS = 5_000L
    /** Speed older than this doesn't count when judging whether the car is driving (battery rule, see [AlertMonitor]). */
    private const val SPEED_MAX_AGE_MS = 5_000L
    /**
     * The battery pack value (PID 5B) is polled every few seconds on screen and every minute out of sight
     * ([PollScheduler.BACKGROUND_PACK_MS]); older than this counts as not read.
     */
    private const val PACK_MAX_AGE_MS = 120_000L
    /** Wait for a Mode 09 text reply (calibration IDs, ECU name): several lines, more on an older car. */
    private const val MODE09_TEXT_TIMEOUT_MS = 8_000L
    /**
     * Fuel level (%), and how old a reading may be for the range: it's polled every few seconds on screen and
     * every minute out of sight ([PollScheduler.BACKGROUND_FUEL_LEVEL_MS]).
     */
    private const val FUEL_LEVEL_PID = 0x2F
    private const val FUEL_LEVEL_MAX_AGE_MS = 120_000L
    /** Hybrid / EV battery pack remaining (%), Mode 01 PID 5B. */
    private const val BATTERY_PACK_PID = PowerType.BATTERY_PACK_PID
    /** Values the alert rules watch: the scheduler reads them at least every few seconds. */
    private val ALERT_PIDS = setOf(AlertMonitor.PID_COOLANT, AlertMonitor.PID_OIL, AlertMonitor.PID_MODULE_VOLTAGE)
    /** The driving-alert code check: three requests on separate ticks so live values keep flowing. */
    private val codeCheck = CodeCheck(onStale = { Session.log("Code check started over: too long between its requests") })
    /** The broadcast Android answers a USB permission request with (only this app receives it). */
    private const val ACTION_USB_PERMISSION = "com.obdreader.app.USB_PERMISSION"
    private const val USB_UNPLUGGED = "USB adapter unplugged"
    /** The state detail while reconnecting after the adapter dropped out. */
    private const val DROPPED_OUT = "Adapter dropped out. Reconnecting…"
    /** The state detail while reconnecting to reset an adapter that didn't go back to normal. */
    private const val RESETTING_ADAPTER = "Resetting the adapter. Reconnecting…"
    /** A code scan on a car using OBD on UDS whose answer the app can't read. */
    private const val CODES_UNREADABLE = "Couldn't read this car's fault codes (newer OBD on UDS format). The adapter log has the details."
    /** [readTests] on a car using OBD on UDS. */
    private const val TESTS_NOT_ON_UDS = "Test results can't be read yet on this car: it uses the newer OBD on UDS (SAE J1979-2)"
    /** A value the car never answers is hidden after this many misses in a row over at least this long. */
    private const val MAX_MISSES = 3
    private const val MISS_HIDE_MS = 20_000L
    /** Alert-watched values get longer: hiding one switches its warning off for the drive. */
    private const val ALERT_PID_MAX_MISSES = 8
    private const val ALERT_PID_MISS_HIDE_MS = 40_000L

    init {
        Session.onLog = { emit { it.onLogChanged() } }
        Session.onBridge = {
            checkBridgeRestore()
            emit { it.onBridgeChanged(); it.onLiveRunningChanged(pollTask != null) }
        }
    }

    // ================================================================ screen attach / detach

    fun attach(v: ObdView) {
        view = v
        if (v is Context) appContext = v.applicationContext
        // only on the first screen of this process: a theme change or rebuilt screen must not reconnect
        val ctx = appContext
        if (!launchChecked && ctx != null) {
            launchChecked = true
            // the maker code lists take a moment to read: do it now, off the main thread, not at the first code shown
            io.execute { DtcDescriptions.preloadLists() }
            loadUnits(ctx)
            chosenCarId = carPrefs(ctx).getString(KEY_CURRENT_CAR, null)
            registerUsbReceiver(ctx)
            (ctx as? Application)?.registerActivityLifecycleCallbacks(screenWatcher)
                ?: Session.log("Can't follow the app's screens: live data stays full in the background")
            startAutoConnect(ctx, autoConnectCandidates(ctx))
        }
    }

    /**
     * Display units (see [Units]: metric, US, UK or mixed), saved on the phone. Takes effect at once
     * for everything formatted after the change; redraw the screen after setting it. Readings, alert
     * rules, history and recordings stay metric. Reading it before [attach] gives metric (the saved
     * choice isn't loaded yet); setting it before [attach] throws, since there's nowhere to save it.
     */
    var units: Units.Settings
        get() = Units.current
        set(s) {
            val ctx = requireContext("units") // before changing anything: nothing half-set if this throws
            unitPrefs(ctx).edit().putString(KEY_UNITS, Units.encode(s)).apply()
            Units.current = s
        }

    private fun loadUnits(ctx: Context) {
        Units.current = Units.decode(unitPrefs(ctx).getString(KEY_UNITS, null))
    }

    private fun unitPrefs(ctx: Context) = ctx.getSharedPreferences(UNITS_PREFS, Context.MODE_PRIVATE)
    private const val UNITS_PREFS = "obd_units"
    private const val KEY_UNITS = "units"
    /** Probe report files start with this (see [probeMakerData]). */
    private const val PROBE_PREFIX = "obd-probe-"
    /** Probe runs kept on the phone, and how many of the newest are shared (cold + warm). */
    private const val PROBES_KEPT = 4
    private const val PROBES_SHARED = 2

    fun detach(v: ObdView) { if (view === v) view = null }

    /** Call when the app is really closing (not on a theme change): stops everything. */
    fun shutdown() {
        autoRun = null
        cancelConnect()
        stopPolling()
        stopBleScan()
        Recorder.event("drive ended", "app closed")
        endDrive()
        Session.stopBridge()
        val l = Session.link; Session.link = null
        Session.resetVehicle()
        state = State.OFFLINE
        appContext?.let { apply(it, Cars.Outcome.NONE) } // no car for new checks once the app is closed
        worker.execute { l?.close() }
    }

    private fun emit(block: (ObdView) -> Unit) { main.post { view?.let(block) } }

    private fun setState(s: State, detail: String? = null) {
        state = s
        emit { it.onStateChanged(s, detail) }
    }

    // ================================================================ Bluetooth helpers for the UI

    /** Runtime permissions needed before listing / connecting to adapters (empty = none). */
    fun bluetoothPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()

    fun hasBluetoothPermissions(ctx: Context) =
        bluetoothPermissions().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /**
     * Permission for the "connected" notification shown while running in the background
     * (Android 13+). Optional: without it the connection still survives, the notification is just hidden.
     */
    fun notificationPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()

    sealed class Paired {
        object NoBluetooth : Paired()
        object BluetoothOff : Paired()
        /** Paired devices, likely OBD adapters first. */
        class Devices(val list: List<BluetoothDevice>) : Paired()
    }

    @SuppressLint("MissingPermission")
    fun pairedAdapters(ctx: Context): Paired {
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return Paired.NoBluetooth
        if (!adapter.isEnabled) return Paired.BluetoothOff
        return Paired.Devices(adapter.bondedDevices.sortedByDescending { d -> BleUart.looksLikeObd(d.name) })
    }

    // ================================================================ Bluetooth LE adapters

    /**
     * Runtime permissions needed to scan for Bluetooth LE adapters (they aren't paired, so they have to
     * be found). Android 12+: nearby devices; older: location, and location must be switched on.
     */
    fun bleScanPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasBleScanPermissions(ctx: Context) =
        bleScanPermissions().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** A Bluetooth LE device seen while scanning. [likelyAdapter] = its name looks like an OBD adapter. */
    class BleFound(val device: BluetoothDevice, val name: String, val rssi: Int, val likelyAdapter: Boolean)

    /**
     * Why a scan couldn't start. LOCATION_OFF: Android 11 and older only find BLE devices with
     * location switched on. TOO_SOON: Android allows 5 scans in 30 s and returns nothing for more.
     */
    enum class BleScanProblem { NO_BLUETOOTH, BLUETOOTH_OFF, NO_PERMISSION, LOCATION_OFF, TOO_SOON }

    private var bleScan: ScanCallback? = null
    private var bleScanStop: Runnable? = null
    /** When recent scans started (elapsedRealtime), for Android's limit ([BleUart.admitScan]). Main thread. */
    private val bleScanStarts = mutableListOf<Long>()

    /**
     * Look for Bluetooth LE devices for [BLE_SCAN_MS] (10 s). [onFound] gets the whole list each time
     * it changes, likely adapters first, then the strongest signal; [onDone] when the scan ends (time
     * up, [stopBleScan], or a failure, which is logged). Main thread. Starting a new scan stops the old.
     * @return null if it started, or why not.
     */
    @SuppressLint("MissingPermission") // checked just below
    fun startBleScan(onFound: (List<BleFound>) -> Unit, onDone: () -> Unit): BleScanProblem? {
        val ctx = requireContext("startBleScan")
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return BleScanProblem.NO_BLUETOOTH
        if (!hasBleScanPermissions(ctx)) return BleScanProblem.NO_PERMISSION
        if (!adapter.isEnabled) return BleScanProblem.BLUETOOTH_OFF
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !locationOn(ctx)) return BleScanProblem.LOCATION_OFF
        val now = android.os.SystemClock.elapsedRealtime() // the wall clock can jump
        if (!BleUart.admitScan(bleScanStarts, now)) return BleScanProblem.TOO_SOON
        val scanner = adapter.bluetoothLeScanner ?: return BleScanProblem.BLUETOOTH_OFF
        stopBleScan()
        val found = LinkedHashMap<String, BleFound>()
        fun finish() {
            if (bleScan == null) return
            stopBleScan()
            onDone()
        }
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val d = result.device
                val name = d.name ?: result.scanRecord?.deviceName ?: return // nameless beacons aren't adapters
                found[d.address] = BleFound(d, name, result.rssi, BleUart.looksLikeObd(name))
                val list = found.values.sortedWith(compareByDescending<BleFound> { it.likelyAdapter }.thenByDescending { it.rssi })
                main.post { if (bleScan === this) onFound(list) }
            }

            override fun onScanFailed(errorCode: Int) {
                Session.log("Bluetooth LE scan failed (error $errorCode)")
                main.post { if (bleScan === this) finish() }
            }
        }
        bleScan = cb
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(null, settings, cb)
        } catch (e: IllegalStateException) {
            bleScan = null // Bluetooth went off since the check above
            Session.log("Bluetooth LE scan didn't start: ${e.message}")
            return BleScanProblem.BLUETOOTH_OFF
        }
        bleScanStarts += now
        val stop = Runnable { finish() }
        bleScanStop = stop
        main.postDelayed(stop, BLE_SCAN_MS)
        return null
    }

    private fun locationOn(ctx: Context): Boolean {
        val lm = ctx.getSystemService(android.location.LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm.isLocationEnabled
        else @Suppress("DEPRECATION") (lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ||
            lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER))
    }

    /** Stop a scan started with [startBleScan] (nothing happens if none is running). */
    @SuppressLint("MissingPermission") // a scan only runs if the permission was there
    fun stopBleScan() {
        val cb = bleScan ?: return
        bleScan = null
        bleScanStop?.let { main.removeCallbacks(it) }
        bleScanStop = null
        val scanner = appContext?.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        try {
            scanner?.stopScan(cb)
        } catch (e: IllegalStateException) {
            Session.log("Stopping the Bluetooth LE scan: ${e.message}") // Bluetooth was turned off meanwhile
        }
    }

    /**
     * Connect to a Bluetooth LE adapter found by [startBleScan]; pass [BleFound.name] as [name] so it's
     * remembered under it. Needs [bluetoothPermissions].
     */
    fun connectBle(device: BluetoothDevice, name: String? = null) = connectBle(device, name, quiet = false)

    private fun connectBle(device: BluetoothDevice, name: String?, quiet: Boolean, keepIds: Boolean = false) {
        val ctx = requireContext("connectBle")
        Session.isDemo = false
        Session.lastAdapter = AdapterTarget.Ble(device, name)
        val conn = BleElm327Connection(ctx) { Session.log(it) }
        runConnect(keepIds = keepIds, quiet = quiet, cancel = { conn.abort() }) { conn.also { it.connect(device) } }
    }

    @SuppressLint("MissingPermission")
    fun deviceName(d: BluetoothDevice): String = AdapterTarget.Bluetooth(d).displayName

    // ================================================================ USB adapters

    /** A USB OBD cable that's plugged in, with the [name] to show (e.g. "OBDLink SX (USB)"). */
    class UsbFound(val device: UsbDevice, val name: String)

    /**
     * USB OBD cables plugged in now (through a USB-OTG adapter) that the app has a driver for: FTDI,
     * CH340, CP210x, PL2303 and standard USB serial chips. Empty when nothing is plugged in or the phone
     * can't host USB devices. Needs no permission to list; fine on the main thread.
     */
    fun usbAdapters(ctx: Context): List<UsbFound> = pluggedUsb(ctx).map { UsbFound(it.device, it.displayName) }

    private fun pluggedUsb(ctx: Context): List<AdapterTarget.Usb> {
        val manager = ctx.getSystemService(UsbManager::class.java) ?: return emptyList()
        val prober = UsbSerialProber.getDefaultProber()
        return manager.deviceList.values.mapNotNull { d ->
            prober.probeDevice(d)?.let { AdapterTarget.Usb(d, UsbAdapter.chipName(it.javaClass.simpleName)) }
        }
    }

    /**
     * Connect to a USB cable from [usbAdapters]. Android asks the user to let the app use it, the first time
     * and each time it's plugged in again, unless they ticked "always" when Android offered to open the app
     * for it; a refusal ends in [ObdView.onConnectFailed]. No Bluetooth permission needed. While connected,
     * unplugging it disconnects ("USB adapter unplugged"). Throws if used before [attach].
     */
    fun connectUsb(device: UsbDevice) {
        // the user's choice ends auto-connect now: it may first wait for Android's permission answer, and
        // auto-connect's next try would otherwise drop that wait (the other connects reach runConnect at once)
        autoRun = null
        connectUsb(device, quiet = false)
    }

    private fun connectUsb(device: UsbDevice, quiet: Boolean, keepIds: Boolean = false) {
        val ctx = requireContext("connectUsb")
        val manager = ctx.getSystemService(UsbManager::class.java)
        val driver = UsbSerialProber.getDefaultProber().probeDevice(device)
        when {
            manager == null -> failConnect("This phone can't use USB adapters.", quiet, keepIds)
            driver == null -> failConnect(UsbElm327Connection.NOT_SERIAL, quiet, keepIds)
            // a reconnect after a dropout: Android drops the permission when a cable is pulled out, so
            // asking again would be for a cable that's gone
            !manager.hasPermission(device) && keepIds -> failConnect(UsbElm327Connection.NO_PERMISSION, quiet, keepIds)
            !manager.hasPermission(device) -> askUsbPermission(ctx, manager, device) { granted ->
                if (granted) connectUsb(device, quiet, keepIds) else failConnect(UsbElm327Connection.NO_PERMISSION, quiet, keepIds)
            }
            else -> {
                Session.isDemo = false
                Session.lastAdapter = AdapterTarget.Usb(device, UsbAdapter.chipName(driver.javaClass.simpleName))
                val conn = UsbElm327Connection(manager) { Session.log(it) }
                runConnect(keepIds = keepIds, quiet = quiet, cancel = { conn.abort() }) { conn.also { it.connect(device) } }
            }
        }
    }

    /**
     * A connection that can't start: reported like any failed connect (with [quiet] and [keepIds] respected).
     * An adapter that's already connected stays connected: a refused cable is no reason to drop it.
     * A quiet (automatic) attempt only starts when nothing else is connecting, or as auto-connect's next
     * try while still CONNECTING: its failure goes through [runConnect] so auto-connect moves on.
     */
    private fun failConnect(reason: String, quiet: Boolean, keepIds: Boolean) {
        // connected, or another connection is being made; a quiet attempt still CONNECTING is auto-connect's own
        // try, whose failure must reach runConnect to move on, but never tears down a live connection
        if (!keepIds && state != State.OFFLINE && (!quiet || state == State.CONNECTED)) {
            Session.log("Couldn't connect to the USB adapter: $reason")
            if (!quiet) emit { it.onConnectFailed(reason) }
            return
        }
        runConnect(keepIds = keepIds, quiet = quiet) { throw ConnectFailedException(reason) }
    }

    /** A USB permission request waiting for Android's answer. Main thread; [cancelConnect] drops it. */
    private class UsbPermissionWait(val deviceName: String, val gen: Int, val then: (Boolean) -> Unit)
    private var usbPermissionWait: UsbPermissionWait? = null

    private fun askUsbPermission(ctx: Context, manager: UsbManager, device: UsbDevice, then: (Boolean) -> Unit) {
        usbPermissionWait = UsbPermissionWait(device.deviceName, connectGen, then)
        Session.log("Asking to use the USB adapter ${device.deviceName}")
        // Android fills in the answer, so the intent must be mutable (Android 12+); the package makes it explicit
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(ctx.packageName)
        manager.requestPermission(device, PendingIntent.getBroadcast(ctx, 0, intent, flags or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    /** USB permission answers, and USB devices plugged in or pulled out. Registered once, on the application context. */
    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val device = usbDeviceOf(intent) ?: return
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    // an answer after a disconnect or another connect (connectGen moved on) is ignored
                    // a wait that a disconnect or another connect dropped is gone (see cancelConnect)
                    val wait = usbPermissionWait?.takeIf { it.deviceName == device.deviceName && it.gen == connectGen } ?: return
                    usbPermissionWait = null
                    wait.then(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> onUsbPlugged(c, device)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> onUsbUnplugged(device)
            }
        }
    }

    private fun usbDeviceOf(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)

    @SuppressLint("UnspecifiedRegisterReceiverFlag") // before Android 13 there's no flag; the system sends these
    private fun registerUsbReceiver(ctx: Context) {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ctx.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else ctx.registerReceiver(usbReceiver, filter)
    }

    /**
     * A USB adapter auto-connect knows (the last adapter, or a saved car's) was plugged in while the app is
     * open: auto-connect to it, by the usual rules. Not once the app was closed (no screen), though the
     * process may live on for a while.
     */
    private fun onUsbPlugged(ctx: Context, device: UsbDevice) {
        if (view == null) return
        val key = UsbAdapter.keyFor(device.vendorId, device.productId)
        val known = autoConnectCandidates(ctx).filter { it.address == key }
        if (known.isEmpty()) return
        Session.log("USB adapter plugged in")
        startAutoConnect(ctx, known)
    }

    /**
     * The USB adapter in use was pulled out: there's nothing to reconnect to, so the drive ends. Usually the
     * link has already failed and a reconnect is waiting ([reconnectPendingGen]); ending the drive cancels it.
     */
    private fun onUsbUnplugged(device: UsbDevice) {
        val target = Session.lastAdapter as? AdapterTarget.Usb ?: return
        if (Session.isDemo || target.device.deviceName != device.deviceName) return
        if (state == State.OFFLINE && reconnectPendingGen != connectGen) return
        disconnect(USB_UNPLUGGED)
    }

    /** True while the USB cable [target] is no longer plugged in. */
    private fun isUnplugged(target: AdapterTarget.Usb): Boolean {
        val manager = appContext?.getSystemService(UsbManager::class.java) ?: return false
        return manager.deviceList.values.none { it.deviceName == target.device.deviceName }
    }

    // ================================================================ connecting

    /**
     * Connect to the simulated car. [bus] picks how it talks: CAN like most 2008 and newer cars (the
     * default), or an older car's protocol (ISO 9141-2, J1850 VPW, KWP2000) with that protocol's reply
     * format and slower replies, for trying the app as an older car would show it. [electric] = the demo
     * electric car instead (classic OBD on CAN only, see [DemoLink]): fuel type electric, no engine values, battery pack 5B.
     * @throws IllegalArgumentException for [electric] on any bus but [DemoLink.Bus.CAN].
     */
    fun connectDemo(bus: DemoLink.Bus = DemoLink.Bus.CAN, electric: Boolean = false) {
        require(!electric || bus == DemoLink.Bus.CAN) { "The demo electric car talks classic OBD on CAN only" }
        Session.isDemo = true
        runConnect { DemoLink(bus, electric = electric) { Session.log(it) }.also { demoCar = it } }
    }

    fun connectBluetooth(device: BluetoothDevice) = connectBluetooth(device, quiet = false)

    /**
     * [quiet] = an automatic attempt: on failure just go offline, without the "Couldn't connect" callback.
     * [keepIds] = reconnecting to the same car after a dropout.
     */
    private fun connectBluetooth(device: BluetoothDevice, quiet: Boolean, keepIds: Boolean = false) {
        Session.isDemo = false
        Session.lastAdapter = AdapterTarget.Bluetooth(device)
        val conn = Elm327Connection { Session.log(it) }
        runConnect(keepIds = keepIds, quiet = quiet, cancel = { conn.abort() }) { conn.also { it.connect(device) } }
    }

    /**
     * Connect to a Wi-Fi ELM327 adapter. The phone must already be on the adapter's Wi-Fi network
     * (joined in Android's settings). Get [address] from [WifiAddress.parse] of what the user typed,
     * or use [WifiAddress.DEFAULT]. Throws if used before [attach].
     */
    fun connectWifi(address: WifiAddress) = connectWifi(address, quiet = false)

    private fun connectWifi(address: WifiAddress, quiet: Boolean, keepIds: Boolean = false) {
        val factory = wifiSocketFactory(requireContext("connectWifi"), address)
        Session.isDemo = false
        Session.lastAdapter = AdapterTarget.Wifi(address)
        val conn = WifiElm327Connection({ Session.log(it) }, factory)
        runConnect(keepIds = keepIds, quiet = quiet, cancel = { conn.abort() }) { conn.also { it.connect(address) } }
    }

    /** Reconnect to [target] (after a dropout, or on launch). */
    private fun connectTo(target: AdapterTarget, quiet: Boolean, keepIds: Boolean) = when (target) {
        is AdapterTarget.Bluetooth -> connectBluetooth(target.device, quiet, keepIds)
        is AdapterTarget.Ble -> connectBle(target.device, target.name, quiet, keepIds)
        is AdapterTarget.Wifi -> connectWifi(target.address, quiet, keepIds)
        is AdapterTarget.Usb -> connectUsb(target.device, quiet, keepIds)
    }

    /**
     * Sockets on the adapter's Wi-Fi network ([WifiNetworks.pick]). An adapter's Wi-Fi has no
     * internet, so Android keeps mobile data as the default network and a plain socket would go
     * there and never reach the adapter. With no Wi-Fi network the default is used (and logged).
     */
    private fun wifiSocketFactory(ctx: Context, address: WifiAddress): SocketFactory {
        val network = WifiNetworks.pick(networkCandidates(ctx), address)
        if (network == null) {
            Session.log("No Wi-Fi network found: trying $address on the default network")
            return SocketFactory.getDefault()
        }
        return network.socketFactory
    }

    /** What Android says about each network the phone is on, for [WifiNetworks]. */
    private fun networkCandidates(ctx: Context): List<WifiNetworks.Candidate<android.net.Network>> {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        @Suppress("DEPRECATION") // allNetworks: the replacement needs a callback, and this is a one-off look
        return cm.allNetworks.mapNotNull { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
            val subnets = cm.getLinkProperties(n)?.linkAddresses.orEmpty()
                .filter { it.address is java.net.Inet4Address }
                .mapNotNull { la -> la.address.hostAddress?.let { it to la.prefixLength } }
            WifiNetworks.Candidate(
                network = n,
                isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                isVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                subnets = subnets,
            )
        }
    }

    /** Make any connect in progress give up; its socket is closed off the main thread. */
    private fun cancelConnect() {
        connectGen++
        if (usbPermissionWait != null) {
            usbPermissionWait = null // a USB permission answer that comes later belongs to no connection
            Session.log("USB permission request dropped: another connection started")
        }
        val cancel = cancelPending ?: return
        cancelPending = null
        Thread(cancel, "obd-connect-cancel").start()
    }

    // ================================================================ auto-connect on launch

    /**
     * Connect by itself when the app opens: to the current car's adapter, the last adapter, or another
     * saved car's (see [AutoConnect.candidates]). On by default; persisted.
     */
    var autoConnect: Boolean
        get() = AutoConnect.isEnabled(requireContext("autoConnect"))
        set(on) = AutoConnect.setEnabled(requireContext("autoConnect"), on)

    /** Name of the last adapter that connected (Wi-Fi ones: "Wi-Fi adapter 192.168.0.10:35000"), or null if none has connected yet or it was forgotten. */
    fun lastAdapterName(): String? = AutoConnect.saved(requireContext("lastAdapterName"))?.name

    /**
     * Name of the adapter last used with [car] ("OBDII", "IOS-Vlink (Bluetooth LE)", "Wi-Fi adapter
     * 192.168.0.10:35000"), or null if it has none yet (saved by hand and never connected). An adapter that
     * hasn't connected on this phone (e.g. a car from a backup) gets a plain name from its kind, or its
     * paired Bluetooth name. Still shown after [forgetAdapter]: the car keeps it to recognise itself.
     * Fine on the main thread; throws before [attach].
     */
    fun carAdapterName(car: Car): String? {
        val ctx = requireContext("carAdapterName")
        return car.adapterKey?.takeIf { it.isNotBlank() }?.let { adapterName(ctx, it) }
    }

    /**
     * Forget the last adapter, and don't auto-connect to it or to any saved car's adapter until each one
     * connects again (auto-connect then waits for the next successful connection). The cars keep their
     * adapter for recognising the car and for [carAdapterName].
     */
    fun forgetAdapter() {
        val ctx = requireContext("forgetAdapter")
        AutoConnect.forget(ctx, CheckHistory.cars(ctx).map { it.adapterKey })
        autoRun = null // an auto-connect going now tries no more of them (the attempt under way may finish)
    }

    /**
     * True if driving alerts can show as phone notifications: notifications are on for the app and
     * neither alert category was switched off in Android's settings. Read-only; throws before [attach].
     */
    fun alertNotificationsOn(): Boolean = ObdService.alertsCanShow(requireContext("alertNotificationsOn"))

    private fun requireContext(op: String): Context =
        checkNotNull(appContext) { "ObdController.$op called before attach()" }

    /** An adapter's name: the one it last connected under, or one from its kind (see [carAdapterName]). */
    private fun adapterName(ctx: Context, key: String): String =
        AutoConnect.nameOf(ctx, key) ?: AutoConnect.fallbackName(key, pairedDevice(ctx, key)?.let { deviceName(it) })

    /** The paired Bluetooth Classic device with [address], or null (none, Bluetooth off, or no permission). */
    @SuppressLint("MissingPermission") // bondedDevices is only read when hasBluetoothPermissions() is true
    private fun pairedDevice(ctx: Context, address: String): BluetoothDevice? {
        if (!hasBluetoothPermissions(ctx)) return null
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled } ?: return null
        return adapter.bondedDevices.orEmpty().firstOrNull { it.address.equals(address, ignoreCase = true) }
    }

    /** The adapters auto-connect may try, best first (see [AutoConnect.candidates]). Main thread. */
    private fun autoConnectCandidates(ctx: Context): List<AutoConnect.Adapter> {
        val cars = CheckHistory.cars(ctx)
        val current = cars.firstOrNull { it.id == chosenCarId }
        fun of(car: Car) = AutoConnect.CarAdapter(car.adapterKey, car.lastUsedMs)
        return AutoConnect.candidates(current?.let(::of), AutoConnect.saved(ctx), cars.map(::of),
            AutoConnect.forgotten(ctx)) { key -> adapterName(ctx, key) }
    }

    /**
     * Auto-connect on launch, or when a known USB cable is plugged in, while it goes from one adapter to the
     * next. Main thread; null when none is running. The user's own connect, a disconnect, Forget and closing
     * the app end it (the public connect calls, [runConnect], [disconnect], [forgetAdapter], [shutdown]).
     * A USB cable that needs the user's permission waits for the answer, however long, unless cancelled.
     */
    private var autoRun: AutoConnect.Run? = null

    /**
     * Try [candidates] quietly, one after the other, by [AutoConnect.plan]: at most [AutoConnect.MAX_TRIES]
     * of those that can be reached now, stopping at the first that connects. Main thread.
     */
    @SuppressLint("MissingPermission") // bondedDevices is only read when hasBluetoothPermissions() is true
    private fun startAutoConnect(ctx: Context, candidates: List<AutoConnect.Adapter>) {
        val usb = if (candidates.any { it.usb }) pluggedUsb(ctx) else emptyList()
        val hasPermission = hasBluetoothPermissions(ctx)
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        val bluetoothOn = adapter?.isEnabled == true
        val paired = if (hasPermission && bluetoothOn) adapter?.bondedDevices.orEmpty() else emptySet()
        val networks = if (candidates.any { it.wifi != null }) networkCandidates(ctx) else emptyList()
        val plan = AutoConnect.plan(AutoConnect.isEnabled(ctx), candidates, hasPermission, bluetoothOn,
            paired.map { it.address }.toSet(), offline = state == State.OFFLINE,
            onAdapterWifi = { WifiNetworks.onAdapterLikeWifi(networks, it) },
            usbPlugged = usb.map { it.key }.toSet())
        plan.skipped.forEach { (a, skip) -> Session.log("Auto-connect: not trying ${a.name}: ${skip.reason}") }
        if (plan.beyondCap.isNotEmpty()) {
            Session.log("Auto-connect: not trying ${plan.beyondCap.joinToString { it.name }}: at most ${AutoConnect.MAX_TRIES} are tried")
        }
        plan.wait?.let { Session.log("Auto-connect skipped: ${it.reason}"); return }
        val run = AutoConnect.Run(plan.tries, SystemClock.elapsedRealtime()) // a clock that doesn't jump
        autoRun = run
        run.next()?.let { tryAdapter(ctx, it) }
    }

    /** Start an auto-connect attempt on [next]; an adapter gone since the plan counts as a failed try. Main thread. */
    @SuppressLint("MissingPermission") // only adapters the plan found reachable, which needs the permission
    private fun tryAdapter(ctx: Context, next: AutoConnect.Adapter) {
        Session.log("Auto-connecting to ${next.name}…")
        val bluetooth = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        val wifi = next.wifi
        val ble = next.ble
        when {
            wifi != null -> connectWifi(wifi, quiet = true)
            next.usb -> pluggedUsb(ctx).firstOrNull { it.key == next.address }?.let { connectUsb(it.device, quiet = true) }
                ?: autoTryFailed(ctx, "The USB adapter isn't plugged in.")
            ble != null && bluetooth != null ->
                connectBle(bluetooth.getRemoteDevice(ble), BleUart.nameFromDisplay(next.name), quiet = true)
            else -> pairedDevice(ctx, next.address)?.let { connectBluetooth(it, quiet = true) }
                ?: autoTryFailed(ctx, "${next.name} isn't paired, or Bluetooth is off.")
        }
    }

    /**
     * An auto-connect attempt failed for [reason]: try the next adapter while [AutoConnect.mayTryAnother],
     * else go offline with [AutoConnect.failureDetail] (no [ObdView.onConnectFailed]). Main thread.
     */
    private fun autoTryFailed(ctx: Context, reason: String) {
        Session.log("Auto-connect failed: $reason")
        val run = autoRun ?: run {
            // ended meanwhile (e.g. Forget) while its last attempt was still going
            setState(State.OFFLINE, AutoConnect.failureDetail(reason, emptyList()))
            return
        }
        when (val step = run.failed(reason, SystemClock.elapsedRealtime())) {
            is AutoConnect.Run.Step.TryNext -> tryAdapter(ctx, step.adapter)
            is AutoConnect.Run.Step.GiveUp -> {
                if (step.untried.isNotEmpty()) Session.log("Auto-connect: out of time, not trying ${step.untried.joinToString { it.name }}")
                autoRun = null
                setState(State.OFFLINE, step.detail)
            }
        }
    }

    /** After a successful real connection: this is the adapter to auto-connect to next time. */
    private fun rememberAdapter() {
        val ctx = appContext ?: return
        val target = Session.lastAdapter ?: return
        AutoConnect.remember(ctx, AutoConnect.Adapter(target.key, target.displayName))
    }

    fun disconnect(message: String = "Disconnected") = disconnect(message, keepIds = false)

    /** Opens a link on the worker thread, discovers supported PIDs, reads basics, starts live data. */
    private fun runConnect(keepIds: Boolean = false, quiet: Boolean = false, cancel: (() -> Unit)? = null, open: () -> ObdLink) {
        // a reconnect after a dropout (keepIds) always starts with the link already gone: it keeps the drive
        check(!keepIds || Session.link == null) { "a same-car reconnect must not replace an open link" }
        stopBleScan() // a scan slows a connection down
        if (!quiet) autoRun = null // the user's own connection (or a reconnect) replaces auto-connect's next tries

        when {
            // another adapter is open (e.g. connecting from the developer menu): let go of it first,
            // or its socket stays open and a Bluetooth adapter is found busy next time
            Session.link != null -> disconnect("Switching adapter")
            // e.g. the demo picked while "Reconnecting…": the old car's recording and service must stop too
            !keepIds -> {
                Recorder.event("drive ended", "a new connection was started")
                endDrive()
            }
        }
        cancelConnect()
        val gen = connectGen
        cancelPending = cancel
        Session.resetVehicle(keepIds)
        if (!keepIds) {
            battery12VThisDrive = null
            battery12VResult = null
            connectedSinceMs = System.currentTimeMillis() // a reconnect after a dropout is the same drive
            appContext?.let { apply(it, Cars.Outcome.NONE) } // a new drive starts with no car until it's matched
        }
        setState(State.CONNECTING)
        worker.execute {
            var opened: ObdLink? = null
            try {
                // a car on OBD on UDS (SAE J1979-2) is read through a link that asks the classic requests in UDS
                val l = ObdOnUds.linkFor(open(), Session::log)
                opened = l
                if (gen != connectGen) { l.close(); return@execute } // disconnected or replaced meanwhile
                Session.link = l
                if (!keepIds) resetAlerts() // a same-car reconnect keeps the alerts and the known codes
                // Ask which PIDs exist: 0100, then 0120, 0140 … while the car says the next block exists
                val sup = mutableSetOf<Int>()
                var base = 0x00
                while (base <= 0xC0) {
                    if (base != 0 && base !in sup) break
                    sup += ObdParser.supportedPids(l.send("01%02X".format(base)), base)
                    base += 0x20
                }
                Session.supported = sup
                misses.clear(); alertPidMisses.clear()
                scheduler = PollScheduler.forMode(pollMode(), ALERT_PIDS)
                scheduledPids = null
                codeCheck.reset()
                lostLink = null
                timing.reset()
                Session.activePids = Pids.LIVE.filter { it.pid in sup }.ifEmpty { Pids.LIVE.take(8) }
                Session.log("Car supports ${sup.size} mode-01 PIDs; ${Session.activePids.size} live values to show")
                Session.modules = discoverModules(l)
                Session.log("Modules answering: " + Session.modules.joinToString { "${it.name} [${it.address}]" })
                if (!keepIds) { Trip.reset(); History.clear() }
                val mil = readMil(l)
                Session.mil = Triple(mil?.first, mil?.second ?: 0, 0)
                readBasics(l)
                Recorder.event("connected", "${l.elmVersion}, protocol ${l.protocol}${if (l.usesObdOnUds) " (OBD on UDS)" else ""}, " +
                    "${Session.modules.size} module(s)")
                main.post {
                    if (gen != connectGen) {
                        // the user disconnected (or connected elsewhere) while we were reading the car
                        if (Session.link === l) Session.link = null
                        worker.execute { l.close() }
                        return@post
                    }
                    cancelPending = null
                    autoRun = null // connected: no more adapters to try
                    setState(State.CONNECTED)
                    matchCar()
                    val pids = Session.activePids
                    emit { it.onLivePidsChanged(pids); it.onMilChanged(); it.onCodesChanged(); it.onVehicleChanged()
                        it.onFreezeChanged(); it.onModulesChanged(); it.onTripChanged(); it.onAlertsChanged() }
                    // keep running with the screen off (real adapter only; the demo doesn't need it)
                    if (!Session.isDemo) {
                        appContext?.let { ObdService.start(it) }
                        rememberAdapter()
                    }
                    if (pollTask == null) startLive() // live data straight away
                    scheduleVinRead(l)
                }
            } catch (e: Exception) {
                opened?.close()
                if (opened != null && Session.link === opened) Session.link = null
                // the raw error is for the adapter log; the user gets a plain sentence saying which step failed
                Session.log("Connect failed: ${e.javaClass.simpleName}: ${e.message}")
                val reason = ConnectFailure.reasonFor(e, linkOpened = opened != null)
                main.post {
                    if (gen != connectGen) return@post // superseded: whoever cancelled it has set the state
                    cancelPending = null
                    if (keepIds) {
                        Recorder.event("reconnect failed", reason) // the shared recording says why it ended
                        endDrive() // the reconnect failed: the drive is over
                    }
                    if (quiet) {
                        // e.g. the app was opened away from the car: no error sheet; the next adapter, or offline
                        val ctx = appContext
                        if (ctx != null) autoTryFailed(ctx, reason)
                        else setState(State.OFFLINE, AutoConnect.failureDetail(reason, emptyList()))
                    } else {
                        setState(State.OFFLINE)
                        emit { it.onConnectFailed(reason) }
                    }
                    if (keepIds) matchCar() // the drive is over: no car for new checks
                }
            }
        }
    }

    /**
     * The drive is over: clear alerts, stop the recording and the background service. A reconnect
     * after a dropout keeps all three, so this runs on a real disconnect, a failed reconnect and a new
     * connection. Safe to call when nothing is running.
     */
    private fun endDrive() {
        clearAlerts()
        if (Recorder.isRecording) { Recorder.stop(); updatePollPace(); emit { it.onRecordingChanged() } }
        appContext?.let { ObdService.stop(it) }
    }

    private fun disconnect(message: String, keepIds: Boolean) {
        autoRun = null // a Disconnect while auto-connect is going stops it, including between adapters
        cancelConnect()
        stopPolling()
        Recorder.event("disconnected", message)
        if (!keepIds) endDrive() // a real disconnect, not an automatic reconnect
        Session.stopBridge()
        val l = Session.link; Session.link = null
        Session.resetVehicle(keepIds)
        worker.execute { l?.close() }
        setState(State.OFFLINE, message)
        if (!keepIds) matchCar() // a reconnect after a dropout is the same drive, with the same car
        emit { it.onMilChanged(); it.onCodesChanged(); it.onFreezeChanged(); it.onVehicleChanged(); it.onModulesChanged()
            it.onAlertsChanged() }
    }

    /**
     * The [connectGen] an automatic reconnect after a dropout is waiting under (the drive isn't over while
     * it's still the current one): a disconnect or another connect moves the generation on. Main thread.
     */
    private var reconnectPendingGen: Int? = null

    /**
     * Called from the worker thread when the adapter link breaks, or the adapter needs resetting.
     * @param detail the state detail while it reconnects.
     * @param isReset the app is resetting an adapter that didn't go back to normal, not recovering from a dropout:
     *   it reconnects even within 20 s of the last automatic reconnect (that limit is against an adapter that keeps
     *   dropping out; a reset follows one user action, so it can't loop).
     */
    private fun onLinkLost(e: Exception, detail: String = DROPPED_OUT, isReset: Boolean = false) {
        noteVinReadLoss()
        lostLink = Session.link // worker thread: polling skips this link instead of reporting it again
        Session.log("Link lost: ${e.message}")
        Recorder.event("link lost", e.message ?: "")
        main.post {
            if (state != State.CONNECTED) return@post
            val target = Session.lastAdapter
            // a USB cable that was pulled out: nothing to reconnect to (the unplug broadcast often comes later)
            if (target is AdapterTarget.Usb && isUnplugged(target)) { disconnect(USB_UNPLUGGED, false); return@post }
            val canRetry = !Session.isDemo && target != null &&
                (isReset || System.currentTimeMillis() - Session.lastAutoReconnect > 20_000)
            if (target == null || !canRetry) { disconnect("Connection lost. Tap Connect to retry.", false); return@post }
            // Cheap adapters often reboot after a long reply: reconnect by ourselves.
            Session.lastAutoReconnect = System.currentTimeMillis()
            disconnect(detail, keepIds = true)
            Session.log("Reconnecting automatically…")
            // a user Disconnect, another connect or closing the app in the meantime bumps the generation
            val genAtDrop = connectGen
            reconnectPendingGen = genAtDrop
            main.postDelayed({
                reconnectPendingGen = null
                if (connectGen == genAtDrop) connectTo(target, quiet = false, keepIds = true)
            }, 2500)
        }
    }

    // ================================================================ live data

    val isLive get() = pollTask != null

    fun toggleLive() { if (pollTask != null) stopPolling() else startLive() }

    fun startLive() {
        if (pollTask != null || Session.link == null) return
        Session.liveOn = true
        worker.execute { timing.reset() } // a pause would skew the first timing line
        schedulePolling()
        emit { it.onLiveRunningChanged(true) }
    }

    /**
     * Start the polling task at the pace [pollMode] wants: in the foreground a short pause after each tick, in the
     * background a fixed rate, so a slow reply doesn't add to the wait (ticks that pile up after a long reply
     * find nothing due and send nothing). Main thread.
     */
    private fun schedulePolling() {
        val mode = pollMode()
        pollTickMs = PollScheduler.tickMsFor(mode)
        pollTask = if (mode == PollScheduler.Mode.BACKGROUND)
            worker.scheduleAtFixedRate({ pollOnce() }, 0, pollTickMs, TimeUnit.MILLISECONDS)
        else worker.scheduleWithFixedDelay({ pollOnce() }, 0, pollTickMs, TimeUnit.MILLISECONDS)
    }

    /**
     * How to poll now (#77): everything while the app is on screen or recording, only what the alerts and
     * the trip computer need in the background. Any thread.
     */
    private fun pollMode(): PollScheduler.Mode = PollScheduler.modeFor(appVisible, Recorder.isRecording)

    /** The app came into sight or went out of it ([screens]): polling follows. Main thread. */
    private fun onVisibilityChanged() {
        appVisible = screens.isVisible
        updatePollPace()
    }

    /**
     * Restart the polling task if its pace no longer fits [pollMode] (the app went out of sight or came back,
     * a recording started or stopped). The poller swaps its scheduler by itself (see [nextLiveValue]); this is
     * only how often it wakes. Live data stays on throughout. Main thread.
     */
    private fun updatePollPace() {
        val task = pollTask ?: return
        if (PollScheduler.tickMsFor(pollMode()) == pollTickMs) return
        task.cancel(false) // the worker is single-threaded: a tick in progress finishes before the new task runs
        schedulePolling()
    }

    private fun stopPolling() {
        pollTask?.cancel(false)
        pollTask = null
        worker.execute { codeCheck.cancel() } // its first readings will be stale by the time live data is back
        Session.liveOn = false
        emit { it.onLiveRunningChanged(false) }
    }

    /**
     * One polling tick: one request to the adapter. Usually the live value the scheduler says is most
     * due; at most every other tick, a step of the alert checks instead. Worker thread.
     * tools/live_check (simulateBackground) copies this turn order and runAlertCheckStep's to check the
     * background gaps: change them together.
     */
    private fun pollOnce() {
        if (Session.bridgeBusy) { codeCheck.cancel(); return } // the laptop has the adapter (and may clear codes)
        val l = Session.link ?: return
        if (l === lostLink) return // already reported; the reconnect or disconnect replaces it
        if (!formatReady(l, tellUser = false)) return // a message every tick would flood; the reconnect is on its way
        val alertTurn = lastTickWasValue
        lastTickWasValue = false
        if (alertTurn && alertCheckStep(l)) return
        val p = nextLiveValue()
        if (p == null) {
            // nothing to poll (every value hidden): the alert checks still get their turn
            if (!alertTurn) alertCheckStep(l)
            return
        }
        lastTickWasValue = true
        try {
            pollValue(l, p)
        } catch (e: IOException) {
            linkLost(l, e)
        } catch (e: Exception) {
            Session.log("Bad reply for PID ${"%02X".format(p.pid)}: ${e.message}")
        }
    }

    /** The live value to ask for now, marked as asked; null if there's none. Worker thread. */
    private fun nextLiveValue(): Pid? {
        val pids = Session.activePids
        val mode = pollMode()
        if (mode != scheduler.mode) {
            scheduler = PollScheduler.forMode(mode, ALERT_PIDS)
            scheduledPids = null
            Session.log(if (mode == PollScheduler.Mode.BACKGROUND) "Live data: app out of sight, reading only what the alerts and trip need"
                else "Live data: reading every value again")
        }
        if (pids !== scheduledPids) { scheduler.setPids(pids.map { it.pid }); scheduledPids = pids }
        val now = System.currentTimeMillis()
        val pid = scheduler.next(now) ?: return null
        scheduler.asked(pid, now)
        return pids.firstOrNull { it.pid == pid }
    }

    /** One step of the alert checks, if one is due. @return true if it sent a request. Worker thread. */
    private fun alertCheckStep(l: ObdLink): Boolean = try {
        runAlertCheckStep(l)
    } catch (e: IOException) {
        linkLost(l, e); true
    } catch (e: ObdOnUds.Unreadable) {
        // the scan a new-code alert starts, on a car whose OBD on UDS code answers can't be read
        Session.log("Code scan failed: ${e.message}")
        message(CODES_UNREADABLE)
        true
    } catch (e: Exception) {
        Session.log("Alert check failed: ${e.message}") // CodeCheck cancelled itself
        true
    }

    /**
     * Any thread (the bridge calls it from its own after each change). Once the laptop has gone and the
     * bridge's restore has run: if it stopped part-way, end the connection like a dropped link, so the
     * automatic reconnect resets the adapter. Queued on the worker, so it runs after the restore even when
     * the bridge stopped waiting for it.
     */
    private fun checkBridgeRestore() {
        val l = Session.link ?: return
        if (Session.bridgeBusy || !l.formatRestorePending) return
        worker.execute {
            if (Session.link !== l) return@execute // already replaced by a disconnect or another connection
            FormatGuard.restoreFailure(l)?.let { linkLost(l, it) }
        }
    }

    /**
     * Guard at the top of every adapter job: false while the bridge's restore is left unfinished, until the
     * reconnect replaces the link, so nothing is read in the laptop's format. Worker thread.
     * @param tellUser say so with a message (user actions); false for automatic work.
     */
    private fun formatReady(l: ObdLink, tellUser: Boolean = true): Boolean =
        FormatGuard.ready(l, if (tellUser) { text -> emit { it.onMessage(text) } } else null)

    /**
     * Report a broken link once, however many ticks run before the disconnect lands. Worker thread.
     * @param detail the state detail while it reconnects.
     * @param isReset see [onLinkLost].
     */
    private fun linkLost(l: ObdLink, e: IOException, detail: String = DROPPED_OUT, isReset: Boolean = false) {
        if (l === lostLink) return
        onLinkLost(e, detail, isReset)
        lostLink = l
    }

    /** Ask for one live value and pass the reading on. Worker thread. */
    private fun pollValue(l: ObdLink, p: Pid) {
        val started = System.currentTimeMillis()
        val raw = l.send("01%02X".format(p.pid), 2000)
        timing.request(p.pid, started, System.currentTimeMillis())
        timing.logIfDue()
        // filler only (the computer with the value missed this one) counts as no answer
        val answer = ObdParser.mode01Data(raw, p.pid, p.bytes)
        val v = answer?.let(p::valueOf)
        val data = answer?.takeIf { v != null }
        val extra = data?.let { d -> p.extra?.invoke(d) }
        val tracker = if (p.pid in ALERT_PIDS) alertPidMisses else misses
        if (data == null) {
            val hide = tracker.missed(p.pid, System.currentTimeMillis())
            if (hide && p.pid != Pids.RPM && p.pid != Pids.SPEED) {
                // the car listed it but never answers: hide it
                Session.activePids = Session.activePids.filter { it.pid != p.pid }
                Session.log("PID ${"%02X".format(p.pid)} never answers; hiding it")
                val now = Session.activePids
                emit { it.onLivePidsChanged(now) }
                applyAlerts(alertMonitor.readingLost(p.pid))
                if (p.pid == AlertMonitor.PID_COOLANT || p.pid == AlertMonitor.PID_OIL) {
                    emit { it.onMessage("${p.label} stopped answering, so it can't warn about overheating on this drive") }
                }
                return
            }
        } else tracker.answered(p.pid)
        if (v != null) {
            History.add(p.pid, v)
            applyAlerts(alertMonitor.reading(p.pid, v, History.latest(Pids.RPM, RPM_MAX_AGE_MS), System.currentTimeMillis(),
                History.latest(Pids.SPEED, SPEED_MAX_AGE_MS)))
        }
        if (p.pid == Pids.RPM || p.pid == Pids.SPEED) {
            Trip.tick()
            val now = System.currentTimeMillis()
            if (now - lastTripEmit >= 1000) {
                lastTripEmit = now
                appContext?.let { FuelRange.track(it, if (Session.isDemo) FuelRange.DEMO_KEY else learningCarId, Trip.snapshot()) }
                emit { it.onTripChanged() }
            }
        }
        emit { it.onLiveValue(p, v, extra) }
    }

    // ================================================================ fault codes

    /** Mode 01 PID 01 → (check-engine light on?, stored code count). Worker thread. */
    private fun readMil(l: ObdLink): Pair<Boolean, Int>? = CodeCheck.milFrom(l.send("0101"))

    /** Stored, pending and permanent codes, then the freeze frame. */
    fun scanCodes() {
        if (bridgeBlocks()) return
        val l = Session.link ?: return
        worker.execute {
            if (!formatReady(l)) return@execute
            try {
                runScan(l)
            } catch (e: IOException) {
                onLinkLost(e)
            } catch (e: ObdOnUds.Unreadable) {
                Session.log("Code scan failed: ${e.message}")
                message(CODES_UNREADABLE)
            } catch (e: Exception) {
                Session.log("Code scan failed: ${e.message}") // the executor would drop it unseen
            }
        }
    }

    /**
     * The scan itself. Worker thread (also used directly by the driving-alert code check).
     * @throws IOException when the link breaks; the caller reports it (once).
     */
    private fun runScan(l: ObdLink) {
        codeCheck.cancel() // this reads the codes afresh; a half-done check would be out of date
        emit { it.onScanRunning(true) }
        try {
            val mil = readMil(l)
            val list = readDtcsByModule(l)
            fun of(k: Dtc.Kind) = list.filter { it.kind == k }.map { it.code }.distinct()
            val stored = of(Dtc.Kind.STORED)
            val pending = of(Dtc.Kind.PENDING)
            val permanent = of(Dtc.Kind.PERMANENT)
            Session.dtcList = list
            // the engine range now has newer word; the other computers' codes stay as last read
            Session.computerScan = Session.computerScan?.afterEmissionsScan()
            Session.mil = Triple(mil?.first, stored.size, pending.size)
            Session.codes = Pair(stored, pending)
            Session.permanent = permanent
            alertMonitor.codesRead(mil?.first, stored + pending) // seen now: no "new code" alert for these later
            Recorder.event("codes scanned", if (list.isEmpty()) "none" else list.joinToString("; ") { "${it.code} ${it.kind.name.lowercase()} (${it.module})" })
            emit { it.onMilChanged(); it.onCodesChanged() }
            // an OBD-on-UDS car's freeze frames (service 19 04) aren't read yet: left as not read, not "none"
            Session.freezeFrame = if (l.usesObdOnUds) null else readFreezeFrame(l)
            saveCheck(l)
            emit { it.onFreezeChanged(); it.onHistoryChanged() }
        } finally {
            emit { it.onScanRunning(false) } // also on a bad reply, so the spinner never sticks
        }
    }

    /** Mode 04. The UI must confirm with the user first (see CLAUDE.md, safety text). */
    fun clearCodes() {
        if (bridgeBlocks()) return
        val l = Session.link ?: return
        val codesBefore = (Session.codes?.let { it.first + it.second } ?: emptyList()).distinct()
        worker.execute {
            if (!formatReady(l)) return@execute
            codeCheck.cancel() // readings from before the clear must not be compared with after it
            try {
                val r = l.send("04", 8000)
                val ok = ObdParser.cleanLines(r).any { it.startsWith("44") }
                val mil = readMil(l)
                Session.mil = Triple(mil?.first, mil?.second ?: 0, 0)
                // permanent codes are NOT cleared by mode 04; the car removes them after re-testing
                if (ok) {
                    Session.codes = Pair(emptyList(), emptyList()); Session.freezeFrame = null
                    Session.dtcList = Session.dtcList.filter { it.kind == Dtc.Kind.PERMANENT }
                    // Mode 04 reaches only the emissions computers: the ABS, airbag… codes stay as last read
                    Session.computerScan = Session.computerScan?.afterEmissionsScan()
                    applyAlerts(alertMonitor.codesCleared(mil?.first), byUser = true)
                }
                Recorder.event("codes cleared", if (ok) "ok" else "refused: ${r.trim()}")
                if (ok) appContext?.let {
                    CheckHistory.addClear(it, codesBefore, Session.isDemo) // under the connected car (CheckHistory.carForNewChecks)
                    emit { v -> v.onHistoryChanged() }
                }
                emit { it.onMilChanged(); it.onFreezeChanged(); it.onCodesCleared(ok, r.trim()) }
            } catch (e: IOException) { onLinkLost(e) }
        }
    }

    /** Mode 02: the snapshot saved when a fault code was set. Worker thread. */
    private fun readFreezeFrame(l: ObdLink): FreezeFrame {
        val sup = ObdParser.supportedPids(l.send("020000"), 0x00, "42")
        val dtc = ObdParser.freezeData(l.send("020200"), 0x02, 2)?.let { ObdParser.decodeDtc(it[0], it[1]) }
        if (sup.isEmpty() && dtc == null) return FreezeFrame(null, emptyList())
        val values = mutableListOf<Pair<Pid, Double>>()
        for (p in Pids.LIVE) {
            if (p.pid !in sup) continue
            val d = ObdParser.freezeData(l.send("02%02X00".format(p.pid)), p.pid, p.bytes) ?: continue
            values += p to (p.valueOf(d) ?: continue)
        }
        return FreezeFrame(dtc, values)
    }

    // ================================================================ vehicle info

    /** Battery, status PIDs and readiness (short, safe requests). */
    fun refreshVehicleInfo() {
        if (bridgeBlocks()) return
        val l = Session.link ?: return
        worker.execute {
            if (!formatReady(l)) return@execute
            try {
                readBasics(l)
                emit { it.onVehicleChanged() }
            } catch (e: IOException) { onLinkLost(e) }
        }
    }

    /** Worker thread. */
    private fun readBasics(l: ObdLink) {
        Session.battery = l.readVoltage().volts?.let { String.format(Locale.US, "%.1fV", it) } ?: "—"
        val info = mutableListOf<Pair<String, String>>()
        for (ip in InfoPids.ALL) {
            if (ip.pid !in Session.supported) continue
            val d = ObdParser.mode01Data(l.send("01%02X".format(ip.pid)), ip.pid, ip.bytes) ?: continue
            info += ip.label to ip.decode(d)
            if (ip.pid == 0x51) Session.fuelType = d[0]
        }
        Session.info = info
        Readiness.read(l)?.let { Session.readiness = it }
    }

    /**
     * Mode 09: VIN, calibration IDs, computer name. Each result is saved as soon as it arrives.
     * Long replies can make clone adapters reboot; the UI must warn first (see CLAUDE.md).
     */
    fun readEcuIds() {
        if (bridgeBlocks()) return
        val l = Session.link ?: return
        emit { it.onEcuReadRunning(true) }
        worker.execute {
            if (!formatReady(l)) { emit { it.onEcuReadRunning(false) }; return@execute }
            try { l.engineOnly {
                val sup9 = ObdParser.supportedPids(l.send("0900"), 0x00, "49")
                Session.log("Mode 09 supports: ${sup9.sorted().joinToString { "%02X".format(it) }}")
                fun save(label: String, value: String) {
                    Session.ecu = Session.ecu.filter { it.first != label } + (label to value)
                    emit { it.onVehicleChanged() }
                }
                if (sup9.isEmpty() || 0x02 in sup9) {
                    // same rule as the automatic read: a failed or partial reply leaves the VIN as it was
                    val vin = LegacyInfo.readVin(l.isCan, l.protocol, checkBytesUsable, VinAutoRead.TIMEOUT_MS,
                        { cmd, timeout -> l.send(cmd, timeout) }, Session::log)
                    if (vin != null) Session.vin = vin else Session.log("Couldn't read the VIN (no clear answer)")
                    emit { it.onVehicleChanged() }
                    if (vin != null) main.post { if (Session.link === l) matchCar() }
                }
                if (0x04 in sup9) readText(l, 0x04)
                    .takeIf { it.isNotEmpty() }?.let { save("Calibration ID", it.joinToString("\n")) }
                if (0x0A in sup9) readText(l, 0x0A)
                    .takeIf { it.isNotEmpty() }?.let { save("Computer name", it.joinToString("\n")) }
                if (sup9.isEmpty() && Session.ecu.isEmpty()) save("Computer IDs", "Not reported by this car")
                Unit
                }
                emit { it.onEcuReadRunning(false) }
            } catch (e: IOException) {
                emit { it.onEcuReadRunning(false) }
                onLinkLost(e)
            }
        }
    }

    /** Which link loss to blame on the automatic VIN read (worker thread only). */
    private val vinBlame = VinAutoRead.LossBlame()

    /**
     * After connecting: read the VIN by itself, unless it's known already or this adapter dropped out
     * doing it before (see [VinAutoRead]). Main thread; the read runs on the worker between ticks.
     */
    private fun scheduleVinRead(l: ObdLink, delayMs: Long = VinAutoRead.DELAY_MS) {
        val ctx = appContext
        val address = if (Session.isDemo) null else Session.lastAdapter?.key
        val skipped = address != null && ctx != null && AutoConnect.skipsAutoVin(ctx, address)
        if (skipped) Session.log("Not reading the VIN by itself: this adapter dropped out doing it before")
        if (!VinAutoRead.shouldRead(Session.vin != Session.VIN_UNKNOWN, skipped)) return
        val gen = connectGen
        worker.schedule({ readVinOnce(l, address, gen) }, delayMs, TimeUnit.MILLISECONDS)
    }

    /** One VIN read (support list, then PID 02) from the engine computer only. Worker thread. */
    private fun readVinOnce(l: ObdLink, address: String?, gen: Int) {
        if (Session.link !== l || Session.vin != Session.VIN_UNKNOWN) return
        if (Session.bridgeBusy) { main.post { if (gen == connectGen) scheduleVinRead(l, VinAutoRead.BRIDGE_RETRY_MS) }; return }
        if (!formatReady(l, tellUser = false)) return // the reconnect replaces this link and reads the VIN again
        vinBlame.started(l, address)
        try {
            val vin = l.engineOnly {
                val support = l.send("0900")
                checkNotRestarted(support)
                val sup9 = ObdParser.supportedPids(support, 0x00, "49")
                if (!VinAutoRead.shouldAskVin(sup9)) Session.VIN_NOT_REPORTED
                // every reply checked: an older car whose headers-on reply can't be used is asked twice
                else LegacyInfo.readVin(l.isCan, l.protocol, checkBytesUsable, VinAutoRead.TIMEOUT_MS,
                    { cmd, timeout -> l.send(cmd, timeout).also { checkNotRestarted(it) } }, Session::log)
            }
            vinBlame.returned(System.currentTimeMillis())
            if (vin == null) { Session.log("Couldn't read the VIN (no clear answer); it stays unknown"); return }
            address?.let { a -> appContext?.let { AutoConnect.clearAutoVinStrikes(it, a) } }
            // on the main thread, so a disconnect that happened meanwhile can't get this car's VIN
            main.post {
                if (gen != connectGen || Session.link !== l || Session.vin != Session.VIN_UNKNOWN) return@post
                Session.vin = vin
                Session.log("VIN read after connecting: $vin")
                emit { it.onVehicleChanged() }
                matchCar()
            }
        } catch (e: IOException) {
            linkLost(l, e) // onLinkLost asks vinBlame whether this read caused it
        } catch (e: Exception) {
            vinBlame.returned(System.currentTimeMillis())
            Session.log("Couldn't read the VIN: ${e.message}")
        }
    }

    /** Mode 09 text items ([pid] 04 calibration IDs, 0A ECU name), every module's. Worker thread. */
    private fun readText(l: ObdLink, pid: Int): List<String> =
        LegacyInfo.readText(pid, l.isCan, l.protocol, checkBytesUsable, MODE09_TEXT_TIMEOUT_MS, { cmd, timeout -> l.send(cmd, timeout) }, Session::log)

    /** Throws if [reply] shows the adapter restarted; a low-voltage reset isn't blamed on the read. */
    private fun checkNotRestarted(reply: String) {
        when (VinAutoRead.restartIn(reply)) {
            VinAutoRead.Restart.OVERFLOW -> throw IOException("The adapter restarted while reading the VIN")
            VinAutoRead.Restart.LOW_VOLTAGE -> { vinBlame.clear(); throw IOException("The adapter restarted (low voltage)") }
            null -> Unit
        }
    }

    /** A link was lost (worker thread): if an automatic VIN read on it caused that, give the adapter a strike. */
    private fun noteVinReadLoss() {
        val address = vinBlame.onLoss(Session.link, System.currentTimeMillis()) ?: return
        val ctx = appContext ?: return
        if (AutoConnect.strikeAutoVin(ctx, address)) {
            Session.log("The adapter dropped out while reading the VIN twice in a row: from now on it's only read from the menu")
        } else {
            Session.log("The adapter dropped out while reading the VIN (once; a second time in a row and it won't be read automatically)")
        }
    }

    // ================================================================ modules & codes per module

    /** Turn headers on for [block] so replies show which module sent them. Worker thread. */
    private fun <T> withHeaders(l: ObdLink, block: () -> T): T {
        l.send("ATH1")
        try { return block() } finally { l.send("ATH0") }
    }

    /**
     * Whether this connection's adapter shows usable check bytes with headers on (older cars only; see
     * [LegacyInfo.checkBytesUsable]). Set by [discoverModules] on every connection; worker thread.
     */
    @Volatile private var checkBytesUsable = true

    /** Which modules answer, and how many PIDs each supports; also decides [checkBytesUsable]. Worker thread. */
    private fun discoverModules(l: ObdLink): List<Module> = try {
        checkBytesUsable = true
        val raw = withHeaders(l) { l.send("0100", 6000) }
        if (!l.isCan && !LegacyInfo.checkBytesUsable(raw, l.protocol)) {
            checkBytesUsable = false
            Session.log("This adapter's lines with headers on can't be checked: the VIN and computer IDs are read with headers off")
        }
        Diagnostics.modulesFrom(raw, l.isCan, l.is29bit, l.protocol)
    } catch (e: IOException) { throw e } catch (e: Exception) {
        Session.log("Module discovery failed: ${e.message}"); emptyList()
    }

    /**
     * Stored (03), pending (07) and permanent (0A) codes, tagged with the module that reported them.
     * Falls back to the plain (headers off) parser if the tagged replies can't be read.
     */
    private fun readDtcsByModule(l: ObdLink): List<Dtc> {
        // OBD on UDS: service 19's answers say which computer sent each code and keep its failure type
        // (an answer it can't read throws: the scan fails with a log line instead of saving "no codes")
        if (l.usesObdOnUds) return withHeaders(l) { ObdOnUds.readEmissionCodes({ cmd, timeout -> l.send(cmd, timeout) }, l.is29bit, Session::log) }
        val modes = listOf(Triple("03", 0x43, Dtc.Kind.STORED), Triple("07", 0x47, Dtc.Kind.PENDING),
            Triple("0A", 0x4A, Dtc.Kind.PERMANENT))
        try {
            val raws = withHeaders(l) { modes.map { l.send(it.first, 6000) } }
            val perMode = modes.mapIndexed { i, (_, modeByte, kind) ->
                Diagnostics.dtcsFrom(raws[i], modeByte, kind, l.isCan, l.is29bit, l.protocol)
            }
            // an older car with no permanent-code support refuses 0A: the other two still count
            if (perMode.any { it != null }) return perMode.flatMap { it.orEmpty() }.distinct()
            Session.log("Tagged code replies not understood; using the plain reader")
        } catch (e: IOException) { throw e } catch (e: Exception) {
            Session.log("Tagged code read failed (${e.message}); using the plain reader")
        }
        val out = mutableListOf<Dtc>()
        for ((cmd, modeByte, kind) in modes) {
            ObdParser.parseDtcs(l.send(cmd, 6000), "%02X".format(modeByte), l.isCan)
                .forEach { out += Dtc(it, kind, "Unknown module") }
        }
        return out
    }

    // ================================================================ codes from every computer

    private val readingAllComputers = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Why the connected car's other computers (ABS, airbags…) can't be read, as a sentence to show; null when they
     * can (11-bit CAN), or when nothing is connected.
     */
    val otherComputersUnavailable: String?
        get() = Session.link?.let { AllComputers.unavailableReason(it.isCan, it.is29bit) }

    /**
     * Read the codes of every computer the app knows for this car: the standard range and, by the make from the
     * VIN (or the saved car's make), its ABS, airbag, body and instrument computers (see [AllComputers]).
     * Read-only. Live values pause meanwhile (a few seconds). Progress: [ObdView.onScanRunning]; how each
     * computer answered and its codes go into [Session.computerScan] (not [Session.dtcList], which stays the
     * emissions scan's) with [ObdView.onCodesChanged], and a one-line result comes as [ObdView.onMessage]. On a
     * car where this can't be done, only the message (see [otherComputersUnavailable]).
     */
    fun scanAllComputers() {
        if (bridgeBlocks()) return
        val l = Session.link ?: run { message("Connect to the car first"); return }
        AllComputers.unavailableReason(l.isCan, l.is29bit)?.let { message(it); return }
        if (!readingAllComputers.compareAndSet(false, true)) { message("Already reading every computer"); return }
        val make = if (Session.isDemo) AllComputers.DEMO_MAKE else AllComputers.makeOf(Session.vin, currentCar?.make)
        emit { it.onScanRunning(true) }
        worker.execute {
            try {
                if (!formatReady(l)) return@execute
                readAllComputers(l, make)
            } catch (e: IOException) {
                Session.log("Reading every computer stopped: ${e.message}")
                if (Session.link === l) linkLost(l, e) // else the user already let go of this adapter
            } catch (e: AllComputers.Failed) {
                // a bug, not the car: say so instead of ending without a word
                val cause = e.cause ?: e
                Session.log("Reading every computer failed: ${cause.javaClass.simpleName}: ${cause.message}")
                message("Reading every computer failed: ${cause.message ?: cause.javaClass.simpleName}. The Log tab has details.")
                if (!e.restored && Session.link === l) resetAfterAllComputers(l)
            } catch (e: Exception) {
                // a bug before the read started (nothing was switched): say so
                Session.log("Reading every computer failed: ${e.javaClass.simpleName}: ${e.message}")
                message("Reading every computer failed: ${e.message ?: e.javaClass.simpleName}. The Log tab has details.")
            } finally {
                readingAllComputers.set(false)
                emit { it.onScanRunning(false) } // also on a failure, so the spinner never sticks
            }
        }
    }

    /** The read itself. Worker thread. @throws IOException when the link breaks. */
    private fun readAllComputers(l: ObdLink, make: DtcDescriptions.Make?) {
        Session.log("Reading every computer (make: ${make?.label ?: "not known"})")
        val scan = AllComputers.run(l, AllComputers.computersFor(make), knowsMake = AllComputers.knowsComputersOf(make), log = Session::log,
            stop = { Session.link !== l || Session.bridgeBusy })
        if (Session.link !== l) return // the user let go of this adapter meanwhile
        Session.computerScan = scan
        Recorder.event("all computers read", scan.summary)
        emit { it.onCodesChanged(); it.onMessage(scan.summary) }
        if (!scan.restored) resetAfterAllComputers(l)
    }

    /**
     * The adapter didn't confirm it's back to every computer with headers off, and live values can't be read
     * like that: reconnect, which sets it up afresh. The same car, so the read's result is kept. Worker thread.
     */
    private fun resetAfterAllComputers(l: ObdLink) {
        Session.log("The adapter didn't confirm it's back to normal after reading every computer: reconnecting to reset it")
        linkLost(l, IOException("Resetting the adapter after reading every computer"), RESETTING_ADAPTER, isReset = true)
    }

    // ================================================================ Mode 06 test results

    /**
     * Reads the car's own self-test results: misfire counts per cylinder, catalyst, O2 sensors…
     * CAN cars only (most 2008+ cars). Sent to the engine computer only (long replies).
     */
    fun readTests() {
        if (bridgeBlocks()) return
        val l = Session.link ?: return
        if (!l.isCan) {
            Session.tests = emptyList()
            emit { it.onTestsChanged(); it.onMessage("Test results are only available on CAN cars (most 2008 and newer)") }
            return
        }
        if (l.usesObdOnUds) {
            // J1979-2 moves them to service 22 DIDs F6xx, whose layout isn't confirmed yet (see ObdOnUds)
            Session.tests = emptyList()
            emit { it.onTestsChanged(); it.onMessage(TESTS_NOT_ON_UDS) }
            return
        }
        emit { it.onTestsRunning(true) }
        worker.execute {
            if (!formatReady(l)) { emit { it.onTestsRunning(false) }; return@execute }
            try {
                val results = l.engineOnly {
                    withHeaders(l) {
                        val mids = mutableSetOf<Int>()
                        var base = 0x00
                        while (base <= 0xE0) {
                            if (base != 0 && base !in mids) break
                            val raw = l.send("06%02X".format(base), 6000)
                            for (m in Diagnostics.messages(raw, l.isCan, l.is29bit)) {
                                val d = m.data
                                if (d.size >= 6 && d[0] == 0x46 && d[1] == base) {
                                    for (byteIdx in 0 until 4) for (bit in 0 until 8)
                                        if (d[2 + byteIdx] and (0x80 shr bit) != 0) mids += base + byteIdx * 8 + bit + 1
                                }
                            }
                            base += 0x20
                        }
                        Session.log("Mode 06 monitors: ${mids.sorted().joinToString { "%02X".format(it) }}")
                        val all = mutableListOf<TestResult>()
                        for (mid in mids.sorted()) {
                            if (mid % 0x20 == 0) continue // range markers, not monitors
                            all += Diagnostics.testResults(
                                Diagnostics.messages(l.send("06%02X".format(mid), 8000), l.isCan, l.is29bit),
                                l.isCan, l.is29bit)
                        }
                        all
                    }
                }
                Session.tests = results
                Session.misfire = Misfire.summarize(results)
                Session.misfire?.let { Session.log("Misfire verdict: ${it.verdict} — ${it.reason}") }
                val failed = results.filter { !it.passed }
                Recorder.event("tests read", "${results.size} results, ${failed.size} outside limits" +
                    if (failed.isEmpty()) "" else ": " + failed.joinToString("; ") { "${it.monitor} / ${it.test}" })
                emit { it.onTestsChanged(); it.onTestsRunning(false) }
            } catch (e: IOException) {
                emit { it.onTestsRunning(false) }
                onLinkLost(e)
            }
        }
    }

    // ================================================================ manufacturer-specific data probe

    private val probing = java.util.concurrent.atomic.AtomicBoolean(false)

    /** A [probeMakerData] is running. */
    val isProbing: Boolean get() = probing.get()

    /**
     * Ask the engine and gearbox computers which manufacturer-specific values they answer (Mode 21/22,
     * read-only) and sample them next to standard readings, for mapping a car's extra values (issue #5).
     * Takes a few minutes; live values pause meanwhile. Messages ([ObdView.onMessage]) say when it starts
     * and ends; afterwards [probeShareIntent] shares the report. 11-bit CAN cars only.
     */
    fun probeMakerData() {
        if (bridgeBlocks()) return
        val l = Session.link
        val ctx = appContext
        if (l == null || ctx == null) { emit { it.onMessage("Connect to the car first") }; return }
        if (!l.isCan || l.is29bit) {
            emit { it.onMessage("The extra-data probe works on cars with 11-bit CAN only (protocol 6 or 8); this one is ${l.protocol}") }
            return
        }
        if (!probing.compareAndSet(false, true)) { emit { it.onMessage("The probe is already running") }; return }
        emit { it.onMessage("Probing the car: live values and warnings pause for a few minutes") }
        worker.execute {
            try {
                if (!formatReady(l)) return@execute // finally lets go of the probe flag
                val started = Date()
                // a disconnect, or a connection to anything else, replaces Session.link: stop at the next request.
                // The probe turns headers on and off itself, so a failure putting them back can't lose its results.
                val result = MakerProbe.run(l, { Session.log("Probe: $it") }, stop = { Session.link !== l },
                    screen = { line -> emit { it.onMessage(line) } })
                // read before any reset, which may clear the car's details
                val intro = listOf(
                    "mobilemek extra-data probe, " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(started),
                    "VIN: ${Session.vin}", "Adapter: ${l.elmVersion}, protocol ${l.protocol}",
                    "Read-only requests (Mode 21 and 22) to the engine (7E0) and gearbox (7E1).")
                val ours = Session.link === l
                val dropped = result.linkError
                val reset = !result.restored && ours && dropped == null
                Session.log("Probe: ${result.found.size} answered, ${result.absent.size} computers silent")
                // before the files: whatever happens writing them, the adapter mustn't stay on one computer
                // (a dropped link reconnects; that comes after the files, so they're written before the screen changes)
                if (reset) resetAfterProbe(l)
                if (writeProbe(ctx, started, result, intro)) {
                    val early = result.samplingEnded?.let { " Sampling ended early (${result.samples.size} rounds): $it" }.orEmpty()
                    emit { it.onMessage("Probe done: ${result.found.size} values answered.$early Share the report from the developer menu." +
                        if (reset) " The adapter didn't go back to normal, so the app resets the connection." else "") }
                }
                // asked again: the user may have let go of this adapter while the files were written
                if (dropped != null && Session.link === l) linkLost(l, dropped)
            } catch (e: MakerProbe.Stopped) {
                Session.log("Probe: ${e.message}")
                emit { it.onMessage(e.message ?: MakerProbe.STOPPED) }
                if (!e.restored && Session.link === l) resetAfterProbe(l)
            } catch (e: IOException) {
                Session.log("Probe stopped: ${e.message}")
                if (Session.link === l) linkLost(l, e) // else the user already let go of this adapter
            } catch (e: Exception) {
                // a bug, not the car: say so instead of ending without a word. The probe tried to put the
                // adapter back, unconfirmed; resetting is cheap next to live data read the wrong way
                Session.log("Probe failed: ${e.javaClass.simpleName}: ${e.message}")
                emit { it.onMessage("The probe failed: ${e.message ?: e.javaClass.simpleName}. The Log tab has details.") }
                if (Session.link === l) resetAfterProbe(l)
            } finally {
                probing.set(false)
            }
        }
    }

    /** The adapter may still be talking to one computer only: reconnect, which sets it up afresh. Worker thread. */
    private fun resetAfterProbe(l: ObdLink) {
        Session.log("The adapter didn't confirm it's back to all computers after the probe: reconnecting to reset it")
        linkLost(l, IOException("Reconnecting to reset the adapter after the probe"))
    }

    /** Saves the report and samples, then keeps only the last [PROBES_KEPT] runs; false if they couldn't be saved. Worker thread. */
    private fun writeProbe(ctx: Context, started: Date, result: MakerProbe.Result, intro: List<String>): Boolean {
        val dir = RecordingsProvider.probesDir(ctx)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(started)
        val (report, samples) = MakerProbe.fileNames(PROBE_PREFIX, stamp)
        try {
            File(dir, report).writeText(MakerProbe.report(result, intro))
            File(dir, samples).writeText(MakerProbe.samplesCsv(result))
        } catch (e: IOException) {
            // not the adapter's fault: keep the connection, say what happened
            Session.log("Probe report $stamp couldn't be written: ${e.message}")
            emit { it.onMessage("The probe finished, but its report couldn't be saved: ${e.message}") }
            return false
        }
        MakerProbe.toDelete(dir.list()?.toList().orEmpty(), PROBE_PREFIX, PROBES_KEPT, PROBE_PREFIX + stamp).forEach { name ->
            if (!File(dir, name).delete()) Session.log("Couldn't delete old probe file $name")
        }
        return true
    }

    /** Share intent for the last two probe runs (e.g. cold and warm), or null if there is none. */
    fun probeShareIntent(): Intent? {
        val ctx = requireContext("probeShareIntent")
        val dir = RecordingsProvider.probesDir(ctx)
        val files = MakerProbe.runs(dir.list()?.toList().orEmpty(), PROBE_PREFIX).take(PROBES_SHARED).flatten()
            .map { File(dir, it) }.takeIf { it.isNotEmpty() } ?: return null
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.map { RecordingsProvider.probeUriFor(ctx, it) }))
            putExtra(Intent.EXTRA_SUBJECT, "mobilemek extra-data probe")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    // ================================================================ driving alerts

    /** Active alerts are in [Session.alerts]. Dismissing one hides it (and its notification) until it happens again. */
    fun dismissAlert(kind: AlertKind) {
        worker.execute { applyAlerts(listOfNotNull(alertMonitor.dismiss(kind)), byUser = true) }
    }

    private fun newAlertMonitor() = AlertMonitor(
        chargesWhileDriving = { powerType.hasTractionBattery },
        // only what the user said counts here: an electric car not asked yet keeps the alerts it always had
        leadAcidLimitsApply = { battery12VChosen != Battery12VType.LITHIUM },
        describe = { code -> currentCar.let { car -> PlainTitles.of(DtcDescriptions.describe(code, Session.vin, car?.model, car?.year)) } },
        temperatureText = { Units.temperature(it).text },
    )

    /** A new connection starts with no alerts and no known codes. Worker thread. */
    private fun resetAlerts() {
        alertMonitor = newAlertMonitor()
        lastVoltageCheck = 0L
        codeCheck.reset()
        Session.alerts = emptyList()
    }

    /**
     * End of a drive (main thread). Clears now for the screen, and again on the worker: that runs
     * after any poll still in progress, which could otherwise write the old alerts back.
     */
    private fun clearAlerts() {
        Session.alerts = emptyList()
        worker.execute { Session.alerts = emptyList(); emit { it.onAlertsChanged() } }
    }

    /**
     * At most one request for the checks live polling doesn't cover: a step of the code check (every
     * [CodeCheck.PERIOD_MS]) and the adapter's voltage when the car reports none.
     * @return true if it sent a request. Worker thread.
     */
    private fun runAlertCheckStep(l: ObdLink): Boolean {
        val now = System.currentTimeMillis()
        if (codeCheck.isDue(now)) {
            codeCheck.step({ cmd, timeout -> l.send(cmd, timeout) }, l.isCan, now)?.let { finishCodeCheck(l, it) }
            return true
        }
        val carReportsVoltage = Session.activePids.any { it.pid == AlertMonitor.PID_MODULE_VOLTAGE }
        if (!carReportsVoltage && now - lastVoltageCheck >= VOLTAGE_CHECK_MS) {
            lastVoltageCheck = now
            val volts = l.readVoltage().volts
            if (volts != null) applyAlerts(alertMonitor.voltage(volts, History.latest(Pids.RPM, RPM_MAX_AGE_MS), now,
                History.latest(Pids.SPEED, SPEED_MAX_AGE_MS)))
            return true
        }
        return false
    }

    /**
     * Compare a finished code check with what's known; when something new shows up, run a full scan
     * so the codes screen, freeze frame and history match the alert. Worker thread.
     */
    private fun finishCodeCheck(l: ObdLink, r: CodeCheck.Result) {
        val changes = alertMonitor.codes(r.milOn, r.stored, r.pending, r.startedMs)
        if (r.milOn != null && r.milOn != Session.mil.first) {
            Session.mil = Session.mil.copy(first = r.milOn)
            emit { it.onMilChanged() }
        }
        applyAlerts(changes)
        if (changes.any { it is AlertChange.Raised }) {
            Session.log("New fault found while driving; reading the codes")
            runScan(l)
        }
    }

    /**
     * Publish alert changes: Session, log, recording, notification, screen. [byUser] = the user
     * cleared or dismissed it, so its notification goes too. An alert that ends by itself keeps its
     * notification: a driver who missed "overheating" should still find it afterwards. Worker thread.
     */
    private fun applyAlerts(changes: List<AlertChange>, byUser: Boolean = false) {
        if (changes.isEmpty()) return
        // a poll still finishing after Disconnect must not bring back alerts the disconnect cleared
        if (Session.link == null) return
        Session.alerts = alertMonitor.alerts
        val ctx = appContext
        for (c in changes) when (c) {
            is AlertChange.Raised -> {
                val a = c.alert
                Session.log("Alert: ${a.title}")
                Recorder.event("alert", "${a.title}: ${a.message.replace('\n', ' ')}")
                ctx?.let { ObdService.showAlert(it, a) }
            }
            is AlertChange.Cleared -> {
                Session.log("Alert ended: ${c.kind.name.lowercase()}")
                Recorder.event("alert ended", c.kind.name.lowercase())
                if (byUser) ctx?.let { ObdService.cancelAlert(it, c.kind) }
            }
        }
        emit { it.onAlertsChanged() }
    }

    // ================================================================ battery health

    /** The demo car connected last, so a 12V check can have it act out a parked car or a start ([DemoLink.play]). */
    @Volatile private var demoCar: DemoLink? = null
    /** What the user said the 12V battery is on a car that isn't saved (or the demo car), until the next connection. */
    @Volatile private var battery12VThisDrive: Battery12VType? = null
    /** The 12V check under way: its own object, so one that was stopped can tell it's no longer the current one. */
    private class Battery12VRun(val kind: Battery12VCheckKind)
    @Volatile private var battery12VRun: Battery12VRun? = null

    /** What the user said the current car's 12V battery is; null = not said. Set it with [setBattery12VType]. */
    val battery12VChosen: Battery12VType? get() = currentCar.let { if (it != null) it.battery12V else battery12VThisDrive }

    /**
     * What the 12V limits go by: what the user said, or lead-acid for a car with only an engine, or null = ask
     * (an electric car or hybrid: many have a lithium one, which none of the limits fit). [Battery12V.typeFor].
     */
    val battery12VType: Battery12VType?
        get() = Battery12V.typeFor(battery12VChosen, powerType,
            noEngineValues = state == State.CONNECTED && Pids.RPM !in Session.supported && AlertMonitor.PID_COOLANT !in Session.supported)

    /**
     * Say what the current car's 12V battery is (null = not sure). Kept with a saved car (and in backups); for the demo
     * car, or one that isn't saved, until the next connection. Then [ObdView.onCarsChanged].
     */
    fun setBattery12VType(type: Battery12VType?) {
        val ctx = requireContext("setBattery12VType")
        val car = currentCar
        battery12VThisDrive = if (car == null) type else null
        if (car != null) reportSave(CheckHistory.saveCar(ctx, car.copy(battery12V = type)), "the car")
        emit { it.onCarsChanged() }
    }

    /** The 12V checks that fit this car: the starting one only for a car whose engine it starts. */
    val battery12VKinds: List<Battery12VCheckKind>
        get() = Battery12V.kindsFor(powerType, reportsRpm = state != State.CONNECTED || Pids.RPM in Session.supported)

    /** The 12V check under way, or null. Changes arrive with [ObdView.onBattery12VChanged]. */
    @Volatile var battery12VProgress: Battery12VProgress? = null
        private set

    /** The last 12V check of this connection, also one that "couldn't check" (those aren't saved); null = none yet. */
    @Volatile var battery12VResult: Battery12VCheck? = null
        private set

    /**
     * Start a 12V battery check ([Battery12VCheckKind]); see [battery12VProgress] for what to tell the user to do.
     * Read-only. Live values go on during the resting and charging checks (5 s; up to 2 minutes when it isn't clearly
     * charging) and pause during the starting one (up to 90 s). A check with a verdict is saved ([battery12VChecks]).
     * Refused, with an [ObdView.onMessage], when nothing is connected, a laptop has the adapter, or the battery is
     * lithium or its type isn't known ([battery12VType]).
     */
    fun startBattery12VCheck(kind: Battery12VCheckKind) {
        if (bridgeBlocks()) return
        val l = Session.link
        if (l == null || state != State.CONNECTED) { message("Connect to the car first."); return }
        if (battery12VRun != null) return
        when (battery12VType) {
            Battery12VType.LITHIUM -> { message("The app's limits are for lead-acid batteries, so it can't judge a lithium one."); return }
            null -> { message("Choose the type of 12V battery first."); return }
            Battery12VType.LEAD_ACID -> Unit
        }
        if (kind !in battery12VKinds) { message("This car can't have that check."); return }
        val run = Battery12VRun(kind)
        battery12VRun = run
        battery12VResult = null
        battery12VProgress = Battery12VProgress(kind,
            if (kind == Battery12VCheckKind.STARTING) Battery12VProgress.Step.GET_READY else Battery12VProgress.Step.READING, null)
        batteryLog("${kind.label}, ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}" + if (Session.isDemo) " (demo car)" else "")
        batteryLog("Adapter: ${l.adapterInfo?.name ?: l.elmVersion}. Protocol: ${l.protocol}. Car: ${powerType.label}. " +
            "12V battery: ${Battery12VType.LEAD_ACID.label}${if (battery12VChosen == null) " (assumed)" else ""}")
        emit { it.onBattery12VChanged() }
        val stopped = { battery12VRun !== run || Session.link !== l || Session.bridgeBusy }
        val runner = Battery12VRunner(l, kind, powerType.hasTractionBattery, Session.supported, SystemClock::elapsedRealtime, Thread::sleep,
            ::batteryLog, stopped) { p ->
            if (battery12VRun === run) { battery12VProgress = p; emit { it.onBattery12VChanged() } }
        }
        worker.execute {
            // the demo car acts from here, not from the tap: a scan before this in the queue could outlast its start
            if (Session.isDemo && !stopped()) demoCar?.play(when (kind) {
                Battery12VCheckKind.RESTING -> DemoLink.BatteryScene.RESTED
                Battery12VCheckKind.STARTING -> DemoLink.BatteryScene.START
                Battery12VCheckKind.CHARGING -> null
            })
            battery12VStep(l, run, runner, stopped)
        }
    }

    /** Stop the 12V check under way, if any. Nothing is saved. */
    fun stopBattery12VCheck() {
        if (battery12VRun == null) return
        endBattery12VRun()
        emit { it.onBattery12VChanged() }
    }

    private fun endBattery12VRun() {
        battery12VRun = null
        battery12VProgress = null
        if (Session.isDemo) demoCar?.play(null)
    }

    /** One reading of a resting or charging check, then the next a second later with live values in between; or the whole starting check. Worker thread. */
    private fun battery12VStep(l: ObdLink, run: Battery12VRun, runner: Battery12VRunner, stopped: () -> Boolean) {
        if (stopped() || !formatReady(l)) { dropBattery12VRun(run); return }
        val result = try {
            if (run.kind == Battery12VCheckKind.STARTING) runner.start() ?: return dropBattery12VRun(run)
            else runner.step()
        } catch (e: IOException) {
            batteryLog("Connection lost: ${if (e is AdapterRestartedException) e.message else e.javaClass.simpleName}")
            finishBattery12VRun(run, Battery12VRunner.Result(
                if (run.kind == Battery12VCheckKind.STARTING) Battery12VOutcome.START_ADAPTER_LOST else Battery12VOutcome.ADAPTER_LOST, null))
            linkLost(l, e) // reconnecting also sets a restarted adapter up again
            return
        } catch (e: Exception) {
            Session.log("12V battery check failed: ${e.message}")
            return dropBattery12VRun(run)
        }
        if (result != null) finishBattery12VRun(run, result)
        else worker.schedule({ battery12VStep(l, run, runner, stopped) }, Battery12VWatch.STEP_MS, TimeUnit.MILLISECONDS)
    }

    /** A check that ended without a result (stopped, disconnected, the bridge took over). Worker thread. */
    private fun dropBattery12VRun(run: Battery12VRun) {
        if (battery12VRun !== run) return
        endBattery12VRun()
        emit { it.onBattery12VChanged() }
    }

    /** Keep the result, and save it when it's a verdict. Worker thread. */
    private fun finishBattery12VRun(run: Battery12VRun, r: Battery12VRunner.Result) {
        if (battery12VRun !== run) return // stopped just now: the user doesn't want it
        endBattery12VRun()
        val now = System.currentTimeMillis()
        val check = Battery12VCheck(now, now, Session.isDemo, run.kind, r.outcome, r.volts, r.lowest)
        battery12VResult = check
        val saved = r.outcome.verdict != BatteryVerdict.NOT_CHECKED && appContext?.let { CheckHistory.addBattery12V(it, check) } == true
        emit { it.onBattery12VChanged(); if (saved) it.onHistoryChanged() }
    }

    /** Battery results are the demo car's: it's connected, or was last with no saved car to show instead. */
    private val batteryOfDemo: Boolean get() = Session.isDemo && currentCar == null

    /** Whether a battery result is the current car's. Of a connected car that isn't saved, only this drive's are surely its own. */
    private fun isCurrentCars(demo: Boolean, carId: String?, timeMs: Long): Boolean =
        demo == batteryOfDemo && carId == currentCar?.id && (demo || !unsavedCarConnected || timeMs >= connectedSinceMs)

    /** Saved 12V checks of the current car, newest first; in demo mode the demo cars', without the checks this one can't have. */
    fun battery12VChecks(): List<Battery12VCheck> {
        val kinds = battery12VKinds
        return appContext?.let { ctx ->
            CheckHistory.battery12V(ctx).filter { isCurrentCars(it.demo, it.carId, it.timeMs) && (!it.demo || it.kind in kinds) }
        } ?: emptyList()
    }

    /** Saved main-battery estimates of the current car, newest first; like [battery12VChecks]. */
    fun batteryEstimates(): List<CapacityEstimate> =
        appContext?.let { ctx -> CheckHistory.estimates(ctx).filter { isCurrentCars(it.demo, it.carId, it.timeMs) } } ?: emptyList()

    /**
     * Work out the main battery's health from a charge and save it for the current car. Needs no connection.
     * Then [ObdView.onHistoryChanged].
     * @throws IllegalArgumentException when the figures can't be used; the message is a sentence for the user.
     */
    fun estimateBattery(input: ChargeInput): CapacityEstimate {
        val ctx = requireContext("estimateBattery")
        ChargeEstimate.problem(input)?.let { throw IllegalArgumentException(it) }
        val now = System.currentTimeMillis()
        val e = CapacityEstimate(now, now, batteryOfDemo, input, currentCar?.id)
        reportSave(CheckHistory.addEstimate(ctx, e), "the estimate")
        batteryLog("Estimate: ${input.addedKwh} kWh from ${input.startPercent} to ${input.endPercent} %, original ${input.originalKwh} kWh, " +
            "${input.meter.name}${input.chargeType?.let { " " + it.name } ?: ""}: ${e.health.text}")
        emit { it.onHistoryChanged() }
        return e
    }

    /** Delete one saved 12V check or estimate. Then [ObdView.onHistoryChanged]. */
    fun deleteBatteryResult(id: Long) {
        appContext?.let { CheckHistory.deleteBatteryResult(it, id) }
        if (battery12VResult?.id == id) battery12VResult = null
        emit { it.onHistoryChanged() }
    }

    /** How many battery results (12V checks and estimates) are saved under a car, for the question before deleting it. */
    fun batteryResultCount(carId: String): Int = appContext?.let { ctx ->
        CheckHistory.battery12V(ctx).count { it.carId == carId } + CheckHistory.estimates(ctx).count { it.carId == carId }
    } ?: 0

    /** The battery checks' own log, to share: without the VIN or the adapter's address ([BatteryLog]). Empty = nothing yet. */
    fun batteryLogText(): String = BatteryLog.text()

    private fun batteryLog(line: String) =
        BatteryLog.add(line, listOfNotNull(Session.vin.takeIf { it.length == Cars.VIN_LENGTH }, Session.lastAdapter?.key))

    // ================================================================ trip computer

    /** Current trip figures (distance, fuel, consumption…). */
    val trip: TripStats get() = Trip.snapshot()

    /**
     * How far the car can still go on the fuel in its tank, in km (show it with [Units.distance]), or
     * null: not connected, the car doesn't report its fuel level, it isn't saved or has no tank size
     * ([CarDetails.tankLitres]), or it reports no fuel use (see [TripStats.fuelUsedL]). The first time,
     * it needs a few km of driving; after that the car's fuel use over its last few hundred km counts
     * from the start of a drive. The demo car has a 50 L tank. Changes with the fuel level and with
     * [ObdView.onTripChanged]. An estimate, like a car's own: say so where it's shown in full.
     */
    val rangeKm: Double?
        get() {
            val ctx = appContext ?: return null
            if (state == State.OFFLINE) return null
            val tank = if (Session.isDemo) FuelRange.DEMO_TANK_L else currentCar?.tankLitres ?: return null
            return FuelRange.rangeKm(History.latest(FUEL_LEVEL_PID, FUEL_LEVEL_MAX_AGE_MS), tank,
                FuelRange.use(ctx, fuelUseKey(), Trip.snapshot()))
        }

    /**
     * The car's power type (#70) and which areas it doesn't have ([PowerInfo.notApplicable]): from the
     * connected car's fuel-type value (PID 51, read while connecting) and the current car's saved choice
     * ([Car.powerType]), by the rule in [PowerType.decide]. Offline, the current car's saved choice only.
     * Changes arrive with [ObdView.onVehicleChanged] (the fuel type is read with the vehicle info),
     * [ObdView.onCarsChanged] (another car, or its saved choice changed) and [ObdView.onStateChanged].
     * Reads the saved cars (a small file kept in memory): fine on the main thread.
     */
    val power: PowerInfo
        get() {
            val connected = state != State.OFFLINE
            return PowerType.decide(
                fuelCode = if (connected) Session.fuelType else null,
                saved = currentCar?.powerType,
                // the car listing 5B says it has a pack, even if it never answers it (see reportsBatteryPack)
                reportsPackLife = connected && BATTERY_PACK_PID in Session.supported,
                hasEngineValues = connected && (Pids.RPM in Session.supported || AlertMonitor.PID_COOLANT in Session.supported),
            )
        }

    /** [power]'s type: what screens go by. [PowerType.UNKNOWN] = treat it as a car with an engine. */
    val powerType: PowerType get() = power.type

    /**
     * The high-voltage battery pack, in %, from PID 5B, or null (offline, the car doesn't report it, not read yet
     * on this connection, or no reading in the last [PACK_MAX_AGE_MS]; [reportsBatteryPack] tells these apart). SAE J1979 names it "battery pack remaining life", but cars seem to use it
     * for the charge left (docs/ev-research.md): call it the battery's charge, not its health. It's also a
     * live value ([Session.activePids]); new readings come with [ObdView.onLiveValue].
     */
    val batteryPackPercent: Double?
        // only once connected: while connecting, History can still hold the last car's readings
        get() = if (state != State.CONNECTED) null else History.latest(BATTERY_PACK_PID, PACK_MAX_AGE_MS)

    /**
     * True while connected to a car whose battery pack (PID 5B) is being read: then a null [batteryPackPercent]
     * means the first reading hasn't come yet, not "this car doesn't report it". False offline, while connecting
     * (nothing is known yet), for cars that don't list 5B, and once a listed 5B that never answers is taken out
     * of the live values ([ObdView.onLivePidsChanged]).
     */
    val reportsBatteryPack: Boolean
        get() = PowerType.packReadable(state == State.CONNECTED, Session.activePids.map { it.pid })

    /** The car whose learned fuel use the range uses: the demo car, the saved car connected (a first guess too), or none. */
    private fun fuelUseKey(): String? = if (Session.isDemo) FuelRange.DEMO_KEY else CheckHistory.carForNewChecks

    fun resetTrip() {
        Trip.reset()
        Recorder.event("trip reset", "")
        emit { it.onTripChanged() }
    }

    // ================================================================ recording

    val isRecording get() = Recorder.isRecording

    /** The file being recorded right now, or null. */
    val currentRecording: File? get() = Recorder.current

    /** Start recording every live value (1 row per second) plus an events log. */
    fun startRecording() {
        val ctx = appContext ?: return
        if (state != State.CONNECTED) { emit { it.onMessage("Connect first to record a drive") }; return }
        try {
            val f = Recorder.start(ctx, Session.activePids)
            Session.log("Recording to ${f.name}")
        } catch (e: Exception) {
            emit { it.onMessage("Couldn't start recording: ${e.message}") }
        }
        updatePollPace() // a recording needs every column, also with the screen off
        emit { it.onRecordingChanged() }
    }

    fun stopRecording() {
        Recorder.stop()
        updatePollPace()
        emit { it.onRecordingChanged() }
    }

    /** Saved recordings, newest first. */
    fun recordings(): List<File> = appContext?.let { Recorder.files(it) } ?: emptyList()

    /** Intent to share a recording (CSV + events). Show it with Intent.createChooser. */
    fun shareIntent(file: File): Intent? = appContext?.let { Recorder.shareIntent(it, file) }

    fun deleteRecording(file: File) {
        Recorder.delete(file)
        emit { it.onRecordingChanged() }
    }

    // ================================================================ check history

    /** Save the scan that just finished. Worker thread. */
    private fun saveCheck(l: ObdLink) {
        val ctx = appContext ?: return
        val now = System.currentTimeMillis()
        val ready = Session.readiness?.second?.filter { it.state != Readiness.State.NOT_SUPPORTED }
        val tests = Session.tests
        val record = CheckRecord(
            id = now, timeMs = now, demo = Session.isDemo,
            vin = Session.vin.takeIf { it.length == 17 },
            adapter = l.elmVersion,
            milOn = Session.mil.first,
            // the emissions scan's codes only: the other computers' (Session.computerScan) aren't saved yet
            dtcs = Session.dtcList,
            readinessComplete = ready?.count { it.state == Readiness.State.COMPLETE },
            readinessTotal = ready?.size,
            batteryV = Session.battery.filter { it.isDigit() || it == '.' }.toDoubleOrNull(),
            coolantC = History.latest(0x05, 60_000),
            misfire = Session.misfire?.verdict,
            misfireCylinder = Session.misfire?.worstCylinder,
            testsFailed = tests?.count { !it.passed },
            // carId: CheckHistory.add puts it under the connected car, under its own lock
        )
        try {
            if (CheckHistory.add(ctx, record)) Session.log("Check saved (${record.codes.size} code(s))")
        } catch (e: Exception) {
            Session.log("Couldn't save check: ${e.message}")
        }
    }

    /** Saved checks, newest first. Includes demo checks (see CheckRecord.demo). */
    fun checkHistory(): List<CheckRecord> = appContext?.let { CheckHistory.all(it) } ?: emptyList()

    /** What changed since the previous check of the same car, or null for the first one. */
    fun checkDiff(r: CheckRecord): CheckDiff? = appContext?.let { CheckHistory.diff(it, r) }

    /** Codes that were cleared and came back on the same car: "switched off but never fixed". Only [carId]'s when given. */
    fun comebacks(demo: Boolean = Session.isDemo, carId: String? = null): List<Comeback> =
        appContext?.let { CheckHistory.comebacks(it, demo, carId) } ?: emptyList()

    fun deleteCheck(id: Long) {
        appContext?.let { CheckHistory.delete(it, id) }
        emit { it.onHistoryChanged() }
    }

    fun clearHistory() {
        appContext?.let { CheckHistory.clearAll(it) }
        emit { it.onHistoryChanged() }
    }

    // ================================================================ saved cars

    /** The saved car connected or chosen last (saved on the phone). Written on the main thread; volatile because the alert rules read it (through [powerType]) on the worker. */
    @Volatile private var chosenCarId: String? = null
    /** True while a real car that matches no saved car is connected. Written on the main thread; volatile like [chosenCarId]. */
    @Volatile private var unsavedConnected = false
    /** With [unsavedConnected]: a saved car without a VIN used last with this adapter ([Cars.Match.Unsaved.likely]). */
    private var likelyCarId: String? = null
    /** When this drive's connection started (a reconnect after a dropout keeps it): its checks follow the car. */
    private var connectedSinceMs = 0L
    /**
     * The connected saved car once it's known for sure ([Cars.Outcome.sure]), null otherwise: its fuel use is
     * learned ([FuelRange.track]); a first guess by adapter teaches nothing. Set on main, read by the worker.
     */
    @Volatile private var learningCarId: String? = null
    private const val CAR_PREFS = "obd_cars"
    private const val KEY_CURRENT_CAR = "current_car"

    /** Saved cars, most recently used first. Reads a small file; fine on the main thread. Empty before [attach]. */
    fun cars(): List<Car> = appContext?.let { CheckHistory.cars(it) } ?: emptyList()

    /**
     * The car checks are saved under, and the one History shows first. While connected (or reconnecting
     * after a dropout): the saved car that is connected, or null for the demo car and for a car that
     * isn't saved. Offline, and while a new connection is being made: the car connected or chosen last
     * (null = none yet).
     */
    val currentCar: Car?
        get() {
            if (state != State.OFFLINE && (Session.isDemo || unsavedConnected)) return null
            val id = chosenCarId ?: return null
            return cars().firstOrNull { it.id == id }
        }

    /**
     * True while a real car is connected that matches no saved car (by VIN, or by adapter when the
     * car has no VIN): offer to save it ([addCar] with isConnectedCar) or to pick one it is ([selectCar]),
     * [likelyCar] first. Its checks are saved without a car meanwhile, and go under the car once it's
     * saved or picked.
     */
    val unsavedCarConnected: Boolean get() = unsavedConnected && state != State.OFFLINE

    /**
     * With [unsavedCarConnected]: a saved car without a VIN that was last used with this adapter, so
     * probably this car, saved before its VIN was read. Offer it first ("Is this Mum's Corolla?"); it
     * isn't chosen by itself because the adapter may have moved to another car. Null otherwise.
     */
    val likelyCar: Car? get() = likelyCarId?.takeIf { unsavedConnected }?.let { id -> cars().firstOrNull { it.id == id } }

    /** The make the connected car's VIN points to (e.g. "Toyota/Lexus"), to suggest in a new car's details; null = unknown. */
    fun connectedCarMake(): String? = DtcDescriptions.Make.fromVin(Session.vin.takeIf { it.length == Cars.VIN_LENGTH })?.label

    /**
     * Save a car. With [isConnectedCar], it's the real car connected now: it takes that car's VIN and
     * adapter, becomes the current car, and this drive's checks go under it. Otherwise it's saved on its
     * own, and becomes the current car if nothing is connected.
     * Then [ObdView.onCarsChanged] and [ObdView.onHistoryChanged].
     * @return the car, or null when it wasn't saved; an [ObdView.onMessage] says why (too many cars,
     * nothing connected, its VIN already saved).
     * @throws IllegalArgumentException when [details] can't be used; the message is a sentence for the user.
     */
    fun addCar(details: CarDetails, isConnectedCar: Boolean): Car? {
        val ctx = requireContext("addCar")
        val d = details.cleaned()
        val cars = CheckHistory.cars(ctx)
        if (cars.size >= Cars.MAX_CARS) { message("You can save up to ${Cars.MAX_CARS} cars. Delete one first."); return null }
        if (isConnectedCar && !connectedToRealCar()) { message("Connect to the car first."); return null }
        val car = Car(UUID.randomUUID().toString(), d.name, null, d.make, d.model, d.year, null, 0L, tankLitres = d.tankLitres,
            powerType = Cars.powerTypeToSave(d, current = null), battery12V = battery12VThisDrive.takeIf { isConnectedCar })
        if (isConnectedCar) {
            val vin = ConnectedVin.of(Session.vin)
            Cars.refusalToConnect(car, cars, vin)?.let { message(it); return null }
            apply(ctx, Cars.confirmed(car, vin, Session.lastAdapter?.key, CheckHistory.carForNewChecks, System.currentTimeMillis()))
            return CheckHistory.cars(ctx).firstOrNull { it.id == car.id }
        }
        reportSave(CheckHistory.saveCar(ctx, car), "the car")
        if (state == State.OFFLINE) choose(ctx, car.id)
        emit { it.onCarsChanged() }
        return car
    }

    /**
     * Change a saved car's name, make, model, year, tank size and power type. A null [CarDetails.powerType]
     * keeps the car's, [PowerType.UNKNOWN] clears it. Then [ObdView.onCarsChanged].
     * @throws IllegalArgumentException when [details] can't be used; the message is a sentence for the user.
     */
    fun updateCar(id: String, details: CarDetails) {
        val ctx = requireContext("updateCar")
        val d = details.cleaned()
        val car = CheckHistory.cars(ctx).firstOrNull { it.id == id } ?: run { message("That car isn't saved any more."); return }
        reportSave(CheckHistory.saveCar(ctx, car.copy(name = d.name, make = d.make, model = d.model, year = d.year, tankLitres = d.tankLitres,
            powerType = Cars.powerTypeToSave(d, car.powerType))), "the car")
        emit { it.onCarsChanged() }
    }

    /**
     * Make a saved car the current one. While a real car is connected, that says it *is* the connected
     * car: it takes the car's VIN (if it had none) and adapter, and this drive's checks go under it.
     * Refused, with an [ObdView.onMessage], when its VIN says it's another car or the demo car is connected.
     * Then [ObdView.onCarsChanged] and [ObdView.onHistoryChanged].
     */
    fun selectCar(id: String) {
        val ctx = requireContext("selectCar")
        val cars = CheckHistory.cars(ctx)
        val car = cars.firstOrNull { it.id == id } ?: run { message("That car isn't saved any more."); return }
        if (state != State.OFFLINE && Session.isDemo) { message("The demo car is connected. Disconnect it to choose a saved car."); return }
        if (!connectedToRealCar()) {
            choose(ctx, car.id)
            emit { it.onCarsChanged() }
            return
        }
        val vin = ConnectedVin.of(Session.vin)
        Cars.refusalToConnect(car, cars, vin)?.let { message(it); return }
        apply(ctx, Cars.confirmed(car, vin, Session.lastAdapter?.key, CheckHistory.carForNewChecks, System.currentTimeMillis()))
    }

    /**
     * Delete a saved car, with its checks and code clears when [deleteChecks], or else keeping them
     * without a car. If it's the connected car, the car counts as unsaved again. Then
     * [ObdView.onCarsChanged] and [ObdView.onHistoryChanged].
     */
    fun deleteCar(id: String, deleteChecks: Boolean) {
        val ctx = requireContext("deleteCar")
        val wasConnectedCar = CheckHistory.carForNewChecks == id
        if (wasConnectedCar) learningCarId = null // nothing more is learned for a car being deleted
        reportSave(CheckHistory.deleteCar(ctx, id, deleteChecks), "the change")
        FuelRange.forget(ctx, id)
        if (chosenCarId == id) choose(ctx, null)
        if (likelyCarId == id) likelyCarId = null
        if (wasConnectedCar) unsavedConnected = connectedToRealCar()
        emit { it.onCarsChanged(); it.onHistoryChanged() }
    }

    /**
     * Put a saved check under a saved car by hand ([carId] null = under none), e.g. an old check from
     * before cars were saved. A check with a saved car's VIN goes back under that car the next time the
     * car is saved or found, so "none" only sticks for checks without that VIN. Refused, with an
     * [ObdView.onMessage], for a demo check or one whose VIN is another car's. Then [ObdView.onHistoryChanged].
     */
    fun assignCheck(checkId: Long, carId: String?) {
        val ctx = requireContext("assignCheck")
        try {
            reportSave(CheckHistory.assignCheck(ctx, checkId, carId), "the change")
        } catch (e: IllegalArgumentException) {
            message(e.message ?: "That check can't go under that car.")
            return
        }
        emit { it.onHistoryChanged() }
    }

    /**
     * Work out which saved car is connected (after connecting, once the VIN is read, and when the
     * drive ends). The rules are [Cars.matched]; a first guess by adapter that the VIN overturns takes
     * this drive's checks with it. Main thread.
     */
    private fun matchCar() {
        val ctx = appContext ?: return
        val outcome = if (!connectedToRealCar()) Cars.Outcome.NONE
            else {
                val before = CheckHistory.carForNewChecks
                Cars.matched(CheckHistory.cars(ctx), ConnectedVin.of(Session.vin), Session.lastAdapter?.key,
                    before, System.currentTimeMillis(), beforeSure = before != null && before == learningCarId)
            }
        apply(ctx, outcome)
    }

    /** Carry out a decision about the connected car: history, current car, unsaved state, callbacks. Main thread. */
    private fun apply(ctx: Context, o: Cars.Outcome) {
        val before = CheckHistory.carForNewChecks
        reportSave(CheckHistory.apply(ctx, o, connectedSinceMs), "the car")
        learningCarId = o.checkCarId?.takeIf { o.sure }
        unsavedConnected = o.unsaved
        likelyCarId = o.likely?.id
        o.checkCarId?.let { choose(ctx, it) }
        if (o.checkCarId != before) {
            Session.log(when {
                o.checkCarId != null -> "Connected car: ${o.save?.name ?: o.checkCarId}"
                o.unsaved -> "The connected car isn't one of the saved cars"
                else -> "No saved car connected"
            })
        }
        emit { it.onCarsChanged(); if (o.movesChecks) it.onHistoryChanged() }
    }

    private fun connectedToRealCar() = state == State.CONNECTED && !Session.isDemo

    private fun choose(ctx: Context, id: String?) {
        if (chosenCarId == id) return
        chosenCarId = id
        carPrefs(ctx).edit().putString(KEY_CURRENT_CAR, id).apply()
    }

    /** A history change that couldn't be written: it's kept in memory, and the user is told. */
    private fun reportSave(saved: Boolean, what: String) {
        if (!saved) message("Couldn't save $what. The phone's storage may be full.")
    }

    private fun message(text: String) = emit { it.onMessage(text) }

    private fun carPrefs(ctx: Context) = ctx.getSharedPreferences(CAR_PREFS, Context.MODE_PRIVATE)

    /** File reads for imports: off the main thread, and off the adapter thread so polling isn't held up. */
    private val io = Executors.newSingleThreadExecutor()

    /**
     * Share-sheet intent with the whole history: a backup (.json, which [importHistory] reads on
     * another phone) and a spreadsheet copy (.csv). Show it with Intent.createChooser. Null when the
     * files couldn't be written (an [ObdView.onMessage] says why). Main thread; the files are small.
     */
    fun exportHistoryIntent(): Intent? {
        val ctx = requireContext("exportHistoryIntent")
        return try {
            val dir = RecordingsProvider.exportsDir(ctx)
            dir.listFiles()?.forEach { it.delete() } // only the latest export is kept
            val base = "mobilemek-history-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
            val json = File(dir, "$base.json").apply { writeText(CheckHistory.exportJson(ctx)) }
            val csv = File(dir, "$base.csv").apply { writeText(CheckHistory.exportCsv(ctx)) }
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*" // one .json and one .csv: no narrower type covers both
                putParcelableArrayListExtra(Intent.EXTRA_STREAM,
                    arrayListOf(RecordingsProvider.exportUriFor(ctx, json), RecordingsProvider.exportUriFor(ctx, csv)))
                putExtra(Intent.EXTRA_SUBJECT, "mobilemek check history")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (e: IOException) {
            Session.log("History export failed: ${e.message}")
            emit { it.onMessage("Couldn't prepare the history file: ${e.message}") }
            null
        }
    }

    /** Intent to pick a backup file. Start it for a result and pass the returned Uri to [importHistory]. */
    fun importHistoryIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        // any file: providers label .json inconsistently (text/json, application/x-json, octet-stream…),
        // and importHistory refuses anything that isn't a backup anyway
        type = "*/*"
    }

    /**
     * Add the checks in a backup file (from [exportHistoryIntent], on this or another phone) to the
     * history. Runs in the background; afterwards [ObdView.onHistoryChanged] (if any check or code
     * clear was added) and [ObdView.onMessage] with a one-line result or the reason it failed.
     */
    fun importHistory(uri: Uri) {
        val ctx = requireContext("importHistory")
        io.execute {
            val message = try {
                val text = readLimited(ctx, uri, HistoryBackup.MAX_FILE_BYTES)
                    ?: throw BackupFormatException("That file is too big to be a history backup.")
                val result = CheckHistory.import(ctx, text)
                Session.log("History import: $result")
                if (result.added > 0 || result.clearsAdded > 0) emit { it.onHistoryChanged() }
                result.summary()
            } catch (e: BackupFormatException) {
                e.message ?: "That file isn't a history backup."
            } catch (e: HistorySaveException) {
                e.message ?: "Couldn't save the imported checks."
            } catch (e: IOException) {
                Session.log("History import couldn't read $uri: ${e.message}")
                "Couldn't read that file."
            } catch (e: SecurityException) {
                Session.log("History import not allowed to read $uri: ${e.message}")
                "Couldn't read that file."
            } catch (e: Exception) {
                // anything else must not kill the import thread (an uncaught exception ends the app)
                Session.log("History import failed for $uri: $e")
                "Couldn't import that file."
            }
            emit { it.onMessage(message) }
        }
    }

    /** The file's text, or null if it's longer than [maxBytes] (read no further than that). */
    private fun readLimited(ctx: Context, uri: Uri, maxBytes: Long): String? {
        val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("No data")
        input.use { s ->
            val bytes = s.readNBytesCompat(maxBytes + 1)
            return if (bytes.size > maxBytes) null else String(bytes, Charsets.UTF_8)
        }
    }

    /** InputStream.readNBytes is API 33+; minSdk is 26. */
    private fun java.io.InputStream.readNBytesCompat(limit: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size.toLong(), limit - out.size()).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    // ================================================================ Wi-Fi bridge

    fun toggleBridge() {
        val b = Session.bridge
        if (b?.isRunning == true) { b.stop(); return }
        if (Session.link == null) { emit { it.onMessage("Connect to the adapter (or demo mode) first") }; return }
        Session.bridge = BridgeServer().also { it.start() }
    }

    /** While a laptop uses the adapter, the app's own requests would clash with it. */
    private fun bridgeBlocks(): Boolean {
        if (!Session.bridgeBusy) return false
        emit { it.onMessage("A laptop is using the adapter through the bridge") }
        return true
    }
}
