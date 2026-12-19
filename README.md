# mobilemek: an Android app for ELM327 Bluetooth adapters

This app connects to a Bluetooth Classic ELM327 adapter (the blue and orange "ELM 327 Interface" dongle) and lets you:

- **Read fault codes**: stored and pending codes, each with a short description
- **Clear fault codes**: turns off the check-engine light, after asking you to confirm
- **See the check-engine light status** and how many codes are stored
- **Watch live data**: RPM, speed, coolant temperature, engine load, throttle, intake temperature, MAP, MAF, timing, fuel trims, fuel level, oil temperature and more. The app only shows values your car actually supports.
- **Read vehicle info**: VIN, battery voltage, adapter version and OBD protocol
- **View the adapter log**: the raw commands and replies, which helps with troubleshooting
- **Share the adapter with a laptop** over Wi-Fi (see Wi-Fi bridge below)
- **Demo mode** with a simulated car, light and dark themes

It uses only the Android framework, with no third-party libraries. It runs on Android 8.0 or newer.

## Build and install

1. Install **Android Studio** (free) on a Windows, Mac or Linux computer.
2. Unzip this folder, then choose **File → Open** and select the `ObdReader` folder.
   Let Gradle sync. The first sync downloads Gradle and the Android SDK, which takes a few minutes.
3. On your phone, turn on **Developer options**: go to Settings → About phone and tap *Build number* 7 times. Then turn on **USB debugging**.
4. Plug the phone into the computer with a USB cable, select it in the device dropdown and press **Run ▶**.

To get an APK file you can copy to your phone instead, choose **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
The file is created at `app/build/outputs/apk/debug/app-debug.apk`.

## Using it

1. Plug the adapter into the car's OBD-II port, which is under the dashboard on the driver's side. Turn the ignition **ON**.
2. In the phone's Bluetooth settings, pair with **OBDII**. The PIN is usually `1234` or `0000`.
3. Open the app, tap **Connect** and pick the adapter. The first connection can take up to 15 seconds while the adapter detects your car's protocol.
4. Tap **Read codes**, or tap **Start** under Live data.

## Wi-Fi bridge (phone → laptop)

The **Bridge** tab turns the phone into a Wi-Fi ELM327: the phone stays connected to the adapter
over Bluetooth, and a laptop connects to the phone on **port 35000**.

1. Connect the app to the adapter (or demo mode).
2. Put the laptop on the same Wi-Fi as the phone, or on the phone's hotspot.
3. Open the **Bridge** tab and tap **Start bridge**. It shows the phone's address.
4. On the laptop, point any software that supports Wi-Fi ELM327 adapters at that address and port 35000.

Quick test from the Mac's Terminal:

```
cd ~/Documents/ObdReader
python3 tools/bridge_test.py <phone-ip>          # adapter info, RPM, speed, coolant, codes
python3 tools/bridge_test.py <phone-ip> --live   # stream values
```

With the python-OBD library: `obd.OBD("socket://<phone-ip>:35000")`.

While a laptop is connected, the app pauses its own live data so the two don't clash. When the
laptop disconnects, the app resets the adapter's output format and resumes. Keep the app open on screen
during a session.

## Troubleshooting

| Problem | Fix |
|---|---|
| "The adapter answered, but the car didn't" (the adapter log shows `UNABLE TO CONNECT` or `NO DATA`) | Turn the ignition fully on, or start the engine. Unplug the adapter, wait 5 s and plug it back in. |
| Connection fails immediately | Close other OBD apps (Torque, Car Scanner). Only one app can use the adapter at a time. |
| Some live values show "—" | Your car doesn't report that value. This is normal. |
| Codes won't clear | Have the ignition ON and the engine OFF. Some cars refuse to clear codes while the engine is running. |
| Doesn't work on iPhone | This adapter type uses Bluetooth Classic, which iOS does not allow apps to use. Android only. |

## Code layout

- `Elm327Connection.kt`: Bluetooth socket, ELM327 setup commands (`ATZ`, `ATE0`, `ATSP0`…) and reading replies up to the `>` prompt. Includes a workaround for clone adapters.
- `ObdParser.kt`: decodes replies (no Android code, so it's easy to test): mode 01 values, supported-PID bitmasks, trouble codes (CAN and older protocols), VIN. It also holds the list of live PIDs and their formulas.
- `DtcDescriptions.kt`: descriptions of common trouble codes.
- `MainActivity.kt`: the screen. It sends every adapter command from one background thread, so commands never overlap.

To add another live value, add a line to `Pids.LIVE` in `ObdParser.kt` with the PID number, label, unit and formula from the
[OBD-II PID list](https://en.wikipedia.org/wiki/OBD-II_PIDs).

## License

mobilemek is released under the [MIT License](LICENSE). The Manrope font ships under its own licence, the SIL Open Font
License (`app/src/main/assets/licenses/Manrope-OFL.txt`).
The maker fault-code meanings in `maker-codes/*.csv` come from third-party sites and aren't covered by the MIT License;
see `maker-codes/README.md`.
