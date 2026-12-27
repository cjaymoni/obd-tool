# mobilemek — guide for agents working on the UI

Android app (Kotlin) that talks to an ELM327 OBD-II adapter over Bluetooth (Classic or LE), Wi-Fi or USB and shows
live engine data, fault codes, freeze frame, readiness monitors and vehicle info. It can also
share the adapter with a laptop over Wi-Fi (the "bridge").

## What the app does

**On screen now (4 tabs: Home, Health, History, Profile)**
- **First-time setup:** welcome, body type (sedan, SUV, pickup…), the car's make, model and year,
  connecting the adapter, and a first check. The car details and the adapter can be skipped.
- **Home:** the car's name (tap to switch car), driving alert banners, auto-connect notes, then the
  car from above with a pill on each part that has issues (its count and name), or, with no issues,
  the car from the side and "No issues found"; overall status (issues count) with "Run diagnostics"
  (scans codes), Live view and Dashboard buttons, reading tiles, and the car's areas with "See all N
  issues" above them.
- **Battery health** (from Home): the 12V battery's resting, starting and charging checks with their history (Good / Getting
  weak / Get it tested / Couldn't check, never a percentage), and for electric cars and hybrids the main battery: its charge
  when the car reports it, and its health estimated from a charge, always as a range. Limits and sources: `docs/battery-health.md`.
- **Health:** the car's areas (engine, 12V battery, engine temperature, engine
  performance, emissions readiness), each opening a detail screen; warning codes with
  plain-English meanings, freeze frame, and clearing codes behind the safety warning.
- **Live view** (from Home or Health): speed and engine speed, a 15-minute graph, and a tile for every
  value the car reports (about 75 are built in; only the ones the car supports are shown).
- **Dashboard** (from Home or Live view): a car-style instrument screen (speed, rev dial, engine
  temperature, fuel, battery, trip, warning lights) that keeps the screen on. The rev dial turns
  amber at high revs and red past the red line (lower on a diesel). Upright it's a phone
  layout; turned sideways it's a wide cluster (the only screen that rotates).
- **History:** every saved check, what changed since the last one, codes that came back after a
  clear, and backup / restore of the history.
- **Profile:** the car (picture, name, Edit, My cars), adapter connection, auto-connect and forget
  adapter, notifications, units, appearance, help, and "For mechanics and enthusiasts": all
  warning codes by computer, self-test results with the misfire verdict, trip computer and drive
  recordings, the laptop bridge, live view, the adapter log, vehicle info (VIN, computer IDs) and
  the developer tools.
- **Saved cars:** choose car (from the Home title or History; with two or more saved cars the app opens
  on it every time, with no default car), My cars, and add / edit a car with
  its body type. A real car that isn't saved yet gets a one-time "save this car?" prompt.
- **Connect your adapter:** paired Bluetooth adapters, a Bluetooth LE scan, a Wi-Fi adapter
  sheet, and the demo car (its only entry point: not in first-time setup or Profile).
- **Home screen widget:** the current car's last check, up to two issues, and when it was made.

**Across the app**
- Light, dark and system themes.
- **Demo mode** with a simulated car, so every screen can be tested without a vehicle.
- Automatic reconnect when a cheap adapter drops out, and auto-connect on launch.
- Units: metric, US, UK, or mixed by hand.
- Handles cars where two computers answer at once, including one that sends "not available"
  filler values.
- Short screen and press animations (`Motion.kt`), off when the phone's "Remove animations" is on.

Every feature on the functionality side now has a screen. The developer menu (`DevActions.kt`:
"For mechanics and enthusiasts" → Developer tools, or long-press the Home profile button, the Home
car name or the Profile title) remains for testing and owner-only tools.

---

**Work is split between two people:**

| Area | Owner | What it covers |
|---|---|---|
| **UI** | UI developer (you, if you were asked to work on screens, layout, styling or UX) | Everything the user sees and touches: layouts, styles, colours, icons, custom views, screen structure, navigation, animations, copy |
| **Functionality** | Project owner | Adapter communication, OBD protocol, parsing/decoding, PID tables, polling, the Wi-Fi bridge, demo simulator, session/state model |

If a UI task seems to need a change on the functionality side, **don't make it**. Stop and
describe the change you need (what data, in what shape, from where) so the owner can add it.
A small, clearly separated read-only accessor is the most you should add without asking.

---

## Build and run

- Open the repo root in **Android Studio**. Gradle JDK: Android Studio's bundled **JDK 21**
  (Gradle 8.13 does not run on JDK 25).
- AGP 8.13.2, Gradle 8.13, Kotlin 2.0.21, `compileSdk`/`targetSdk` 36, `minSdk` 26. Raise `targetSdk` as Google Play requires: see `docs/android-release-checklist.md`.
- **One third-party library, and no AndroidX for the UI:** plain `android.app.Activity`,
  framework widgets, `Theme.Material`. The one library is usb-serial-for-android (USB cables, from
  JitPack; it brings `androidx.annotation`, annotations only). Adding AndroidX, Material Components or
  Jetpack Compose is a project decision: propose it, with the reason, before adding any dependency.
- There is no Gradle wrapper script in the repo; Android Studio uses
  `gradle/wrapper/gradle-wrapper.properties`.
- `local.properties`, `.idea/`, `.gradle/` and `build/` are git-ignored. Never commit them.

### Testing the UI without a car

Use **Connect adapter → Demo mode (simulated car)**. `DemoLink` simulates a car doing a
drive loop, including 3 fault codes (2 stored, 1 pending), a freeze frame, readiness monitors
with one incomplete, VIN, calibration ID and computer name, and a second module that answers
some requests with `FF` filler like the owner's real car. Every screen can be exercised this way.
To try driving alerts it also follows a script: a new pending code (P0302) appears 90 s after
connecting (and again about 20 s after clearing codes), the engine overheats around 2½–3½ minutes
in, and the battery stops charging from 6 to 9 minutes in (the alert shows at about 8 minutes).
This repeats every 15 minutes.

The demo car can also talk like an older (pre-2008, non-CAN) car: developer menu → "Demo car
(older, non-CAN)…" → ISO 9141-2, SAE J1850 VPW or ISO 14230-4 KWP2000 (`connectDemo(bus)`). It's
the same car (same codes, VIN, calibration ID, readings and alert script), but answers in that
protocol's format and more slowly: about 100 ms a reply instead of 30, more for multi-line replies,
and on ISO 9141-2 a 2½ s wake-up on the first request. Like a real older car it has no permanent
codes, no computer name, and no self-test results (the app only reads those from CAN cars), and
Vehicle info shows its connection type as the older protocol. Use it to check screens that show
the protocol, the modules or the codes, and how they cope with slower live values. It doesn't go
through the adapter's protocol search (`Elm327Link`), so it says nothing about whether a real ISO
9141-2 or KWP2000 car is found within the 15 s connect timeout: only a real older car shows that.

It can also talk like a newer car on OBD on UDS (SAE J1979-2, some US cars from model year 2023): developer
menu → "Demo car (OBD on UDS, SAE J1979-2)" (`connectDemo(DemoLink.Bus.OBD_ON_UDS)`). The same car, codes,
VIN, readings and alert script, on CAN at the usual speed, but it answers only the UDS requests, so the app
reads it the way it reads such a car (see OBD on UDS below). Its freeze frame and self-test results aren't
read, and its codes carry a failure type (00 on the demo car).

There is also a demo **electric** car: developer menu → "Demo electric car" (`connectDemo(electric = true)`,
CAN only). It reports fuel type electric (PID 51 = 08), so `ObdController.powerType` is ELECTRIC, and of the
standard values only what a car with no engine has: speed, the battery pack (PID 5B, running down from 80 to
70 % over each 15 minutes), control module voltage (the 12 V battery), ambient temperature, distances, run
time and odometer. No RPM, coolant, fuel or misfires; readiness lists no monitors; no emissions codes (Mode 03/07/0A),
freeze frame or self-test results; no gearbox answering; its own VIN (`DemoLink.EV_VIN`), calibration ID and computer name.
"Read codes from every computer" gives the same ABS codes as the usual demo car (C0035, C0040, U0100 and the
tyre code C0077), the airbag answers with none, and the engine range answers with no codes.
Its 12 V battery follows the same script (not charging from 6 to 9 minutes in, the alert at about 8
minutes, worded for the 12 V battery); nothing overheats. Use it to check screens that hide the engine
areas (see Power type below).

Check every UI change in:
- **Light and dark** (Profile → Appearance → Light / Dark / Match phone). Switching themes
  recreates the Activity while connected; the connection and data must survive.
- **Offline, Connecting, Connected (real) and Demo** states.
- A small phone screen (about 360 dp wide) with large system font size.
- Android 15+ edge-to-edge (the emulator image is API 37) and an older API if possible.

The app is portrait (`screenOrientation="portrait"` in the manifest), except the Dashboard, which
follows the phone's rotation while it's open and puts portrait back when it closes. The activity
handles rotation itself (`configChanges`), so turning the phone doesn't rebuild the screen.

---

## Files: who owns what

### UI-owned (change freely)
```
app/src/main/res/layout/activity_main.xml       root, screen host and floating nav bar host
app/src/main/res/layout/widget_check*.xml       home screen widget, large (4 × 3) and small (2 × 2)
app/src/main/res/xml/car_widget_info.xml        home screen widget size and preview
app/src/main/res/values/colors.xml              LIGHT theme colour tokens
app/src/main/res/values-night/colors.xml        DARK theme colour tokens (same names)
app/src/main/res/values/themes.xml              light theme (+ values-v27 for nav bar icons)
app/src/main/res/values-night/themes.xml        dark theme
app/src/main/res/values/styles.xml              Btn.*, Tab, Card, Label text/button styles
app/src/main/res/values/strings.xml
app/src/main/res/drawable/*                     backgrounds, icons, launcher icon, widget_* (widget shapes)
car pictures (not in the app)                   the body-type photos (sedan, SUV, pickup…) in each of the 5 colours
                                                (white, black, grey, blue, red), downloaded when the app opens (see
                                                Pictures.kt) from the public repo langf00rd/obd-reader-assets,
                                                https://langf00rd.github.io/obd-reader-assets/cars/v1/. Side views
                                                vehicle_<type>_<colour>.webp: 1008 × 672 (3:2), three-quarter front
                                                view facing left, transparent, no shadow, all framed the same (lowest
                                                wheel on y 578). Top views vehicle_top_<type>_<colour>.webp (Home car
                                                map, Health, sideways Dashboard): 600 × 1200 (1:2), nose up, centred,
                                                soft shadow baked in, all framed the same; the engine and exhaust
                                                spots are set per type in Vehicles.kt. Generic cars, no real make's
                                                look or badges. A published folder never changes: new pictures go in
                                                cars/v2/ with the app pointed there
makers' logos (not in the app)                  logos/v1/logo_<make>.webp in the same repo, 128 × 128, white on
                                                transparent (tinted in the app), downloaded with the car pictures; the
                                                make → file list is in MakerLogos.kt. Fixed or new logos go in logos/v2/.
                                                https://langf00rd.github.io/obd-reader-assets/ shows every picture and logo
app/src/main/res/font/manrope_*.ttf             the app font (Manrope Regular and SemiBold)
app/src/main/assets/licenses/Manrope-OFL.txt    Manrope's licence (SIL OFL); must ship with the font
app/src/main/java/com/obdreader/app/MainActivity.kt   screen host: navigation stack, nav bar, sheets, theme, ObdView callbacks
app/src/main/java/com/obdreader/app/Ui.kt             view-building toolkit (boxes, cards, rows, buttons, text, shadows)
app/src/main/java/com/obdreader/app/Widgets.kt        DialView, TickBar, SparkView, RangeBar, CarView, HotspotCarView and other custom views
app/src/main/java/com/obdreader/app/GaugeView.kt      GaugeView (dial) and BarView (tile bar)
app/src/main/java/com/obdreader/app/Motion.kt         animations (screen transitions, stagger, count-up, pulse, press)
app/src/main/java/com/obdreader/app/CarStatus.kt      plain-language status from Session (levels, areas, notes)
app/src/main/java/com/obdreader/app/PlainTitles.kt    fault-code meanings in a driver's words (maker-codes/plain-titles.tsv,
                                                      checked by tools/plain_check)
maker-codes/plain-titles.tsv                          the plain titles themselves (mechanic's description<TAB>plain title)
app/src/main/java/com/obdreader/app/ScreensMain.kt    Home, Health, Readiness, Codes, Fault screens
app/src/main/java/com/obdreader/app/ScreensBattery.kt Battery health: 12V battery, main battery, one 12V check, estimate from a charge
app/src/main/java/com/obdreader/app/ScreensCheck.kt   the check while it runs (ring, steps, result) and CheckRun, its progress from the callbacks
app/src/main/java/com/obdreader/app/ScreensDrive.kt   Live view and Dashboard screens
app/src/main/java/com/obdreader/app/DashboardViews.kt the Dashboard's custom views (rev ring, half dials, sideways cluster, graph)
app/src/main/java/com/obdreader/app/ScreensSetup.kt   first-time setup, choose car, My cars, add / edit car, save-this-car prompt
app/src/main/java/com/obdreader/app/ScreensMore.kt    Connect, Profile, Units, Advanced, Tests, Trip, Recordings, Bridge, Log
app/src/main/java/com/obdreader/app/ScreensHistory.kt History and saved-check screens
app/src/main/java/com/obdreader/app/Vehicles.kt       body types (sedan, SUV, pickup…, with their pictures' names), the 5 car colours (CarColour)
                                                      and each saved car's body type and colour, kept on the phone (the saved car itself has
                                                      neither)
app/src/main/java/com/obdreader/app/Pictures.kt       car pictures and makers' logos: PictureDownloads fetches the ones not on the phone yet when
                                                      the app opens (this car's first, then the logos) and keeps them outside backups; Pictures
                                                      loads one at the size it's shown, or a placeholder that fills itself in when it arrives
app/src/main/java/com/obdreader/app/MakerLogos.kt     car makers' logos for the make picker and beside a car's name: which make has which
                                                      downloaded logo; tinted to the theme; a make without one (or before it arrives) gets its
                                                      first letter
app/src/main/java/com/obdreader/app/CarWidget.kt      home screen widget; reads the check history only, so it works with the app closed
```

### Shared contract: `ObdView.kt` (agree before changing)
The two halves meet in one small interface:

```
MainActivity (UI)  ──calls──▶  ObdController (functionality)  ──fills──▶  Session (data)
       ▲                                │
       └──── ObdView callbacks ◀────────┘   "what changed" (main thread)
```

- **`MainActivity` is entirely UI.** It has no adapter, parsing or polling code. Restructure
  it however you like: fragments, custom views, a new layout system.
- User actions call **`ObdController`** methods:
  `connectDemo()`, `connectBluetooth(device)`, `connectWifi(address)`, `startBleScan(onFound, onDone)`,
  `stopBleScan()`, `connectBle(device, name)`, `usbAdapters(ctx)`, `connectUsb(device)`, `disconnect()`, `toggleLive()`, `scanCodes()`,
  `clearCodes()`, `refreshVehicleInfo()`, `readEcuIds()`, `toggleBridge()`, `readTests()`,
  `resetTrip()`, `startRecording()`, `stopRecording()`, `recordings()`, `shareIntent(file)`,
  `deleteRecording(file)`, `checkHistory()`, `checkDiff(record)`, `comebacks()`,
  `deleteCheck(id)`, `clearHistory()`, `exportHistoryIntent()`, `importHistoryIntent()`, `importHistory(uri)`,
  `lastAdapterName()`, `carAdapterName(car)`, `forgetAdapter()`, `dismissAlert(kind)`, `cars()`, `addCar(details, isConnectedCar)`,
  `updateCar(id, details)`, `selectCar(id)`, `deleteCar(id, deleteChecks)`, `assignCheck(checkId, carId)`,
  `connectedCarMake()`, `scanAllComputers()`,
  plus helpers for the device picker: `bluetoothPermissions()`, `hasBluetoothPermissions(ctx)`,
  `pairedAdapters(ctx)` (→ `Paired.NoBluetooth` / `BluetoothOff` / `Devices(list)`),
  `deviceName(device)`, and `notificationPermissions()` (see Background below).
  Read `ObdController.state`, `isLive`, `isRecording`, `currentRecording`, `trip`, `currentCar`,
  `unsavedCarConnected`, `likelyCar`, `otherComputersUnavailable`; read and set
  `ObdController.autoConnect` and `ObdController.units`.
- The screen implements **`ObdView`** and calls `ObdController.attach(this)` in `onCreate`
  (the controller takes its application context from the attached Activity),
  `detach(this)` in `onDestroy`, and `shutdown()` in `onDestroy` **only when `isFinishing`**
  (the user really closed the app). A theme change, or Android destroying a backgrounded
  screen, must not drop the connection. Every `ObdView` callback has an empty default, arrives on the main thread, and
  says *what* changed. Read the data from `Session` (see the contract below).
- After `attach`, redraw everything from current state (`renderAll()` does this), because a
  screen rebuilt mid-session receives no replay of earlier callbacks.
- `ObdView.kt` is the only file both sides depend on. To add or change a callback, agree with
  the owner first and make that change in its own commit.

### Functionality-owned (do not edit)
```
HistoryBackup.kt      check-history file format: backup/storage JSON, import checks, merge, CSV
Alerts.kt             driving alert rules (thresholds, debounce, new-code detection): Alert, AlertKind
AutoConnect.kt        remembered adapter + auto-connect-on-launch setting and rules (which saved cars' adapters
                      to try, in what order, how many), adapter names, forgotten adapters; adapters that skip the
                      automatic VIN read
VinAutoRead.kt        rules for reading the VIN by itself after connecting
Units.kt              display units (metric / US / UK): converts and formats metric values for screens
ObdController.kt      connect/disconnect, auto-reconnect, live polling, codes, freeze frame,
                      vehicle info, VIN/IDs, Mode 06 tests, trip, recording, bridge;
                      calls ObdView callbacks
Diagnostics.kt        modules, codes per module, Mode 06 decoding (Module, Dtc, TestResult),
                      misfire verdict (Misfire, MisfireSummary)
AllComputers.kt       codes from every computer (ABS, airbag, body…) with UDS service 19 on 11-bit CAN: which
                      addresses per make, reading the answers, status → kind, keeping the code list
ObdOnUds.kt           OBD on UDS (SAE J1979-2, newer US cars): telling such a car apart while connecting, the link
                      that asks classic requests as UDS ones (22 F4xx, 22 F8xx, 19 42 / 19 55, 14 FFFF33) and turns
                      the answers back, emissions codes with their failure types; protocol facts and what isn't confirmed
LegacyInfo.kt         reading Mode 09 (VIN, calibration IDs): an older (non-CAN) car's with headers on and sorted by
                      module, or headers off when the adapter's check bytes can't be used
CheckHistory.kt       saved checks, clears and cars on the phone (CheckRecord, CheckDiff, Comeback),
                      HistoryRules (diff, comebacks, moving checks between cars)
Cars.kt               saved cars (Car, CarDetails) and their rules: which saved car is connected, which
                      checks a car takes
PowerType.kt          power type (petrol, diesel, hybrid, plug-in hybrid, electric) from the fuel-type value
                      (PID 51) and the saved car, and which areas (CarArea) each kind of car doesn't have
Battery12V.kt         the 12V battery's checks: limits (lead-acid only), results and their words, the resting / charging and
                      starting check rules; no adapter or Android in it
Battery12VRunner.kt   runs one 12V check over an ObdLink: the adapter's voltage, engine speed and coolant only
MainBattery.kt        the main battery's health estimated from a charge (losses, range, refused figures), the source labels
BatteryLog.kt         the battery checks' own log, cleaned of the VIN and the adapter's address as lines are added
Trip.kt               History (value history for graphs), Trip / TripStats (trip computer)
FuelRange.kt          range on the fuel left: fuel use learned per car (last 500 km, kept on the phone)
Recorder.kt           drive recording to CSV + RecordingsProvider (sharing files)
ObdService.kt         foreground service + notification: stays connected in the background
DevActions.kt         developer menu (long-press header): plain dialogs for the features
                      above until the UI has real screens for them
Elm327Link.kt         the ELM327 conversation over any connection: init, command/reply I/O, engine-only and
                      one-computer addressing,
                      falling back when a clone refuses a command
ConnectFailure.kt     plain connect-failure reasons, one per step (phone can't reach the adapter, adapter
                      silent or stopped, car silent, adapter dropped after the car answered), ConnectFailedException
AdapterChip.kt        telling OBDLink/STN chips, ELM327s and clones apart (AdapterInfo, AdapterKind), which
                      optional commands to use, engine-only addresses; the sources for each clone rule
FormatGuard.kt        after the bridge: skip adapter work while the adapter is half put back, and end the
                      connection (automatic reconnect) when putting it back stopped part-way
Elm327Connection.kt   Bluetooth Classic socket (uses Elm327Link)
WifiElm327Connection.kt  Wi-Fi (TCP) socket (uses Elm327Link)
BleElm327Connection.kt   Bluetooth LE (GATT) connection (uses Elm327Link)
BleUart.kt            picking a BLE adapter's serial service, packets, BLE keys and names, scan limit,
                      connect-error text, ByteQueueInputStream (replies arriving as notifications),
                      GattSteps (one GATT operation at a time, each finished only by its own callback)
WifiAdapter.kt        WifiAddress: a Wi-Fi adapter's host and port, parsing what the user typed
UsbElm327Connection.kt   USB cable (USB-OTG) through usb-serial-for-android: finding its speed (uses Elm327Link)
UsbAdapter.kt         USB adapters' keys, names, chip kinds and serial speeds
ObdParser.kt          reply cleaning, data extraction (FF-filler handling), DTC/VIN/ASCII parsing
PidTable.kt           Pids (all live values + formulas), InfoPids, Readiness decoding
DemoLink.kt           ObdLink interface + simulated car, on CAN or an older protocol (DemoLink.Bus), or electric
BridgeServer.kt       Wi-Fi bridge (TCP 35000)
Session.kt            state that survives Activity recreation
DtcDescriptions.kt    fault-code descriptions (generic codes, maker codes per make from the VIN with the maker
                      document each comes from, then the maker code lists, fallbacks)
MakerCodeList.kt      the maker code lists: reading maker-codes/<maker>.csv, applies_to (years, models), each source
                      page's models, years and brand, matching a saved car's model, one meaning or none
maker-codes/          the maker code lists as CSV (one per maker, see its README), mostly from code-lookup sites;
                      app/build.gradle.kts packages the CSVs (not the README) as Java resources under maker-codes/
AndroidManifest.xml   permissions (UI may only touch label/icon/theme attributes)
MakerProbe.kt         manufacturer-specific data probe (Mode 21/22, read-only requests to the engine and gearbox
                      computers, report + samples to share); developer menu only, for mapping a car's extra values
ScreenVisibility.kt   whether one of the app's screens is showing (activity starts/stops, a short delay before
                      "out of sight"), for the background polling
PollScheduler.kt      which live value to ask for next (RPM ~every 200 ms, speed 400 ms, throttle/load
                      700 ms, others 1.5–3.5 s), the lighter background mode (only what the alerts and trip
                      need, when the app is out of sight and not recording), MissTracker (hiding values that
                      never answer) and LiveTiming (the "Live timing:" log line every 10 s)
CodeCheck.kt          the driving-alert code check, one request per polling tick
tools/                laptop-side scripts; tools/alerts_check, history_check, live_check, dtc_check,
                      vin_check, units_check, adapter_check, maker_check, range_check, legacy_check, uds_check, ev_check and battery_check
                      (each run.sh) check the alert rules, the history format, saved cars and the power type, the live
                      polling order, the fault-code descriptions and every computer's codes (UDS),
                      the VIN read, the units and Wi-Fi addresses, Bluetooth LE, auto-connect, the ELM327 connection (with
                      fake OBDLink, ELM327 and clone chips), the extra-data probe, the fuel range, and older (non-CAN) cars'
                      replies and the demo car's non-CAN modes, OBD on UDS cars and that demo mode, the demo electric car
                      and its alerts, on the computer (dtc_check also checks every row of
                      maker-codes/ and fails on any it can't read)
```

---

## Rules the UI must keep

1. **The UI never talks to the adapter.** No `ObdLink.send`, no `Session.worker`, no
   `ObdParser` calls from UI code. Call `ObdController` and react to `ObdView` callbacks.
   Don't write to `Session` fields either (except `Session.tab`, the selected tab).
2. **No hard-coded colours.** Use `@color/…` / `getColor(R.color.…)` tokens so light and dark
   both work. A new token must be added to **both** `values/colors.xml` and
   `values-night/colors.xml`. Custom views read colours with `context.getColor(...)` (see
   `GaugeView`). Current tokens: `bg surface surface2 stroke text muted text_secondary ink on_ink`;
   status `green amber red blue`, each with `_text` and `_bg`; `danger`; dark cards
   `hero_*`; the brand yellow `brand` / `on_brand` (only for the main action, Run diagnostics; never a status); full-screen photo pages (Welcome) `photo_ground photo_scrim on_photo on_photo_muted`, the same in both themes; the nav bar `nav_*`; `tick_off blueprint_grid accent tabs_bg tab_selected gauge_track
   gauge_red gauge_tick btn_outline_stroke danger_bg danger_stroke terminal_bg terminal_text`; and
   the Dashboard's own (light and dark like the rest), `dash_*`.
3. **Status colour meanings are fixed:** red = fault / check-engine on / stored code / overheat;
   amber = warning / pending code / readiness not complete; green = OK / complete / healthy
   battery; blue = informational (permanent codes, temperatures, demo). Keep these meanings even
   if the exact colours change.
4. **Keep safety text.** The "Clear fault codes?" confirmation must still say that clearing
   erases freeze-frame data and resets readiness monitors (the car may fail an inspection),
   and that it should be done with the ignition on and the engine off. The "Read VIN & computer
   IDs" warning must still say that cheap adapters may reboot. The wording can change; the meaning can't.
5. **Edge-to-edge:** on API 35+ the app draws behind the system bars. `handleEdgeToEdge()` pads
   the header and root. Keep that behaviour in any new layout structure.
6. **View IDs used from code:** if you rename or remove an `android:id` in the layout, update
   every `findViewById` that uses it. Build and run demo mode before committing.
7. Portrait only (the Dashboard is the one exception), minSdk 26: no APIs above 26 without a `Build.VERSION.SDK_INT` check.

---

## Data the UI can display (read-only contract)

Everything below is filled by the functionality side. Treat it as read-only.

**Live values:** `Session.activePids: List<Pid>` (what this car supports, in display order).
`Pid` has `pid`, `label`, `unit`, `decimals`, `min`, `max` (for bars/gauges) and an optional
`extra` second line (e.g. O2 sensor trim). The list arrives through
`onLivePidsChanged(pids)` and readings through `onLiveValue(pid, value: Double?, extra: String?)`:
`null` means no reading, so show "—".
`Pids.RPM` and `Pids.SPEED` go to the two gauges; everything else is a tile. A car can expose
anywhere from about 5 to 60+ values, so layouts must handle both.
Values don't all update at the same rate: the adapter answers one request at a time, so RPM comes
several times a second, throttle and load about every ¾ s, temperatures every few seconds. With
replies around 100 ms, RPM arrives every 250–350 ms: a dial animation longer than that makes the
needle trail the engine.
While no screen of the app is showing (screen off, another app in front, for more than about ¾ s) and no
drive is being recorded, polling is lighter to save battery (#77): only RPM and speed (every 2 s, before the rest), coolant, oil
temperature and control module voltage (every 3.5 s), fuel rate (or air flow when the car has no fuel rate, every
2.5 s), fuel level and the battery pack (PID 5B, every minute), so the alerts, the trip computer, the range and
the battery level keep working. The other values
get no `onLiveValue` (and no graph points) until a screen starts again; then RPM and speed come straight away and
the rest as each takes its turn, a few seconds on a car with many values. Live data stays on (`isLive` doesn't
change). The controller follows the app's activities by itself; the UI needs to do nothing for it.

**Connection:** `ObdController.state` (OFFLINE / CONNECTING / CONNECTED; changes arrive via
`onStateChanged(state, detail)`, and connection errors via `onConnectFailed(reason)`; `reason` is a plain
sentence to show as is, saying which step failed: the phone couldn't reach the adapter (with what to check for
Bluetooth, Bluetooth LE, Wi-Fi or USB), the adapter didn't answer or stopped answering ("The phone reached the
adapter, but…"), the adapter answered but the car didn't ("The adapter answered, but the car didn't. Is the
ignition on?…"), or the car answered but then the adapter dropped out ("The car answered, but then the adapter dropped out…"); the constants are in
`ConnectFailure`. Raw replies (`NO DATA`, `UNABLE TO CONNECT`) and Android's own error text go to the adapter log,
never into `reason`),
`ObdController.isLive`, `Session.isDemo`,
`Session.link?.elmVersion`, `Session.link?.protocol` (→ `protocolName()`),
`Session.liveOn`, `Session.bridgeBusy` (a laptop is using the adapter, so live data is paused).
`Session.link?.isCan` is false on an older car (protocols 1–5: J1850, ISO 9141-2, KWP2000). Everything
above works the same there except self-test results (`readTests()` says they're CAN-only) and the
extra-data probe; permanent codes and the computer name are usually missing. Live values come more
slowly (each reply takes about 100 ms, and the first can wait 2–3 s while the car's bus wakes up).
`connectDemo(bus: DemoLink.Bus = DemoLink.Bus.CAN)`: `connectDemo()` is the usual demo car; pass
`DemoLink.Bus.ISO_9141`, `J1850_VPW` or `KWP_FAST` for the same car on an older protocol
(`Bus.label` is a name for a menu row), or `OBD_ON_UDS` for it on OBD on UDS (`Bus.obdOnUds` is true; it's a
CAN bus, so lists of older protocols filter on `!isCan` as before). `connectDemo(electric = true)` is the demo
electric car (classic OBD on CAN only; with any other bus it throws `IllegalArgumentException`).

**OBD on UDS** (SAE J1979-2): `Session.link?.usesObdOnUds` is true for a car that answers the newer UDS
requests instead of the classic modes (California allows it from model year 2023 and requires it from 2027).
The app finds that out while connecting, only when the car gives no classic
answer to 0100, so classic cars connect as before. Such a car is CAN (`isCan` true, `protocol` "6" for
11-bit 500 kbit/s, the usual one); show "OBD on UDS" next to the connection type where the protocol is shown.
Everything works through the usual fields and callbacks (live values, supported values, modules, light and
code counts, codes, permanent codes, clearing with the same safety text, readiness, VIN, calibration ID,
computer name, driving alerts, check history, codes from every computer), with these differences: the freeze
frame isn't read yet, so `Session.freezeFrame` stays null (not read) after a code scan, never empty; and
`readTests()` sends `onMessage` saying test results can't be read yet on this car, with `Session.tests` empty.
The car's codes have a failure type: in `Session.dtcList` each code has `failureType`, `status` and `address`
(with `warningLightOn`) like the codes from every computer, but `source` stays `OBD` (it's the emissions scan);
`code` is the base code ("P0301"), so `DtcDescriptions` describes it as usual, and the failure type can be
shown after it for mechanics ("P0301-00"). `Session.codes`, `Session.permanent`, the check history and alerts
hold the base codes. If the car answers the code requests in a way the app can't read, the scan fails (a Log
line with the bytes, `onScanRunning(false)`, `onMessage` saying the codes couldn't be read, no `onCodesChanged`,
nothing saved) rather than showing "no codes"; the driving-alert code check then finds no new codes on that car
(the check-engine alert still works). Finding out costs a car that doesn't answer at all (ignition off, away
from the car) a few more seconds before `onConnectFailed`: after the adapter's own search, the app tries the
four CAN settings once each (not when the adapter itself never answered: that fails as before). If the car
answers OBD on UDS but the adapter won't say on which protocol, the connection fails as the adapter having
stopped answering. The developer menu has "Demo car (OBD on UDS, SAE J1979-2)".

When the laptop leaves and the adapter won't go back to the app's settings, the connection drops and
reconnects by itself (detail "Adapter dropped out. Reconnecting…"); a button pressed in the seconds before
that gets `onMessage("The adapter isn't answering clearly yet; try again in a moment")` instead of a result.

**Adapter type** (for an "Adapter" row, #54): `Session.link?.adapterInfo: AdapterInfo?`. It's null for the
demo car and when offline, set partway through connecting (so it may already be there while CONNECTING), and
complete by CONNECTED: redraw it at `onStateChanged(CONNECTED)`. `kind`
(`AdapterKind`): STN (an OBDLink, or another adapter on an STN chip), ELM327 (says it's an ELM327 and showed no
sign of being a copy; a good copy can't be told apart, so don't call it "genuine"), CLONE (a copy: it claims a
version Elm Electronics never made, such as the common "v1.5", or lacks commands its version has). `name` is a
short name to show as is ("OBDLink MX+", "ELM327 v1.4b", "ELM327 v1.5 (clone)", "ELM327 clone").
For a details view: `claimedVersion` ("1.5", null = it names none), `chip` (STN chip and firmware, "STN2120
v5.6.19"), `device` (STN device name with its hardware revision), `cloneSigns` (plain sentences saying why it's
taken for a clone, e.g. "it claims v1.5, which Elm Electronics never released"; empty = none), `refused` (commands
it answered "?" to, which the app works around), `fastTiming` (faster reply timing in use, OBDLink only) and
`summary` (the one line the adapter log shows). After CONNECTED the verdict (`kind`, `name`, `cloneSigns`)
doesn't change; only `refused` can grow, at an engine-only read (the VIN, about 2 s after connecting), and no
callback says so: read it when drawing rather than keeping a copy. A clone is no fault of the user's and works with the app; word it calmly
("a copy of the ELM327: it works, but may be slower or drop out more"), not as an error. `elmVersion` is
unchanged: still what the adapter says it is.

**Codes tab:** `Session.mil: Triple<Boolean?, Int, Int>` (check-engine light on? / stored count /
pending count; `null` = unknown), `Session.codes: Pair<stored, pending>?` (`null` = not
scanned yet), `Session.permanent: List<String>`, `DtcDescriptions.describe(code, vin)`.
Pass the VIN of the car the code came from: `Session.vin` for the current car, `CheckRecord.vin`
for a saved check (never the current car's VIN for an old check, which may be another car). With no
VIN, codes set by the car maker (P1xxx, B/C/U 1xxx…) only say that their meaning depends on the make.
`DtcDescriptions.info(code, vin)` also tells you whether the code was `known` (false = a fallback
such as "Fuel and air system fault (this code isn't in the app's list)", which could be styled
quieter or offer a web search) and whether it's `manufacturerSpecific`, with the `make` it applies to.
A known maker code also has a `source` (`DtcSource`: `title`, `documentId`, `url`, `read`, `linkIsDocument`), the
maker document or service bulletin its description was written from, e.g. for a "Source" line or link on the
fault screen (`read` is the date its link and code meanings were last checked). `linkIsDocument` false means
`url` is NHTSA's zipped data file (older bulletins are only published there, as a summary): show `documentId`
as text to look up rather than linking the zip. A bulletin with no number of its own reads "Honda service
bulletin, Feb 2014 (unnumbered)", its `documentId` "NHTSA 10139609". Null for generic codes and fallbacks.
Maker codes (125): Toyota/Lexus 16, Honda/Acura 17, Ford/Lincoln 39 (not European-built Fords, VIN WF0…),
GM's US brands 16, Chrysler/Dodge/Jeep/Ram 32, Hyundai/Kia 2, Volkswagen 2, Audi 1. Many hold only for some
model years (VIN position 10), and a VIN whose year can't be read gets no cited meaning for those: every Chrysler
code from the first year its bulletin covers, Ford's 2004 summary codes for 2004 cars and its 2020–2023 ones
for those years (the 7 codes both give the same meaning, P1233, P1235, P1237, P1289, P1290, P1299 and P1450,
for 2004–2023), GM's 2004 V6 codes for 2004 cars and its 2012 ones from 2012 (Korean-built KL… cars get only
those, from 2012), Kia P1326 for 2014–2015. Where no cited entry holds for the car (outside its years too), the description may come from the **maker code lists**
(`maker-codes/*.csv`, about 5,300 rows, mostly from code-lookup websites such as troublecodes.net): then
`fromList` is true (false for cited, generic and fallback descriptions), so style it more quietly than a
cited one (e.g. "From a public code list" next to the source), and `source` is the page it came from
(`title` the site, e.g. "troublecodes.net", `documentId` the page's path, `url` the page, `read` when the
lists last changed, `linkIsDocument` true). The lists add Nissan/Infiniti, Mercedes-Benz, BMW, Mini, Mazda, Mitsubishi and Subaru
(as `make`) to the makes above. A list meaning holds only for its source page's era: the years the CSV or the
page's address gives, else up to model year 2009 for troublecodes.net (almost every row), so newer cars get
few or none. The year is the VIN's, but a European-built car's VIN (starting S to Z) isn't trusted for it (its
10th character needn't be a year), and some VINs' year can't be read: for those the car's saved year
(`Car.year`) is used, and without one they get no year-limited list meaning (of the European makes only
Mercedes-Benz's list, another site with no years, still applies; with the year saved, a 2005 Audi gets the
VW/Audi list, a 2005 BMW or Mini theirs). A VIN year that can be trusted always wins over a typed one, and the
cited tables go by the VIN alone. A page about some models holds only for those models, and a page of one
brand only for that brand's VINs (Acura vs Honda, Lexus vs Toyota, Infiniti vs Nissan, Kia vs Hyundai). So
pass the car's saved model and year too: `describe(code, vin, model, year)` / `info(code, vin, model, year)`,
with `Car.model` and `Car.year` of the car the code came from (`currentCar?.model` and `currentCar?.year` for
the current car, the check's own car's for a saved check, null when there's none). The model is matched whole, case, accents, spaces and punctuation aside ("CR-V" =
"cr v"), plus a few family names ("F-150" is in the F-Series, "1500" a Ram pickup, "ES" any non-hybrid ES):
"Civic EX" or "Ram ProMaster" don't match "Civic" or "Ram", so a model typed with its trim gets the fallback.
Without a model, model-limited meanings are skipped, which is most list codes for Toyota, Honda, Nissan, GM
and Chrysler. When the rows that hold disagree, none is shown. Other makes (Opel/Vauxhall, Skoda, Seat, Peugeot/Citroën, Renault…) always get the fallback (a
WF0 or older KL… car is still named Ford or GM in `make`, and gets neither table nor list; so do cars built for
other markets: Toyotas from Thailand, Indonesia, South Africa or Turkey (MR0, MHF, AHT, NMT), Turkish-built
Fords (NM0), and Hyundais and Kias from Czechia, Slovakia or India (TMA, U5Y, MAL)). When the make's
table or list is off for the car, has the code only for other model years or models, or disagrees on it, the
fallback says the code isn't in the app's list "for this car".
`Session.freeze: Pair<String?, List<Pair<label, value>>>?`: the code that triggered it plus
label/value rows, with values already in the chosen units (they follow a change of units when read
again); `null` = not read yet; empty = car has none. The numbers themselves are in
`Session.freezeFrame` (`code`, `values: List<Pair<Pid, Double>>`, metric) for a screen that wants
to lay them out itself with `Units.live`.

**Vehicle tab:** `Session.vin` (read by itself about 2 s after connecting, then `onVehicleChanged()`; `"—"` until then, `"Not reported by this car"` only when the car answered without one; a failed read leaves `"—"`. An adapter that drops out during that read twice in a row is skipped from then on (`forgetAdapter()` clears that), so "Read VIN & computer IDs" stays the way to get it there and to get the calibration ID and computer name. Compare with `Session.VIN_UNKNOWN` / `VIN_NOT_REPORTED` rather than the literals), `Session.battery` (text like "13.6V"), `Session.info:
List<Pair<label, value>>` (fuel system, OBD standard, fuel type, O2 sensors…),
`Session.readiness: Pair<diesel: Boolean, List<Readiness.Monitor>>?` (each monitor COMPLETE /
INCOMPLETE / NOT_SUPPORTED), `Session.ecu: List<Pair<label, value>>` (calibration ID, computer
name; a car with several calibration IDs gives them one per line in the one value), `Session.supported`
(all supported PID numbers).

**Bridge tab:** `Session.bridge` (`isRunning`, `clientAddress`, `commandCount`, `error`),
`BridgeServer.localAddresses()` → `(label, ip)`, `BridgeServer.DEFAULT_PORT`.

**Log tab:** `Session.logText()`; new lines → `onLogChanged()`.

**Modules:** `Session.modules: List<Module>` (`address` e.g. "7E8", `name` e.g. "Engine (ECM)",
`pidCount`) → `onModulesChanged()`. Many cars have a second module (e.g. transmission) that
answers alongside the engine.

**Codes per module:** `Session.dtcList: List<Dtc>` (`code`, `kind` STORED / PENDING / PERMANENT,
`module` name). `Session.codes` / `Session.permanent` still hold the plain lists. All three are the
emissions scan's only ("scan for codes": Mode 03 / 07 / 0A, engine and gearbox); the other computers' codes
are kept apart, below, so the issue counts mean what they did. Each `Dtc` also has `system` (`Dtc.System`:
ENGINE, TRANSMISSION, BRAKES, TYRES, AIRBAG, BODY, INSTRUMENTS, OTHER, each with a `label` such as "Brakes
(ABS)" or "Tyres (TPMS)") and `source` (`Dtc.Source.OBD` = the emissions scan, `UDS` = read from one
computer, below); a UDS code also has `address` (the computer's reply address, e.g. "7B8"), `failureType`
(the byte after the code, e.g. 0x1C; 0 = no detail; could be shown as "C0035-1C") and `status` (the raw
status byte), with `warningLightOn` (true = that computer has its warning light on for it). These are null on emissions-scan codes, except on a car
using OBD on UDS (above), whose emissions-scan codes have them too.
A UDS code's `system` is its computer's, except a standard tyre-pressure code from a computer outside the
engine range, which is TYRES whichever computer sent it (most cars keep the tyre warning in the body computer
or the ABS): C0077 low tyre pressure, C0083 tyre warning light, C0750 / C0755 / C0760 / C0765 / C0775 tyre
sensors, U0127 / U0430 the tyre computer (`Dtc.System.isTyreCode(code)`; sources in `docs/tpms-research.md`).
The same code from the engine range (7E8–7EF) or the emissions scan keeps its computer's system, on purpose.
`module` still names the computer ("Brakes (ABS)") while `system` says tyres, so showing `system.label` as
where an other-computer code belongs (as the screens do) reads "Tyres (TPMS)"; `module` says which computer
sent it. A maker's own tyre codes (C1xxx, C2xxx, B…) can't be told apart by number and stay under their
computer. There are no tyre pressures yet, only codes (#103).

**Codes from every computer** (ABS, airbags, body, instruments: C, B and U codes; UI issue #55 shows these):
`ObdController.scanAllComputers()` asks each computer the app knows for this car with the UDS request
"read DTC information" (read-only; nothing is cleared). It runs on its own, not with "scan for codes":
it takes a few seconds (each computer that isn't there costs a fraction of a second) and live values
pause meanwhile. Progress comes as `onScanRunning(true/false)` (the same callback as the code scan: if both
are queued one after the other, the first one's `false` can arrive while the second is still to run), the
result as `onCodesChanged()` and a one-line summary as `onMessage(text)` ("Asked 11 computers: 3 answered,
2 with codes (7 codes). 1 refused."). Everything is in `Session.computerScan: AllComputers.Scan?` (null =
not read on this connection), **not** in `Session.dtcList`: `codes: List<Dtc>` (all `source == UDS`), and
`reports` (one per computer: `computer.name`, `computer.system`, `computer.reply`, and `outcome` ANSWERED /
REFUSED / BUSY / NO_ANSWER / UNREADABLE / NOT_ASKED, with `text(codeCount)` in words; its codes are the
`codes` whose `address` is `computer.reply`), `knowsMake` (false = the app has no addresses for this make's
other computers, whether the make is unknown or known without them, like Honda or Mercedes-Benz, so only the
standard engine-range addresses were asked: say the ABS and airbags couldn't be reached) and `summary`
(about the read as it was made). It's as of that read: a later "scan for codes" or code clear drops the
engine range's reports and codes (7E0–7E7, which that scan has newer word on, and which a clear wipes) and
keeps the rest, and `summary` then keeps its counts with a sentence added saying so; a code clear
(Mode 04) doesn't reach the ABS, airbag and other computers, so their codes stay: don't promise the clear
removes them. Which computers: every car's engine range (7E0–7E7), plus the ABS, airbag, body and
instrument computers of Toyota/Lexus, Hyundai/Kia and Ford/Lincoln, by the make from the VIN (or the saved
car's make). Ford's and newer Hyundai/Kias' tyre warning lives in their body computer, already asked; no
make's own tyre computer is asked yet. The UDS status maps to our kinds: confirmed = STORED, pending or
failed this drive = PENDING;
there is no PERMANENT from these computers. **Older cars:** only the engine's codes can be read.
`ObdController.otherComputersUnavailable: String?` is null when the other computers can be read, else a
sentence to show ("On this car only the engine's codes can be read…"; also for 29-bit CAN cars, which
aren't done yet); calling `scanAllComputers()` then only sends that sentence as `onMessage`. If the adapter
doesn't confirm it's back to normal afterwards, the app reconnects to reset it (state detail "Resetting the
adapter. Reconnecting…", even straight after another automatic reconnect); the read's result is kept
through that reconnect. If the reconnect fails, the result stays in `Session.computerScan` while offline
(like the VIN) until the next connection, so label it as from the last connection. The demo car never
needs a reset. These codes aren't saved in the check history yet.
On the demo car (CAN), the ABS answers with C0035 (warning light on), C0040 (pending), U0100 and C0077
(pending, low tyre pressure: `system` TYRES, `module` "Brakes (ABS)"), the
gearbox refuses, the airbag answers after a "busy" with no codes, the instruments don't answer; the older
demo buses say engine only. The developer menu has "Read codes from every computer" until there's a screen (#55).

**Test results (Mode 06):** `Session.tests: List<TestResult>?` (`null` = not read). Each has
`monitor` (e.g. "Misfire cylinder 1", "Catalyst bank 1"), `test`, `value`, `min`, `max`,
`unit`, `passed`, `module` → `onTestsRunning(Boolean)`, `onTestsChanged()`. `value`, `min` and
`max` are metric: show them with `Units.of(t.value, t.unit, t.decimals)` (`decimals` comes from
the car's scaling). Group by `monitor`;
misfire counts per cylinder are the headline. Only CAN cars report these.

**Misfire verdict:** `Session.misfire: MisfireSummary?` (`null` = tests not read, or the car
reports no misfire counts), filled together with `Session.tests` → `onTestsChanged()`.
`cylinders: List<(cylinder, count)>`, `source` ("this drive" / "average of last 10 drives"),
`verdict` OK / WATCH / PROBLEM, `worstCylinder` (null = none, or all cylinders together) and
`reason` (one plain sentence you can show as is, or rewrite). **Use this for the misfire card,
not `TestResult.passed`:** cars often report the misfire limit as 65535 ("no limit"), so every
count passes. Colours: OK green, WATCH amber, PROBLEM red.

**Check history (History tab):** every "scan for codes" saves a `CheckRecord`; code clears are
remembered too. `ObdController.checkHistory(): List<CheckRecord>` (newest first): `timeMs`,
`demo` (made with the demo car; hide or label these), `vin?`, `milOn?`, `dtcs` (with kind and
module), `codes` (stored + pending), `readinessComplete?` / `readinessTotal?`, `batteryV?`,
`coolantC?`, `misfire?` + `misfireCylinder?` (if self-tests were read in that session),
`testsFailed?`. `checkDiff(record): CheckDiff?` → `newCodes`, `goneCodes`, `stillThere` vs
the previous check of the same car (`null` for the first). `comebacks(): List<Comeback>`
(`code`, `clearedAtMs`, `backAtMs`, `module`): codes that were cleared and showed up again,
"switched off but never fixed", which is the History headline when present.
`deleteCheck(id)`, `clearHistory()`. Changes arrive via `onHistoryChanged()`.
These calls read a small file; calling them on the main thread is fine.

**History backup** (to move the history to a new phone): `exportHistoryIntent(): Intent?` writes
the whole history as a backup (`.json`) plus a spreadsheet copy (`.csv`) and returns a share
intent; show it with `startActivity(Intent.createChooser(intent, "Share check history"))`. Null
means the files couldn't be written (an `onMessage` says why). To import, start
`importHistoryIntent()` (a file picker) for a result and pass the returned `Uri` to
`importHistory(uri)`. That runs in the background and merges: checks already on the phone are
kept, but the history holds at most 500, so importing a large backup can remove the phone's own
oldest checks (the result message says how many). Then it calls `onHistoryChanged()` if any check
or code clear was added and always `onMessage(text)` with a one-line result ("Imported 12 checks
(3 already on this phone).") or the reason it failed ("This file isn't a mobilemek history
backup."). Show that text as is. Only the `.json` file can be imported; the `.csv` is for reading.
Both files contain the car's VIN and the time of every check (demo checks included): say so where
the user exports, since they may send the file to someone. The developer menu has Export and
"Re-import last export" for testing.

**Saved cars:** the user can save cars, and every check and code clear is tied to one
(`CheckRecord.carId`, null = not under a car). `ObdController.cars(): List<Car>` (most recently used
first; `id`, `name`, `vin?`, `make?`, `model?`, `year?`). `currentCar: Car?` is the car checks are
saved under and the one History should show first: while connected, the saved car that is connected
(null for the demo car and for a car that isn't saved); offline, the last one connected or chosen
(null = none yet); while a new connection is being made it's still the last one. After connecting the
app finds the car by itself: by VIN, or for a car that reports none, the car last used with that
adapter. Until the VIN is read (about 2 s, or never when the adapter skips the automatic read) the car
last used with the adapter is a first guess, so with one adapter shared by two cars it may assume the
wrong one: show which car it assumed and let the user switch with `selectCar`. `unsavedCarConnected` is
true while a real car is connected that matches no saved car: offer to save it
(`addCar(details, isConnectedCar = true)`, which takes its VIN and adapter and puts this drive's checks
under it) or to say which saved car it is (`selectCar(id)`, refused with an `onMessage` when the car's
VIN says otherwise). Offer `likelyCar` first when it's set: a saved car with no VIN yet, last used with
this adapter, so probably this car saved before its VIN was read ("Is this Mum's Corolla?"); the app
doesn't take it by itself because the adapter may be in another car. Offline,
`selectCar(id)` just changes the current car. `addCar(details, isConnectedCar = false)` saves a car by
hand. `CarDetails(name, make?, model?, year?, tankLitres?, powerType?)`: `addCar` and `updateCar` throw
`IllegalArgumentException` with a sentence to show when it can't be used (blank or over 40 characters,
year outside 1900–2100, tank outside `Cars.TANK_LITRES`, 2–250 L). `Car.tankLitres` is the fuel tank
size in litres (null = not given; it's what makes a range possible); turn a size typed in gallons into
litres with `Units.litres(volume)`. `Car.powerType` is what the user said moves the car (`PowerType`, see
Power type below; null = not given). In `CarDetails`, `powerType = null` means "not asked": `addCar` saves
none and `updateCar` **keeps** the car's own, so an edit screen that doesn't ask for it doesn't erase it;
pass `PowerType.UNKNOWN` to clear it. `connectedCarMake()` suggests a make from the VIN ("Toyota/Lexus", null =
unknown); it now also gives "Volkswagen" and "Audi" for their VINs, and a saved car's typed make "Volkswagen"
or "Audi" is now recognised (for the codes from every computer). `deleteCar(id, deleteChecks)`: say what happens to its checks (deleted, or kept without a
car). `assignCheck(checkId, carId)` moves one check by hand (e.g. old checks from before cars, which
are only matched by VIN; a check with a saved car's VIN goes back under that car when it's next found,
so moving one of those to "none" doesn't last). Changes arrive via `onCarsChanged()` (also sent after connecting, once the VIN
is read and on disconnecting) and `onHistoryChanged()`. Filter History with `CheckRecord.carId`;
`comebacks(demo, carId)` gives one car's. At most 50 cars; the demo car is never saved. These read
the history file: fine on the main thread, and they throw if used before `attach()` (`cars()` returns
empty instead). Backups carry the cars, tank size included (format version 2; version-1 backups still import, their
checks matched to cars by VIN). The CSV has a `car` column. Backups now also hold car names and
the adapter each car was used with (a Bluetooth adapter's address): include the car names in the
export notice next to the VIN and check times. The developer menu has "Saved cars…" until My cars exists.

**Power type** (electric and hybrid cars, #70): `ObdController.powerType: PowerType` (PETROL, DIESEL,
HYBRID, PLUG_IN_HYBRID, ELECTRIC, UNKNOWN; `label` is a name to show, "Plug-in hybrid") and the details in
`ObdController.power: PowerInfo`: `type` (the same), `source` (CAR = the car's fuel-type value, SAVED_CAR =
the saved car's `powerType`, NONE), `reported` (the car's fuel-type value as it sent it, null = nothing usable;
it can differ from `type`: "electric" from a car that also lists RPM or coolant is taken as HYBRID), `saved` (the
saved car's choice, null = none), `savedDisagrees` (the type taken from the car differs from the saved choice:
offer to save `type`, not `reported`, e.g. "This car reports it's electric. Update Mum's car?", or for that
hybrid case "This car has an engine as well as its battery. Save it as a hybrid?") and `notApplicable: Set<CarArea>`:
the areas this car doesn't have, to hide rather than show "—". `CarArea`: ENGINE_TEMPERATURE (coolant and oil
temperature, overheating), ENGINE_SPEED (RPM, rev dial), MISFIRES, EMISSIONS_READINESS, FUEL (fuel level, use,
economy, range, trims) and BATTERY_PACK (the hybrid / electric battery). An electric car has none of the first
five; a hybrid or plug-in has everything (its engine is often off while driving, so RPM 0 and a cool engine are
normal there); petrol, diesel and UNKNOWN have no battery pack, unless the car reports PID 5B. BATTERY_PACK
applying means the car has one, not that the app can read it: many hybrids and EVs don't report PID 5B, so
once connected, when `ObdController.reportsBatteryPack` is false show something like "This car doesn't report
its battery level" rather than a bare "—"; when it's true and `batteryPackPercent` is still null, the first
reading hasn't come yet (a few seconds after connecting). Both are false / null while connecting and offline
(show neither message then); redraw at `onStateChanged` and `onLivePidsChanged` (a listed 5B that never
answers is taken out of the live values, and `reportsBatteryPack` turns false). UNKNOWN means
neither the car nor the saved car says: treat it as a car with an engine (show everything, as today).
How it's decided (`PowerType.decide`): the car's fuel-type value (PID 51, read while connecting, also shown as
"Fuel type" in `Session.info`) when it gives one and nothing is saved; the saved car's when the car says
nothing (many pure EVs answer little or no standard OBD) and always offline; and when both say something,
the car, except that a saved hybrid or plug-in hybrid always wins (the standard has no plug-in code, a hybrid's
code follows its running mode and some report just their fuel). A car that says electric but lists engine
speed or coolant temperature counts as HYBRID, so its engine areas stay. Ethanol, LPG, CNG and other spark-ignition
fuels count as PETROL; the exact fuel stays in "Fuel type". Redraw at `onVehicleChanged()`, `onCarsChanged()`
and `onStateChanged`. Both read the saved cars (in memory): fine on the main thread.
`ObdController.batteryPackPercent: Double?` is the battery pack value (PID 5B, %), null unless connected, when not
reported, not read yet (`reportsBatteryPack` says which) or with no reading in the last 2 minutes. SAE calls it "battery pack remaining life", but cars seem to use it as the charge left (see
`docs/ev-research.md`), so show it as the battery's charge ("Battery 72 %"), never as its health. It's also an
ordinary live value (label "Battery pack remaining", until now "Hybrid battery life", which also renames
its drive-recording column), so new readings come with `onLiveValue`. Battery health,
cell voltages and pack temperature are maker data (Mode 21/22), not read yet: `docs/ev-research.md` lists
where they are for some models, to verify on real cars with the extra-data probe.

**12V battery checks:** `ObdController.battery12VType: Battery12VType?` is what the limits go by: LEAD_ACID, LITHIUM, or
null = ask the user (an electric car or hybrid, or an unknown car with no engine values). `battery12VChosen` is what the
user said (null = nothing; a car with only an engine then counts as lead-acid), set with `setBattery12VType(type)`: kept
with a saved car, else until the next connection → `onCarsChanged()`. For anything but LEAD_ACID show the voltage without
judging it. `battery12VKinds` lists the checks this car can have (no STARTING on an electric car or hybrid, or without
engine speed). `startBattery12VCheck(kind)` runs one, `stopBattery12VCheck()` stops it (call it when the screen is left).
Both report through `onBattery12VChanged()`: `battery12VProgress` (`kind`, `volts`, and `step`: READING; or for the starting
check GET_READY = don't start yet, START_ENGINE = tell the user to start now, STARTING; null = none running) and then
`battery12VResult: Battery12VCheck?` (the last one of this connection: `verdict` with its `label`, `outcome.text` to show
as is, `volts` it was judged by, `lowest` single reading). The resting check takes about 5 s and the charging one 5 s to
2 minutes, with live values going on; the starting one holds the adapter for up to 90 s, so live values pause. A result with
a verdict is saved (`battery12VChecks()`, the current car's, newest first; `deleteBatteryResult(id)`); "Couldn't check" isn't.
An adapter that restarts during a start gives no verdict and the app reconnects. The voltage comes through
`ObdLink.readVoltage()`, so another kind of adapter only has to supply that. A lithium battery (when the user said so)
also gets no voltage driving alerts; an electric car whose type isn't given keeps them. Never show a 12V health percentage.
On the demo car the resting and starting checks act out a parked car and a start.

**Main battery:** no health is read from a car yet. `batteryEstimates(): List<CapacityEstimate>` (the current car's, newest
first): `health.text` ("85–97 %"), `input`. `estimateBattery(ChargeInput)` works one out and saves it, with no connection
needed, or throws `IllegalArgumentException` with a sentence to show. Always show `ChargeEstimate.explanation(input)` (the
losses allowed for) and `ChargeEstimate.DISCLAIMER` with it, and label each figure with `BatterySource.label` ("Read from
your car" / "Estimate"); never average two sources. Changes → `onHistoryChanged()`. `batteryResultCount(carId)` counts a
car's saved results for the question before deleting it. `batteryLogText()` is the checks' log to share, without the VIN
and the adapter's address.

**Trip computer:** `ObdController.trip: TripStats` (`durationS`, `movingS`, `idleS`,
`distanceKm`, `avgSpeedKmh`, `maxSpeedKmh`, `maxRpm`, `fuelUsedL?`, `avgLPer100km?`,
`instantLPer100km?` (null when stopped), `instantLPerHour?`, `fuelSource?`) →
`onTripChanged()` about once a second. Fuel values are `null` when the car reports neither fuel
rate nor air flow, or is not petrol (MAF estimate). Say "not available" rather than 0.
`ObdController.rangeKm: Double?` is how far the fuel left goes, in km (show with `Units.distance`): the
fuel level of the current car's tank size, at its fuel use learned over its last 500 km of driving,
idling included (kept on the phone, so it's there from the start of a drive). A car's fuel use is only learned
once the app is sure which car it is (by the VIN, or the user picked it): a first guess by adapter shows the
range from what was learned before but teaches it nothing (unless it's the only saved car, which counts as sure), so a guessed car with nothing learned yet shows no
range at all, however far it's driven. Calling `selectCar` with the current car (for example a "Yes, this is <car>" on the car row) makes it
sure; the controller doesn't yet say whether the current car is sure. Null when offline, when the car has no
tank size, reports no fuel level (in the last 2 minutes) or no fuel use, or has fewer than 3 km learned.
The demo car has a 50 L tank. Read it with the trip, about once a second; it's an estimate.

**Units:** every value above is metric (°C, km/h, km, kPa, L, L/100 km) and stays metric inside
the app. Don't convert numbers in UI code: show them through `Units`, which follows the user's
choice. `Units.live(pid, value)` gives a `Reading` for a live value (`text` = "194 °F", `number`,
`unit`; `"—"` for null), `Units.liveUnit(pid)` and `Units.liveRange(pid)` (min..max for dials and
bars; converted exactly, so a dial may round its ends outward). For the rest: `Units.temperature(c)`, `speed(kmh)`, `distance(km)`, `pressure(kpa)`,
`smallPressure(pa)` (EVAP: inches of water with psi), `torque(nm)` (lb-ft with psi),
`volume(litres)`, `fuelRate(litresPerHour)`, `economy(lPer100km)` (mpg or km/L is the inverse,
so 0 or null has no value), and `Units.of(value, metricUnit, decimals)` for any value given with
its metric unit (self-test results; Pa/s follows Pa); `Units.number(v)` for a number with no unit
(plain digits on every phone). Units it doesn't convert (%, V, g/s…) come back unchanged.
Not-a-number values show "—" like null. Pressures aren't marked gauge or absolute (the label says).
The choice is `ObdController.units` (`Units.Settings`: temperature, distance and speed, pressure,
economy, fuel volume; the UK preset is mpg with fuel in litres, as UK pumps sell it); `Units.Preset` has METRIC, US and UK with a
`label` for a settings row, and `Preset.of(settings)` (null = mixed by hand). It's saved on the
phone; after setting it, redraw. Alert messages use it too (from the next alert). Saved checks and
recordings stay metric: recording columns name their unit, so a file means the same whatever the
setting. The developer menu has a Units item until there's a settings row.

**Graphs:** `History.series(pid, windowMs)` → `List<Sample(timeMs, value)>` (last 15 minutes),
`History.latest(pid)`. Read on the main thread when drawing; new points arrive with
`onLiveValue`.

**Recording:** `ObdController.isRecording`, `currentRecording`, `recordings(): List<File>`
(newest first), `shareIntent(file)`: show it with
`startActivity(Intent.createChooser(intent, "Share recording"))` → `onRecordingChanged()`.
Recording stops when the user disconnects, when an automatic reconnect fails, when a new connection
is started (another adapter, the same one, or the demo) and when the app is closed, so
`onRecordingChanged()` can arrive with no user action. Files are CSV (1 row per second) plus `_events.csv`.

**Background:** while a real adapter is connected, `ObdService` keeps the app running with a
notification (screen off / other app in front). On Android 13+ the notification is only visible
if the user grants `ObdController.notificationPermissions()`; ask for it once, for example after
the first successful connection. The connection works either way. Polling is lighter meanwhile
(see Live values above).

**Auto-connect:** the last adapter that connected successfully is remembered on the phone, and so is
the adapter last used with each saved car (`Car.adapterKey`). When the app opens (first screen of the
process only, not on a theme change), if `ObdController.autoConnect` is on (default), the controller
tries by itself, in this order: the current car's adapter (so choosing a car with `selectCar` offline
makes its adapter the first one tried), then the last adapter that connected, then the other saved
cars' adapters, most recently used first. Each adapter once (two cars can share one), and only those
it can reach now: for a Bluetooth adapter, Bluetooth is on and permitted and the adapter is still
paired; for a USB cable, it's plugged in (and also when one of these cables is plugged in later while
the app is open); or for a Wi-Fi adapter, the phone is
on a Wi-Fi without internet whose addresses include the adapter's, like an adapter's own (so
normally not on home Wi-Fi, and not on the emulator, whose Wi-Fi has internet; a home router on
the adapter's subnet, e.g. 192.168.0.x, can still get one quiet attempt in the seconds before Android has checked its internet).
It tries at most 3, one after the other, stopping at the first that connects, and starts no new one
once 45 s have passed. You'll see the usual CONNECTING → CONNECTED callbacks; while it moves to the
next adapter the state stays CONNECTING (`onStateChanged(CONNECTING, null)` may come again). Which car
it is then follows the usual rules (Saved cars, below): an adapter that belongs to another saved car
doesn't make that car the current one by itself. If every attempt fails (for example, the phone is
away from the car), there is **no** `onConnectFailed`:
the state goes back to OFFLINE with one `detail` starting "Couldn't connect automatically:"
(`AutoConnect.FAILURE_PREFIX`) plus the last adapter's plain reason (the same sentences as `onConnectFailed`),
then a sentence naming the adapters tried when there were several ("Couldn't connect automatically: The phone
couldn't reach the adapter over Bluetooth. Is it plugged in…? Tried OBDII and Vgate."). The UI should show that
detail as is, since nothing else tells the user. Away from the car,
each attempt can take 20–40 s; `disconnect()` cancels it straight away, between adapters too (so does
picking another adapter or the demo), so offer a Cancel while CONNECTING. `lastAdapterName()` (null =
none yet) and `forgetAdapter()` are for a settings row. `forgetAdapter()` forgets the last adapter and
stops auto-connect to every saved car's adapter until each connects again (so auto-connect waits for
the next successful connection, as before); the cars keep their adapter, since it's how a car without
a VIN is recognised. `carAdapterName(car)` names a car's adapter for My cars (#52): "OBDII",
"IOS-Vlink (Bluetooth LE)", "Wi-Fi adapter 192.168.0.10:35000"; null = the car has no adapter yet (saved
by hand and never connected). An adapter that never connected on this phone (a car from a backup) gets
a plain name ("USB adapter", "Bluetooth adapter 00:1D:…", or its paired name). A car's adapter changes
when the car is connected through another one. These and `autoConnect` throw if used before
`attach()`. The whole detail is plain user copy; the technical detail is in the adapter log.
The demo car is never remembered.

**Wi-Fi adapters:** `ObdController.connectWifi(address: WifiAddress)`. The user first joins the
adapter's Wi-Fi in Android's settings (the app doesn't switch networks). Most adapters are at
`WifiAddress.DEFAULT` (192.168.0.10:35000); for a typed address use `WifiAddress.parse(text)`
(null = not a usable address; IPv4 only, no names; no port means 35000), and `toString()` to show
one. Connecting while another adapter is open closes that one first: the UI briefly gets
`onStateChanged(OFFLINE, "Switching adapter")` before CONNECTING, which isn't an error. After that it's
the same as Bluetooth: CONNECTING → CONNECTED, `onConnectFailed(reason)` (it says to check the
phone is on the adapter's Wi-Fi), automatic reconnect, auto-connect on launch, and
`lastAdapterName()` reads "Wi-Fi adapter 192.168.0.10:35000". No Bluetooth permission is needed
for it. The developer menu has "Connect to a Wi-Fi adapter…" until the picker offers it.

**USB adapters:** a cable with a USB plug, through a USB-OTG adapter. `ObdController.usbAdapters(ctx)`
lists the ones plugged in now (`UsbFound`: `device`, `name`, e.g. "OBDLink SX (USB)" or "USB adapter
(CH340)"); empty when none is, or the phone can't host USB. Listing needs no permission. Then
`connectUsb(found.device)`: Android asks the user to let the app use the cable (each time it's plugged
in, unless they ticked "always" when Android offered to open the app for it, which plugging it in does),
then the usual CONNECTING → CONNECTED, or `onConnectFailed(reason)` with a sentence ("The app wasn't
allowed to use the USB adapter.", "The USB device didn't answer like an OBD adapter at any speed…").
The app finds the cable's serial speed by itself (a second or two). No Bluetooth permission is needed.
Pulling the cable out disconnects with the detail "USB adapter unplugged". Auto-connect works for it,
on launch and when the remembered cable is plugged in while the app is open. Two cables of the same
model count as the same adapter. The manifest makes Android offer to open the app when one is plugged
in; the activity is `singleTop`, so that doesn't open it twice. The developer menu has "Connect to a
USB adapter…" until the picker offers it (#54).

**Bluetooth LE adapters:** they aren't paired, so the picker scans for them. Ask for
`ObdController.bleScanPermissions()` first (`hasBleScanPermissions(ctx)`): nearby devices on
Android 12+, location on older phones, which also need location switched on. Then
`startBleScan(onFound = { list -> … }, onDone = { … })` returns null if it started, or a
`BleScanProblem`: NO_BLUETOOTH, BLUETOOTH_OFF, NO_PERMISSION, LOCATION_OFF (Android 11 and older
find nothing with location off) or TOO_SOON (Android allows 5 scans in 30 s and silently finds
nothing for more, so say "wait a moment"). `onFound` gets the whole list each
time it changes (`BleFound`: `device`, `name`, `rssi`, `likelyAdapter` = the name looks like an OBD
adapter; those come first, then the strongest signal), `onDone` when the 10 s scan ends. Both arrive
on the main thread. Call `stopBleScan()` when the list closes; connecting stops it too. Then
`connectBle(found.device, found.name)` (the name is what it's remembered under): the usual CONNECTING → CONNECTED, `onConnectFailed(reason)` (plain sentences, e.g.
"This Bluetooth LE device isn't an OBD adapter" or "Couldn't reach the Bluetooth LE adapter. Is it
plugged in…"), reconnect after a dropout and auto-connect on launch.
`lastAdapterName()` reads e.g. "IOS-Vlink (Bluetooth LE)". The developer menu has "Scan for
Bluetooth LE adapters…" until the picker offers it.

**Driving alerts:** `Session.alerts: List<Alert>`, active right now, newest first (empty = none;
cleared when the drive ends) → `onAlertsChanged()` whenever one starts, changes or ends. `Alert` has
`kind` (`AlertKind`: COOLANT_HOT, OIL_HOT, BATTERY_NOT_CHARGING, BATTERY_OVERCHARGING,
CHECK_ENGINE, NEW_CODE), `critical` (true = red, stop soon; false = amber), `title` and `message`
(plain sentences you can show as they are; a code alert's message lists one "P0302: description"
per line) and `raisedAtMs`. Each one is also posted as a phone notification (works with the screen
off; needs the Android 13+ notification permission). `dismissAlert(kind)` removes it and its
notification; it comes back only if the problem stops and starts again. A code alert also starts
a full code scan by itself, so `onScanRunning`, `onCodesChanged` and `onHistoryChanged` follow.
Value alerts end by themselves once the reading is back to normal (battery ones only while the
engine runs, or for a hybrid or electric car also while driving above 5 km/h: its 12 V battery is charged
from the high-voltage battery whenever the car is on, engine or not, so `BATTERY_NOT_CHARGING` is judged
then too, titled "12V battery isn't charging"; a parked electric car isn't judged, since standard OBD can't
tell "ready" from switched on); code alerts end when codes are cleared. Alerts survive an automatic reconnect and
are cleared on disconnect, when that reconnect fails, and when a new connection is started. They are checked only while live data is on (they need the readings).
The scan a code alert starts pauses live values for a few seconds (longer on pre-2008 cars).

**Progress and messages:** `onScanRunning`, `onEcuReadRunning`, `onCodesCleared(ok, reply)`,
`onMessage(text)` (short notices such as "a laptop is using the adapter").

`Session.onLog` and `Session.onBridge` belong to `ObdController`. Don't reassign them from UI code.

If you need something that isn't here (a history of values for graphs, units in °F, a list of
which module answered…), ask the owner for it instead of computing it from raw replies.

---

## Known UI issues (to fix)

None open. (The adapter log screen that jumped while live data ran was fixed in PR #11; the
blurry vehicle pictures in PR #80.)

---

## Git workflow

- Branch from `main` as `ui/<short-description>`; open a PR into `main`. Don't push to `main`
  directly.
- Keep UI PRs free of changes to functionality-owned files. If one is unavoidable, put it in a
  separate commit and call it out in the PR description.
- PR description: what changed, screenshots in light and dark, and confirmation that demo mode
  was tested on every tab.
