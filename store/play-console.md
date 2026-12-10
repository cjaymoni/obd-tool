# OBD Reader: Google Play Console answers

Everything to paste or pick in Play Console, in the order the console asks for it.
The images are in `store/graphics/`.

## Links

- Privacy policy: https://langfordship.notion.site/OBD-Reader-Privacy-Policy-42fd6fc42a6780b1bf4bead6837a39a4
- Terms of use: https://langfordship.notion.site/OBD-Reader-Terms-Conditions-42fd6fc42a6780a5a085c611277c4faa

Both pages also open from the app: Profile → Privacy policy / Terms of use.

## Create app

| Field | Answer |
|---|---|
| App name | OBD Reader |
| Default language | English (United Kingdom) – en-GB |
| App or game | App |
| Free or paid | Free (you can't switch a free app to paid later) |
| Package name | com.obdreader.app (set by the first upload, can never change) |

## Store listing

**App name** (30 max): `OBD Reader`

**Short description** (80 max):

```
See what your car's warning lights mean, in plain English, with an OBD adapter.
```

**Full description** (4000 max):

```
Plug a small OBD-II adapter into your car and OBD Reader tells you what's going on, in words you don't need a mechanic to understand.

WARNING LIGHTS EXPLAINED
Tap Check my car and see every warning code your car has saved, what it means, and how urgent it is: fine to keep driving, check soon, or see a mechanic today. The app shows which part of the car each problem is in.

ALERTS WHILE YOU DRIVE
Get a warning if the engine starts to overheat, the battery stops charging, or a new fault code appears, even with the screen off.

A HISTORY TO SHOW YOUR MECHANIC
Every check is saved, so you can see what changed since last time, and spot codes that came back after being cleared. Back it up or share a report.

LIVE VIEW AND DASHBOARD
Watch speed, engine speed, temperatures, fuel, battery and every other reading your car reports, live, with a 15-minute graph. Turn on the Dashboard for a car-style instrument screen, upright or sideways.

MORE
• Battery, engine temperature and emissions readiness at a glance
• Several cars, each with its own history
• Trip computer, fuel use and the distance you can go on the fuel left
• Metric, US or UK units, light and dark themes
• For mechanics and enthusiasts: self-test results, misfire counts, freeze frame, vehicle info and the adapter log
• Try it first with the built-in demo car, no adapter needed

PRIVATE BY DESIGN
No account, no ads, no tracking. Everything stays on your phone.

WHAT YOU NEED
An ELM327-compatible OBD-II adapter (Bluetooth, Bluetooth LE or Wi-Fi), sold separately. Works with most petrol cars from 2001, diesels from 2004 and US cars from 1996.

OBD Reader helps you understand your car. It doesn't replace a mechanic: ask one before you replace parts.
```

**Graphics**

| Asset | File |
|---|---|
| App icon, 512 × 512 | `store/graphics/icon-512.png` |
| Feature graphic, 1024 × 500 | `store/graphics/feature-graphic.png` |
| Phone screenshots (upload in this order) | `store/graphics/screenshots/01-home.png` … `08-welcome.png` |

All screenshots come from the demo car, which is the app's own built-in demo.

**Store settings**

| Field | Answer |
|---|---|
| Category | Auto & Vehicles |
| Tags | Car diagnostics, Car maintenance |
| Email | your developer email (shown publicly; the policies point to it) |
| Website | optional; the Notion page works |

## App content (Policy → App content)

**Privacy policy**: the link above.

**App access**: All functionality is available without special access. Add this note for reviewers, since they won't have a car:

```
No login is needed. To try every screen without a car or adapter: open the adapter status at the top of Home ("Not connected"), then tap "No adapter yet? Try the demo car". The demo car simulates a car with warning codes, live readings and driving alerts.
```

**Ads**: No, the app has no ads.

**Content rating** (IARC questionnaire):
- Category: All other app types.
- Violence, sexuality, language, controlled substances, gambling: No to all.
- Users can talk to or share content with other users: No.
- Shares the user's location with other users: No.
- Digital purchases: No.
- Expected result: Everyone / PEGI 3.

**Target audience**: 18 and over. Not designed for children. (Choosing under-13 brings in the Families policy.)

**Data safety**:
- Does your app collect or share any of the required user data types? **No.**
  The app sends nothing about the user to the developer or anyone else. Its only internet requests download its car pictures and car makers' logos from GitHub Pages (langf00rd.github.io), and they carry no user data. The history backup and recordings leave the phone only when the user shares them through Android's share menu, which Google doesn't count as collection.
- That ends the form. It will show "No data collected" and "No data shared".

**Advertising ID**: No, the app doesn't use it.

**Government app / Financial features / Health / News**: No to each.

**Foreground service permissions** (asked because of FOREGROUND_SERVICE_CONNECTED_DEVICE):
- Task: Connected device. Keeps the connection to the user's OBD-II adapter open while the screen is off or another app is in front.
- Description:

```
OBD Reader connects to an OBD-II adapter that the user plugs into their car (Bluetooth or Wi-Fi). While connected, a foreground service keeps that connection open so the app can keep reading engine data and warn the driver about an overheating engine, a battery that isn't charging, or a new fault code, even when the screen is off. The service starts only after the user connects to an adapter, shows an ongoing notification, and stops when they disconnect.
```

- Impact if deferred or interrupted: driving alerts would stop and the adapter would disconnect.
- Video: a short screen recording on a real phone with a real adapter: connect, show the ongoing notification, turn the screen off and on, show the app still connected. Upload it to YouTube as unlisted and paste the link. The demo car doesn't start the service, so this needs a real adapter.

## Testing and release

1. Personal developer accounts made after November 2023: run a **closed test** with at least 12 testers who stay opted in for 14 days in a row. Then apply for production access from the Dashboard.
2. Upload `app/build/outputs/bundle/release/app-release.aab` to the closed-testing track.
3. Leave **Play App Signing** on (the default). Google keeps the app signing key; your file `~/.android/obd-reader-upload.jks` is only the upload key. Back it up with its password.
4. Countries: pick all, or at least where you'll support it.

**Release notes** (first release):

```
First release: check your car's warning lights in plain English, get alerts while you drive, and keep a history of every check.
```
