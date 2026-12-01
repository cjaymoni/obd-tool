package com.obdreader.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {

    private enum class State { OFFLINE, CONNECTING, CONNECTED }

    private val ui = Handler(Looper.getMainLooper())
    private val worker get() = Session.worker
    @Volatile private var pollTask: ScheduledFuture<*>? = null

    private var link: ObdLink?
        get() = Session.link
        set(v) { Session.link = v }
    private var isDemo: Boolean
        get() = Session.isDemo
        set(v) { Session.isDemo = v }
    private var supported: Set<Int>
        get() = Session.supported
        set(v) { Session.supported = v }
    private var activePids: List<Pid>
        get() = Session.activePids
        set(v) { Session.activePids = v }
    private var state = State.OFFLINE

    private class Tile(val pid: Pid, val value: TextView, val bar: BarView, val extra: TextView)
    private val misses = mutableMapOf<Int, Int>()
    private var rr = 0
    private val tiles = mutableMapOf<Int, Tile>()

    // views
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var subtitle: TextView
    private lateinit var btnConnect: TextView
    private lateinit var tabs: List<TextView>
    private lateinit var pages: List<View>
    private lateinit var gaugeRpm: GaugeView
    private lateinit var gaugeSpeed: GaugeView
    private lateinit var liveHint: TextView
    private lateinit var btnLive: TextView
    private lateinit var tileGrid: LinearLayout
    private lateinit var milIconBg: View
    private lateinit var milIcon: ImageView
    private lateinit var milState: TextView
    private lateinit var milSub: TextView
    private lateinit var btnScan: TextView
    private lateinit var btnClear: TextView
    private lateinit var codesHeader: TextView
    private lateinit var codeList: LinearLayout
    private lateinit var vehicleRows: LinearLayout
    private lateinit var freezeList: LinearLayout
    private lateinit var readinessHeader: TextView
    private lateinit var readinessList: LinearLayout
    private lateinit var ecuRows: LinearLayout
    private lateinit var btnEcu: TextView
    private lateinit var btnVehicle: TextView
    private lateinit var logView: TextView
    private lateinit var btnTheme: ImageView
    private lateinit var bridgeIconBg: View
    private lateinit var bridgeIcon: ImageView
    private lateinit var bridgeState: TextView
    private lateinit var bridgeSub: TextView
    private lateinit var bridgeAddrs: LinearLayout
    private lateinit var btnBridge: TextView
    private lateinit var bridgeHelp: TextView
    private lateinit var bridgeCode: TextView
    private var bridgeWasRunning: Boolean? = null

    private var vin: String
        get() = Session.vin
        set(v) { Session.vin = v }
    private var battery: String
        get() = Session.battery
        set(v) { Session.battery = v }

    // ================================================================ theme

    /** Applies the user's Light / Dark choice (or follows the phone when set to System). */
    override fun attachBaseContext(newBase: Context) {
        val mode = newBase.getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_THEME, THEME_SYSTEM)
        if (mode == THEME_SYSTEM) { super.attachBaseContext(newBase); return }
        val cfg = Configuration(newBase.resources.configuration)
        val night = if (mode == THEME_DARK) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }

    private fun themeMode() = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_THEME, THEME_SYSTEM)

    private fun chooseTheme() {
        val current = themeMode()
        AlertDialog.Builder(this)
            .setTitle("Appearance")
            .setSingleChoiceItems(arrayOf("System default", "Light", "Dark"), current) { d, which ->
                d.dismiss()
                if (which != current) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(KEY_THEME, which).apply()
                    recreate() // the adapter connection lives in Session, so it survives this
                }
            }
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        subtitle = findViewById(R.id.subtitle)
        btnConnect = findViewById(R.id.btnConnect)
        tabs = listOf(findViewById(R.id.tabDash), findViewById(R.id.tabCodes), findViewById(R.id.tabBridge),
            findViewById(R.id.tabVehicle), findViewById(R.id.tabLog))
        pages = listOf(findViewById(R.id.pageDash), findViewById(R.id.pageCodes), findViewById(R.id.pageBridge),
            findViewById(R.id.pageVehicle), findViewById(R.id.pageLog))
        gaugeRpm = findViewById(R.id.gaugeRpm)
        gaugeSpeed = findViewById(R.id.gaugeSpeed)
        liveHint = findViewById(R.id.liveHint)
        btnLive = findViewById(R.id.btnLive)
        tileGrid = findViewById(R.id.tileGrid)
        milIconBg = findViewById(R.id.milIconBg)
        milIcon = findViewById(R.id.milIcon)
        milState = findViewById(R.id.milState)
        milSub = findViewById(R.id.milSub)
        btnScan = findViewById(R.id.btnScan)
        btnClear = findViewById(R.id.btnClear)
        codesHeader = findViewById(R.id.codesHeader)
        codeList = findViewById(R.id.codeList)
        vehicleRows = findViewById(R.id.vehicleRows)
        freezeList = findViewById(R.id.freezeList)
        readinessHeader = findViewById(R.id.readinessHeader)
        readinessList = findViewById(R.id.readinessList)
        ecuRows = findViewById(R.id.ecuRows)
        btnEcu = findViewById(R.id.btnEcu)
        btnVehicle = findViewById(R.id.btnVehicle)
        logView = findViewById(R.id.log)
        btnTheme = findViewById(R.id.btnTheme)
        bridgeIconBg = findViewById(R.id.bridgeIconBg)
        bridgeIcon = findViewById(R.id.bridgeIcon)
        bridgeState = findViewById(R.id.bridgeState)
        bridgeSub = findViewById(R.id.bridgeSub)
        bridgeAddrs = findViewById(R.id.bridgeAddrs)
        btnBridge = findViewById(R.id.btnBridge)
        bridgeHelp = findViewById(R.id.bridgeHelp)
        bridgeCode = findViewById(R.id.bridgeCode)
        btnBridge.setOnClickListener { toggleBridge() }
        btnTheme.setImageResource(when (themeMode()) {
            THEME_LIGHT -> R.drawable.ic_theme_light
            THEME_DARK -> R.drawable.ic_theme_dark
            else -> R.drawable.ic_theme_auto
        })
        btnTheme.imageTintList = ColorStateList.valueOf(getColor(R.color.text))
        btnTheme.setOnClickListener { chooseTheme() }

        gaugeRpm.apply { label = "Engine"; unit = "rpm"; minValue = 0f; maxValue = 8000f; redline = 6500f }
        gaugeSpeed.apply { label = "Speed"; unit = "km/h"; minValue = 0f; maxValue = 240f; majorTicks = 12; arcColor = getColor(R.color.blue) }

        handleEdgeToEdge()
        tabs.forEachIndexed { i, t -> t.setOnClickListener { selectTab(i) } }
        selectTab(Session.tab)

        btnConnect.setOnClickListener { if (state == State.OFFLINE) chooseSource() else disconnect("Disconnected") }
        btnLive.setOnClickListener { toggleLive() }
        btnScan.setOnClickListener { readCodes() }
        btnClear.setOnClickListener { confirmClear() }
        btnVehicle.setOnClickListener { readVehicleInfo() }
        btnEcu.setOnClickListener { confirmEcuRead() }

        Session.onLog = { ui.post { renderLog() } }
        renderLog()
        Session.onBridge = { ui.post { renderBridge(); refreshLiveHint() } }

        if (link?.isConnected == true) {
            // Screen was rebuilt (theme change) while connected: restore everything.
            applyState(State.CONNECTED)
            buildTiles(activePids.filter { it.pid != Pids.RPM && it.pid != Pids.SPEED })
            val (on, stored, pending) = Session.mil
            showMil(on, stored, pending)
            Session.codes?.let { (s, p) -> showCodes(s, p, Session.permanent) }
                ?: showCodesPlaceholder("Ready to scan", "Tap Scan for codes to read the car's fault memory.")
            refreshVehicle()
            renderFreeze()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Session.liveOn) startLive() else liveHint.text = "Live data paused"
        } else {
            buildTiles(Pids.LIVE.filter { it.pid != Pids.RPM && it.pid != Pids.SPEED }.take(6))
            showMil(null, 0, 0)
            showCodesPlaceholder("No scan yet", "Connect to your adapter, then tap Scan for codes.")
            refreshVehicle()
            renderFreeze()
            applyState(State.OFFLINE)
        }
    }

    override fun onResume() {
        super.onResume()
        bridgeWasRunning = null // re-read network addresses (Wi-Fi may have changed)
        renderBridge()
    }

    override fun onDestroy() {
        super.onDestroy()
        pollTask?.cancel(false)
        pollTask = null
        Session.onLog = null
        Session.onBridge = null
        if (!isChangingConfigurations) {
            // Really leaving the app: stop the bridge and close the adapter connection.
            Session.stopBridge()
            val l = link; link = null
            Session.resetVehicle()
            worker.execute { l?.close() }
        }
    }

    // ================================================================ tabs & state

    private fun selectTab(index: Int) {
        tabs.forEachIndexed { i, t ->
            val sel = i == index
            t.setBackgroundResource(if (sel) R.drawable.bg_tab_selected else 0)
            t.setTextColor(getColor(if (sel) R.color.text else R.color.muted))
        }
        pages.forEachIndexed { i, p -> p.visibility = if (i == index) View.VISIBLE else View.GONE }
        Session.tab = index
        if (index == 2) { bridgeWasRunning = null; renderBridge() }
        if (index == 4) scrollLogToEnd()
    }

    private fun applyState(s: State, detail: String? = null) {
        state = s
        val (dotColor, label) = when (s) {
            State.OFFLINE -> R.color.muted to "Offline"
            State.CONNECTING -> R.color.amber to "Connecting"
            State.CONNECTED -> (if (isDemo) R.color.blue else R.color.green) to (if (isDemo) "Demo" else "Online")
        }
        statusDot.background = round(getColor(dotColor), 100f)
        statusText.text = label
        subtitle.text = detail ?: when (s) {
            State.OFFLINE -> "ELM327 car diagnostics"
            State.CONNECTING -> "Talking to the adapter…"
            State.CONNECTED -> link?.elmVersion ?: ""
        }

        when (s) {
            State.OFFLINE -> {
                btnConnect.text = "Connect adapter"
                btnConnect.setBackgroundResource(R.drawable.bg_btn_primary)
                btnConnect.setTextColor(Color.WHITE)
            }
            State.CONNECTING -> btnConnect.text = "Connecting…"
            State.CONNECTED -> {
                btnConnect.text = "Disconnect"
                btnConnect.setBackgroundResource(R.drawable.bg_btn_outline)
                btnConnect.setTextColor(getColor(R.color.text))
            }
        }
        btnConnect.isEnabled = s != State.CONNECTING
        val on = s == State.CONNECTED
        listOf(btnLive, btnScan, btnClear, btnVehicle, btnEcu).forEach { setEnabledLook(it, on) }
        if (::btnBridge.isInitialized) renderBridge()
        setEnabledLook(btnConnect, s != State.CONNECTING)
        if (!on) {
            gaugeRpm.setValue(null); gaugeSpeed.setValue(null)
            tiles.values.forEach { it.value.text = "—"; it.bar.setFraction(0f) }
            liveHint.text = "Connect to your adapter to see live data"
        }
    }

    private fun setEnabledLook(v: View, enabled: Boolean) {
        v.isEnabled = enabled
        v.alpha = if (enabled) 1f else 0.4f
    }

    // ================================================================ connecting

    private fun chooseSource() {
        AlertDialog.Builder(this)
            .setTitle("Connect")
            .setItems(arrayOf("Bluetooth OBD adapter", "Demo mode (simulated car)")) { _, which ->
                if (which == 0) connectBluetooth() else startDemo()
            }
            .show()
    }

    private fun startDemo() {
        isDemo = true
        runConnect { DemoLink { Session.log(it) } }
    }

    private fun connectBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQ_BT)
            return
        }
        showDevicePicker()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) showDevicePicker()
            else toast("Bluetooth permission is needed to talk to the adapter")
        }
    }

    @SuppressLint("MissingPermission")
    private fun showDevicePicker() {
        val adapter: BluetoothAdapter? = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) { toast("This device has no Bluetooth. Try demo mode."); return }
        if (!adapter.isEnabled) {
            toast("Turn Bluetooth on first")
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            return
        }
        val devices = adapter.bondedDevices.sortedByDescending { d ->
            val n = (d.name ?: "").uppercase()
            n.contains("OBD") || n.contains("ELM") || n.contains("VLINK") || n.contains("V-LINK")
        }
        val dialog = AlertDialog.Builder(this)
        if (devices.isEmpty()) {
            dialog.setTitle("No paired adapter")
                .setMessage("Plug the adapter into the car, turn the ignition on, then pair it in " +
                    "Bluetooth settings. It usually appears as \"OBDII\" with PIN 1234 or 0000.")
                .setPositiveButton("Bluetooth settings") { _, _ -> startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        dialog.setTitle("Choose your adapter")
            .setItems(devices.map { "${it.name ?: "Unknown"}  ·  ${it.address}" }.toTypedArray()) { _, which ->
                isDemo = false
                val device = devices[which]
                Session.lastDevice = device
                runConnect { Elm327Connection { Session.log(it) }.also { c -> c.connect(device) } }
            }
            .setNeutralButton("Pair new…") { _, _ -> startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            .show()
    }

    /** Opens a link on the worker thread, discovers supported PIDs, then updates the UI. */
    private fun runConnect(keepIds: Boolean = false, open: () -> ObdLink) {
        Session.resetVehicle(keepIds)
        applyState(State.CONNECTING)
        worker.execute {
            try {
                val l = open()
                link = l
                // Ask which PIDs exist: 0100, then 0120, 0140 … while the car says the next block exists
                val sup = mutableSetOf<Int>()
                var base = 0x00
                while (base <= 0xC0) {
                    if (base != 0 && base !in sup) break
                    sup += ObdParser.supportedPids(l.send("01%02X".format(base)), base)
                    base += 0x20
                }
                supported = sup
                misses.clear()
                activePids = Pids.LIVE.filter { it.pid in sup }.ifEmpty { Pids.LIVE.take(8) }
                Session.log("Car supports ${sup.size} mode-01 PIDs; ${activePids.size} live values to show")
                val mil = readMil(l)
                readBasics(l)
                ui.post {
                    applyState(State.CONNECTED)
                    buildTiles(activePids.filter { it.pid != Pids.RPM && it.pid != Pids.SPEED })
                    Session.mil = Triple(mil?.first, mil?.second ?: 0, 0)
                    showMil(mil?.first, mil?.second ?: 0, 0)
                    showCodesPlaceholder("Ready to scan", "Tap Scan for codes to read the car's fault memory.")
                    refreshVehicle()
                    renderFreeze()
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (pollTask == null) startLive() // start live data straight away
                }
            } catch (e: Exception) {
                link?.close(); link = null
                ui.post {
                    applyState(State.OFFLINE)
                    AlertDialog.Builder(this)
                        .setTitle("Couldn't connect")
                        .setMessage((e.message ?: e.toString()) +
                            "\n\n• Ignition must be ON (engine running is best)\n" +
                            "• Close other OBD apps that may hold the adapter\n" +
                            "• Unplug the adapter for 5 seconds and try again")
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private fun disconnect(message: String, keepIds: Boolean = false) {
        pollTask?.cancel(false)
        pollTask = null
        Session.stopBridge()
        val l = link; link = null
        Session.resetVehicle(keepIds)
        worker.execute { l?.close() }
        btnLive.text = "Start live data"
        applyState(State.OFFLINE, message)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun onLinkLost(e: Exception) {
        Session.log("Link lost: ${e.message}")
        ui.post {
            if (isDestroyed || state != State.CONNECTED) return@post
            val device = Session.lastDevice
            val canRetry = !isDemo && device != null &&
                System.currentTimeMillis() - Session.lastAutoReconnect > 20_000
            if (!canRetry) { disconnect("Connection lost. Tap Connect to retry."); return@post }
            // Cheap adapters often reboot after a long reply: reconnect by ourselves.
            Session.lastAutoReconnect = System.currentTimeMillis()
            disconnect("Adapter dropped out. Reconnecting…", keepIds = true)
            Session.log("Reconnecting automatically…")
            ui.postDelayed({
                if (!isDestroyed && state == State.OFFLINE) {
                    isDemo = false
                    runConnect(keepIds = true) { Elm327Connection { Session.log(it) }.also { c -> c.connect(device!!) } }
                }
            }, 2500)
        }
    }

    // ================================================================ live data

    private fun toggleLive() {
        if (pollTask != null) {
            pollTask?.cancel(false)
            pollTask = null
            Session.liveOn = false
            btnLive.text = "Start live data"
            liveHint.text = "Live data paused"
            return
        }
        startLive()
    }

    private fun startLive() {
        Session.liveOn = true
        btnLive.text = "Pause live data"
        pollTask = worker.scheduleWithFixedDelay({ pollOnce() }, 0, 120, TimeUnit.MILLISECONDS)
        refreshLiveHint()
    }

    private fun refreshLiveHint() {
        if (state != State.CONNECTED) return
        liveHint.text = when {
            Session.bridgeBusy -> "Paused · a laptop is using the adapter"
            pollTask == null -> "Live data paused"
            isDemo -> "Simulated drive · live"
            else -> "Live from your car"
        }
    }

    /** The adapter is shared with a laptop right now: app requests would clash with it. */
    private fun bridgeBlocks(): Boolean {
        if (!Session.bridgeBusy) return false
        toast("A laptop is using the adapter through the bridge")
        return true
    }

    private fun pollOnce() {
        if (Session.bridgeBusy) return // the laptop has the adapter
        val l = link ?: return
        val pids = activePids
        // RPM and speed every cycle; the other values take turns, 4 per cycle
        val fast = pids.filter { it.pid == Pids.RPM || it.pid == Pids.SPEED }
        val slow = pids - fast.toSet()
        val batch = fast + if (slow.isEmpty()) emptyList() else List(minOf(4, slow.size)) { slow[(rr + it) % slow.size] }
        rr = if (slow.isEmpty()) 0 else (rr + 4) % slow.size
        for (p in batch) {
            if (pollTask == null) return
            try {
                val data = ObdParser.mode01Data(l.send("01%02X".format(p.pid), 2000), p.pid, p.bytes)
                val v = data?.let { p.decode(it) }
                val extra = data?.let { d -> p.extra?.invoke(d) }
                if (data == null) {
                    val n = (misses[p.pid] ?: 0) + 1
                    misses[p.pid] = n
                    if (n >= 3 && p.pid != Pids.RPM && p.pid != Pids.SPEED) {
                        // the car listed it but never answers: hide it
                        activePids = activePids.filter { it.pid != p.pid }
                        Session.log("PID ${"%02X".format(p.pid)} never answers; hiding it")
                        ui.post { buildTiles(activePids.filter { it.pid != Pids.RPM && it.pid != Pids.SPEED }) }
                        continue
                    }
                } else misses[p.pid] = 0
                ui.post { showValue(p, v, extra) }
            } catch (e: IOException) {
                onLinkLost(e); return
            } catch (e: Exception) {
                Session.log("Bad reply for PID ${"%02X".format(p.pid)}: ${e.message}")
            }
        }
    }

    private fun showValue(p: Pid, v: Double?, extra: String? = null) {
        when (p.pid) {
            Pids.RPM -> gaugeRpm.setValue(v?.toFloat())
            Pids.SPEED -> gaugeSpeed.setValue(v?.toFloat())
            else -> tiles[p.pid]?.let { t ->
                t.value.text = if (v == null) "—" else "%.${p.decimals}f".format(v)
                t.extra.text = extra ?: ""
                t.extra.visibility = if (extra.isNullOrEmpty()) View.GONE else View.VISIBLE
                t.bar.setFraction(if (v == null) 0f else ((v - p.min) / (p.max - p.min)).toFloat())
                t.bar.color = tileColor(p, v)
            }
        }
    }

    private fun tileColor(p: Pid, v: Double?): Int = getColor(
        when {
            v == null -> R.color.muted
            p.pid == 0x05 && v >= 105 -> R.color.red          // overheating
            p.pid == 0x5C && v >= 130 -> R.color.red
            (p.pid == 0x06 || p.pid == 0x07) && kotlin.math.abs(v) > 10 -> R.color.amber
            p.pid == 0x2F && v < 15 -> R.color.amber
            p.pid == 0x05 || p.pid == 0x0F || p.pid == 0x5C || p.pid == 0x46 -> R.color.blue
            else -> R.color.accent
        }
    )

    private fun buildTiles(pids: List<Pid>) {
        tileGrid.removeAllViews()
        tiles.clear()
        pids.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(10), 0, 0)
            }
            pair.forEachIndexed { i, p ->
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_tile)
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                }
                tile.addView(TextView(this).apply {
                    text = p.label.uppercase()
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    textSize = 11f
                    letterSpacing = 0.1f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(getColor(R.color.muted))
                })
                val valueRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.BOTTOM
                    setPadding(0, dp(6), 0, 0)
                }
                val value = TextView(this).apply {
                    text = "—"
                    textSize = 26f
                    typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
                    setTextColor(getColor(R.color.text))
                    includeFontPadding = false
                }
                valueRow.addView(value)
                valueRow.addView(TextView(this).apply {
                    text = p.unit
                    textSize = 13f
                    setTextColor(getColor(R.color.muted))
                    setPadding(dp(5), 0, 0, dp(2))
                })
                tile.addView(valueRow)
                val extra = TextView(this).apply {
                    textSize = 12f
                    setTextColor(getColor(R.color.muted))
                    setPadding(0, dp(2), 0, 0)
                    visibility = View.GONE
                }
                tile.addView(extra)
                val bar = BarView(this)
                tile.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(5)).apply {
                    topMargin = dp(12)
                })
                row.addView(tile, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i == 1) marginStart = dp(10)
                })
                tiles[p.pid] = Tile(p, value, bar, extra)
            }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = dp(10) })
            tileGrid.addView(row)
        }
    }

    // ================================================================ fault codes

    /** Mode 01 PID 01 → (check-engine light on?, stored code count) */
    private fun readMil(l: ObdLink): Pair<Boolean, Int>? {
        val d = ObdParser.mode01Data(l.send("0101"), 0x01)?.takeIf { it.isNotEmpty() } ?: return null
        return Pair(d[0] and 0x80 != 0, d[0] and 0x7F)
    }

    private fun showMil(on: Boolean?, stored: Int, pending: Int) {
        val c = getColor(when (on) { true -> R.color.red; false -> R.color.green; null -> R.color.muted })
        milIconBg.background = round(Color.argb(46, Color.red(c), Color.green(c), Color.blue(c)), 100f)
        milIcon.imageTintList = ColorStateList.valueOf(c)
        milState.text = when (on) { true -> "ON"; false -> "OFF"; null -> "Unknown" }
        milState.setTextColor(if (on == null) getColor(R.color.text) else c)
        milSub.text = when (on) {
            null -> "Connect and scan to check"
            else -> "$stored stored · $pending pending"
        }
    }

    private fun readCodes() {
        if (bridgeBlocks()) return
        val l = link ?: return
        btnScan.text = "Scanning…"
        setEnabledLook(btnScan, false)
        worker.execute {
            try {
                val mil = readMil(l)
                val stored = ObdParser.parseDtcs(l.send("03", 6000), "43", l.isCan)
                val pending = ObdParser.parseDtcs(l.send("07", 6000), "47", l.isCan)
                val permanent = ObdParser.parseDtcs(l.send("0A", 6000), "4A", l.isCan)
                Session.mil = Triple(mil?.first, stored.size, pending.size)
                Session.codes = Pair(stored, pending)
                Session.permanent = permanent
                ui.post {
                    showMil(mil?.first, stored.size, pending.size)
                    showCodes(stored, pending, permanent)
                }
                Session.freeze = readFreezeFrame(l)
                ui.post {
                    btnScan.text = "Scan again"
                    setEnabledLook(btnScan, true)
                    renderFreeze()
                }
            } catch (e: IOException) {
                onLinkLost(e)
                ui.post { btnScan.text = "Scan for codes" }
            }
        }
    }

    private fun showCodes(stored: List<String>, pending: List<String>, permanent: List<String> = emptyList()) {
        codeList.removeAllViews()
        if (stored.isEmpty() && pending.isEmpty() && permanent.isEmpty()) {
            codesHeader.text = "Trouble codes"
            showCodesPlaceholder("All clear", "No stored, pending or permanent trouble codes.", ok = true)
            return
        }
        codesHeader.text = "Trouble codes · ${stored.size + pending.size + permanent.size}"
        stored.forEach { codeList.addView(codeCard(it, "Stored", R.color.red)) }
        pending.forEach { codeList.addView(codeCard(it, "Pending", R.color.amber)) }
        // permanent codes can't be cleared with a scanner; they go away once the car re-tests the fault
        permanent.forEach { codeList.addView(codeCard(it, "Permanent", R.color.blue)) }
    }

    private fun codeCard(code: String, kind: String, colorRes: Int): View {
        val c = getColor(colorRes)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_tile)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
            clipToOutline = true
        }
        card.addView(View(this).apply { setBackgroundColor(c) },
            LinearLayout.LayoutParams(dp(4), LinearLayout.LayoutParams.MATCH_PARENT))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = code
            textSize = 20f
            typeface = Typeface.create("monospace", Typeface.BOLD)
            setTextColor(getColor(R.color.text))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(this).apply {
            text = kind.uppercase()
            textSize = 10f
            letterSpacing = 0.1f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(c)
            background = round(Color.argb(40, Color.red(c), Color.green(c), Color.blue(c)), 100f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        })
        body.addView(top)
        body.addView(TextView(this).apply {
            text = DtcDescriptions.describe(code)
            textSize = 14f
            setTextColor(getColor(R.color.muted))
            setPadding(0, dp(4), 0, 0)
        })
        card.addView(body, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return card
    }

    private fun showCodesPlaceholder(title: String, message: String, ok: Boolean = false) {
        codeList.removeAllViews()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundResource(R.drawable.bg_tile)
            setPadding(dp(20), dp(28), dp(20), dp(28))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        if (ok) {
            val g = getColor(R.color.green)
            box.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = ColorStateList.valueOf(g)
                background = round(Color.argb(46, Color.red(g), Color.green(g), Color.blue(g)), 100f)
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { bottomMargin = dp(12) })
        }
        box.addView(TextView(this).apply {
            text = title
            textSize = 17f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(getColor(R.color.text))
            gravity = Gravity.CENTER
        })
        box.addView(TextView(this).apply {
            text = message
            textSize = 14f
            setTextColor(getColor(R.color.muted))
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        })
        codeList.addView(box)
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("Clear fault codes?")
            .setMessage("This turns off the check-engine light and erases stored codes and freeze-frame data. " +
                "It also resets emissions readiness monitors, so the car may fail an inspection until it " +
                "has been driven for a while.\n\nDo this with the ignition ON and the engine OFF. " +
                "If the fault is still there, the light will come back.")
            .setPositiveButton("Clear codes") { _, _ -> clearCodes() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun clearCodes() {
        if (bridgeBlocks()) return
        val l = link ?: return
        worker.execute {
            try {
                val r = l.send("04", 8000)
                val ok = ObdParser.cleanLines(r).any { it.startsWith("44") }
                val mil = readMil(l)
                Session.mil = Triple(mil?.first, mil?.second ?: 0, 0)
                if (ok) { Session.codes = Pair(emptyList(), emptyList()); Session.freeze = null }
                ui.post {
                    showMil(mil?.first, mil?.second ?: 0, 0)
                    renderFreeze()
                    if (ok) showCodesPlaceholder("Codes cleared", "The check-engine light has been reset.", ok = true)
                    else showCodesPlaceholder("Car refused to clear",
                        "Try with the ignition ON and the engine OFF.\nReply: ${r.trim()}")
                }
            } catch (e: IOException) { onLinkLost(e) }
        }
    }

    // ================================================================ vehicle info

    private fun readVehicleInfo() {
        if (bridgeBlocks()) return
        val l = link ?: return
        worker.execute {
            try {
                readBasics(l)
                ui.post { refreshVehicle() }
            } catch (e: IOException) { onLinkLost(e) }
        }
    }

    /** Safe, short requests: battery voltage, status PIDs and readiness monitors. Worker thread. */
    private fun readBasics(l: ObdLink) {
        battery = l.send("ATRV").trim().ifEmpty { "—" }
        val info = mutableListOf<Pair<String, String>>()
        for (ip in InfoPids.ALL) {
            if (ip.pid !in supported) continue
            val d = ObdParser.mode01Data(l.send("01%02X".format(ip.pid)), ip.pid, ip.bytes) ?: continue
            info += ip.label to ip.decode(d)
        }
        Session.info = info
        ObdParser.mode01Data(l.send("0101"), 0x01, 4)?.let { Session.readiness = Readiness.decode(it) }
    }

    /** Mode 02: the snapshot saved when a fault code was set. Worker thread. */
    private fun readFreezeFrame(l: ObdLink): Pair<String?, List<Pair<String, String>>> {
        val sup = ObdParser.supportedPids(l.send("020000"), 0x00, "42")
        val dtc = ObdParser.freezeData(l.send("020200"), 0x02, 2)?.let { ObdParser.decodeDtc(it[0], it[1]) }
        if (sup.isEmpty() && dtc == null) return null to emptyList()
        val rows = mutableListOf<Pair<String, String>>()
        for (p in Pids.LIVE) {
            if (p.pid !in sup) continue
            val d = ObdParser.freezeData(l.send("02%02X00".format(p.pid)), p.pid, p.bytes) ?: continue
            rows += p.label to ("%.${p.decimals}f".format(p.decode(d)) + if (p.unit.isEmpty()) "" else " ${p.unit}")
        }
        return dtc to rows
    }

    private fun renderFreeze() {
        freezeList.removeAllViews()
        val f = Session.freeze
        when {
            f == null -> addNote(freezeList, if (state == State.CONNECTED) "Tap Scan for codes to read the freeze frame."
                else "Connect and scan to read the freeze frame.")
            f.first == null && f.second.isEmpty() -> addNote(freezeList, "No freeze frame stored. The car saves one when a fault code is set.")
            else -> {
                f.first?.let { addKV(freezeList, "Saved when this code was set", "$it — ${DtcDescriptions.describe(it)}", color = R.color.red) }
                f.second.forEach { (k, v) -> addKV(freezeList, k, v) }
            }
        }
    }

    private fun confirmEcuRead() {
        if (bridgeBlocks()) return
        AlertDialog.Builder(this)
            .setTitle("Read VIN & computer IDs?")
            .setMessage("These are long replies, and some cheap adapters (including clones like yours) " +
                "reboot when they get them. If that happens the app reconnects by itself, and whatever " +
                "was read before the drop is kept.")
            .setPositiveButton("Read") { _, _ -> readEcuIds() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Mode 09: VIN, calibration IDs, ECU name. Each step saved as soon as it arrives. */
    private fun readEcuIds() {
        val l = link ?: return
        btnEcu.text = "Reading…"
        setEnabledLook(btnEcu, false)
        worker.execute {
            try {
                val sup9 = ObdParser.supportedPids(l.send("0900"), 0x00, "49")
                Session.log("Mode 09 supports: ${sup9.sorted().joinToString { "%02X".format(it) }}")
                fun save(label: String, value: String) {
                    Session.ecu = Session.ecu.filter { it.first != label } + (label to value)
                    ui.post { refreshVehicle() }
                }
                if (sup9.isEmpty() || 0x02 in sup9) {
                    val v = ObdParser.parseVin(l.send("0902", 8000))
                    vin = v ?: "Not reported by this car"
                    ui.post { refreshVehicle() }
                }
                if (0x04 in sup9) ObdParser.parseAscii(l.send("0904", 8000), 0x04, l.isCan)
                    .takeIf { it.isNotEmpty() }?.let { save("Calibration ID", it.joinToString("\n")) }
                if (0x0A in sup9) ObdParser.parseAscii(l.send("090A", 8000), 0x0A, l.isCan)
                    .takeIf { it.isNotEmpty() }?.let { save("Computer name", it.joinToString("\n")) }
                if (sup9.isEmpty() && Session.ecu.isEmpty()) save("Computer IDs", "Not reported by this car")
                ui.post { btnEcu.text = "Read VIN & computer IDs"; setEnabledLook(btnEcu, state == State.CONNECTED) }
            } catch (e: IOException) {
                ui.post { btnEcu.text = "Read VIN & computer IDs" }
                onLinkLost(e)
            }
        }
    }

    private fun refreshVehicle() {
        vehicleRows.removeAllViews()
        val l = link
        addKV(vehicleRows, "VIN", vin, mono = true)
        addKV(vehicleRows, "Battery", battery, color = batteryColor(battery))
        Session.info.forEach { (k, v) -> addKV(vehicleRows, k, v) }
        addKV(vehicleRows, "Protocol", protocolName(l?.protocol ?: ""))
        addKV(vehicleRows, "Adapter", l?.elmVersion ?: "—")
        addKV(vehicleRows, "Live values supported",
            if (supported.isEmpty()) "—" else "${Pids.LIVE.count { it.pid in supported }} sensors (${supported.size} PIDs in total)")

        // readiness monitors
        readinessList.removeAllViews()
        val r = Session.readiness
        if (r == null) {
            readinessHeader.text = "Emissions readiness"
            addNote(readinessList, "Connect to read whether the car's emissions self-tests have run.")
        } else {
            val (diesel, monitors) = r
            val tested = monitors.filter { it.state != Readiness.State.NOT_SUPPORTED }
            val done = tested.count { it.state == Readiness.State.COMPLETE }
            readinessHeader.text = "Emissions readiness · ${if (diesel) "diesel" else "petrol"} · $done of ${tested.size} complete"
            tested.forEach { m -> addStatusRow(readinessList, m.name, m.state == Readiness.State.COMPLETE) }
            val unsupported = monitors.filter { it.state == Readiness.State.NOT_SUPPORTED }
            if (unsupported.isNotEmpty()) addNote(readinessList, "Not used on this car: " + unsupported.joinToString { it.name })
        }

        // mode 09
        ecuRows.removeAllViews()
        if (Session.ecu.isEmpty()) addNote(ecuRows, "Calibration ID and computer name, if the car reports them.")
        else Session.ecu.forEach { (k, v) -> addKV(ecuRows, k, v, mono = true) }
    }

    /** Label + value row with a divider above it (except the first). */
    private fun addKV(parent: LinearLayout, label: String, value: String, mono: Boolean = false, color: Int = R.color.text) {
        if (parent.childCount > 0) parent.addView(View(this).apply { setBackgroundColor(getColor(R.color.stroke)) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        row.addView(TextView(this).apply {
            text = label.uppercase(); textSize = 11f; letterSpacing = 0.1f
            setTextColor(getColor(R.color.muted))
        })
        row.addView(TextView(this).apply {
            text = value
            textSize = 16f
            setPadding(0, dp(3), 0, 0)
            typeface = if (mono) Typeface.create("monospace", Typeface.BOLD) else Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(getColor(color))
            setTextIsSelectable(true)
        })
        parent.addView(row)
    }

    /** Name on the left, Complete / Not complete chip on the right. */
    private fun addStatusRow(parent: LinearLayout, name: String, ok: Boolean) {
        if (parent.childCount > 0) parent.addView(View(this).apply { setBackgroundColor(getColor(R.color.stroke)) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(11), 0, dp(11))
        }
        row.addView(TextView(this).apply {
            text = name; textSize = 15f
            setTextColor(getColor(R.color.text))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val c = getColor(if (ok) R.color.green else R.color.amber)
        row.addView(TextView(this).apply {
            text = if (ok) "COMPLETE" else "NOT COMPLETE"
            textSize = 10f; letterSpacing = 0.1f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(c)
            background = round(Color.argb(40, Color.red(c), Color.green(c), Color.blue(c)), 100f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        })
        parent.addView(row)
    }

    private fun addNote(parent: LinearLayout, text: String) {
        parent.addView(TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(getColor(R.color.muted))
            setPadding(0, dp(10), 0, dp(10))
        })
    }

    private fun batteryColor(v: String): Int {
        val volts = v.filter { it.isDigit() || it == '.' }.toDoubleOrNull() ?: return R.color.text
        return when {
            volts < 11.8 -> R.color.red
            volts < 12.3 -> R.color.amber
            else -> R.color.green
        }
    }

    private fun protocolName(p: String) = when (p) {
        "1" -> "SAE J1850 PWM"
        "2" -> "SAE J1850 VPW"
        "3" -> "ISO 9141-2"
        "4" -> "ISO 14230-4 KWP (5-baud init)"
        "5" -> "ISO 14230-4 KWP (fast init)"
        "6" -> "CAN 11-bit · 500 kbaud"
        "7" -> "CAN 29-bit · 500 kbaud"
        "8" -> "CAN 11-bit · 250 kbaud"
        "9" -> "CAN 29-bit · 250 kbaud"
        else -> "—"
    }

    // ================================================================ Wi-Fi bridge

    private fun toggleBridge() {
        val b = Session.bridge
        if (b?.isRunning == true) { b.stop(); return }
        if (link == null) { toast("Connect to the adapter (or demo mode) first"); return }
        Session.bridge = BridgeServer().also { it.start() }
    }

    private fun renderBridge() {
        val b = Session.bridge
        val running = b?.isRunning == true
        val client = b?.clientAddress
        val err = b?.error

        val (colorRes, title, sub) = when {
            client != null -> Triple(R.color.green, "Connected", "Laptop $client · ${b?.commandCount ?: 0} commands")
            running -> Triple(R.color.blue, "Waiting", "Waiting for a laptop to connect…")
            err != null -> Triple(R.color.red, "Error", err)
            else -> Triple(R.color.muted, "Off", "Share the adapter with a laptop")
        }
        val c = getColor(colorRes)
        bridgeIconBg.background = round(Color.argb(46, Color.red(c), Color.green(c), Color.blue(c)), 100f)
        bridgeIcon.imageTintList = ColorStateList.valueOf(c)
        bridgeState.text = title
        bridgeState.setTextColor(if (colorRes == R.color.muted) getColor(R.color.text) else c)
        bridgeSub.text = sub

        if (running) {
            btnBridge.text = "Stop bridge"
            btnBridge.setBackgroundResource(R.drawable.bg_btn_outline)
            btnBridge.setTextColor(getColor(R.color.text))
            setEnabledLook(btnBridge, true)
        } else {
            btnBridge.text = if (state == State.CONNECTED) "Start bridge" else "Connect first to start the bridge"
            btnBridge.setBackgroundResource(R.drawable.bg_btn_primary)
            btnBridge.setTextColor(Color.WHITE)
            setEnabledLook(btnBridge, state == State.CONNECTED)
        }

        // network addresses only need re-reading when the bridge starts/stops or the tab opens
        if (bridgeWasRunning != running) {
            bridgeWasRunning = running
            renderBridgeAddresses()
        }
    }

    private fun renderBridgeAddresses() {
        bridgeAddrs.removeAllViews()
        val addrs = BridgeServer.localAddresses()
        val port = BridgeServer.DEFAULT_PORT
        if (addrs.isEmpty()) {
            bridgeAddrs.addView(TextView(this).apply {
                text = "This phone isn't on a network. Join Wi-Fi, or turn on the phone's hotspot and connect the laptop to it."
                textSize = 14f
                setTextColor(getColor(R.color.amber))
            })
        } else {
            addrs.forEachIndexed { i, (label, ip) ->
                if (i > 0) bridgeAddrs.addView(View(this).apply { setBackgroundColor(getColor(R.color.stroke)) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                        topMargin = dp(10); bottomMargin = dp(10)
                    })
                bridgeAddrs.addView(TextView(this).apply {
                    text = "$label address".uppercase(); textSize = 11f; letterSpacing = 0.1f
                    setTextColor(getColor(R.color.muted))
                })
                bridgeAddrs.addView(TextView(this).apply {
                    text = "$ip : $port"
                    textSize = 22f
                    typeface = Typeface.create("monospace", Typeface.BOLD)
                    setTextColor(getColor(R.color.text))
                    setTextIsSelectable(true)
                    setPadding(0, dp(2), 0, 0)
                })
            }
        }
        val ip = addrs.firstOrNull()?.second ?: "PHONE_IP"
        bridgeHelp.text = "1.  Connect the laptop to the same Wi-Fi as this phone, or to this phone's hotspot.\n" +
            "2.  Tap Start bridge.\n" +
            "3.  In your diagnostic software choose a Wi-Fi (TCP) ELM327 adapter, address $ip, port $port.\n\n" +
            "To test from the Mac's Terminal (script is in the project's tools folder):"
        bridgeCode.text = "python3 tools/bridge_test.py $ip\n\n# Python OBD library:\nobd.OBD(\"socket://$ip:$port\")"
    }

    // ================================================================ helpers

    private fun renderLog() {
        val text = Session.logText()
        logView.text = text.ifEmpty { "Adapter commands and replies will appear here." }
        if (pages[4].visibility == View.VISIBLE) scrollLogToEnd()
    }

    private fun scrollLogToEnd() {
        val sv = pages[4] as ScrollView
        sv.post { sv.fullScroll(View.FOCUS_DOWN) }
    }

    private fun round(color: Int, radiusDp: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Android 15+ draws apps edge-to-edge; pad so nothing hides under the system bars. */
    private fun handleEdgeToEdge() {
        if (Build.VERSION.SDK_INT < 35) return
        val header = findViewById<View>(R.id.header)
        val root = findViewById<View>(R.id.root)
        val l = header.paddingLeft; val t = header.paddingTop; val r = header.paddingRight; val b = header.paddingBottom
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            header.setPadding(l, t + bars.top, r, b)
            root.setPadding(0, 0, 0, bars.bottom)
            insets
        }
    }

    companion object {
        private const val REQ_BT = 42
        private const val PREFS = "settings"
        private const val KEY_THEME = "theme"
        private const val THEME_SYSTEM = 0
        private const val THEME_LIGHT = 1
        private const val THEME_DARK = 2
    }
}
