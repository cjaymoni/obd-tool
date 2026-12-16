# Electric and hybrid cars: what an ELM327 app can read (issue #70)

Research notes, December 2026. Every claim has a link. "Not verified" means no source was found;
it is not a guess either way. Maker-specific requests in section 3 are **candidates to verify on a
real car with MakerProbe**, never a shipped table.

Source quality, roughly best first:
- Regulations and standards excerpts (CARB, EU, Tesla's own service manual).
- Open-source code used on real cars: OVMS v3 vehicle modules ([OVMS], commit `230e2de`) and the
  WiCAN adapter's vehicle profiles ([WICAN], commit `b44b399`, community-contributed, ELM327-style
  AT commands, so close to what this app would send).
- Community PID collections for Torque Pro ([JEJU]) and small hobby projects (BETSY for Toyota).
- Forum posts: used only as pointers, never as confirmation.

---

## 1. Background

### Why pure EVs may answer few or no standard OBD-II requests

- OBD-II is an emissions rule. In the EU type-approval table, the "On-board diagnostics" row is
  "Yes" for petrol, gas, flex-fuel and diesel vehicles *including hybrids*, and blank for pure
  electric and fuel-cell vehicles (Regulation (EU) 2017/1151, Annex I, table "Application of test
  requirements for type-approval and extensions"; UK-retained copy at [EU1151-A1]). A malfunction in
  the Regulation's OBD sense is a failure "of an emission-related component" ([EU1151]).
- California's OBD II rule (13 CCR 1968.2) applies to 2004+ passenger cars, light-duty trucks and
  medium-duty vehicles, and defines "hybrid vehicle" as *including* plug-in hybrids ([CCR1968]).
  So hybrids and plug-in hybrids, which have a combustion engine, are covered and should answer the
  usual Mode 01 engine values. Its monitors are written around the combustion engine; no explicit
  battery-EV exemption was found in the part read, so "BEVs are exempt" is not verified from the
  text itself. What is documented is the practical result below.
- Tesla's own service manual: "Some Model 3 and Model Y might not have an OBD connector installed,
  as this was not mandatory for electric vehicles until 2024" ([TESLA-OBD]).
- CSS Electronics (CAN logger maker): EVs from Nissan, Hyundai and VW "support limited or no OBD2
  communication, but do respond to UDS requests" through the OBD connector ([CSS-UDS]); their 2019
  Leaf "does not support OBD2 requests" ([CSS-LEAF]). The Leaf OBD-II manual project also says the
  Leaf doesn't support standard PIDs ([LEAFOBD-ELM]).
- This is changing for new cars only: CARB's Advanced Clean Cars II (13 CCR 1962.5) requires
  standardised ZEV/PHEV data on the same connector, based on SAE J1979-3 ("ZEVonUDS"), phased in
  from 40% of model-year 2026 ZEVs and PHEVs to 100% from 2027 ([INSIDEEVS], [SOFTING]). J1979-3
  is UDS (service 0x22 with DIDs), not Mode 01; Softing's example reads battery state of health with
  `22 F4 B2` ([SOFTING]). That does not help the used-car fleet this app targets, but it is the
  future path for EVs. (The CARB regulation PDF itself could not be text-extracted here; the
  phase-in figures come from the two secondary sources.)

Not researched: Ghana has no OBD rule that was looked at; UK rules follow the retained EU text above.

### PID 0x51 (fuel type) values

Single byte A, enumerated. Values are decimal in most sources; hex added here.

| Dec | Hex | Meaning |
|---|---|---|
| 0 | 0x00 | Not available |
| 1 | 0x01 | Gasoline |
| 2 | 0x02 | Methanol |
| 3 | 0x03 | Ethanol |
| 4 | 0x04 | Diesel |
| 5 | 0x05 | LPG |
| 6 | 0x06 | CNG |
| 7 | 0x07 | Propane |
| 8 | 0x08 | **Electric** |
| 9 | 0x09 | Bifuel running gasoline |
| 10 | 0x0A | Bifuel running methanol |
| 11 | 0x0B | Bifuel running ethanol |
| 12 | 0x0C | Bifuel running LPG |
| 13 | 0x0D | Bifuel running CNG |
| 14 | 0x0E | Bifuel running propane |
| 15 | 0x0F | Bifuel running electricity |
| 16 | 0x10 | Bifuel running electric and combustion engine |
| 17 | 0x11 | Hybrid gasoline |
| 18 | 0x12 | Hybrid ethanol |
| 19 | 0x13 | Hybrid diesel |
| 20 | 0x14 | Hybrid electric |
| 21 | 0x15 | Hybrid running electric and combustion engine |
| 22 | 0x16 | Hybrid regenerative |
| 23 | 0x17 | Bifuel running diesel |

Any other value is reserved ([WIKI-PIDS], which names SAE J1979 as the basis but gives no citation
on this table). Identical tables, value for value, in the Wireshark OBD-II dissector ([WIRESHARK]),
python-OBD ([PYOBD]), SavvyCAN, scapy and the Rust `automotive_diag` crate ([AUTODIAG]); these may
all descend from the same public copy, so they confirm consistency rather than the standard.
SAE J1979 / ISO 15031-5 themselves are paywalled and were not read.

Corrections to the brief: the bifuel/hybrid block is 0x09-0x10 (bifuel) and 0x11-0x16 (hybrid),
with 0x17 bifuel diesel. 0x0F and 0x10 are *bifuel* (electricity; electric and combustion), not
hybrid. No source disagrees on any value.

**Plug-in hybrid code: none.** No source lists a separate plug-in value; the table above is the
whole defined range. A plug-in hybrid can't be told from a plain hybrid by PID 0x51. No source says
which of 0x11-0x16 a given maker actually reports, or whether hybrids report 0x01 gasoline instead:
not verified for any car.

### PID 0x5B

"Hybrid battery pack remaining life", 1 byte, `A * 100 / 255` %, range 0-100 ([WIKI-PIDS]).
Conflict in practice: WiCAN's Toyota RAV4 profile reads `015B` and labels it **SOC** with
`(B3*20)/51`, the same formula ([WICAN-RAV4]); its Chevrolet Volt profile also uses `015B` as SOC
([WICAN-VOLT]). So at least these cars seem to report charge level, not wear. Label it in the app
as charge, or neutrally, not as battery health. Not verified against J1979's own wording, and not
verified for the Prius (a search hit suggested a Prius scan log showing it, but the file couldn't be
read).

---

## 2. Popular EVs and hybrids

"Mode 01" = answers standard SAE requests at all. Hybrids are expected to (they're covered by the
OBD rules above), but per-model confirmation is listed where found.

| Car | Type | Standard Mode 01 | Battery data | Source |
|---|---|---|---|---|
| Toyota Prius gen 2/3/4, other Toyota/Lexus hybrids | HEV | Expected yes (engine car); 0x5B not verified | Maker-specific (service 21/22 on hybrid/battery ECU, see 3.5) | [CCR1968], [BETSY] |
| Toyota RAV4 (profile not split hybrid/plug-in) | HEV/PHEV | Yes, incl. 0x5B used as SOC | 0x5B; others not verified | [WICAN-RAV4] |
| Toyota Prius Prime / RAV4 plug-in | PHEV | Expected yes (engine); per-model not verified | Not verified | [CCR1968] |
| Honda Insight / Accord / CR-V hybrid | HEV | Expected yes (engine); per-model not verified | Not verified (no open source found) | [CCR1968] |
| Hyundai Ioniq hybrid | HEV | Expected yes (engine); not verified | Maker: 7E4, service 21 `2101` (SOC) | [JEJU-IONIQHEV], [WICAN-IONIQHEV] |
| Hyundai Ioniq plug-in | PHEV | Expected yes (engine); not verified | Maker: 7E4, `2101`/`2105` (SOC, SOH) | [JEJU-IONIQPHEV] |
| Hyundai Ioniq Electric (28 kWh, 2016-19) | BEV | "Limited or no" (Hyundai EVs generally) | Maker: 7E4, service 21 `2101`-`2105` | [CSS-UDS], [OVMS-IONIQ] |
| Hyundai Kona Electric | BEV | "Limited or no" | Maker: 7E4, service 22 `220101`-`220106` | [CSS-UDS], [OVMS-NIRO] |
| Kia Niro hybrid / plug-in | HEV/PHEV | Expected yes (engine); not verified | Maker: 7E4, service 21 `2101`/`2105` | [JEJU-NIROHEV], [WICAN-NIROPHEV] |
| Kia Niro EV | BEV | "Limited or no" | Maker: as Kona Electric | [CSS-UDS], [OVMS-NIRO] |
| Kia EV6 / Hyundai Ioniq 5 (and Ioniq 6 in WiCAN) | BEV | "Limited or no" | Maker: 7E4, `220101`-`220105`, `22010A`-`22010C` | [CSS-UDS], [OVMS-I5], [WICAN-I5] |
| Nissan Leaf (all) | BEV | No standard PIDs | Maker: 79B/7BB, service 21 | [CSS-LEAF], [LEAFOBD-ELM], [OVMS-LEAF] |
| Chevrolet Volt | PHEV | Yes, incl. 0x5B | Maker: 7E4/7E7, service 22 | [WICAN-VOLT] |
| Chevrolet Bolt | BEV | Not verified | Maker: 7E4, service 22 (e.g. `228334` SOC) | [WICAN-BOLT], [OVMS-BOLT] |
| BMW i3 | BEV (REx option) | Not verified | Maker: BMW extended addressing via 6F1, `22DDBC` SOC | [WICAN-I3] |
| Renault Zoe (2012-19) | BEV | Not verified | Maker: service 22 (`222002` SOC, `223206` SOH); OVMS uses 7E4/7EC | [WICAN-ZOE], [OVMS-ZOE] |
| VW e-Golf | BEV | "Limited or no" (VW EVs generally) | Maker: 7E5, `22028C` SOC | [CSS-UDS], [WICAN-EGOLF] |
| VW ID.3 / ID.4 (MEB) | BEV | "Limited or no" | Maker: 29-bit CAN, e.g. header `FC007B`, `22028C` | [CSS-UDS], [WICAN-ID] |
| Tesla Model 3 / Y | BEV | Some cars have no OBD connector (not mandatory for EVs until 2024); where fitted, a J1962 port. Mode 01 support not verified | Not verified | [TESLA-OBD] |
| Tesla Model S / X | BEV | Not verified (OVMS uses its own "early Teslas" cable, not the OBD port) | Not verified | [OVMS-TESLAS] |
| Mitsubishi Outlander PHEV (2023+) | PHEV | Expected yes (engine); not verified | Maker: 29-bit `18DB33F1`, `2201D1` SOC | [WICAN-OUTLANDER] |
| Mitsubishi Outlander PHEV (2013-2022) | PHEV | Not verified | Not verified | none found |

Wider point: for every BEV above, battery data (SOC, SOH, cell voltages, pack temperature) is
maker-specific. Even where a BEV answers a few Mode 01 PIDs, no source shows one reporting
battery health through Mode 01.

---

## 3. Where the maker battery values live

All rows: **candidates to verify on a real car with MakerProbe.** "Service 21" = KWP-style read by
1-byte local ID (`21 xx`, positive reply `61 xx`); "service 22" = UDS read by 2-byte DID (`22 xx xx`,
reply `62 xx xx`) ([OVMS] defines `VEHICLE_POLL_TYPE_OBDIIGROUP 0x21` and `...READDATA 0x22` in
`vehicle/OVMS.V3/components/vehicle/vehicle_common.h`). Byte positions below are as the source
counts them and aren't comparable between sources without checking.

### 3.1 Hyundai Kona Electric / Kia Niro EV (64 kWh generation)

Request 7E4, reply 7EC, 11-bit CAN, service 22.

| DID | Holds (per source) | Source |
|---|---|---|
| `0101` | BMS SOC (byte/2), pack current (signed /10 A), pack voltage (/10 V), min/max and module temps (°C, signed), max cell voltage (/50 V) | [OVMS-NIRO] `kn_can_poll.cpp` `IncomingBMC` case 0x0101; [JEJU-KONA] `003_Kona&Niro_EV_BMS.csv` |
| `0102`, `0103`, `0104` | Cell voltages, 32 per page, byte × 0.02 V | [OVMS-NIRO] case 0x0102-0x0104 |
| `0105` | SOH (16-bit /10 %), displayed SOC (byte/2), cells 97-98, heater temp | [OVMS-NIRO] case 0x0105; [JEJU-KONA] |
| `0106` | polled, contents not decoded in the part read | [OVMS-NIRO] `vehicle_kianiroev.cpp` poll list |

Two SOC values exist: "BMS SOC" (0101) and "Display SOC" (0105); they differ ([JEJU-KONA] names
both). WiCAN's Niro EV profile agrees on 7E4 + `220101` (SOC, current, voltage, temps) and `220105`
(SOH, display SOC) ([WICAN-NIRO]). OVMS registers this module as "Kia Niro / Hyundai Kona EV".

### 3.2 Kia EV6 / Hyundai Ioniq 5 (E-GMP)

7E4/7EC, service 22. OVMS registers it as "Hyundai Ioniq 5 EV/KIA EV6" ([OVMS-I5]).

| DID | Holds | Source |
|---|---|---|
| `0101` | BMS SOC (byte/2), current, voltage, relay, temps | [OVMS-I5] `hif_can_poll.cpp` `IncomingBMC_Full` case 0x0101 |
| `0102`-`0104`, `010A`-`010C` | Cell voltages (six pages; the pack has more cells than the Kona's) | [OVMS-I5] poll list `vehicle_hyundai_ioniq5.cpp` lines ~89-96 |
| `0105` | SOH (16-bit /10 %), display SOC (byte/2), more module temps | [OVMS-I5] case 0x0105 |

CSS Electronics shows the EV6 answering 7E4 `22 01 01` on 7EC with SOC ([CSS-UDS]). WiCAN's EV6
profile simply reuses its Ioniq 5/6 profile ([WICAN-I5]).

### 3.3 Hyundai Ioniq (2016-2019) and Kia Niro hybrids/plug-ins

Older Hyundai/Kia BMS: 7E4/7EC, **service 21**, groups `01`-`05`.

| Request | Holds | Source |
|---|---|---|
| `2101` | BMS SOC (byte/2), current, voltage, module temps | [OVMS-IONIQ] `vehicle_hyundai_ioniqvfl.cpp` (Ioniq Electric); [JEJU-IONIQEV]; [JEJU-IONIQHEV] |
| `2102`-`2104` | Cell voltages 1-96, byte × 0.02 V | [OVMS-IONIQ] |
| `2105` | SOH (16-bit /10 %), display SOC | [OVMS-IONIQ]; [JEJU-IONIQPHEV]; [WICAN-NIROPHEV] |

WiCAN's Ioniq hybrid profile sets explicit flow control (`ATFCSH7E4;ATFCSD300000;ATFCSM1`)
([WICAN-IONIQHEV]); its Kona and Ioniq EV profiles don't. Whether hybrids give SOH in `2105` like
the EV: JejuSoul's Ioniq PHEV list says yes; for the plain hybrids not verified.

### 3.4 Nissan Leaf

Request 79B, reply 7BB, service 21 ([OVMS-LEAF] `vehicle_nissanleaf.cpp`, `BMS_TXID 0x79B`,
`BMS_RXID 0x7BB`).

| Request | Holds | Source |
|---|---|---|
| `2101` | SOC, pack Ah, Hx, pack voltage and current. Reply length differs by generation: ZE1 (2018+) 51 bytes, earlier shorter; offsets and Hx scale differ (ZE1 /102.4, older /100) | [OVMS-LEAF] `PollReply_Battery` |
| `2102` | 96 cell voltages (2 bytes each, mV), then pack and bus voltage (/100 V) | [OVMS-LEAF] |
| `2104` | Pack temperatures (thermistor + °C pairs); 14 bytes ZE0/AZE0, 29 bytes ZE1 | [OVMS-LEAF] |
| `2106` | Cell balancing shunts | [OVMS-LEAF] |
| `2161` | SOH, ZE1 only | [OVMS-LEAF] poll list `obdii_polls_ze1` |

OVMS computes SOH on older Leafs from Ah against a configured new-car capacity, noting it "can be
read directly from the BMS (group 61) for ZE1" ([OVMS-LEAF]). WiCAN agrees on 79B/7BB and `2101`
(SOC, SOH) and `2104` (temps) ([WICAN-LEAF-AZE0], [WICAN-LEAF-ZE1]).

Two practical points, both worth testing first:
- **Flow control.** WiCAN sets `ATFCSH79B;ATFCSD300000;ATFCSM1` and `ATCRA7BB` for the Leaf
  ([WICAN-LEAF-AZE0]). The ELM327's automatic flow control would not address 79B, so without this
  the multi-frame reply may never arrive. CSS Electronics also sends its own flow control frame
  ([CSS-LEAF]).
- **Which bus.** OVMS reads the LBC on the Leaf's EV-CAN ([OVMS-LEAF-DOCS] "CAN Bus Mapping"); the
  diagnostic connector carries Car-CAN on pins 6/14 (what an ELM327 uses) and EV-CAN on 12/13
  ([LEAFOBD-PINS]). Yet CSS (2019 Leaf) and WiCAN reach 79B through the normal connector, and on ZE1
  the connector sits behind a gateway ([OVMS-LEAF-DOCS]). Whether an ordinary ELM327 on pins 6/14
  reaches the LBC on every generation is **not verified**.

### 3.5 Toyota Prius

Sources disagree on the address, and the main one is a small hobby project ([BETSY], 2-star repo,
which marks each claim "measured" on a 2009 Prius or "inferred"):

| Generation | Request | Holds | Status in source |
|---|---|---|---|
| Gen 2 (2004-09) | 7E3, `21CE` | SOC (byte/2), pack current, block voltages | measured |
| Gen 2 | 7E3, `21CF` | 12 V, charge/discharge limits, delta SOC, battery temps TB1-TB3 | measured |
| Gen 2 | 7E3, `21D0` | Block internal resistance | measured |
| Gen 3 (2010-15) | 7E2, `2181` (blocks), `2195` (resistance) | | inferred |
| Gen 4 (2016+) | 7D2, `221809` | | recognised, not supported |
| Gen 4.5 | 747, `221F9A` | | recognised, not supported |

BETSY states that on gen 2 "the battery ECU is `7E3`, not `7E2`, this is stated backwards in a lot
of" places, and that a 2009 car answered `NO DATA` to `2181` on 7E2 and `61CE` on 7E3. Another small
project agrees on 7E3 `21CE`/`21CF`/`21D0` for 2004-09 ([GCAE360]). This **conflicts with the brief's
"7E2 21C3/21CE/21CF"**: on 7E2, `21C3`/`21C4` appear as hybrid-system values (regen torque, engine
request) in a community WiCAN profile, not battery data ([VHUB-PRIUS], marked "raw-only candidates",
"not a validated decode"). OVMS has no Prius module. Treat all Prius rows as unverified.

### 3.6 Other EVs, briefly (all candidates)

- Chevrolet Bolt: 7E4, service 22, e.g. `228334` SOC, `22432D` HV voltage, `22434F` HV temp
  ([WICAN-BOLT], [OVMS-BOLT] `vehicle_boltev.cpp`).
- Renault Zoe ph1: `222002` SOC, `223206` SOH, `222001` battery temp ([WICAN-ZOE]); OVMS addresses
  the same DIDs at 7E4/7EC ([OVMS-ZOE] `vehicle_renaultzoe.cpp`).
- VW e-Golf: 7E5, `22028C` SOC ([WICAN-EGOLF]). VW ID: 29-bit CAN (`ATSP7`), header `FC007B`,
  `22028C` SOC ([WICAN-ID]). This app's MakerProbe would need 29-bit support for these.
- BMW i3: extended addressing (`ATCEA07`, header 6F1), `22DDBC` SOC ([WICAN-I3]).

---

## 4. What this means for the app

1. **Power type rule.** Reading PID 0x51 works when the car answers it: 0x08 = electric; 0x11-0x16
   = hybrid; 0x0F/0x10 are "bifuel" with electricity and are best treated as hybrid. There is no
   plug-in code, so plug-in vs plain hybrid can only come from the user's saved choice. Falling back
   to the saved choice is needed often: pure EVs frequently don't answer Mode 01 at all
   ([CSS-UDS], [CSS-LEAF]), so a missing 0x51 says nothing. Which code real hybrids send (0x11 vs
   0x01) is not verified; test on a Prius or Ioniq hybrid before trusting "0x01 = not a hybrid".
2. **Expect empty screens on EVs.** A Leaf, Kona Electric, Ioniq 5 or ID.3 may connect (the adapter
   talks CAN fine) yet list few or no live values, no readiness monitors and possibly no codes over
   Mode 03. The UI should say that's normal for an electric car rather than looking broken.
3. **PID 0x5B** is worth showing for hybrids that answer it, labelled as battery charge, not health
   (section 1).
4. **MakerProbe next steps** (developer tool, read-only):
   - Add header 7E4/7EC with service 22 DIDs `0101`-`0106`, `010A`-`010C` (Kona/Niro EV, EV6/Ioniq 5)
     and service 21 `01`-`05` (older Ioniq/Niro, hybrids).
   - Add 79B/7BB with service 21 `01`, `02`, `04`, `06`, `61`, and the custom flow control
     (`ATFCSH79B`, `ATFCSM1`) for the Leaf.
   - Add 7E3 `21CE`/`21CF`/`21D0` and 7E2 `2181`/`2195` for Prius gen 2/3.
   - Later: 29-bit addressing for VW MEB and newer Mitsubishi; 7E5 for e-Golf.
5. **Before shipping any maker table:** capture raw replies with MakerProbe on at least one real
   car per model (and generation: Leaf ZE0/AZE0 vs ZE1 replies differ in length and scale), check
   decoded SOC against the car's own display, and keep "BMS SOC" and "display SOC" apart. None of
   the section 3 offsets come from maker documentation.
6. **Longer term:** cars built to CARB 1962.5 / SAE J1979-3 (some 2026, all 2027+ California ZEVs
   and PHEVs) should give standard battery data, including SOH, over UDS service 22 ([SOFTING]).
   Exact DIDs beyond Softing's `F4B2` example would need the standard (paywalled).

---

## Sources

- AUTODIAG: <https://github.com/oxibus/automotive_diag/blob/main/src/obd2/fuel_types.rs>
- BETSY: <https://github.com/alrighdee/BETSY/blob/8175c6807a05cb45b03eee94f7237fe504925ece/docs/PROTOCOL.md>
- CCR1968: <https://www.law.cornell.edu/regulations/california/13-CCR-1968.2>
- CSS-LEAF: <https://csselectronics.com/pages/nissan-leaf-can-bus-obd2-soc-state-of-charge>
- CSS-UDS: <https://www.csselectronics.com/pages/uds-protocol-tutorial-unified-diagnostic-services>
- EU1151: <https://www.legislation.gov.uk/eur/2017/1151/body>
- EU1151-A1: <https://www.legislation.gov.uk/eur/2017/1151/annex/I>
- GCAE360: <https://github.com/Laziii54/Gcae360/blob/HEAD/Services/ToyotaHybridBattery.cs>
- INSIDEEVS: <https://insideevs.com/news/696065/ev-diagnostic-system-arriving-by-2026/>
- JEJU: <https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/tree/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee>
- JEJU-IONIQEV: <https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/blob/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee/Ioniq%20EV%20-%2028kWh/extendedpids/Hyundai_Ioniq_EV_BMS_data.csv>
- JEJU-IONIQHEV: <https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/blob/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee/Ioniq%20HEV/extendedpids/Hyundai_Ioniq_HEV_BMS_data.csv>
- JEJU-IONIQPHEV: <https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/blob/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee/Ioniq%20PHEV%20-%208.9kWh/extendedpids/Hyundai_Ioniq_PHEV_BMS_data.csv>
- JEJU-KONA: <https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/blob/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee/Hyundai%20Kona%20EV%20%26%20Kia%20Niro%20EV/extendedpids/003_Kona%26Niro_EV_BMS.csv>
- JEJU-NIROHEV: <https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/blob/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee/Kia%20Niro%20HEV/extendedpids/000_Niro_HEV_BMS_data.csv>
- LEAFOBD-ELM: <https://leaf-obd.readthedocs.io/en/latest/tutorial/elm327.html>
- LEAFOBD-PINS: <https://leaf-obd.readthedocs.io/en/latest/diagnostic-connector.html>
- OVMS: <https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/tree/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components>
- OVMS-BOLT: <https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/blob/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_boltev/src/vehicle_boltev.cpp>
- OVMS-I5: <https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/tree/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_hyundai_ioniq5/src>
- OVMS-IONIQ: <https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/blob/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_hyundai_ioniqvfl/src/vehicle_hyundai_ioniqvfl.cpp>
- OVMS-LEAF: <https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/blob/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_nissanleaf/src/vehicle_nissanleaf.cpp>
- OVMS-LEAF-DOCS: <https://docs.openvehicles.com/en/latest/components/vehicle_nissanleaf/docs/index.html>
- OVMS-NIRO: <https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/tree/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_kianiroev/src>
- OVMS-TESLAS: <https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/blob/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_teslamodels/docs/index.rst>
- OVMS-ZOE: <https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/blob/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_renaultzoe/src/vehicle_renaultzoe.cpp>
- PYOBD: <https://github.com/brendan-w/python-OBD/blob/master/obd/codes.py>
- SOFTING: <https://automotive.softing.com/service/automotive-blog/obd-in-zero-emission-vehicles.html>
- TESLA-OBD: <https://service.tesla.com/docs/Model3/ServiceManual/en-us/GUID-79B765C9-662A-45EE-88C9-4D34EBC4C947.html>
- VHUB-PRIUS: <https://github.com/chintito4ever/vehiclehub-wican-profiles/blob/HEAD/vehiclehub-profiles/toyota/prius-gen2/1.4.0.json>
- WICAN: <https://github.com/meatpiHQ/wican-fw/tree/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles>
- WICAN-BOLT: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/chevrolet/bolt.json>
- WICAN-EGOLF: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/vw/e-golf.json>
- WICAN-I3: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/bmw/i3.json>
- WICAN-I5: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/hyundai/ioniq5-6.json>
- WICAN-ID: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/vw/id.json>
- WICAN-IONIQHEV: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/hyundai/ioniq_hev.json>
- WICAN-LEAF-AZE0: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/nissan/leaf-aze0.json>
- WICAN-LEAF-ZE1: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/nissan/leaf-ze1.json>
- WICAN-NIRO: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/kia/niro-ev.json>
- WICAN-NIROPHEV: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/kia/niro-phev.json>
- WICAN-OUTLANDER: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/mitsubishi/outlander.json>
- WICAN-RAV4: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/toyota/rav4.json>
- WICAN-VOLT: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/chevrolet/volt.json>
- WICAN-ZOE: <https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/renault/Renault%20Zoe%20R110.json>
- WIKI-PIDS: <https://en.wikipedia.org/wiki/OBD-II_PIDs>
- WIRESHARK: <https://github.com/wireshark/wireshark/blob/master/epan/dissectors/packet-obd-ii.c>

<!-- link definitions for the bracketed keys above -->
[AUTODIAG]: https://github.com/oxibus/automotive_diag/blob/main/src/obd2/fuel_types.rs
[BETSY]: https://github.com/alrighdee/BETSY/blob/8175c6807a05cb45b03eee94f7237fe504925ece/docs/PROTOCOL.md
[CCR1968]: https://www.law.cornell.edu/regulations/california/13-CCR-1968.2
[CSS-LEAF]: https://csselectronics.com/pages/nissan-leaf-can-bus-obd2-soc-state-of-charge
[CSS-UDS]: https://www.csselectronics.com/pages/uds-protocol-tutorial-unified-diagnostic-services
[EU1151]: https://www.legislation.gov.uk/eur/2017/1151/body
[EU1151-A1]: https://www.legislation.gov.uk/eur/2017/1151/annex/I
[GCAE360]: https://github.com/Laziii54/Gcae360/blob/HEAD/Services/ToyotaHybridBattery.cs
[INSIDEEVS]: https://insideevs.com/news/696065/ev-diagnostic-system-arriving-by-2026/
[JEJU]: https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/tree/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee
[JEJU-IONIQEV]: https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/blob/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee/Ioniq%20EV%20-%2028kWh/extendedpids/Hyundai_Ioniq_EV_BMS_data.csv
[JEJU-IONIQHEV]: https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/blob/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee/Ioniq%20HEV/extendedpids/Hyundai_Ioniq_HEV_BMS_data.csv
[JEJU-IONIQPHEV]: https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/blob/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee/Ioniq%20PHEV%20-%208.9kWh/extendedpids/Hyundai_Ioniq_PHEV_BMS_data.csv
[JEJU-KONA]: https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/blob/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee/Hyundai%20Kona%20EV%20%26%20Kia%20Niro%20EV/extendedpids/003_Kona%26Niro_EV_BMS.csv
[JEJU-NIROHEV]: https://github.com/JejuSoul/OBD-PIDs-for-HKMC-EVs/blob/493b335a52a2b9d7a2aa3fa747c1d56e94f575ee/Kia%20Niro%20HEV/extendedpids/000_Niro_HEV_BMS_data.csv
[LEAFOBD-ELM]: https://leaf-obd.readthedocs.io/en/latest/tutorial/elm327.html
[LEAFOBD-PINS]: https://leaf-obd.readthedocs.io/en/latest/diagnostic-connector.html
[OVMS]: https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/tree/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components
[OVMS-BOLT]: https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/blob/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_boltev/src/vehicle_boltev.cpp
[OVMS-I5]: https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/tree/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_hyundai_ioniq5/src
[OVMS-IONIQ]: https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/blob/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_hyundai_ioniqvfl/src/vehicle_hyundai_ioniqvfl.cpp
[OVMS-LEAF]: https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/blob/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_nissanleaf/src/vehicle_nissanleaf.cpp
[OVMS-LEAF-DOCS]: https://docs.openvehicles.com/en/latest/components/vehicle_nissanleaf/docs/index.html
[OVMS-NIRO]: https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/tree/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_kianiroev/src
[OVMS-TESLAS]: https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/blob/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_teslamodels/docs/index.rst
[OVMS-ZOE]: https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3/blob/230e2de9956b74dfb92371a4ce6de0aeeabc70b2/vehicle/OVMS.V3/components/vehicle_renaultzoe/src/vehicle_renaultzoe.cpp
[PYOBD]: https://github.com/brendan-w/python-OBD/blob/master/obd/codes.py
[SOFTING]: https://automotive.softing.com/service/automotive-blog/obd-in-zero-emission-vehicles.html
[TESLA-OBD]: https://service.tesla.com/docs/Model3/ServiceManual/en-us/GUID-79B765C9-662A-45EE-88C9-4D34EBC4C947.html
[VHUB-PRIUS]: https://github.com/chintito4ever/vehiclehub-wican-profiles/blob/HEAD/vehiclehub-profiles/toyota/prius-gen2/1.4.0.json
[WICAN]: https://github.com/meatpiHQ/wican-fw/tree/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles
[WICAN-BOLT]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/chevrolet/bolt.json
[WICAN-EGOLF]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/vw/e-golf.json
[WICAN-I3]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/bmw/i3.json
[WICAN-I5]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/hyundai/ioniq5-6.json
[WICAN-ID]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/vw/id.json
[WICAN-IONIQHEV]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/hyundai/ioniq_hev.json
[WICAN-LEAF-AZE0]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/nissan/leaf-aze0.json
[WICAN-LEAF-ZE1]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/nissan/leaf-ze1.json
[WICAN-NIRO]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/kia/niro-ev.json
[WICAN-NIROPHEV]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/kia/niro-phev.json
[WICAN-OUTLANDER]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/mitsubishi/outlander.json
[WICAN-RAV4]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/toyota/rav4.json
[WICAN-VOLT]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/chevrolet/volt.json
[WICAN-ZOE]: https://github.com/meatpiHQ/wican-fw/blob/b44b3998f4ebf7c4b4eeb8ad12df75738de67c10/vehicle_profiles/renault/Renault%20Zoe%20R110.json
[WIKI-PIDS]: https://en.wikipedia.org/wiki/OBD-II_PIDs
[WIRESHARK]: https://github.com/wireshark/wireshark/blob/master/epan/dissectors/packet-obd-ii.c
