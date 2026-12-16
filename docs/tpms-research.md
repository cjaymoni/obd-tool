# Tyre pressure (TPMS): where the data is, and what can be built (issue #103)

Research notes, December 2026. "Confirmed" below means a primary or recorded source says so; it does not mean
the app has seen it on a real car. Nothing here has been tried on a car yet. Forum posts are listed as
candidates to check, not as facts.

## Sources

| Short name | What it is | Why it's trusted (or not) |
|---|---|---|
| **J2012 (2007)** | SAE J2012, revised Dec 2007, as uploaded to SlideShare ("SAE DTC definitions J2012 revised Dec2007") | The standard itself, an old revision. Its chassis table C1 has C0077, C0078 and C0083 and says C0xxx is "ISO/SAE controlled", C1xxx–C2xxx "manufacturer controlled". The current revision (J2012-DA) is paywalled and wasn't read. |
| **GM Volt SM** | Chevrolet Volt service manual, Tire Pressure Monitoring section (tis-volt.by/volt2/sm/part26.htm) | Maker service information. Lists the DTCs, which computer sets them (BCM), and the scan-tool data (pressure per wheel, sensor mode, battery). |
| **Saab WIS** | Saab 9-5 (2010–2011) and 9-4X service pages for C0750–C0765 and C0775 (saabwisonline.com) | Maker service information (GM-era Saab), agrees with the Volt manual. |
| **OBDb** | github.com/OBDb, per-model `signalsets/v3/default.json` (CC BY-SA 4.0), read 16 Dec 2026: Ford-F-150 (61c816c), Ford-Focus (cf3e287), Ford-Mustang-Mach-E, Ford-Taurus, Ford-E-Series, Kia (d589879), Hyundai-Veloster (22a1ddb), Kia-Stonic, Toyota-RAV4 (7121ec2), Toyota-Prius, Toyota-Tacoma | A crowd-sourced database of manufacturer requests built from recordings of real cars. Better than a forum post (each entry is a request and reply layout others have reused), but not maker documentation; entries marked `"dbg": true` are still being checked. Licence: anything copied from it must credit OBDb and be shared alike, so the app should cite it, not copy tables. |
| **evDash** | github.com/nickn17/evDash (CarKiaEniro.cpp, CarHyundaiIoniq.cpp, CarHyundaiEgmp.cpp, CarKiaEV9.cpp) | Open-source dashboard used on many Hyundai/Kia EVs; independent of OBDb. Sends 22 C00B to 7A0 for "tire pressure/temp". |
| **Theengs** | github.com/theengs/decoder, `src/devices/TPMS_json.h`, `TPMSBR_json.h` and their docs pages (GPL-3.0) | Open-source BLE advertisement decoder used by OpenMQTTGateway and Home Assistant. Reverse-engineered, not a maker's spec. GPL: read for the layout, don't copy code. |
| **TPMS-advanced** | github.com/VincentMasselis/TPMS-advanced | Open-source Android app for BLE valve-cap sensors (Sysgration, Pecham, Bekubee). |
| Code-list sites | obd-codes.com, crypton.co.za, repairpal.com, ucode.neocities.org, openlaborproject.com | Secondary. Used only where nothing better was found, and said so. |
| Forums | clublexus.com thread 885827 (Torque custom PIDs for TPMS), ford-trucks.com 1615566 | Candidates only. |

## Codes: which mean "tyres" on every make

A code's meaning is only the same on every make in the ranges SAE controls: C0xxx and U0xxx. A maker's own
tyre codes (Toyota C2111–C2125 and C2177 per its TPMS bulletins and Modern Tire Dealer's Highlander notes,
Chrysler C1501 per the Wrangler JK service pages, Ford B1182 per a ford-trucks.com post) mean other things on other makes, so the app
can't put them under tyres from the code alone. They still show, under the computer that sent them.

| Code | Meaning | Source | In `Dtc.System.isTyreCode` |
|---|---|---|---|
| C0077 | Low tire pressure (subfault) | J2012 (2007) table C1. Chrysler's wireless control module uses it too (Jeep Wrangler JK service page). | yes |
| C0078 | Tire diameter (subfault) | J2012 (2007) | **no**: a wrong tyre size for the ABS's wheel-speed sums, not tyre pressure. It stays under the ABS. |
| C0083 | Tire pressure monitor malfunction indicator (subfault) | J2012 (2007) | yes |
| C0750, C0755, C0760, C0765 | Left front, right front, left rear, right rear tire pressure sensor (failure types 03 low voltage, 29 too few pulses, 39 internal) | GM Volt SM, Saab WIS: set by the BCM | yes |
| C0775 | Tire pressure monitoring system sensors malfunction: sensor IDs not learned | GM Volt SM, Saab WIS | yes |
| C0751–C0774 (the rest) | Not found in a primary source. One aftermarket bulletin (Bartec RP-561-012) gives C0751 "reception failure"; one code list says reserved. | | **no**: only codes a source names |
| U0127 | Lost communication with tire pressure monitor module | Lexus LS 460, Chrysler 300 and Ram service code charts (manuals.autorepairshq.com); Audi bulletins (U012700) | yes |
| U0430 | Invalid data received from tire pressure monitor module | Code-list sites only (repairpal.com, ucode.neocities.org). openlaborproject.com gives U0428 instead; U0428 is usually listed as the steering angle sensor. | yes, the weakest entry: drop it if J2012-DA says otherwise |

The C0750 block is GM's use of an SAE-controlled range. The wheel order (C0750 left front…) is GM's; the
descriptions in `DtcDescriptions` say "on GM cars" for that reason.

## Per make: where the tyre data lives

### Ford / Lincoln

- **Where:** the body computer (BCM, request 726, reply 72E), already in `MAKER_COMPUTERS`. The sensors talk
  to a receiver (RTM) that passes the data to the BCM over LIN; "All TPMS functions are controlled by the BCM"
  (Modern Tire Dealer, "TPMS: 2023 Ford F-150", which also says clearing the data resets "the tire pressure
  DID's" to 1033 kPa: a reading of 1033 kPa means "no reading", not a real pressure). So Ford tyre codes already come back from the body computer
  read, and the standard ones now go under tyres. No new computer was added.
- **Pressures by UDS 22:** OBDb (F-150 from 2009, Focus, Taurus from 2013, E-Series, Mach-E) reads DIDs
  **2813, 2814, 2815, 2816** (front left, front right, rear right outer, rear left outer) and **2817, 2818**
  (rear inner, dual rear wheels) from 726, and **280B** tyre temperature. The Club Lexus thread's Focus RS
  example uses the same request (726, 22 2813). Two independent sources, but neither is Ford's.
- **Warning light:** OBDb reads DID **61A5** from the instrument cluster (720 → 728) as "Tire pressure
  warning". The 2019 Ranger workshop manual (204-04B, Diagnosis and Testing, unverified copy on
  servicemanuals-backend.fly.storage.tigris.dev) names a `TPMS_STATUS` PID in the BCM that reads LOW when a
  sensor reports low.
- **Not Ford-built-in-Europe:** WF0 VINs aren't treated as Ford by the app at all (see CLAUDE.md), and many
  European Fords use an indirect system (below); unverified.

### Hyundai / Kia

- **Where:** two places, depending on the car.
  - The body computer (7A0 → 7A8), already listed: DID **C00B** (pressure, temperature and an alert flag per
    wheel) and **C002** (the four sensor IDs). OBDb (Kia, Hyundai-Veloster) and evDash (Kona, Niro, Ioniq,
    E-GMP cars, EV9) agree on the request.
  - A tyre computer of its own at **7D6 → 7DE**: OBDb's Kia and Hyundai-Veloster sets read pressures and
    temperatures there with the older request **21 06** (marked `dbg`, still being checked). **Not added** to `MAKER_COMPUTERS`
    yet: on every car without it (most newer ones) the read would list "Tyres (TPMS): no answer" and the check
    summary would say the tyres couldn't be read, though their codes came back from the BCM. It answers in
    KWP2000 style, so it may refuse UDS 19 anyway. Add it once a real car shows it answering.
- **Indirect:** OBDb's Kia-Stonic (a Europe-only model) reads tyre "deflation odometer" history from the ABS
  (7D1, DID C104), alongside wheel speeds: an ABS-based system with no pressures.

### Toyota / Lexus

- **Where:** a tyre pressure warning ECU of its own. OBDb (RAV4, Prius, Tacoma) reaches it at request **750
  with extended address 2A** (reply 758, also extended): 21 30 and 22 1005 pressures, 21 16 and 22 1004
  temperatures, 22 2021 which sensor is on which wheel. A Lexus ES service-manual excerpt posted on Club Lexus
  (attachment 404739, "2007 TPMS not functioning") says the codes are stored in the tire pressure warning ECU
  and read with Techstream through the DLC3.
- **Not added:** `AllComputers` only does normal 11-bit addressing (reply = request + 8). Extended addressing
  needs `ATCEA2A` and its own flow control, like Toyota's body computer; not yet. So Toyota tyre codes don't
  show today, and Toyota's tyre codes are maker codes (C21xx) anyway, so they'd show under the tyre
  computer's own system once it's reachable.
- The Club Lexus thread's ScanGauge strings (header 822 / "AF", 21 38) didn't work for the people who tried
  them; ignore.

### Makes the app doesn't reach yet

GM (replies not at request + 8; TPMS in the BCM per the Volt manual), VW group (indirect on many European
cars), Nissan, BMW and Mercedes (extended addressing). Nothing added.

## Indirect (wheel-speed) systems

Many European cars (and some Asian ones sold there) have no sensor in the wheel: the ABS notices a tyre turning
faster than the others. These give a warning light and codes, never pressures. The app can only say "this car
works out low tyres from wheel speeds and doesn't report pressures". There's no standard way to tell the two
kinds apart over OBD; the honest test is whether a pressure read answers.

## Bluetooth valve-cap sensors

Cheap caps that replace the valve cap and broadcast over BLE (no pairing, no adapter needed). None of the
makers publishes the format; everything below is reverse-engineered.

| Kind | How to spot it | Layout (from Theengs) |
|---|---|---|
| "TPMS" caps (the common Aliexpress kind, sold under many names; also what TPMS-advanced reads, made by Sysgration, Pecham, Bekubee) | Name starts `TPMS` (e.g. `TPMS1_xxxxxx`), 18 bytes of manufacturer data, the sensor's address repeated inside | Sensor number in the first bytes; pressure 4 bytes little-endian in Pa (÷100000 = bar); temperature 4 bytes little-endian in 0.01 °C; battery 1 byte %; an alarm bit |
| "BR" caps | Name starts `BR`, 7 bytes of manufacturer data | Voltage 1 byte (÷10 V), temperature 1 byte °C, pressure 2 bytes ((x ÷ 10 − 14.5) ÷ 14.5 bar: an absolute reading in psi turned into gauge bar) |
| Tesla-protocol sensors (Tesla, Autel MX-Sensor BLE and copies) | Sensors inside the wheel, not caps | A different protocol; see github.com/anufryieu/tesla-tpms-ble. Out of scope. |

Open questions before building: whether "TPMS" caps report gauge or absolute pressure (Theengs just divides);
how each cap is matched to a wheel (the user has to say which is which, by the sensor number or address); and
battery use from scanning in the background (Android's scan limits apply, see `BleUart`).

## What was built for #103 now

- `Dtc.System.TYRES` ("Tyres (TPMS)") and `Dtc.System.isTyreCode` / `forCode`: the standard tyre codes above
  go under tyres whichever computer outside the engine range sent them (`AllComputers` codes only; the engine
  range's and the emissions scan's keep their computer's system, so a gearbox code stays with the gearbox).
- Generic descriptions for those codes in `DtcDescriptions`, with plain titles.
- No new computer: Ford's and newer Hyundai/Kias' tyre data is in the body computer, already asked; Hyundai/Kia's
  7D6 is unconfirmed and Toyota's needs extended addressing.
- The demo car's ABS reports pending **C0077** (low tyre pressure), so the tyres group shows in "codes from
  every computer".

No pressure DIDs are in the code.

## Recommendation: what next

1. **Ford pressures first.** Ford's tyre data is on a computer the app already reaches with normal addressing
   (726), and the DIDs (2813–2818, 280B, plus 61A5 on 720 for the light) come from two independent sources.
   Before decoding, run `MakerProbe` against 726 on one real Ford (it needs a target besides engine and
   gearbox) and check the replies against a tyre gauge, cold. OBDb's scaling must be confirmed, not copied.
2. **Hyundai/Kia second:** 7A0 22 C00B on a real car, again checked against a gauge; then find out what the
   7D6 computer says to UDS 19 and to 21 06 on a car that has it.
3. **Agree the data shape and callback with the UI developer** (per wheel: pressure kPa, temperature °C,
   battery low, status OK / LOW / VERY_LOW / NO_SIGNAL / FAULT, each nullable; warning light; source car or
   caps; one `ObdView` callback) before any of it reaches a screen. That's an `ObdView` change, so it needs
   their agreement first.
4. **Toyota** needs extended addressing in `AllComputers` (and its own flow control) before anything else;
   do it together with Toyota's body computer.
5. **Valve caps** last, starting with the "TPMS" kind, with a real cap on the desk to settle gauge vs absolute.
6. **Confirm U0430, and whether C0751–C0774 mean anything,** against J2012-DA if anyone can get a copy.

**Needs a real car with MakerProbe:** every pressure DID above (Ford 726, Hyundai/Kia 7A0 and 7D6, Toyota 750/2A
once reachable), whether each answers in the default session or needs an extended one (10 03, which the app
doesn't open), the update rate (evDash and an n-cars.net post say Hyundai/Kia refreshes C00B about every 5 s),
and what a car with an indirect system answers (nothing, or a refusal).
