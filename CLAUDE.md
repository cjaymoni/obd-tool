# OBD Reader — guide for agents working on the UI

Android app (Kotlin) that talks to an ELM327 OBD-II adapter over Bluetooth Classic and shows
live engine data, fault codes, freeze frame, readiness monitors and vehicle info. It can also
share the adapter with a laptop over Wi-Fi (the "bridge").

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
- AGP 8.13.2, Gradle 8.13, Kotlin 2.0.21, `compileSdk`/`targetSdk` 35, `minSdk` 26.
- **No third-party libraries and no AndroidX** at the moment: plain `android.app.Activity`,
  framework widgets, `Theme.Material`. Adding AndroidX, Material Components or Jetpack Compose
  is a project decision: propose it, with the reason, before adding any dependency.
- There is no Gradle wrapper script in the repo; Android Studio uses
  `gradle/wrapper/gradle-wrapper.properties`.
- `local.properties`, `.idea/`, `.gradle/` and `build/` are git-ignored. Never commit them.

### Testing the UI without a car

Use **Connect adapter → Demo mode (simulated car)**. `DemoLink` simulates a car doing a
drive loop, including 3 fault codes (2 stored, 1 pending), a freeze frame, readiness monitors
with one incomplete, VIN, calibration ID and computer name, and a second module that answers
some requests with `FF` filler like the owner's real car. Every screen can be exercised this way.

Check every UI change in:
- **Light and dark** (header theme button → Light / Dark / System default). Switching themes
  recreates the Activity while connected; the connection and data must survive.
- **Offline, Connecting, Connected (real) and Demo** states.
- A small phone screen (about 360 dp wide) with large system font size.
- Android 15+ edge-to-edge (the emulator image is API 37) and an older API if possible.

The app is portrait-only (`screenOrientation="portrait"` in the manifest).

---

## Files: who owns what

### UI-owned (change freely)
```
app/src/main/res/layout/activity_main.xml       whole screen: header, tabs, 5 pages
app/src/main/res/values/colors.xml              LIGHT theme colour tokens
app/src/main/res/values-night/colors.xml        DARK theme colour tokens (same names)
app/src/main/res/values/themes.xml              light theme (+ values-v27 for nav bar icons)
app/src/main/res/values-night/themes.xml        dark theme
app/src/main/res/values/styles.xml              Btn.*, Tab, Card, Label text/button styles
app/src/main/res/values/strings.xml
app/src/main/res/drawable/*                     backgrounds, icons, launcher icon
app/src/main/java/com/obdreader/app/GaugeView.kt     GaugeView (dial) and BarView (tile bar)
app/src/main/java/com/obdreader/app/MainActivity.kt  the screen: views, rendering, dialogs, theme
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
  `connectDemo()`, `connectBluetooth(device)`, `disconnect()`, `toggleLive()`, `scanCodes()`,
  `clearCodes()`, `refreshVehicleInfo()`, `readEcuIds()`, `toggleBridge()`,
  plus helpers for the device picker: `bluetoothPermissions()`, `hasBluetoothPermissions(ctx)`,
  `pairedAdapters(ctx)` (→ `Paired.NoBluetooth` / `BluetoothOff` / `Devices(list)`),
  `deviceName(device)`. Read `ObdController.state` and `ObdController.isLive`.
- The screen implements **`ObdView`** and calls `ObdController.attach(this)` in `onCreate`,
  `detach(this)` in `onDestroy`, and `shutdown()` in `onDestroy` only when
  `!isChangingConfigurations` (the app is really closing; a theme change must not drop the
  connection). Every `ObdView` callback has an empty default, arrives on the main thread, and
  says *what* changed. Read the data from `Session` (see the contract below).
- After `attach`, redraw everything from current state (`renderAll()` does this), because a
  screen rebuilt mid-session receives no replay of earlier callbacks.
- `ObdView.kt` is the only file both sides depend on. To add or change a callback, agree with
  the owner first and make that change in its own commit.

### Functionality-owned (do not edit)
```
ObdController.kt      connect/disconnect, auto-reconnect, live polling, codes, freeze frame,
                      vehicle info, VIN/IDs, bridge start/stop; calls ObdView callbacks
Elm327Connection.kt   Bluetooth socket, ELM327 init and command/reply I/O
ObdParser.kt          reply cleaning, data extraction (FF-filler handling), DTC/VIN/ASCII parsing
PidTable.kt           Pids (all live values + formulas), InfoPids, Readiness decoding
DemoLink.kt           ObdLink interface + simulated car
BridgeServer.kt       Wi-Fi bridge (TCP 35000)
Session.kt            state that survives Activity recreation
DtcDescriptions.kt    fault-code descriptions
AndroidManifest.xml   permissions (UI may only touch label/icon/theme attributes)
tools/                laptop-side scripts
```

---

## Rules the UI must keep

1. **The UI never talks to the adapter.** No `ObdLink.send`, no `Session.worker`, no
   `ObdParser` calls from UI code. Call `ObdController` and react to `ObdView` callbacks.
   Don't write to `Session` fields either (except `Session.tab`, the selected tab).
2. **No hard-coded colours.** Use `@color/…` / `getColor(R.color.…)` tokens so light and dark
   both work. A new token must be added to **both** `values/colors.xml` and
   `values-night/colors.xml`. Custom views read colours with `context.getColor(...)` (see
   `GaugeView`). Current tokens: `bg surface surface2 stroke text muted accent blue green red
   amber tabs_bg tab_selected gauge_track gauge_red gauge_tick btn_outline_stroke danger_bg
   danger_stroke terminal_bg terminal_text`.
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
7. Portrait only, minSdk 26: no APIs above 26 without a `Build.VERSION.SDK_INT` check.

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

**Connection:** `ObdController.state` (OFFLINE / CONNECTING / CONNECTED; changes arrive via
`onStateChanged(state, detail)`, and connection errors via `onConnectFailed(reason)`),
`ObdController.isLive`, `Session.isDemo`,
`Session.link?.elmVersion`, `Session.link?.protocol` (→ `protocolName()`),
`Session.liveOn`, `Session.bridgeBusy` (a laptop is using the adapter, so live data is paused).

**Codes tab:** `Session.mil: Triple<Boolean?, Int, Int>` (check-engine light on? / stored count /
pending count; `null` = unknown), `Session.codes: Pair<stored, pending>?` (`null` = not
scanned yet), `Session.permanent: List<String>`, `DtcDescriptions.describe(code)`.
`Session.freeze: Pair<String?, List<Pair<label, value>>>?`: the code that triggered it plus
label/value rows; `null` = not read yet; empty = car has none.

**Vehicle tab:** `Session.vin`, `Session.battery` (text like "13.6V"), `Session.info:
List<Pair<label, value>>` (fuel system, OBD standard, fuel type, O2 sensors…),
`Session.readiness: Pair<diesel: Boolean, List<Readiness.Monitor>>?` (each monitor COMPLETE /
INCOMPLETE / NOT_SUPPORTED), `Session.ecu: List<Pair<label, value>>` (calibration ID, computer
name), `Session.supported` (all supported PID numbers).

**Bridge tab:** `Session.bridge` (`isRunning`, `clientAddress`, `commandCount`, `error`),
`BridgeServer.localAddresses()` → `(label, ip)`, `BridgeServer.DEFAULT_PORT`.

**Log tab:** `Session.logText()`; new lines → `onLogChanged()`.

**Progress and messages:** `onScanRunning`, `onEcuReadRunning`, `onCodesCleared(ok, reply)`,
`onMessage(text)` (short notices such as "a laptop is using the adapter").

`Session.onLog` and `Session.onBridge` belong to `ObdController`. Don't reassign them from UI code.

If you need something that isn't here (a history of values for graphs, units in °F, a list of
which module answered…), ask the owner for it instead of computing it from raw replies.

---

## Git workflow

- Branch from `main` as `ui/<short-description>`; open a PR into `main`. Don't push to `main`
  directly.
- Keep UI PRs free of changes to functionality-owned files. If one is unavoidable, put it in a
  separate commit and call it out in the PR description.
- PR description: what changed, screenshots in light and dark, and confirmation that demo mode
  was tested on every tab.
