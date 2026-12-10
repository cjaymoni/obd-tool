package com.obdreader.app

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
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

/**
 * Pick an adapter: paired Bluetooth ones, a Wi-Fi adapter, a Bluetooth LE scan, or the demo car.
 * [onboarding] shows the setup step dots (after connecting, onboarding goes on to the first check).
 */
class ConnectScreen(a: MainActivity, private val onboarding: Boolean = false) : Screen(a) {
    // Bluetooth LE scan: these adapters don't pair in the phone's settings, so we look for them
    private var found: List<ObdController.BleFound> = emptyList()
    private var bleScanning = false
    private var bleScanned = false
    private var bleProblem: ObdController.BleScanProblem? = null

    /** Why the last attempt failed (set by the host, shown in place); cleared by the next attempt. */
    var failed: String? = null
    /** The adapter tapped last, and how to try it again. */
    private var pickedName: String? = null
    private var retry: (() -> Unit)? = null

    override fun refreshesOn(e: Ev) = e == Ev.STATE

    private fun attempt(name: String, go: () -> Unit) {
        pickedName = name; failed = null; retry = go
        go()
    }

    /** After an automatic connect failed, the user chose to pick an adapter instead of trying again. */
    private var picking = false

    override fun build(): View = with(ui) {
        val state = a.ctl.state
        val connecting = state == State.CONNECTING
        val paired = if (a.ctl.hasBluetoothPermissions(a)) a.ctl.pairedAdapters(a) else null
        val devices = (paired as? ObdController.Paired.Devices)?.list.orEmpty()
        val best = devices.firstOrNull { looksLikeAdapter(a.ctl.deviceName(it)) }
        val again = retry
        val autoFailed = a.autoConnectFailed && state == State.OFFLINE && pickedName == null && !picking
        // a message about the last attempt takes the place of the list until the user picks again (as on the board)
        val showList = failed == null && !autoFailed

        setupPage(setupHeader(a::back, if (onboarding) stepDots(3) else null), content = {
            add(intro("Connect your adapter", null).apply { setPadding(dp(8), 0, dp(8), 0) })
            when {
                failed != null -> add(message(R.drawable.ic_warning, R.color.red_text, R.color.red_bg, "Couldn't reach ${pickedName ?: "the adapter"}",
                    "Check it's plugged in and the key is at ON, then try again.", failed,
                    primary = again?.let { retryIt -> "Try again" to { failed = null; retryIt() } },
                    secondary = "Pick another adapter" to { failed = null; pickedName = null; a.rerender() }))
                autoFailed -> add(message(R.drawable.ic_info, R.color.blue_text, R.color.blue_bg, "Couldn't connect by itself",
                    "We tried ${a.ctl.lastAdapterName() ?: "your adapter"}. Is the adapter plugged in and the key at ON?", null,
                    primary = best?.let { dev -> "Try again" to { attempt(a.ctl.deviceName(dev)) { a.connectDevice(dev) } } },
                    secondary = "Pick an adapter" to { picking = true; a.rerender() }))
                paired == null -> add(message(R.drawable.ic_bluetooth, R.color.text, R.color.surface, "Let us find your adapter",
                    "Your phone will ask for \"Nearby devices\". We only use it to reach the adapter.", null,
                    primary = "Continue" to { a.requestBluetoothPermission() }))
                paired is ObdController.Paired.BluetoothOff -> add(message(R.drawable.ic_bluetooth, R.color.text, R.color.surface, "Bluetooth is off",
                    "Turn it on to see your adapters.", null, primary = "Turn on Bluetooth" to { a.openBluetoothSettings() }))
                paired is ObdController.Paired.NoBluetooth -> add(notice("This phone has no Bluetooth. Use a Wi-Fi or USB adapter.", R.color.amber_text, R.color.amber_bg, R.drawable.ic_warning))
                state == State.CONNECTED -> add(notice(
                    "Connected to ${if (Session.isDemo) "the demo car" else a.ctl.lastAdapterName() ?: "your adapter"}. Pick another one to switch.",
                    R.color.green_text, R.color.green_bg, R.drawable.ic_check))
            }
            add(listCard(CONNECT_STEPS.mapIndexed { i, s -> step(i + 1, s) }))
            if (!showList) return@setupPage

            add(text("Your adapters", 15f, weight = Ui.Weight.MEDIUM).apply { setPadding(dp(8), dp(12), 0, 0) })
            add(listCard(adapterRows(paired, devices, connecting)))
            add(note("Works with most cars from 2001 (diesel: 2004, US cars: 1996).").apply { setPadding(dp(8), 0, dp(8), 0) })
        }, actions = {
            if (best != null && state == State.OFFLINE && showList) a.ctl.deviceName(best).let { name ->
                add(button("Connect to $name") { attempt(name) { a.connectDevice(best) } })
            }
            // the demo car lives here only (not in first-time setup or Profile); while it runs, a way out
            if (Session.isDemo && state != State.OFFLINE) add(textButton("Stop the demo car") { a.ctl.disconnect() })
            else if (!onboarding) { if (showList) add(textButton("No adapter yet? Try the demo car") { attempt("the demo car") { a.connectDemo() } }) }
            // no adapter at hand during setup: go on without one rather than be stuck here
            else if (!connecting) add(textButton("Skip for now") { a.finishOnboarding() })
        })
    }

    /** Every way to reach an adapter, in one list: paired Bluetooth, Wi-Fi, a nearby search (Bluetooth on only) and USB. */
    private fun Ui.adapterRows(paired: ObdController.Paired?, devices: List<android.bluetooth.BluetoothDevice>, connecting: Boolean): List<View> {
        val rows = mutableListOf<View>()
        devices.forEach { dev ->
            val name = a.ctl.deviceName(dev)
            val likely = looksLikeAdapter(name)
            rows += adapterRow(name, if (likely) "Paired · looks like a car adapter" else "Paired · probably not an adapter",
                if (likely) R.color.green_text else R.color.muted, R.drawable.ic_bluetooth) { attempt(name) { a.connectDevice(dev) } }
        }
        if (paired is ObdController.Paired.Devices && devices.isEmpty()) rows += adapterRow("No adapter paired yet",
            "Pair it in Bluetooth settings (code 1234 or 0000)", R.color.muted, R.drawable.ic_bluetooth) { a.openBluetoothSettings() }
        rows += adapterRow(WIFI, "Join its Wi-Fi first", R.color.muted, R.drawable.ic_wifi) { wifiSheet() }
        if (paired is ObdController.Paired.Devices) {
            rows += adapterRow(if (bleScanned) "Search again" else "Search for nearby adapters", scanStatus(),
                if (bleProblem != null) R.color.amber_text else R.color.muted, R.drawable.ic_search,
                busyOverride = bleScanning, onClick = if (bleScanning) null else ({ startScan() }))
            found.forEach { f ->
                rows += adapterRow(f.name, if (f.likelyAdapter) "Nearby · looks like a car adapter" else "Nearby · probably not an adapter",
                    if (f.likelyAdapter) R.color.green_text else R.color.muted, R.drawable.ic_bluetooth) {
                    a.ctl.stopBleScan(); bleScanning = false
                    attempt(f.name) { a.connectBle(f) }
                }
            }
        }
        val cables = a.ctl.usbAdapters(a)
        cables.forEach { cable ->
            rows += adapterRow(cable.name, "USB cable · plugged in", R.color.green_text, R.drawable.ic_usb) { attempt(cable.name) { a.connectUsb(cable) } }
        }
        if (cables.isEmpty()) rows += adapterRow(USB, "Plug it in with a USB-OTG adapter", R.color.muted, R.drawable.ic_usb) {
            // plugged in since this list was drawn: show it; otherwise say what's missing
            if (a.ctl.usbAdapters(a).isEmpty()) a.toast("No USB adapter found. Plug it in, then tap here again.") else redraw()
        }
        // an automatic connect, or the demo car, has no row of its own: it goes first, with its Cancel
        if (connecting && rows.none { it.tag == BUSY }) rows.add(0, busyRow(pickedName ?: a.ctl.lastAdapterName() ?: "your adapter"))
        return rows
    }

    /** A message about the last attempt or what's needed first: icon, title, text, then its buttons. */
    private fun Ui.message(iconRes: Int, fgRes: Int, bgRes: Int, title: String, text: String, detail: String?,
                           primary: Pair<String, () -> Unit>?, secondary: Pair<String, () -> Unit>? = null): View = vbox(16) {
        background = shape(color(bgRes), Ui.CARD_RADIUS)
        setPadding(dp(20), dp(20), dp(20), dp(20))
        add(hbox(12, center = false) {
            add(iconTile(iconRes, fgRes, color(if (bgRes == R.color.surface) R.color.surface2 else R.color.surface), 40, 18, 14f))
            add(vbox(4) {
                add(text(title, 15f, weight = Ui.Weight.MEDIUM))
                add(text(text, 15f, R.color.text_secondary, spacing = Ui.PARAGRAPH))
                // the phone's own reason, when there is one: quieter, for whoever helps them
                if (detail != null) add(text(detail, 12f, R.color.muted, spacing = 1.2f))
            }, weight = 1f)
        })
        if (primary != null || secondary != null) add(vbox(8) {
            primary?.let { (label, go) -> add(button(label, height = 48) { go() }) }
            secondary?.let { (label, go) -> add(button(label, Ui.Btn.QUIET, height = 48) { go() }) }
        })
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun looksLikeAdapter(name: String) = name.uppercase().let { "OBD" in it || "ELM" in it || "LINK" in it || "SCAN" in it }

    /** One adapter: icon, name and a hint; the one being connected to shows [busyRow] instead. */
    private fun Ui.adapterRow(name: String, hint: String, hintColor: Int, iconRes: Int, busyOverride: Boolean = false, onClick: (() -> Unit)?): View {
        if (pickedName == name && a.ctl.state == State.CONNECTING) return busyRow(name)
        return hbox(12) {
            minimumHeight = dp(64)
            setPadding(0, dp(12), 0, dp(12))
            add(iconTile(iconRes, R.color.text, color(R.color.surface2), 40, 18, 14f))
            add(vbox(2) {
                add(text(name, 15f, weight = Ui.Weight.MEDIUM, maxLines = 2))
                add(text(hint, 12f, hintColor, spacing = 1.2f))
            }, weight = 1f)
            add(if (busyOverride) spinner() else icon(R.drawable.ic_chevron, R.color.muted, 14))
            contentDescription = "$name. $hint"
            if (onClick != null && !busyOverride) {
                background = pressable(shape(Color.TRANSPARENT, 12f))
                isClickable = true; setOnClickListener { onClick() }
            }
        }
    }

    /** The adapter being connected to: a spinner, how long it can take, and Cancel. */
    private fun Ui.busyRow(name: String): View = hbox(12) {
        tag = BUSY
        minimumHeight = dp(64)
        setPadding(0, dp(8), 0, dp(8))
        add(FrameLayout(c).apply {
            background = shape(color(R.color.surface2), 14f)
            addView(spinner(), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }, width = 40, height = 40)
        add(vbox(2) {
            add(text("Connecting to $name…", 15f, weight = Ui.Weight.MEDIUM, maxLines = 2))
            add(text("This can take up to 30 seconds.", 12f, R.color.muted, spacing = 1.2f))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, weight = 1f)
        add(button("Cancel", Ui.Btn.SECONDARY, height = 48) { a.ctl.disconnect() })
    }

    private fun scanStatus() = when {
        bleScanning -> "Looking for adapters nearby…"
        bleProblem != null -> problemText(bleProblem!!)
        bleScanned && found.isEmpty() -> "Nothing found. Is the adapter plugged in, with the key ON?"
        else -> "For adapters that don't pair"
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
            setSingleLine(); textSize = 15f
            typeface = regular
            setTextColor(color(R.color.text))
            background = shape(color(R.color.surface2), 16f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            contentDescription = "Adapter address"
        }
        val error = note("", R.color.red_text).apply { visibility = View.GONE }
        vbox(16) {
            add(iconTile(R.drawable.ic_wifi, R.color.text, color(R.color.surface2), 48, 22, 24f))
            add(title("Connect over Wi-Fi", 20f))
            add(body("First join the adapter's Wi-Fi in your phone's settings (often \"WiFi_OBDII\"). It has no internet: stay connected anyway.", R.color.text_secondary))
            add(button("Open Wi-Fi settings", Ui.Btn.QUIET, R.drawable.ic_wifi) { a.openWifiSettings() })
            add(vbox(6) {
                add(label("Adapter address"))
                add(input)
                add(error)
                add(note("Most adapters use ${WifiAddress.DEFAULT}. Only change it if your manual says so."))
            })
            add(button("Connect") {
                val address = WifiAddress.parse(input.text.toString())
                if (address == null) {
                    error.text = "That isn't an address. Try one like ${WifiAddress.DEFAULT}."
                    error.visibility = View.VISIBLE
                } else { dismiss(); attempt(WIFI) { a.connectWifi(address) } }
            })
        }
    }

    private fun Ui.step(n: Int, s: String): View = hbox(12) {
        minimumHeight = dp(56)
        add(text(n.toString(), 12f, weight = Ui.Weight.MEDIUM, center = true).apply { background = shape(color(R.color.surface2), 14f) }, width = 28, height = 28)
        add(text(s, 15f, spacing = Ui.PARAGRAPH), weight = 1f)
    }

    private companion object { const val WIFI = "Wi-Fi adapter"; const val USB = "USB cable"; const val BUSY = "busy" }
}

// Profile ----------------------------------------------------------------------------------------

class ProfileScreen(a: MainActivity) : Screen(a) {
    override val navTab = MainActivity.TAB_PROFILE

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.VEHICLE, Ev.CARS, Ev.HISTORY)

    override fun build(): View = with(ui) {
        page {
            add(title("Profile", 20f).apply {
                letterSpacing = -0.01f
                setPadding(dp(8), dp(12), 0, dp(12))
                setOnLongClickListener { a.openDevMenu(); true }
            })
            add(carCard())
            add(adapterCard())
            add(listCard(listOf(
                notificationsRow(),
                settingRow("Units", "${a.ctl.units.distance.distanceUnit} · ${a.ctl.units.temperature.unit}") { a.push(UnitsScreen(a)) },
                settingRow("Appearance", a.themeLabel()) { a.chooseTheme() },
                settingRow("Help", null) { showHelp() },
            )))
            // one place for the in-depth stuff (codes, self-tests, logs, developer tools), like "stats for nerds"
            add(listCard(listOf(row("For mechanics and enthusiasts", "Issues by computer, self-test results, trips, laptop link, developer tools") { a.push(AdvancedScreen(a)) })))
            add(listCard(listOf(
                row("About", trailing = "Version " + versionName(), titleWeight = Ui.Weight.REGULAR, chevron = false),
                settingRow("Privacy policy", null) { a.openLink(a.getString(R.string.privacy_url)) },
                settingRow("Terms of use", null) { a.openLink(a.getString(R.string.terms_url)) },
            )))
        }
    }

    /** The car the app shows: its picture, name and details, Edit, and the way to the other saved cars. */
    private fun Ui.carCard(): View {
        val state = a.ctl.state
        val car = a.ctl.currentCar
        val cars = a.ctl.cars()
        val demo = Session.isDemo && state != State.OFFLINE
        val unsaved = a.ctl.unsavedCarConnected
        val (name, detail) = when {
            car != null -> car.name to (carDetail(car) ?: "Tap Edit to add make and model".takeIf { car.make.isNullOrBlank() && car.model.isNullOrBlank() })
            demo -> "Demo car" to "A pretend car for trying the app"
            unsaved -> "This car" to "Not saved yet"
            else -> "Add your car" to "Save it to keep its checks together"
        }
        return card(pad = 24, gap = 16) {
            add(vehicleImage(Vehicles.current(a), 244, 163, Vehicles.currentColour(a))).also { (it.layoutParams as android.widget.LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL }
            add(hbox(12) {
                add(vbox(4) {
                    add(hbox(8) {
                        gravity = Gravity.CENTER_VERTICAL
                        makerLogo(car?.make, 22)?.let { add(it) }
                        add(text(name, 20f, weight = Ui.Weight.MEDIUM, maxLines = 2), weight = 1f)
                    })
                    if (detail != null) add(text(detail, 12f, R.color.muted))
                }, weight = 1f)
                when {
                    car != null -> add(smallPill("Edit") { a.push(AddCarScreen(a, AddCarScreen.Mode.EDIT, Vehicles.of(a, car.id), Vehicles.colour(a, car.id), carId = car.id)) })
                    unsaved -> add(smallPill("Save") { showUnsavedCarPrompt(a) })
                    !demo -> add(smallPill("Add") { startAddCar(a, this@ProfileScreen) })
                }
            })
            if (cars.isNotEmpty()) {
                add(divider())
                add(hbox(12) {
                    minimumHeight = dp(56)
                    add(hbox {
                        cars.take(3).forEachIndexed { i, c ->
                            add(FrameLayout(this@carCard.c).apply {
                                background = shape(color(R.color.surface2), 20f, color(R.color.surface), 2f)
                                clipToOutline = true
                                addView(vehicleImage(Vehicles.of(a, c.id), 42, 28, Vehicles.colour(a, c.id)), FrameLayout.LayoutParams(dp(42), dp(28), Gravity.CENTER))
                            }, width = 40, height = 40).also { if (i > 0) (it.layoutParams as android.widget.LinearLayout.LayoutParams).leftMargin = -dp(12) }
                        }
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    })
                    add(vbox(2) {
                        add(text("My cars", 15f, weight = Ui.Weight.MEDIUM))
                        add(text(CarStatus.plural(cars.size, "car"), 12f, R.color.muted))
                    }, weight = 1f)
                    add(icon(R.drawable.ic_chevron, R.color.muted, 14))
                    contentDescription = "My cars. ${CarStatus.plural(cars.size, "car")}"
                    background = pressable(shape(Color.TRANSPARENT, 12f))
                    isClickable = true; setOnClickListener { a.push(MyCarsScreen(a)) }
                })
            }
        }
    }

    private fun openText(cars: List<Car>): String = when (val choice = a.openCarChoice) {
        null -> "opens the last one used"
        MainActivity.OPEN_ASK -> "asks which one on open"
        else -> cars.firstOrNull { it.id == choice }?.let { "always opens ${it.name}" } ?: "opens the last one used"
    }

    /** The adapter, its connection, auto-connect and forgetting it. */
    private fun Ui.adapterCard(): View {
        val state = a.ctl.state
        val saved = a.ctl.lastAdapterName()
        val demo = Session.isDemo && state != State.OFFLINE
        val (status, level) = when {
            state == State.CONNECTED -> "Connected" to CarStatus.Level.GOOD
            state == State.CONNECTING -> "Connecting…" to CarStatus.Level.UNKNOWN
            a.autoConnectFailed -> "Couldn't connect by itself" to CarStatus.Level.ATTENTION
            else -> "Not connected" to CarStatus.Level.UNKNOWN
        }
        return vbox {
            background = shape(color(R.color.surface), Ui.CARD_RADIUS)
            setPadding(dp(20), dp(8), dp(20), dp(8))
            add(hbox(12) {
                minimumHeight = dp(64)
                add(iconTile(if (saved?.startsWith("Wi-Fi") == true && !demo) R.drawable.ic_wifi else R.drawable.ic_bluetooth,
                    R.color.text, color(R.color.surface2), 40, 18, 14f))
                add(vbox(2) {
                    add(text(if (demo) "Demo car" else saved ?: "Car adapter", 15f, weight = Ui.Weight.MEDIUM, maxLines = 1))
                    add(statusLine(status, level))
                }, weight = 1f)
                if (state != State.OFFLINE) add(smallPill(if (state == State.CONNECTING) "Cancel" else "Disconnect") { a.ctl.disconnect() })
                else add(icon(R.drawable.ic_chevron, R.color.muted, 14))
                contentDescription = "${if (demo) "Demo car" else saved ?: "Car adapter"}. $status. Opens the adapter list"
                background = pressable(shape(Color.TRANSPARENT, 12f))
                isClickable = true; setOnClickListener { a.push(ConnectScreen(a)) }
            })
            add(divider())
            var toggle: View? = null
            add(hbox(16) {
                minimumHeight = dp(64)
                add(vbox(2) {
                    add(text("Connect when I open the app", 15f))
                    add(text(saved?.let { "To $it" } ?: "To your adapter, after the first time", 12f, R.color.muted))
                }, weight = 1f)
                add(setupToggle(a.ctl.autoConnect, "Connect when I open the app") { a.ctl.autoConnect = it }.also { toggle = it })
                isClickable = true; setOnClickListener { toggle?.performClick() }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            if (saved != null) {
                add(divider())
                add(row("Forget this adapter", "Stops connecting to it by itself", titleWeight = Ui.Weight.REGULAR, chevron = false) {
                    a.ctl.forgetAdapter(); a.toast("Forgot $saved"); a.rerender()
                })
            }
        }
    }

    /** A plain settings row: its name, the current value and a chevron (no icon, as on the board). */
    private fun Ui.settingRow(title: String, value: String?, onClick: () -> Unit): View =
        row(title, trailing = value, titleWeight = Ui.Weight.REGULAR, onClick = onClick)

    private fun Ui.smallPill(s: String, onClick: () -> Unit): View = text(s, 12f, weight = Ui.Weight.MEDIUM, center = true).apply {
        background = pressable(shape(color(R.color.fill), 24f))
        minHeight = dp(48); setPadding(dp(16), 0, dp(16), 0)
        isClickable = true; setOnClickListener { onClick() }
        Motion.pressable(this)
    }

    /** Whether driving alerts can show as phone notifications; tapping turns them on (or opens their settings). */
    private fun Ui.notificationsRow(): View {
        val on = a.ctl.alertNotificationsOn()
        return row("Notifications",
            sub = if (on) null else "Driving alerts won't show as phone notifications",
            trailing = if (on) "On" else "Off", trailingColorRes = if (on) R.color.green_text else R.color.amber_text,
            titleWeight = Ui.Weight.REGULAR) { a.turnOnNotifications() }
            .apply { contentDescription = if (on) "Notifications, on. Opens notification settings" else "Notifications, off. Turn them on" }
    }

    private fun versionName(): String = try {
        a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "—"
    } catch (e: Exception) { "—" }

    private fun showHelp() = a.sheet { dismiss ->
        vbox(12) {
            add(title("Help", 20f))
            add(body("Plug in the adapter, turn the key to ON and tap Run diagnostics. Won't connect? Unplug it for 10 seconds and try again.", R.color.text_secondary))
            add(note("This app can't confirm a diagnosis. Ask a mechanic before replacing parts."))
            add(button("OK") { dismiss() })
        }
    }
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
                    add(title("For mechanics and enthusiasts", 32f))
                    add(text("Extra detail. Not needed for everyday checks.", 15f, R.color.muted, spacing = Ui.PARAGRAPH))
                })
                add(listCard(listOf(
                    row("All warning codes", "Every code, including permanent ones, by computer") { a.push(AllCodesScreen(a)) },
                    row("Self-test results", "Misfire counts and detailed part tests") { a.push(TestsScreen(a)) },
                    row("Trip and recordings", "Fuel use, distance, and drive recordings") { a.push(TripScreen(a)) },
                    row("Share with a laptop", "Use your adapter from laptop software") { a.push(BridgeScreen(a)) },
                    row("Live view", "Every reading your car reports, live") { a.push(LiveScreen(a)) },
                    row("Adapter log", "Raw messages, for troubleshooting") { a.push(LogScreen(a)) },
                    row("Developer tools", "Testing tools. Some pause live readings and warnings.") { a.openDevMenu() },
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
                add(text("Checks your car runs on itself, with its limits. Cars from about 2008 on.", 15f, R.color.muted, spacing = Ui.PARAGRAPH).apply { setPadding(dp(4), 0, dp(4), 0) })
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
                add(text("Counted ${m.source}", 12f, R.color.hero_muted))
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
                    add(text(count.toString(), 12f, if (stands) tone else R.color.hero_text, Ui.Weight.MEDIUM, center = true))
                    add(View(c).apply { background = shape(color(if (stands) tone else R.color.hero_text), 8f) },
                        height = (count * 100 / top).coerceAtLeast(6))
                    add(text("Cyl $cyl", 12f, R.color.hero_muted, center = true))
                    contentDescription = "Cylinder $cyl: $count misfires"
                }, weight = 1f)
            }
        })
        add(text(m.reason, 15f, R.color.hero_text, spacing = Ui.PARAGRAPH))
        add(text("A rough guide. A few misfires are normal, especially on a cold engine.", 12f, R.color.hero_muted, spacing = Ui.PARAGRAPH))
    }

    private fun Ui.testRow(t: TestResult): View = vbox(8) {
        setPadding(0, dp(12), 0, dp(12))
        add(hbox(12) {
            add(vbox(1) {
                add(text(t.monitor, 15f, weight = Ui.Weight.MEDIUM))
                add(text(t.test, 12f, R.color.muted, maxLines = 2))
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
                            add(text("Distance", 12f, R.color.hero_muted))
                            val distance = Units.distance(t.distanceKm)
                            add(bigValue(distance.number, distance.unit, 56f, R.color.hero_text, R.color.hero_muted))
                        }, weight = 1f)
                        add(vbox(2) {
                            gravity = Gravity.END
                            add(text("Time", 12f, R.color.hero_muted))
                            add(text(duration(t.durationS), 20f, R.color.hero_text, Ui.Weight.MEDIUM))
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
                        add(note("Saves every reading as a spreadsheet you can send to a mechanic."))
                    })
                    if (a.ctl.isRecording) add(hbox(12) {
                        background = shape(color(R.color.red_bg), 16f)
                        setPadding(dp(14), dp(10), dp(10), dp(10))
                        add(dot(color(R.color.red), 10))
                        add(text("Recording " + (a.ctl.currentRecording?.name ?: ""), 15f, R.color.red_text, Ui.Weight.MEDIUM, maxLines = 1), weight = 1f)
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
        add(text(label, 12f, R.color.hero_muted))
        add(text(value, 20f, R.color.hero_text, Ui.Weight.MEDIUM, maxLines = 1))
    }

    private fun Ui.stat(label: String, value: String, unit: String): View = card(pad = 14, gap = 4) {
        add(text(label, 12f, R.color.muted))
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
        add(text(SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(f.lastModified())), 15f, weight = Ui.Weight.MEDIUM))
        add(text(fileSize(f.length()), 12f, R.color.muted))
    }, weight = 1f)
    add(roundButton(R.drawable.ic_share, "Share recording") { a.shareIntent(a.ctl.shareIntent(f), "Share recording") })
    add(roundButton(R.drawable.ic_trash, "Delete recording") {
        a.sheet { dismiss ->
            vbox(14) {
                add(title("Delete this recording?", 20f))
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
                    15f, R.color.muted).apply { setPadding(dp(4), 0, dp(4), 0) })
                add(card(gap = 0) { files.forEachIndexed { i, f -> if (i > 0) add(divider(R.color.bg)); add(recordingRow(a, f)) } })
                add(button("Delete all recordings", Ui.Btn.DANGER_TEXT, R.drawable.ic_trash) { confirmDeleteAll(files) })
            })
        }
    }

    private fun confirmDeleteAll(files: List<File>) = a.sheet { dismiss ->
        vbox(14) {
            add(title("Delete all ${files.size} recordings?", 20f))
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
                add(text("Let car software on a laptop use your adapter through this phone.", 15f, R.color.muted, spacing = Ui.PARAGRAPH).apply { setPadding(dp(4), 0, dp(4), 0) })
                if (running) {
                    add(card(dark = true, gap = 14) {
                        add(hbox(8) { add(dot(color(R.color.hero_green))); add(text("Sharing is on", 12f, R.color.hero_green, Ui.Weight.MEDIUM)) })
                        if (addrs.isEmpty()) add(text("This phone isn't on a network. Join Wi-Fi, or turn on the phone's hotspot and connect the laptop to it.", 12f, R.color.hero_amber, spacing = Ui.PARAGRAPH))
                        addrs.forEach { (label, ip) ->
                            add(vbox(4) {
                                add(text("Type this into the laptop software · $label", 12f, R.color.hero_muted))
                                add(text("$ip : $port", 20f, R.color.hero_text, Ui.Weight.MEDIUM).apply { setTextIsSelectable(true) })
                            })
                        }
                        val client = b?.clientAddress
                        add(hbox(12) {
                            background = shape(color(R.color.hero_soft), 16f)
                            setPadding(dp(14), dp(12), dp(14), dp(12))
                            add(icon(R.drawable.ic_laptop, R.color.hero_text, 20))
                            add(vbox(1) {
                                add(text(if (client != null) "Laptop connected" else "Waiting for a laptop…", 15f, R.color.hero_text, Ui.Weight.MEDIUM))
                                add(text(if (client != null) "$client · ${b?.commandCount ?: 0} messages so far" else "Nothing connected yet", 12f, R.color.hero_muted))
                            }, weight = 1f)
                        })
                        b?.error?.let { add(text(it, 12f, R.color.hero_red)) }
                    })
                    add(notice("Live readings on this phone pause while the laptop is using the adapter.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
                } else add(card(gap = 8) {
                    add(hbox(10) { add(dot(color(R.color.muted), 10)); add(text("Sharing is off", 15f, weight = Ui.Weight.MEDIUM)) })
                    b?.error?.let { add(text(it, 12f, R.color.red_text)) }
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
        add(text(n.toString(), 12f, R.color.on_ink, Ui.Weight.MEDIUM, center = true).apply { background = shape(color(R.color.ink), 13f) }, width = 26, height = 26)
        add(text(s, 15f, spacing = Ui.PARAGRAPH), weight = 1f)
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
                add(text("What the phone and adapter said. Share it with support if something's wrong.", 15f, R.color.muted, spacing = Ui.PARAGRAPH).apply { setPadding(dp(4), 0, dp(4), 0) })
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
                    newLines = text("New lines ↓", 12f, R.color.hero_bg, Ui.Weight.MEDIUM).apply {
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
