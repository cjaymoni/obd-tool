package com.obdreader.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.obdreader.app.ObdController.State

/** What changed, so a screen can decide whether to redraw. */
enum class Ev { STATE, LIVE_PIDS, LIVE_RUNNING, MIL, CODES, SCAN, CLEARED, FREEZE, VEHICLE, ECU, BRIDGE, LOG, MODULES, TESTS, TRIP, RECORDING, HISTORY, ALERTS, CARS }

/** One screen. [build] draws it from current state; it is rebuilt when a relevant [Ev] arrives. */
abstract class Screen(protected val a: MainActivity) {
    protected val ui: Ui get() = a.ui
    /** Which bottom-nav tab is highlighted; -1 hides the nav bar (detail screens). */
    open val navTab: Int = -1
    abstract fun build(): View
    open fun refreshesOn(e: Ev): Boolean = e != Ev.LOG && e != Ev.TRIP
    open fun onLiveValue(pid: Pid, value: Double?, extra: String?) {}
    /** New adapter log lines (arrives several times a second while live data runs). */
    open fun onLogChanged() {}
    /** False = the screen fills the window and handles its own scrolling (e.g. the log). */
    open val scrolls: Boolean = true
    /** Called when the screen stops being the one on top (another opened over it, or it was closed). */
    open fun onLeave() {}
    /** How this build arrives on screen; NONE on data refreshes (set by the host before [build]). */
    var entering: Motion.Enter = Motion.Enter.NONE
    /** True only when the screen is being opened, so intro animations never replay on a refresh. */
    protected val intro: Boolean get() = entering != Motion.Enter.NONE && Motion.enabled
    /** When this screen was last built, or last found unchanged by [redrawNowAndThen] (set by the host). */
    var checkedAt = 0L
    /**
     * A value that changes whenever what the screen draws changes: the data it shows, in the form it
     * shows it. When it equals the last build's, a data refresh is skipped, since a rebuild would draw
     * the same page (and restart its looping animations). Null = no key: every refresh rebuilds.
     * Leave out what the screen updates in place (e.g. Home's live tiles). Changes the screen makes
     * itself (a chip, a filter) go through [MainActivity.rerender], which always rebuilds.
     */
    open fun shownKey(): Any? = null
    /**
     * For screens drawn from live readings (battery, temperature): redraw at most every [everyMs]
     * as new values arrive, so they never freeze on what they showed when opened. True = it redrew.
     */
    protected fun redrawNowAndThen(everyMs: Long = 5_000): Boolean {
        if (android.os.SystemClock.uptimeMillis() - checkedAt <= everyMs) return false
        return a.redrawIfChanged(this)
    }
}

/**
 * The screen host. UI-owned: navigation, dialogs and theme.
 *
 * It never talks to the adapter. User actions call [ObdController]; the controller reports
 * back through the [ObdView] callbacks below, and the data itself is read from [Session].
 * See CLAUDE.md for what each side owns.
 */
class MainActivity : Activity(), ObdView {

    val ctl = ObdController
    lateinit var ui: Ui
        private set

    private val stack = ArrayDeque<Screen>()
    private lateinit var host: FrameLayout
    private lateinit var navHost: FrameLayout
    private var scroll: ScrollView? = null
    private var contentHost: ViewGroup? = null
    /** Solid band behind the status bar, so scrolled content never draws over the clock (edge-to-edge). */
    private lateinit var statusScrim: View
    /** Soft fade above the floating nav: content slides under it, which also shows there's more below. */
    private lateinit var navFade: View

    private fun addScrims() {
        val root = findViewById<FrameLayout>(R.id.root)
        val bg = ui.color(R.color.bg)
        navFade = View(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(ui.alpha(bg, 0f), ui.alpha(bg, 0.85f), bg))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        statusScrim = View(this).apply {
            setBackgroundColor(bg)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        // order: screens, fade, status band, nav bar on top
        root.addView(navFade, 1, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(112), Gravity.BOTTOM))
        root.addView(statusScrim, 2, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.TOP))
    }
    private var insetTop = 0
    private var insetBottom = 0
    /** The on-screen keyboard's height over the bottom of the window (0 = hidden). */
    private var insetIme = 0

    // progress flags reported by the controller (the screens read these)
    var scanning = false; private set
    var ecuReading = false; private set
    var testsReading = false; private set
    /** True between tapping a device / demo and the result, so we can go Home once connected. */
    private var awaitingConnect = false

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

    private val prefs get() = getSharedPreferences(PREFS, MODE_PRIVATE)
    fun themeMode() = prefs.getInt(KEY_THEME, THEME_SYSTEM)
    fun themeLabel() = arrayOf("Match phone", "Light", "Dark")[themeMode()]

    fun chooseTheme() {
        val current = themeMode()
        AlertDialog.Builder(this)
            .setTitle("Appearance")
            .setSingleChoiceItems(arrayOf("Match phone", "Light", "Dark"), current) { d, which ->
                d.dismiss()
                if (which != current) {
                    prefs.edit().putInt(KEY_THEME, which).apply()
                    recreate() // the adapter connection lives in Session, so it survives this
                }
            }
            .show()
    }

    /**
     * The name to show for the car: the saved car's (see [ObdController.currentCar]), "Demo car" while the
     * demo runs, else the free-text name from before cars could be saved (empty = none).
     */
    var carName: String
        get() = ctl.currentCar?.name
            ?: (if (Session.isDemo && ctl.state != State.OFFLINE) "Demo car" else null)
            ?: prefs.getString(KEY_CAR, null).orEmpty()
        set(v) { prefs.edit().putString(KEY_CAR, v.trim()).apply() }

    /** Which car the app opens with: null = the last one used, [OPEN_ASK] = ask, else a saved car's id. */
    var openCarChoice: String?
        get() = prefs.getString(KEY_OPEN_CAR, null)
        set(v) { prefs.edit().putString(KEY_OPEN_CAR, v).apply() }

    // ================================================================ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ui = Ui(this)
        host = findViewById(R.id.screenHost)
        navHost = findViewById(R.id.navHost)
        // let the nav bar's soft shadow draw past its own box
        navHost.clipChildren = false; navHost.clipToPadding = false
        findViewById<ViewGroup>(R.id.root).clipChildren = false
        navHost.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16))
        addScrims()
        handleEdgeToEdge()
        // Android 16+ (target 36) no longer calls onBackPressed(); 13–15 keep calling it instead
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        ctl.attach(this)
        // the car pictures aren't in the app: fetch the ones not on the phone yet, this car's first
        CarPictureDownloads.fetch(this, Vehicles.firstPictures(this))
        // a screen rebuilt mid-session receives no replay of earlier callbacks: draw from current state
        if (needsOnboarding()) startOnboarding()
        else {
            openTab(Session.tab)
            if (savedInstanceState == null) applyOpenCarChoice()
        }
        // after an app update the widget still shows the old version's words until something redraws it
        if (savedInstanceState == null) CarWidget.update(this)
        keepScreenOn(ctl.state == State.CONNECTED)
    }

    // ================================================================ onboarding

    /** True while Welcome → … → First check is on screen (the first launch only). */
    var onboarding = false
        private set
    /** The car saved during onboarding: once its adapter connects, it's told that this is that car. */
    var onboardingCarId: String? = null

    /** First launch only: nothing saved yet (an update from an older version has history or an adapter). */
    private fun needsOnboarding(): Boolean {
        if (prefs.getBoolean(KEY_ONBOARDED, false)) return false
        val fresh = ctl.cars().isEmpty() && ctl.lastAdapterName() == null && ctl.checkHistory().isEmpty()
        if (!fresh) prefs.edit().putBoolean(KEY_ONBOARDED, true).apply()
        return fresh && ctl.state == State.OFFLINE
    }

    private fun startOnboarding() {
        onboarding = true
        stack.clear()
        stack.addLast(WelcomeScreen(this))
        render(enter = Motion.Enter.TAB)
    }

    /** Leaves onboarding for Home. */
    fun finishOnboarding() {
        onboarding = false
        onboardingCarId = null
        prefs.edit().putBoolean(KEY_ONBOARDED, true).apply()
        openTab(0)
    }

    /** Fresh launch: open the car the user chose in My cars, or ask which one. */
    private fun applyOpenCarChoice() {
        val choice = openCarChoice ?: return
        val cars = ctl.cars()
        if (choice == OPEN_ASK) { if (cars.size >= 2 && Session.tab == 0) push(ChooseCarScreen(this)); return }
        if (cars.any { it.id == choice } && ctl.currentCar?.id != choice && !Session.isDemo) ctl.selectCar(choice)
    }

    override fun onResume() {
        super.onResume()
        render(keepScroll = true) // Bluetooth or network settings may have changed while away
    }

    override fun onDestroy() {
        super.onDestroy()
        shown?.onLeave()
        ctl.detach(this)
        // Only when the user really closes the app (not a theme change, and not Android tidying up
        // a backgrounded screen: the connection keeps running in ObdService then).
        if (isFinishing) ctl.shutdown()
    }

    // ================================================================ navigation

    fun openTab(index: Int) {
        Session.tab = index
        stack.clear()
        stack.addLast(when (index) {
            TAB_HISTORY -> HistoryScreen(this)
            TAB_PROFILE -> ProfileScreen(this)
            else -> HomeScreen(this)
        })
        render(enter = Motion.Enter.TAB)
    }

    fun push(s: Screen) { stack.addLast(s); render(enter = Motion.Enter.PUSH) }

    /** The screen on top. */
    val top: Screen? get() = stack.lastOrNull()

    /** Close every screen above [s] (back to where a flow started); just [back] if [s] isn't open. */
    fun popTo(s: Screen) {
        if (stack.none { it === s }) { back(); return }
        while (stack.last() !== s) stack.removeLast()
        render(enter = Motion.Enter.POP)
    }

    /** Redraw the current screen in place (e.g. after picking a chip). */
    fun rerender() = render(keepScroll = true)

    fun back() {
        when {
            stack.size > 1 -> { stack.removeLast(); render(enter = Motion.Enter.POP) }
            Session.tab != 0 -> openTab(0)
            else -> finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    private var shown: Screen? = null
    /** The screen [contentHost] was made for: only that screen's redraws reuse it. */
    private var containerOwner: Screen? = null
    /** [Screen.shownKey] of the shown screen's last build. */
    private var lastShownKey: Any? = null
    /** The tab the nav bar was last built for (-1 = hidden, MIN_VALUE = not built yet). */
    private var navBuiltFor = Int.MIN_VALUE

    fun isShowing(s: Screen) = stack.lastOrNull() === s

    /**
     * Draws the screen on top. Opening a screen ([enter] set, or [keepScroll] false) makes a new
     * container at the top of the page. Redrawing the same screen ([keepScroll]) swaps only the
     * content inside the existing container: the ScrollView keeps its position through the swap, so
     * no frame is ever drawn scrolled to the top (a posted scrollTo after a new ScrollView drew one).
     * [key] is the screen's [Screen.shownKey] when the caller already has it.
     */
    private fun render(keepScroll: Boolean = false, enter: Motion.Enter = Motion.Enter.NONE, key: Any? = null) {
        val s = stack.lastOrNull() ?: return
        if (s !== shown) { shown?.onLeave(); shown = s }
        s.entering = enter
        s.checkedAt = android.os.SystemClock.uptimeMillis()
        lastShownKey = key ?: s.shownKey()
        val content = s.build()
        s.entering = Motion.Enter.NONE
        if (enter != Motion.Enter.NONE) {
            Motion.screenIn(content, enter)
            // sections of the page settle in one after another
            (content.findViewWithTag<View>(PAGE_TAG) as? ViewGroup)?.let { Motion.stagger(it) }
        }
        val reuse = contentHost?.takeIf { keepScroll && enter == Motion.Enter.NONE && containerOwner === s }
        if (reuse != null) placeContent(reuse, content, s.scrolls)
        else {
            val container: ViewGroup = if (s.scrolls) ScrollView(this).apply {
                isFillViewport = true
                clipToPadding = false
            } else FrameLayout(this)
            placeContent(container, content, s.scrolls)
            host.removeAllViews()
            host.addView(container)
            contentHost = container
            containerOwner = s
            scroll = container as? ScrollView
        }
        applyContentPadding()
        // rebuilt only when the highlighted tab changes, or to play the tab-switch pop
        val animateNav = enter == Motion.Enter.TAB
        if (s.navTab != navBuiltFor || animateNav) buildNav(s.navTab, animate = animateNav)
    }

    /** Puts a screen's [content] in its [container], replacing what was there. */
    private fun placeContent(container: ViewGroup, content: View, scrolls: Boolean) {
        val height = if (scrolls) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        container.removeAllViews()
        container.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height))
    }

    /**
     * Redraws [s] in place if it's on top and what it shows changed since its last build (see
     * [Screen.shownKey]); otherwise only notes that it was checked. True = it redrew.
     */
    fun redrawIfChanged(s: Screen): Boolean {
        if (stack.lastOrNull() !== s) return false
        val key = s.shownKey()
        if (key != null && s === shown && key == lastShownKey) {
            s.checkedAt = android.os.SystemClock.uptimeMillis()
            return false
        }
        render(keepScroll = true, key = key)
        return true
    }

    /** Keeps content clear of the system bars and the floating nav bar. */
    private fun applyContentPadding() {
        val hasNav = (stack.lastOrNull()?.navTab ?: -1) >= 0
        val bottom = if (hasNav) ui.dp(112) else ui.dp(28)
        val full = stack.lastOrNull() is FullBleed  // draws under the system bars itself
        // with the keyboard up, the page ends just above it (the nav bar is behind the keyboard)
        val end = if (insetIme > 0) insetIme + ui.dp(16) else bottom + insetBottom
        contentHost?.setPadding(0, if (full) 0 else insetTop, 0, if (full) 0 else end)
        statusScrim.layoutParams = statusScrim.layoutParams.apply { height = insetTop }
        statusScrim.visibility = if (insetTop > 0 && !full) View.VISIBLE else View.GONE
        navFade.layoutParams = navFade.layoutParams.apply { height = ui.dp(112) + insetBottom }
        navFade.visibility = if (hasNav) View.VISIBLE else View.GONE
    }

    private fun refresh(e: Ev) {
        val s = stack.lastOrNull() ?: return
        if (s.refreshesOn(e)) redrawIfChanged(s)
    }

    private fun buildNav(active: Int, animate: Boolean = false) {
        navBuiltFor = active
        navHost.removeAllViews()
        if (active < 0) { navHost.visibility = View.GONE; return }
        navHost.visibility = View.VISIBLE
        val items = listOf(R.drawable.ic_home to "Home", R.drawable.ic_clock to "History", R.drawable.ic_user to "Profile")
        val bar = with(ui) {
            hbox(4) {
                background = shape(color(R.color.nav_bg), 32f)
                lift(12)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                items.forEachIndexed { i, (iconRes, label) ->
                    val item = if (i == active) hbox(8) {
                        gravity = Gravity.CENTER
                        background = shape(color(R.color.nav_active_bg), 24f)
                        setPadding(dp(18), 0, dp(18), 0)
                        add(icon(iconRes, R.color.nav_active_text, 20))
                        add(text(label, 14f, R.color.nav_active_text, Ui.Weight.MEDIUM).also { if (animate) Motion.fadeIn(it, 60) })
                        // the active pill pops in when you switch tabs
                        if (animate && Motion.enabled) {
                            scaleX = 0.86f; scaleY = 0.86f
                            animate().scaleX(1f).scaleY(1f).setDuration(260)
                                .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
                        }
                    } else FrameLayout(this@MainActivity).apply {
                        background = pressable(shape(Color.TRANSPARENT, 24f), onDark = true)
                        addView(icon(iconRes, R.color.nav_icon, 22), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                    }
                    item.contentDescription = label
                    item.isClickable = true
                    item.setOnClickListener { if (i != active || stack.size > 1) openTab(i) }
                    add(item, width = if (i == active) null else 56, height = 48)
                }
            }
        }
        navHost.addView(bar)
    }

    // ================================================================ actions the screens call

    /**
     * "Run diagnostics": scan codes, refresh vehicle info and read the other computers, then [show] the check screen;
     * or go connect first. While a check runs it only reopens that screen.
     */
    fun checkCar(show: Boolean = true) {
        if (ctl.state != State.CONNECTED) { push(ConnectScreen(this)); return }
        if (!CheckRun.running) {
            if (scanning) return   // a driving alert's own code scan: its result comes in a moment
            if (Session.bridgeBusy) { toast("A laptop is using the adapter right now"); return }
            // the check covers the brakes, airbags and body too, where the car's make lets the app reach them
            val computers = ctl.otherComputersUnavailable == null
            CheckRun.start(computers, Session.isDemo, Session.link?.isCan != false)
            ctl.scanCodes()
            ctl.refreshVehicleInfo()
            if (computers) { quietComputerScan = true; ctl.scanAllComputers() }
        }
        if (show && stack.lastOrNull() !is CheckScreen) push(CheckScreen(this))
    }

    /** A check, or another code read, is under way: buttons that start one say "Checking…". */
    val checking: Boolean get() = scanning || CheckRun.running

    /** True while a check's own read of the other computers runs: its one-line summary isn't shown as a toast. */
    private var quietComputerScan = false

    fun connectDemo() { awaitingConnect = true; ctl.connectDemo() }

    fun connectDevice(device: android.bluetooth.BluetoothDevice) { awaitingConnect = true; ctl.connectBluetooth(device) }

    fun connectWifi(address: WifiAddress) { awaitingConnect = true; ctl.connectWifi(address) }

    fun connectBle(found: ObdController.BleFound) { awaitingConnect = true; ctl.connectBle(found.device, found.name) }

    fun connectUsb(found: ObdController.UsbFound) { awaitingConnect = true; ctl.connectUsb(found.device) }

    private var afterBleScanPermission: (() -> Unit)? = null

    /** Asks for what a Bluetooth LE scan needs, then runs [then] if it was granted. */
    fun requestBleScanPermission(then: () -> Unit) {
        afterBleScanPermission = then
        requestPermissions(ctl.bleScanPermissions(), REQ_BLE)
    }

    fun openWifiSettings() = startActivity(Intent(android.provider.Settings.ACTION_WIFI_SETTINGS))

    fun requestBluetoothPermission() = requestPermissions(ctl.bluetoothPermissions(), REQ_BT)

    fun openBluetoothSettings() = startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))

    fun share(text: String, title: String) {
        val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
        startActivity(Intent.createChooser(send, title))
    }

    fun shareIntent(intent: Intent?, title: String) {
        if (intent == null) { toast("Nothing to share yet"); return }
        startActivity(Intent.createChooser(intent, title))
    }

    fun openDevMenu() = DevActions.show(this)

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    /**
     * Turn notifications on: Android's own question while it can still be asked (Android 13+, never
     * asked, or refused only once), otherwise the app's notification page in Android's settings.
     * Coming back redraws the screen ([onResume]), so whatever shows the state updates by itself.
     */
    fun turnOnNotifications() {
        val missing = missingNotificationPermissions()
        val canAsk = missing.isNotEmpty() &&
            (!prefs.getBoolean(KEY_ASKED_NOTIF, false) || missing.any { shouldShowRequestPermissionRationale(it) })
        if (canAsk) {
            askNotifications(missing)
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        } catch (e: ActivityNotFoundException) {
            toast("Open your phone's Settings, then Apps, ${getString(R.string.app_name)}, Notifications")
        }
    }

    /**
     * First-time setup: ask Android's notification question straight away (Android 13+), so driving alerts are on
     * from the start. Asked once; after that the Notifications row in Profile turns them on.
     */
    fun askNotificationsInSetup() {
        val missing = missingNotificationPermissions()
        if (missing.isNotEmpty() && !prefs.getBoolean(KEY_ASKED_NOTIF, false)) askNotifications(missing)
    }

    private fun missingNotificationPermissions(): List<String> =
        ctl.notificationPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    private fun askNotifications(perms: List<String>) {
        prefs.edit().putBoolean(KEY_ASKED_NOTIF, true).apply()
        requestPermissions(perms.toTypedArray(), REQ_NOTIF)
    }

    /** Back up the check history: a .json to import on another phone plus a .csv to read. */
    fun exportHistory() {
        // null = the files couldn't be written; onMessage has already said why
        ctl.exportHistoryIntent()?.let { startActivity(Intent.createChooser(it, "Share check history")) }
    }

    /** Pick a backup file; the result goes to importHistory, which reports back through onMessage. */
    fun importHistory() = startActivityForResult(ctl.importHistoryIntent(), REQ_IMPORT)

    @Deprecated("Framework Activity result API; fine for one picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_IMPORT && resultCode == RESULT_OK) data?.data?.let { ctl.importHistory(it) }
    }

    /** A bottom sheet with a title, content and two buttons (used for confirmations). */
    fun sheet(build: Ui.(dismiss: () -> Unit) -> View) {
        val d = Dialog(this)
        val dismiss = { d.dismiss() }
        val content = with(ui) {
            vbox(16) {
                // flush with the bottom edge: only the top corners are rounded
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(color(R.color.surface))
                    val r = dp(28).toFloat()
                    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                }
                setPadding(dp(20), dp(12), dp(20), dp(32) + insetBottom)
                add(View(this@MainActivity).apply { background = shape(color(R.color.stroke), 3f) }, width = 40, height = 5)
                    .also { (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL }
                add(build(dismiss))
            }
        }
        d.setContentView(content)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            // draw under the system nav bar too, so the sheet reaches the bottom edge (its padding keeps clear of the bar)
            if (Build.VERSION.SDK_INT >= 30) setDecorFitsSystemWindows(false)
            if (Build.VERSION.SDK_INT >= 29) isNavigationBarContrastEnforced = false
            @Suppress("DEPRECATION") navigationBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")  // a sheet with a text box rises above the keyboard
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            // slide up from the bottom edge, like a real sheet
            if (Motion.enabled) setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        d.show()
    }

    // ================================================================ permissions

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT && grantResults.any { it != PackageManager.PERMISSION_GRANTED })
            toast("Allow \"Nearby devices\" to reach the adapter")
        if (requestCode == REQ_BLE) {
            val then = afterBleScanPermission; afterBleScanPermission = null
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) then?.invoke()
            else toast("Allow it to look for adapters nearby")
        }
        render(keepScroll = true)
    }

    /** Ask once, after the first real connection, so the background notification can show (Android 13+). */
    private fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33 || Session.isDemo) return
        if (prefs.getBoolean(KEY_OFFERED_NOTIF, false) || prefs.getBoolean(KEY_ASKED_NOTIF, false)) return
        val perms = ctl.notificationPermissions()
        if (perms.isEmpty() || perms.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) return
        // offered, not asked: after "Not now" the Notifications row can still show Android's own question
        prefs.edit().putBoolean(KEY_OFFERED_NOTIF, true).apply()
        sheet { dismiss ->
            vbox(14) {
                add(title("Stay connected with the screen off?", 22f))
                add(body("A small notification keeps the app working in your pocket.", R.color.text_secondary))
                add(hbox(12) {
                    add(button("Not now", Ui.Btn.QUIET) { dismiss() }, weight = 1f)
                    add(button("Allow") { dismiss(); askNotifications(perms.toList()) }, weight = 1f)
                })
            }
        }
    }

    // ================================================================ ObdView callbacks (from the controller)

    /** Set when the automatic connect on launch failed (shown on Home until the next attempt). */
    var autoConnectFailed = false
        private set

    override fun onStateChanged(state: State, detail: String?) {
        keepScreenOn(state == State.CONNECTED)
        CheckRun.onConnection(state)
        // the text after the colon is Android's own message, so Home shows its own words instead
        autoConnectFailed = state == State.OFFLINE && detail?.startsWith("Couldn't connect automatically") == true
        if (state == State.CONNECTED && awaitingConnect) {
            awaitingConnect = false
            // onboarding: the first check asks for notifications itself
            if (onboarding) { push(FirstCheckScreen(this)); return }
            openTab(0)
            askNotificationsOnce()
            return
        }
        if (state == State.OFFLINE) { scanning = false; ecuReading = false; testsReading = false; unsavedPrompted = false }
        refresh(Ev.STATE)
    }

    override fun onConnectFailed(reason: String) {
        awaitingConnect = false
        // the connect screen shows it in place, next to the adapter that didn't answer
        (stack.lastOrNull() as? ConnectScreen)?.let { it.failed = reason; refresh(Ev.STATE); return }
        sheet { dismiss ->
            vbox(14) {
                add(iconTile(R.drawable.ic_warning, R.color.amber_text, color(R.color.amber_bg), 56, 26, 28f))
                add(title("Couldn't connect", 22f))
                add(note(reason))
                add(listCard(listOf(
                    row("Key turned to ON?", "The adapter gets power from the car.", chevron = false),
                    row("Adapter light on?", "If not, push it in firmly.", chevron = false),
                    row("Another car app open?", "Close it and try again.", chevron = false),
                    row("Still stuck?", "Unplug it for 10 seconds, then plug it back in.", chevron = false),
                )))
                add(button("OK") { dismiss() })
            }
        }
        refresh(Ev.STATE)
    }

    override fun onLivePidsChanged(pids: List<Pid>) = refresh(Ev.LIVE_PIDS)
    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) { stack.lastOrNull()?.onLiveValue(pid, value, extra) }
    override fun onLiveRunningChanged(running: Boolean) = refresh(Ev.LIVE_RUNNING)
    override fun onMilChanged() = refresh(Ev.MIL)
    override fun onCodesChanged() = refresh(Ev.CODES)
    override fun onScanRunning(running: Boolean) {
        if (!running) CheckRun.onScanEnded()
        scanning = running; refresh(Ev.SCAN)
    }
    override fun onCodesCleared(ok: Boolean, reply: String) {
        toast(if (ok) "Cleared. If the problem is still there, it'll come back."
            else "The car didn't clear it. Try with the key ON and the engine OFF.")
        refresh(Ev.CLEARED)
    }
    override fun onFreezeChanged() = refresh(Ev.FREEZE)
    override fun onVehicleChanged() { CheckRun.onReadings(); refresh(Ev.VEHICLE) }
    override fun onEcuReadRunning(running: Boolean) { ecuReading = running; refresh(Ev.ECU) }
    override fun onBridgeChanged() = refresh(Ev.BRIDGE)
    override fun onLogChanged() { stack.lastOrNull()?.onLogChanged(); refresh(Ev.LOG) }
    override fun onMessage(text: String) {
        // a check reads the other computers too: its result shows on the screens, so its technical summary isn't toasted
        if (quietComputerScan && text == Session.computerScan?.summary) { quietComputerScan = false; return }
        toast(text)
    }
    override fun onModulesChanged() = refresh(Ev.MODULES)
    override fun onTestsRunning(running: Boolean) { testsReading = running; refresh(Ev.TESTS) }
    override fun onTestsChanged() = refresh(Ev.TESTS)
    override fun onTripChanged() = refresh(Ev.TRIP)
    override fun onRecordingChanged() = refresh(Ev.RECORDING)
    override fun onHistoryChanged() { CarWidget.update(this); refresh(Ev.HISTORY) }
    override fun onAlertsChanged() = refresh(Ev.ALERTS)
    override fun onCarsChanged() {
        CarWidget.update(this)
        linkOnboardingCar()
        promptUnsavedCarOnce()
        refresh(Ev.CARS)
    }

    /** The car saved during onboarding is the one just connected: say so, so it takes its VIN and adapter. */
    private fun linkOnboardingCar() {
        val id = onboardingCarId ?: return
        if (!ctl.unsavedCarConnected) return
        onboardingCarId = null
        ctl.selectCar(id)
    }

    /** Set once the "unsaved car" question was offered for this connection. */
    private var unsavedPrompted = false

    /**
     * A real car that matches no saved car: offer to save it (or pick which one it is), once per
     * connection. Waits a few seconds, since the VIN read right after connecting often finds the car.
     */
    private fun promptUnsavedCarOnce() {
        if (!ctl.unsavedCarConnected || unsavedPrompted || onboarding) return
        unsavedPrompted = true
        host.postDelayed({
            if (!isFinishing && !isDestroyed && !onboarding && stack.lastOrNull() !is ChooseCarScreen && stack.lastOrNull() !is MyCarsScreen)
                showUnsavedCarPrompt(this)
        }, 4_000)
    }

    // ================================================================ helpers

    /** Opens a web page in the phone's browser; with no browser, says so with [noBrowser]. */
    fun openLink(url: String, noBrowser: String = "No browser found to open $url") {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            toast(noBrowser)
        }
    }

    private fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Android 15+ draws apps edge-to-edge; pad so nothing hides under the system bars. */
    /**
     * Scrolls the text box being typed in (and a little below it) clear of the keyboard. Done here
     * because ScrollView's own focus scrolling ignores its bottom padding, which is where the keyboard is.
     */
    private fun keepFocusVisible() {
        val sv = scroll ?: return
        val f = sv.findFocus() ?: return
        val r = android.graphics.Rect(0, 0, f.width, f.height)
        sv.offsetDescendantRectToMyCoords(f, r)
        val visibleBottom = sv.scrollY + sv.height - sv.paddingBottom
        val below = r.bottom + ui.dp(24) - visibleBottom
        if (below > 0) sv.smoothScrollBy(0, below)
    }

    /**
     * From Android 15 the app draws edge to edge and the window no longer shrinks for the keyboard:
     * the bars' and the keyboard's insets pad the content instead. Older phones resize the window.
     */
    private fun handleEdgeToEdge() {
        if (Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            return
        }
        val root = findViewById<View>(R.id.root)
        // moving to the next box with the keyboard up
        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (insetIme > 0 && now != null) root.post { keepFocusVisible() }
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            insetTop = bars.top
            insetBottom = bars.bottom
            val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
            val imeOpened = ime > 0 && insetIme == 0
            insetIme = ime
            (navHost.layoutParams as FrameLayout.LayoutParams).bottomMargin = ui.dp(4) + bars.bottom
            navHost.requestLayout()
            applyContentPadding()
            if (imeOpened) root.post { keepFocusVisible() }
            insets
        }
    }

    companion object {
        /** The nav bar's tabs, in order ([Session.tab]). */
        const val TAB_HOME = 0
        const val TAB_HISTORY = 1
        const val TAB_PROFILE = 2
        private const val REQ_BT = 42
        private const val REQ_NOTIF = 43
        private const val REQ_BLE = 44
        private const val REQ_IMPORT = 45
        private const val PREFS = "settings"
        private const val KEY_THEME = "theme"
        private const val KEY_CAR = "car_name"
        private const val KEY_ONBOARDED = "onboarded"
        private const val KEY_OPEN_CAR = "open_car"
        /** [openCarChoice]: ask which car each time the app opens. */
        const val OPEN_ASK = "ask"
        /** Android's notification question was shown (Allow on the sheet, or the Notifications row). */
        private const val KEY_ASKED_NOTIF = "asked_notifications"
        /** The one-time "Stay connected with the screen off?" sheet was shown. */
        private const val KEY_OFFERED_NOTIF = "offered_notifications"
        const val THEME_SYSTEM = 0
        const val THEME_LIGHT = 1
        const val THEME_DARK = 2
    }
}
