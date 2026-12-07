package com.obdreader.app

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import com.obdreader.app.ObdController.State
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Connect adapter (setup) ------------------------------------------------------------------------

class ConnectScreen(a: MainActivity) : Screen(a) {
    // Bluetooth LE scan: these adapters don't pair in the phone's settings, so we look for them
    private var found: List<ObdController.BleFound> = emptyList()
    private var bleScanning = false
    private var bleScanned = false
    private var bleProblem: ObdController.BleScanProblem? = null

    override fun build(): View = with(ui) {
        val connecting = a.ctl.state == State.CONNECTING
        vbox(12) {
            add(header("Connect your adapter", { a.back() }))
            add(page {
                // where the port is
                add(vbox(4) {
                    background = shape(color(R.color.hero_bg), 26f)
                    setPadding(dp(18), dp(18), dp(18), dp(18))
                    add(text("The plug socket (OBD port)", 14f, R.color.hero_text, Ui.Weight.MEDIUM))
                    add(text("Under the dashboard, near the driver's knees. It has 16 pins and fits the adapter one way.", 13f, R.color.hero_muted, spacing = Ui.PARAGRAPH))
                })
                add(listCard(listOf(
                    step(1, "Turn the key to ON.", "No need to start the engine."),
                    step(2, "Plug the adapter into the socket.", "A small light on it should come on."),
                    step(3, "Choose it below.", "Most adapters use Bluetooth: pair it in your phone's settings first (if it asks for a code, try 1234). Some make their own Wi-Fi network instead."),
                )))

                if (connecting) {
                    add(notice("Connecting to the adapter… this can take up to 20 seconds.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
                    add(button("Cancel", Ui.Btn.QUIET) { a.ctl.disconnect() })
                    return@page
                }

                add(text("Bluetooth", 15f, weight = Ui.Weight.MEDIUM).apply { setPadding(dp(4), dp(6), 0, 0) })
                if (!a.ctl.hasBluetoothPermissions(a)) {
                    add(card {
                        add(text("Let us find your adapter", 16f, weight = Ui.Weight.MEDIUM))
                        add(note("Your phone will ask to allow \"Nearby devices\". We need this to talk to the adapter over Bluetooth."))
                        add(button("Continue") { a.requestBluetoothPermission() })
                    })
                } else when (val paired = a.ctl.pairedAdapters(a)) {
                    is ObdController.Paired.NoBluetooth -> add(notice("This phone has no Bluetooth. Try a Wi-Fi adapter or the demo car.", R.color.amber_text, R.color.amber_bg, R.drawable.ic_warning))
                    is ObdController.Paired.BluetoothOff -> add(card {
                        add(text("Bluetooth is off", 16f, weight = Ui.Weight.MEDIUM))
                        add(note("Turn Bluetooth on so your phone can reach the adapter."))
                        add(button("Open Bluetooth settings") { a.openBluetoothSettings() })
                    })
                    is ObdController.Paired.Devices -> {
                        if (paired.list.isEmpty()) add(card {
                            add(text("No adapter paired yet", 16f, weight = Ui.Weight.MEDIUM))
                            add(note("Pair it in your phone's Bluetooth settings first, then come back. It's often called \"OBDII\" or \"OBD-II\"."))
                            add(button("Open Bluetooth settings", Ui.Btn.QUIET) { a.openBluetoothSettings() })
                        }) else {
                            add(listCard(paired.list.map { dev ->
                                val name = a.ctl.deviceName(dev)
                                adapterRow(name, likely = name.uppercase().let { "OBD" in it || "ELM" in it || "LINK" in it || "SCAN" in it }) { a.connectDevice(dev) }
                            }))
                            add(link("Can't see it? Open Bluetooth settings") { a.openBluetoothSettings() })
                        }
                        add(bleScan())
                    }
                }

                add(text("Wi-Fi", 15f, weight = Ui.Weight.MEDIUM).apply { setPadding(dp(4), dp(6), 0, 0) })
                add(listCard(listOf(row("Wi-Fi adapter", "For adapters that make their own Wi-Fi network",
                    leading = iconTile(R.drawable.ic_wifi, R.color.text, color(R.color.surface2))) { wifiSheet() })))

                add(hbox {
                    gravity = Gravity.CENTER
                    add(text("No adapter? ", 14.5f, R.color.text_secondary))
                    add(link("Use the demo car", R.color.text) { a.connectDemo() })
                })
                add(note("Works with most petrol cars from 2001 and diesel cars from 2004. Cars from the US: 1996 or newer.").apply { setPadding(dp(8), 0, dp(8), 0) })
            })
        }
    }

    private fun Ui.adapterRow(name: String, likely: Boolean, onClick: () -> Unit): View =
        row(name, if (likely) "Looks like a car adapter" else "Probably not an adapter",
            leading = iconTile(R.drawable.ic_bluetooth, if (likely) R.color.on_ink else R.color.text,
                color(if (likely) R.color.ink else R.color.surface2)), onClick = onClick)

    /** "Scan for nearby adapters" plus what the scan found (Bluetooth LE adapters aren't paired). */
    private fun Ui.bleScan(): View {
        val status = when {
            bleScanning -> "Looking for adapters nearby…"
            bleProblem != null -> problemText(bleProblem!!)
            bleScanned && found.isEmpty() -> "Nothing found. Is the adapter plugged in, with the key ON?"
            else -> "For adapters that don't show up in Bluetooth settings"
        }
        val rows = mutableListOf(row(if (bleScanned) "Scan again" else "Scan for nearby adapters", status,
            trailingColorRes = R.color.muted, chevron = !bleScanning,
            leading = iconTile(R.drawable.ic_refresh, R.color.text, color(R.color.surface2)),
            onClick = if (bleScanning) null else ({ startScan() })))
        found.forEach { f -> rows += adapterRow(f.name, f.likelyAdapter) { a.ctl.stopBleScan(); bleScanning = false; a.connectBle(f) } }
        return listCard(rows)
    }

    private fun problemText(p: ObdController.BleScanProblem) = when (p) {
        ObdController.BleScanProblem.NO_BLUETOOTH -> "This phone has no Bluetooth."
        ObdController.BleScanProblem.BLUETOOTH_OFF -> "Bluetooth is off. Turn it on and try again."
        ObdController.BleScanProblem.NO_PERMISSION -> "Allow \"Nearby devices\" so the phone can look for adapters."
        ObdController.BleScanProblem.LOCATION_OFF -> "Turn on Location. Older phones need it to find Bluetooth adapters."
        ObdController.BleScanProblem.TOO_SOON -> "Android only allows a few scans at a time. Wait a moment and try again."
    }

    private fun startScan() {
        if (!a.ctl.hasBleScanPermissions(a)) { a.requestBleScanPermission { startScan() }; return }
        found = emptyList()
        bleProblem = a.ctl.startBleScan(
            onFound = { found = it; redraw() },
            onDone = { bleScanning = false; bleScanned = true; redraw() },
        )
        bleScanning = bleProblem == null
        redraw()
    }

    private fun redraw() { if (a.isShowing(this)) a.rerender() }

    override fun onLeave() {
        if (bleScanning) { a.ctl.stopBleScan(); bleScanning = false }
    }

    /** Wi-Fi adapters: join their network in Android's settings first, then connect to their address. */
    private fun wifiSheet() = a.sheet { dismiss ->
        val input = EditText(a).apply {
            setText(WifiAddress.DEFAULT.toString())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(); textSize = 16f
            setTextColor(color(R.color.text))
            background = shape(color(R.color.surface2), 14f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            contentDescription = "Adapter address"
        }
        val error = note("", R.color.red_text).apply { visibility = View.GONE }
        vbox(16) {
            add(iconTile(R.drawable.ic_wifi, R.color.text, color(R.color.surface2), 48, 22, 24f))
            add(title("Connect over Wi-Fi", 24f))
            add(body("First join the adapter's Wi-Fi network in your phone's settings. It's often called \"WiFi_OBDII\" or similar. It has no internet, so your phone may warn you; stay connected anyway. Then come back here.", R.color.text_secondary))
            add(button("Open Wi-Fi settings", Ui.Btn.QUIET, R.drawable.ic_wifi) { a.openWifiSettings() })
            add(vbox(6) {
                add(label("Adapter address"))
                add(input)
                add(error)
                add(note("Most adapters use ${WifiAddress.DEFAULT}. Only change it if your adapter's manual gives a different one."))
            })
            add(button("Connect") {
                val address = WifiAddress.parse(input.text.toString())
                if (address == null) {
                    error.text = "That isn't an address. Use four numbers with dots, like ${WifiAddress.DEFAULT_HOST}. You can add a port after a colon, like :${WifiAddress.DEFAULT_PORT}."
                    error.visibility = View.VISIBLE
                } else { dismiss(); a.connectWifi(address) }
            })
        }
    }

    private fun Ui.step(n: Int, title: String, sub: String): View = hbox(14, center = false) {
        setPadding(0, dp(12), 0, dp(12))
        add(text(n.toString(), 12.5f, R.color.on_ink, Ui.Weight.MEDIUM, center = true).apply { background = shape(color(R.color.ink), 13f) }, width = 26, height = 26)
        add(vbox(2) {
            add(text(title, 14.5f, weight = Ui.Weight.MEDIUM))
            add(text(sub, 13.5f, R.color.muted, spacing = Ui.PARAGRAPH))
        }, weight = 1f)
    }

    override fun refreshesOn(e: Ev) = e == Ev.STATE
}

// Profile ----------------------------------------------------------------------------------------

class ProfileScreen(a: MainActivity) : Screen(a) {
    override val navTab = 3

    override fun build(): View = with(ui) {
        val state = a.ctl.state
        page {
            add(title("Profile", 32f).apply { setOnLongClickListener { a.openDevMenu(); true } })

            add(FrameLayout(c).apply {
                background = shape(color(R.color.hero_bg), 24f)
                lift(8)
                addView(CarView(c, top = false, tint = color(R.color.hero_text), wDp = 200, hDp = 85).apply { alpha = 0.55f },
                    FrameLayout.LayoutParams(-2, -2, Gravity.END).apply { topMargin = dp(20); rightMargin = -dp(40) })
                addView(vbox(4) {
                    setPadding(dp(18), dp(18), dp(18), dp(18))
                    add(text("Main car", 12f, R.color.hero_muted, Ui.Weight.MEDIUM).apply {
                        background = shape(color(R.color.hero_soft), 999f); setPadding(dp(9), dp(4), dp(9), dp(4))
                    }, width = -2)
                    add(space(56))
                    add(text(a.carName.ifEmpty { "Name your car" }, 20f, R.color.hero_text, Ui.Weight.MEDIUM))
                    add(text(if (Session.vin != "—") "Chassis number …${Session.vin.takeLast(6)}" else "Tap to add make and model", 13f, R.color.hero_muted))
                })
                isClickable = true
                contentDescription = "Your car. Tap to change its name."
                setOnClickListener { editCarName() }
            })

            add(card(pad = 16) {
                add(hbox(14) {
                    add(iconTile(R.drawable.ic_bluetooth, R.color.text, color(R.color.surface2)))
                    add(vbox(2) {
                        add(text(if (Session.isDemo) "Demo car" else "Car adapter", 15f, weight = Ui.Weight.MEDIUM))
                        val (label, fg, dotRes) = when (state) {
                            State.CONNECTED -> Triple(Session.link?.elmVersion ?: "Connected", R.color.green_text, R.color.green)
                            State.CONNECTING -> Triple("Connecting…", R.color.amber_text, R.color.amber)
                            State.OFFLINE -> Triple("Not connected", R.color.muted, R.color.muted)
                        }
                        add(hbox(6) { add(dot(color(dotRes), 7)); add(text(label, 13f, fg, Ui.Weight.MEDIUM)) })
                    }, weight = 1f)
                    add(link(if (state == State.OFFLINE) "Connect" else "Disconnect", R.color.text) {
                        if (state == State.OFFLINE) a.push(ConnectScreen(a)) else a.ctl.disconnect()
                    })
                })
            })

            add(connectionSettings())

            add(listCard(listOf(
                row("For mechanics and enthusiasts", leading = icon(R.drawable.ic_wrench, R.color.text, 20), titleWeight = Ui.Weight.REGULAR) { a.push(AdvancedScreen(a)) },
                notificationsRow(),
                row("Units", trailing = UnitsScreen.shortLabel(a.ctl.units), leading = icon(R.drawable.ic_gauge, R.color.text, 20), titleWeight = Ui.Weight.REGULAR) { a.push(UnitsScreen(a)) },
                row("Appearance", trailing = a.themeLabel(), leading = icon(R.drawable.ic_sun, R.color.text, 20), titleWeight = Ui.Weight.REGULAR) { a.chooseTheme() },
                row("Help and support", leading = icon(R.drawable.ic_question, R.color.text, 20), titleWeight = Ui.Weight.REGULAR) { showHelp() },
                row("Developer tools", sub = "Testing tools. Some pause live readings and warnings.", leading = icon(R.drawable.ic_laptop, R.color.text, 20), titleWeight = Ui.Weight.REGULAR) { a.openDevMenu() },
                row("About", trailing = "Version " + versionName(), leading = icon(R.drawable.ic_info, R.color.text, 20), titleWeight = Ui.Weight.REGULAR, chevron = false) {},
            )))
        }
    }

    /** Whether driving alerts can show as phone notifications; tapping turns them on (or opens their settings). */
    private fun Ui.notificationsRow(): View {
        val on = a.ctl.alertNotificationsOn()
        return row("Notifications",
            sub = if (on) null else "Driving alerts won't show as phone notifications",
            trailing = if (on) "On" else "Off", trailingColorRes = if (on) R.color.green_text else R.color.amber_text,
            leading = icon(R.drawable.ic_bell, R.color.text, 20), titleWeight = Ui.Weight.REGULAR) { a.turnOnNotifications() }
            .apply { contentDescription = if (on) "Notifications, on. Opens notification settings" else "Notifications, off. Turn them on" }
    }

    /** Auto-connect on/off, and forgetting the remembered adapter. */
    private fun Ui.connectionSettings(): View {
        val saved = a.ctl.lastAdapterName()
        val toggle = android.widget.Switch(c).apply {
            isChecked = a.ctl.autoConnect
            contentDescription = "Connect automatically"
            setOnCheckedChangeListener { _, on -> a.ctl.autoConnect = on }
        }
        val rows = mutableListOf<View>(hbox(12) {
            setPadding(0, dp(12), 0, dp(12))
            add(icon(R.drawable.ic_refresh, R.color.text, 20))
            add(vbox(2) {
                add(text("Connect automatically", 15f))
                add(text(saved?.let { "Reconnects to $it when you open the app" }
                    ?: "Reconnects to your adapter when you open the app, after the first time", 13f, R.color.muted, spacing = Ui.PARAGRAPH))
            }, weight = 1f)
            add(toggle)
            isClickable = true; setOnClickListener { toggle.toggle() }
        })
        if (saved != null) rows += row("Forget this adapter", saved, leading = icon(R.drawable.ic_trash, R.color.text, 20),
            titleWeight = Ui.Weight.REGULAR, chevron = false) {
            a.ctl.forgetAdapter(); a.toast("Forgot $saved"); a.rerender()
        }
        return listCard(rows)
    }

    private fun versionName(): String = try {
        a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "—"
    } catch (e: Exception) { "—" }

    private fun editCarName() {
        val input = EditText(a).apply {
            setText(a.carName); hint = "e.g. Toyota Corolla 2014"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSingleLine()
        }
        android.app.AlertDialog.Builder(a)
            .setTitle("Your car")
            .setView(FrameLayout(a).apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(input) })
            .setPositiveButton("Save") { _, _ -> a.carName = input.text.toString(); a.rerender() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showHelp() = a.sheet { dismiss ->
        vbox(12) {
            add(title("Help", 22f))
            add(body("Plug the adapter in, turn the key to ON, then tap Check my car on Home. If it won't connect, unplug the adapter for 10 seconds and try again.", R.color.text_secondary))
            add(note("Possible causes in this app are never a confirmed diagnosis. Always ask a qualified mechanic before replacing parts."))
            add(button("OK") { dismiss() })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.VEHICLE)
}

// For mechanics and enthusiasts ------------------------------------------------------------------

class AdvancedScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        val connected = a.ctl.state == State.CONNECTED
        val l = Session.link
        vbox(12) {
            add(header("", { a.back() }))
            add(page {
                add(vbox(6) {
                    add(title("For mechanics and enthusiasts", 28f))
                    add(text("Extra detail from your car. You don't need any of this for everyday checks.", 14.5f, R.color.muted, spacing = Ui.PARAGRAPH))
                })
                add(listCard(listOf(
                    row("All warning codes", "Every code, including permanent ones, by computer") { a.push(CodesScreen(a)) },
                    row("Self-test results", "Misfire counts and detailed part tests") { a.push(TestsScreen(a)) },
                    row("Trip and recordings", "Fuel use, distance, and drive recordings") { a.push(TripScreen(a)) },
                    row("Share with a laptop", "Use the adapter from PC software over Wi-Fi") { a.push(BridgeScreen(a)) },
                    row("Live view", "Every reading your car reports, live") { a.push(LiveScreen(a)) },
                    row("Adapter log", "Raw messages, for troubleshooting") { a.push(LogScreen(a)) },
                )))

                add(card(gap = 0) {
                    add(label("About this car").apply { setPadding(0, 0, 0, dp(6)) })
                    add(kv("Chassis number (VIN)", Session.vin))
                    add(kv("Battery", Session.battery))
                    Session.info.forEach { (k, v) -> add(kv(k, v)) }
                    add(kv("Connection type", protocolName(l?.protocol ?: "")))
                    add(kv("Adapter", l?.elmVersion ?: "—"))
                    add(kv("Readings available", if (Session.supported.isEmpty()) "—" else "${Pids.LIVE.count { it.pid in Session.supported }}"))
                    if (connected) add(link("Read again") { a.ctl.refreshVehicleInfo() })
                })

                add(card {
                    add(label("Engine computer IDs"))
                    if (Session.ecu.isEmpty()) add(note("Software version and computer name, if your car reports them."))
                    else add(vbox { Session.ecu.forEach { (k, v) -> add(kv(k, v)) } })
                    add(notice("Heads up: some cheap adapters restart while reading these. If yours disconnects, the app reconnects by itself.", R.color.amber_text, R.color.amber_bg))
                    add(button(if (a.ecuReading) "Reading…" else "Read computer IDs and VIN", Ui.Btn.QUIET, height = 48) {
                        if (connected && !a.ecuReading) a.ctl.readEcuIds() else if (!connected) a.toast("Connect your adapter first")
                    })
                })
            })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.VEHICLE, Ev.ECU)

    companion object {
        fun protocolName(p: String) = when (p) {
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
    }
}

// Self-test results (Mode 06) --------------------------------------------------------------------

class TestsScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        val connected = a.ctl.state == State.CONNECTED
        val tests = Session.tests
        vbox(12) {
            add(header("Self-test results", { a.back() }, if (connected) roundButton(R.drawable.ic_refresh, "Read again") {
                if (!a.testsReading) a.ctl.readTests()
            } else null))
            add(page {
                add(text("Detailed checks your car ran on itself, with the limits it allows. Only cars from about 2008 onward report these.", 14f, R.color.muted, spacing = Ui.PARAGRAPH).apply { setPadding(dp(4), 0, dp(4), 0) })
                when {
                    a.testsReading -> add(notice("Reading self-test results…", R.color.blue_text, R.color.blue_bg, R.drawable.ic_refresh))
                    tests == null -> add(button("Read self-test results", iconRes = R.drawable.ic_refresh) {
                        if (connected) a.ctl.readTests() else a.push(ConnectScreen(a))
                    })
                    tests.isEmpty() -> add(notice("Your car didn't report any self-test results.", R.color.muted, R.color.surface2, R.drawable.ic_info))
                    else -> {
                        // misfires: the app's own verdict, not TestResult.passed (cars often report limit 65535)
                        Session.misfire?.let { add(misfireCard(it)) }
                        val others = tests.filter { !it.monitor.startsWith("Misfire") }
                        if (others.isNotEmpty()) add(listCard(others.map { t -> testRow(t) }))
                    }
                }
            })
        }
    }

    /** Misfire card from [MisfireSummary]: OK green, WATCH amber, PROBLEM red (see CLAUDE.md). */
    private fun Ui.misfireCard(m: MisfireSummary): View = card(dark = true, gap = 14) {
        val (label, tone) = when (m.verdict) {
            MisfireSummary.Verdict.OK -> "Looks normal" to R.color.hero_green
            MisfireSummary.Verdict.WATCH -> "Worth watching" to R.color.hero_amber
            MisfireSummary.Verdict.PROBLEM -> "Problem" to R.color.hero_red
        }
        // bars scale to the highest count, not the car's "limit" (often 65535)
        val top = (m.cylinders.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
        add(hbox {
            add(vbox(2) {
                add(text("Engine misfires per cylinder", 15f, R.color.hero_text, Ui.Weight.MEDIUM))
                add(text("Counted ${m.source}", 12.5f, R.color.hero_muted))
            }, weight = 1f)
            add(heroChip(label, color(tone)))
        })
        add(hbox(12, center = false) {
            gravity = Gravity.BOTTOM
            minimumHeight = dp(132)
            m.cylinders.forEach { (cyl, count) ->
                val stands = m.verdict != MisfireSummary.Verdict.OK && (m.worstCylinder == cyl || m.worstCylinder == null)
                add(vbox(6) {
                    gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                    add(text(count.toString(), 13f, if (stands) tone else R.color.hero_text, Ui.Weight.MEDIUM, center = true))
                    add(View(c).apply { background = shape(color(if (stands) tone else R.color.hero_text), 8f) },
                        height = (count * 100 / top).coerceAtLeast(6))
                    add(text("Cyl $cyl", 12f, R.color.hero_muted, center = true))
                    contentDescription = "Cylinder $cyl: $count misfires"
                }, weight = 1f)
            }
        })
        add(text(m.reason, 13.5f, R.color.hero_text, spacing = Ui.PARAGRAPH))
        add(text("A rough guide, not a diagnosis. A few misfires now and then are normal, especially on a cold engine.", 12.5f, R.color.hero_muted, spacing = Ui.PARAGRAPH))
    }

    private fun Ui.testRow(t: TestResult): View = vbox(8) {
        setPadding(0, dp(12), 0, dp(12))
        add(hbox(12) {
            add(vbox(1) {
                add(text(t.monitor, 14.5f, weight = Ui.Weight.MEDIUM))
                add(text(t.test, 12.5f, R.color.muted, maxLines = 2))
            }, weight = 1f)
            add(chip(if (t.passed) "Passed" else "Failed", if (t.passed) R.color.green_text else R.color.red_text, if (t.passed) R.color.green_bg else R.color.red_bg))
        })
        add(RangeBar(c, t.value, t.min, t.max))
        val value = Units.of(t.value, t.unit, t.decimals)
        val lo = Units.of(t.min, t.unit, t.decimals).number
        val hi = Units.of(t.max, t.unit, t.decimals).text
        add(text("Result ${value.text} · allowed $lo–$hi", 12f, R.color.muted))
        contentDescription = "${t.monitor}: ${value.text}, allowed $lo to $hi, ${if (t.passed) "passed" else "failed"}"
    }


    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.TESTS)
}

// Trip computer and recordings -------------------------------------------------------------------

class TripScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        val t = a.ctl.trip
        val connected = a.ctl.state == State.CONNECTED
        vbox(12) {
            add(header("This trip", { a.back() }, pill("Reset") { a.ctl.resetTrip() }))
            add(page {
                add(card(dark = true, gap = 16) {
                    add(hbox(center = false) {
                        gravity = Gravity.BOTTOM
                        add(vbox(2) {
                            add(text("Distance", 13f, R.color.hero_muted))
                            val distance = Units.distance(t.distanceKm)
                            add(bigValue(distance.number, distance.unit, 56f, R.color.hero_text, R.color.hero_muted))
                        }, weight = 1f)
                        add(vbox(2) {
                            gravity = Gravity.END
                            add(text("Time", 13f, R.color.hero_muted))
                            add(text(duration(t.durationS), 22f, R.color.hero_text, Ui.Weight.MEDIUM))
                        })
                    })
                    add(hbox(10) {
                        add(heroStat("Fuel used", t.fuelUsedL?.let { Units.volume(it, decimals = 1).text } ?: "Not available"), weight = 1f)
                        add(heroStat("Average use", t.avgLPer100km?.let { Units.economy(it).text } ?: "Not available"), weight = 1f)
                    })
                    add(text(if (t.fuelSource != null) "Fuel figures are estimates from your car's sensors." else "Your car doesn't report what's needed to estimate fuel use.", 12f, R.color.hero_muted))
                })
                add(grid2(listOf(
                    Units.economy(t.instantLPer100km).let { stat("Right now", it.number, if (it.number == "—") "" else it.unit) },
                    Units.speed(t.avgSpeedKmh).let { stat("Average speed", it.number, it.unit) },
                    Units.speed(t.maxSpeedKmh).let { stat("Top speed", it.number, it.unit) },
                    stat("Highest rpm", Units.number(t.maxRpm), ""),
                    stat("Moving", duration(t.movingS), ""),
                    stat("Standing still", duration(t.idleS), ""),
                )))

                add(card {
                    add(vbox(2) {
                        add(text("Record a drive", 15f, weight = Ui.Weight.MEDIUM))
                        add(note("Saves every reading once a second, as a spreadsheet file you can send to a mechanic."))
                    })
                    if (a.ctl.isRecording) add(hbox(12) {
                        background = shape(color(R.color.red_bg), 16f)
                        setPadding(dp(14), dp(10), dp(10), dp(10))
                        add(dot(color(R.color.red), 10))
                        add(text("Recording " + (a.ctl.currentRecording?.name ?: ""), 14.5f, R.color.red_text, Ui.Weight.MEDIUM, maxLines = 1), weight = 1f)
                        add(link("Stop", R.color.red_text) { a.ctl.stopRecording() })
                    }) else add(button("Start recording", iconRes = R.drawable.ic_record, height = 48) {
                        if (connected) a.ctl.startRecording() else a.toast("Connect your adapter first")
                    })
                    // newest few here; the rest are one tap away, so none get stuck on the phone
                    val files = a.ctl.recordings()
                    files.take(TRIP_RECORDINGS).forEach { f -> add(recordingRow(a, f)) }
                    if (files.size > TRIP_RECORDINGS) add(row("See all recordings (${files.size})",
                        leading = icon(R.drawable.ic_doc, R.color.muted, 18), titleWeight = Ui.Weight.REGULAR) { a.push(RecordingsScreen(a)) })
                })
            })
        }
    }

    private fun Ui.heroStat(label: String, value: String): View = vbox(2) {
        background = shape(color(R.color.hero_soft), 16f)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        add(text(label, 12.5f, R.color.hero_muted))
        add(text(value, 18f, R.color.hero_text, Ui.Weight.MEDIUM, maxLines = 1))
    }

    private fun Ui.stat(label: String, value: String, unit: String): View = card(pad = 14, gap = 4) {
        add(text(label, 12.5f, R.color.muted))
        add(bigValue(value, unit, 20f))
    }

    private fun duration(s: Double): String {
        val m = (s / 60).toInt()
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.TRIP, Ev.RECORDING)

    private companion object { const val TRIP_RECORDINGS = 3 }
}

// Recordings (all of them) -----------------------------------------------------------------------

/** One saved drive: date, size, Share, Delete (with a confirmation). Used on Trip and Recordings. */
fun Ui.recordingRow(a: MainActivity, f: File): View = hbox(10) {
    setPadding(0, dp(8), 0, dp(4))
    add(vbox(1) {
        add(text(SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(f.lastModified())), 14.5f, weight = Ui.Weight.MEDIUM))
        add(text(fileSize(f.length()), 12.5f, R.color.muted))
    }, weight = 1f)
    add(roundButton(R.drawable.ic_share, "Share recording") { a.shareIntent(a.ctl.shareIntent(f), "Share recording") })
    add(roundButton(R.drawable.ic_trash, "Delete recording") {
        a.sheet { dismiss ->
            vbox(14) {
                add(title("Delete this recording?", 22f))
                add(body("It will be removed from your phone for good.", R.color.text_secondary))
                add(hbox(12) {
                    add(button("Keep it", Ui.Btn.QUIET) { dismiss() }, weight = 1f)
                    add(button("Delete", Ui.Btn.DANGER) { dismiss(); a.ctl.deleteRecording(f) }, weight = 1f)
                })
            }
        }
    })
}

private fun fileSize(bytes: Long): String =
    if (bytes >= 1024 * 1024) "%.1f MB".format(bytes / (1024.0 * 1024)) else "%.0f KB".format(bytes / 1024.0)

class RecordingsScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        val files = a.ctl.recordings()
        vbox(12) {
            add(header("Recordings", { a.back() }))
            add(page {
                if (files.isEmpty()) {
                    add(notice("No recordings on this phone.", R.color.muted, R.color.surface2, R.drawable.ic_info))
                    return@page
                }
                add(text("${CarStatus.plural(files.size, "recording")} · ${fileSize(files.sumOf { it.length() })} on this phone",
                    14f, R.color.muted).apply { setPadding(dp(4), 0, dp(4), 0) })
                add(card(gap = 0) { files.forEachIndexed { i, f -> if (i > 0) add(divider(R.color.bg)); add(recordingRow(a, f)) } })
                add(button("Delete all recordings", Ui.Btn.DANGER_TEXT, R.drawable.ic_trash) { confirmDeleteAll(files) })
            })
        }
    }

    private fun confirmDeleteAll(files: List<File>) = a.sheet { dismiss ->
        vbox(14) {
            add(title("Delete all ${files.size} recordings?", 22f))
            add(body("They'll be removed from your phone for good. Share any you want to keep first.", R.color.text_secondary))
            add(hbox(12) {
                add(button("Keep them", Ui.Btn.QUIET) { dismiss() }, weight = 1f)
                add(button("Delete all", Ui.Btn.DANGER) { dismiss(); files.forEach { a.ctl.deleteRecording(it) } }, weight = 1f)
            })
        }
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.RECORDING, Ev.STATE)
}

// Wi-Fi bridge -----------------------------------------------------------------------------------

class BridgeScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        val b = Session.bridge
        val running = b?.isRunning == true
        val connected = a.ctl.state == State.CONNECTED
        val addrs = BridgeServer.localAddresses()
        val port = BridgeServer.DEFAULT_PORT
        vbox(12) {
            add(header("Share with a laptop", { a.back() }))
            add(page {
                add(text("Lets diagnostic software on a laptop use your adapter through this phone, over Wi-Fi.", 14.5f, R.color.muted, spacing = Ui.PARAGRAPH).apply { setPadding(dp(4), 0, dp(4), 0) })
                if (running) {
                    add(card(dark = true, gap = 14) {
                        add(hbox(8) { add(dot(color(R.color.hero_green))); add(text("Sharing is on", 13f, R.color.hero_green, Ui.Weight.MEDIUM)) })
                        if (addrs.isEmpty()) add(text("This phone isn't on a network. Join Wi-Fi, or turn on the phone's hotspot and connect the laptop to it.", 13.5f, R.color.hero_amber, spacing = Ui.PARAGRAPH))
                        addrs.forEach { (label, ip) ->
                            add(vbox(4) {
                                add(text("Type this into the laptop software · $label", 13f, R.color.hero_muted))
                                add(text("$ip : $port", 24f, R.color.hero_text, Ui.Weight.MEDIUM).apply { setTextIsSelectable(true) })
                            })
                        }
                        val client = b?.clientAddress
                        add(hbox(12) {
                            background = shape(color(R.color.hero_soft), 16f)
                            setPadding(dp(14), dp(12), dp(14), dp(12))
                            add(icon(R.drawable.ic_laptop, R.color.hero_text, 20))
                            add(vbox(1) {
                                add(text(if (client != null) "Laptop connected" else "Waiting for a laptop…", 14f, R.color.hero_text, Ui.Weight.MEDIUM))
                                add(text(if (client != null) "$client · ${b?.commandCount ?: 0} messages so far" else "Nothing connected yet", 12.5f, R.color.hero_muted))
                            }, weight = 1f)
                        })
                        b?.error?.let { add(text(it, 13f, R.color.hero_red)) }
                    })
                    add(notice("Live readings on this phone pause while the laptop is using the adapter.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
                } else add(card(gap = 8) {
                    add(hbox(10) { add(dot(color(R.color.muted), 10)); add(text("Sharing is off", 15f, weight = Ui.Weight.MEDIUM)) })
                    b?.error?.let { add(text(it, 13f, R.color.red_text)) }
                })
                add(listCard(listOf(
                    numbered(1, "Put the laptop on the same Wi-Fi as this phone (or on this phone's hotspot)."),
                    numbered(2, "In the software, choose a Wi-Fi (TCP) adapter."),
                    numbered(3, "Enter the address and port shown here (port $port)."),
                )))
                add(when {
                    running -> button("Stop sharing", Ui.Btn.DANGER_TEXT) { a.ctl.toggleBridge() }
                    connected -> button("Start sharing", iconRes = R.drawable.ic_laptop) { a.ctl.toggleBridge() }
                    else -> button("Connect your adapter first", Ui.Btn.QUIET) { a.push(ConnectScreen(a)) }
                })
            })
        }
    }

    private fun Ui.numbered(n: Int, s: String): View = hbox(14) {
        setPadding(0, dp(12), 0, dp(12))
        add(text(n.toString(), 12.5f, R.color.on_ink, Ui.Weight.MEDIUM, center = true).apply { background = shape(color(R.color.ink), 13f) }, width = 26, height = 26)
        add(text(s, 14f, spacing = Ui.PARAGRAPH), weight = 1f)
    }

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.BRIDGE)
}

// Adapter log ------------------------------------------------------------------------------------

/**
 * The adapter log. Built once; new lines only replace the text (at most twice a second), and only
 * while the reader is at the bottom. Scrolling up, selecting text or tapping Pause freezes the view,
 * so the text no longer slides under the finger (Session keeps just the last 200 lines, so a full
 * redraw shifted the content on every new line). Copy and Share sit above the log.
 */
class LogScreen(a: MainActivity) : Screen(a) {
    override val scrolls = false
    override fun refreshesOn(e: Ev) = false

    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var newLines: View
    private lateinit var pauseLabel: TextView
    private var paused = false
    /** True while the reader is at the newest line (the view then follows new lines). */
    private var following = true
    private var updatePending = false
    private var lastUpdate = 0L

    override fun build(): View = with(ui) {
        vbox(12) {
            add(header("Adapter log", { a.back() }))
            add(vbox(12) {
                setPadding(dp(16), 0, dp(16), 0)
                add(text("What the phone and adapter said to each other. If something isn't working, share this with support.", 14f, R.color.muted, spacing = Ui.PARAGRAPH).apply { setPadding(dp(4), 0, dp(4), 0) })
                add(hbox(10) {
                    add(button("Pause", Ui.Btn.SECONDARY, height = 48) { setPaused(!paused) }
                        .also { pauseLabel = findLabel(it) }, weight = 1f)
                    add(button("Copy", Ui.Btn.SECONDARY, R.drawable.ic_copy, height = 48) {
                        a.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Adapter log", Session.logText()))
                        a.toast("Log copied")
                    }, weight = 1f)
                    add(button("Share", iconRes = R.drawable.ic_share, height = 48) { a.share(Session.logText(), "Share adapter log") }, weight = 1f)
                })
                add(FrameLayout(c).apply {
                    logText = TextView(c).apply {
                        text = Session.logText().ifEmpty { "Adapter messages will appear here once you connect." }
                        typeface = Typeface.MONOSPACE
                        textSize = 12.5f
                        setTextColor(color(R.color.terminal_text))
                        setLineSpacing(0f, 1.35f)
                        setTextIsSelectable(true)
                        setPadding(dp(16), dp(16), dp(16), dp(16))
                    }
                    logScroll = ScrollView(c).apply {
                        background = shape(color(R.color.terminal_bg), 24f)
                        clipToOutline = true
                        addView(logText)
                        // scrolling up stops following; coming back to the bottom catches up and follows again
                        setOnScrollChangeListener { _, _, _, _, _ ->
                            following = atBottom()
                            if (following && !paused && newLines.visibility == View.VISIBLE) refreshLog(force = true)
                        }
                    }
                    addView(logScroll, FrameLayout.LayoutParams(-1, -1))
                    // light chip on the dark log so it stands out in both themes
                    newLines = text("New lines ↓", 13.5f, R.color.hero_bg, Ui.Weight.MEDIUM).apply {
                        background = pressable(shape(color(R.color.hero_text), 18f))
                        setPadding(dp(14), dp(9), dp(14), dp(9))
                        lift(6)
                        visibility = View.GONE
                        isClickable = true
                        contentDescription = "Show new lines"
                        setOnClickListener { logText.clearFocus(); following = true; setPaused(false) }
                    }
                    addView(newLines, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(14) })
                }, weight = 1f)
            }, weight = 1f)
        }.also {
            // whenever the text (or the box) gets its new size, stick to the newest line while following
            val stick = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (following) scrollToEnd() }
            logText.addOnLayoutChangeListener(stick)
            logScroll.addOnLayoutChangeListener(stick)
        }
    }

    /** The label inside a toolkit button (the TextView child of its row). */
    private fun findLabel(button: View): TextView =
        (0 until (button as android.view.ViewGroup).childCount).map { button.getChildAt(it) }.filterIsInstance<TextView>().first()

    private fun setPaused(p: Boolean) {
        paused = p
        pauseLabel.text = if (p) "Resume" else "Pause"
        if (!p) { following = true; refreshLog(force = true) }
    }

    private fun atBottom(): Boolean {
        val child = logScroll.getChildAt(0) ?: return true
        return logScroll.scrollY + logScroll.height >= child.height - ui.dp(24)
    }

    private fun scrollToEnd() = logScroll.post {
        logScroll.scrollTo(0, (logText.height - logScroll.height).coerceAtLeast(0))
    }

    override fun onLogChanged() = refreshLog(force = false)

    private fun refreshLog(force: Boolean) {
        if (!::logText.isInitialized) return
        val frozen = paused || logText.hasSelection() || !following
        if (frozen) { newLines.visibility = View.VISIBLE; return }
        val wait = 500 - (System.currentTimeMillis() - lastUpdate)
        if (!force && wait > 0) {
            if (!updatePending) { updatePending = true; logText.postDelayed({ updatePending = false; refreshLog(force = true) }, wait) }
            return
        }
        lastUpdate = System.currentTimeMillis()
        newLines.visibility = View.GONE
        logText.text = Session.logText().ifEmpty { "Adapter messages will appear here once you connect." }
        scrollToEnd()
    }
}

// Units ------------------------------------------------------------------------------------------

/** Metric, US or UK in one tap, or each measurement on its own. Everything on screen follows it. */
class UnitsScreen(a: MainActivity) : Screen(a) {
    override fun build(): View = with(ui) {
        val now = a.ctl.units
        val preset = Units.Preset.of(now)
        vbox(12) {
            add(header("Units", { a.back() }))
            add(page {
                add(listCard(Units.Preset.entries.map { p ->
                    row(shortLabel(p.settings), p.label.substringAfter("(").removeSuffix(")"),
                        leading = check(p == preset), chevron = false) { set(p.settings) }
                }))
                add(text("Or choose each one", 15f, weight = Ui.Weight.MEDIUM).apply { setPadding(dp(4), dp(6), 0, 0) })
                add(listCard(listOf(
                    choice("Temperature", Units.Temperature.entries, now.temperature, { it.unit }) { set(now.copy(temperature = it)) },
                    choice("Speed and distance", Units.Distance.entries, now.distance, { "${it.speedUnit}, ${it.distanceUnit}" }) { set(now.copy(distance = it)) },
                    choice("Pressure", Units.Pressure.entries, now.pressure, { it.unit }) { set(now.copy(pressure = it)) },
                    choice("Fuel economy", Units.Economy.entries, now.economy, ::economyName) { set(now.copy(economy = it)) },
                    choice("Fuel amount", Units.Volume.entries, now.volume, ::volumeName) { set(now.copy(volume = it)) },
                )))
                add(note("Saved checks and drive recordings stay in metric, so a file means the same on any phone.")
                    .apply { setPadding(dp(8), 0, dp(8), 0) })
            })
        }
    }

    private fun Ui.check(on: Boolean): View =
        if (on) iconTile(R.drawable.ic_check, R.color.on_ink, color(R.color.ink), 28, 16, 14f)
        else View(c).apply { background = shape(0, 14f, color(R.color.stroke), 1.5f) }.also { it.layoutParams = android.widget.LinearLayout.LayoutParams(dp(28), dp(28)) }

    private fun <T> Ui.choice(title: String, options: List<T>, current: T, name: (T) -> String, pick: (T) -> Unit): View =
        row(title, trailing = name(current), titleWeight = Ui.Weight.REGULAR) {
            android.app.AlertDialog.Builder(a)
                .setTitle(title)
                .setSingleChoiceItems(options.map(name).toTypedArray(), options.indexOf(current)) { d, i -> d.dismiss(); pick(options[i]) }
                .show()
        }

    private fun set(s: Units.Settings) { a.ctl.units = s; a.rerender() }

    private fun economyName(e: Units.Economy) = when (e) {
        Units.Economy.MPG_US -> "mpg (US gallon)"
        Units.Economy.MPG_UK -> "mpg (UK gallon)"
        else -> e.unit
    }

    private fun volumeName(v: Units.Volume) = when (v) {
        Units.Volume.LITRES -> "Litres"
        Units.Volume.US_GALLONS -> "US gallons"
        Units.Volume.UK_GALLONS -> "UK gallons"
    }

    companion object {
        /** "Metric", "US", "UK", or "Custom" when mixed by hand. */
        fun shortLabel(s: Units.Settings) = when (Units.Preset.of(s)) {
            Units.Preset.METRIC -> "Metric"
            Units.Preset.US -> "US"
            Units.Preset.UK -> "UK"
            null -> "Custom"
        }
    }
}
