# Battery health: where the limits come from

December 2026. What the Battery health screen judges, by which numbers, and which of those numbers are the app's own
choice. Code: `Battery12V.kt` (rules), `Battery12VRunner.kt` (runs a check), `MainBattery.kt` (the estimate).
Tests: `tools/battery_check`.

## 12V battery

Every limit is for a **lead-acid** battery (flooded, EFB, AGM). None is used for a lithium one: Battery University
calls the voltage method impracticable for lithium. A car with only an engine is taken as lead-acid unless the user
says otherwise. An electric car or hybrid isn't judged until the user says which type it has. The app never shows a
12V health percentage: a voltage can't give one.

### Resting check

| Median of 5 readings | Result | From |
|---|---|---|
| 13.2 V and up | Couldn't check (being charged) | App's own line, above any resting voltage below |
| 12.4 V and up | Good | About 75 % charged is 12.45 V ([BU]) |
| 12.0 to 12.4 V | Getting weak | 50 % is 12.24 V, 25 % is 12.06 V ([BU]) |
| Under 12.0 V | Get it tested | Under about 25 % charged ([BU]) |

- Rest time: at least 4 hours, 24 recommended ([BU]). The app can't see how long the car was off, so the user confirms
  it. It refuses when the engine runs or the coolant is over 60 °C (the app's own line).
- This is charge, not wear. "Getting weak" therefore says it may only need charging.
- The adapter usually works only with the ignition on, which pulls the voltage down. How much isn't known, so nothing is
  corrected for it.

### Starting check (petrol and diesel only)

| Lowest voltage held while the starter turns | Result | From |
|---|---|---|
| 10.0 V and up | Good | [TIRE] |
| 9.6 to 10.0 V | Getting weak | Between the two limits; the split is the app's own |
| Under 9.6 V | Get it tested | At least 9.6 V while cranking ([BOSCH]); also [BRAKE], and [MOTOR] (1999, at 70–80 °F) |

- "Held" = every reading over at least 150 ms, so the starter's first short jolt doesn't decide. 150 ms is the app's own
  choice, and still has to be checked on real cars.
- Needs at least 3 readings during the start, never more than 300 ms apart. Otherwise the result is "Couldn't
  measure". Those two numbers are the app's own.
- Cold lowers the voltage. The app doesn't know the battery's temperature, so the text says so.
- An adapter that restarts during the start (its settings are gone) ends the check without a result, and the app
  reconnects to set it up again.

### Charging check

| Voltage with the engine running | Result | From |
|---|---|---|
| 13.2 to 15.5 V, 5 readings in a row | Good | 13.2 V: app's own line. 15.5 V: the driving alert's limit |
| Under 12.3 V for 2 minutes | Get it tested | The driving alert's limit |
| Over 15.5 V for 30 seconds | Get it tested | The driving alert's limit |
| Anything else for 2 minutes | Couldn't check | Smart alternators work between about 12.3 and over 15 V ([MECHMAN], [REDARC]); low charging at idle can be normal ([NHTSA]) |

Electric cars and hybrids: 13.2 to 15.5 V is good. A low voltage is never a fault there, since the car may just not be
switched to ready.

The old Battery screen called anything under 13.0 V with the engine running "Not charging", while the driving alert
deliberately allowed down to 12.3 V. Both now use the same limits.

### Accuracy

The voltage is the adapter's own reading. For the ELM327 its datasheet gives typically 2 %, about 0.25 V at 12.5 V.
That is wide next to these limits, so a close result should be checked again.

## Main battery

Order: read from the car by a tested profile (none yet), then a standard OBD value, then the estimate, then "Not
available for this car". Each figure is labelled "Read from your car" or "Estimate". They are never averaged.

### Standard OBD

- PID 5B is shown as **charge**, not health (`docs/ev-research.md`).
- No standard health value is read. Softing, a tool vendor, shows `22 F4 B2` as state of health, from SAE J1979-3 for
  electric cars. That is one secondary source. The definition is in SAE J1979-DA, which is paid and wasn't read, so
  the length and scale aren't confirmed.
- PID 9A (hybrid / EV system data) is left out too: its byte layout isn't confirmed.

### Charging estimate

`health = kWh stored / (percent added / 100) / original usable kWh × 100`

The kWh stored is the typed figure less the charging losses. Working it out with the least and the most loss gives a
range.

| How it was charged | Lost | From |
|---|---|---|
| Household socket, 2.3 kW | 12.7–24.2 % | [ADAC], five electric cars |
| Wallbox or AC charger | 5.1–12.8 % | [ADAC]: 5.1–7.0 % at 11 and 22 kW, 8.0–12.8 % at 4.1 kW |
| DC fast charger | 1–15 % | [ADAC]: up to 15 % overall, of which only 1–4 % is lost in the car when the battery is warm. The low end assumes the charger shows what it delivered |
| The car's own figure | 0 % | Taken as energy that reached the battery; the text says some cars show something else |

ADAC's figures were read in reports of the test ([ACL], [TNW], [ZECAR]), which agree. The original page wasn't found.

Also allowed for: the car rounding the start and end to whole percent (0.5 points each). Not allowed for: temperature,
the battery's upper and lower reserve changing with age, and a wrong original capacity.

Refused: under 50 points added, percentages outside 0–100, a size outside 4–250 kWh, no energy, and figures that would
mean a health wholly outside 40–115 %. Those size and health bounds are the app's own.

## Sources

- [BU]: <https://batteryuniversity.com/article/how-to-measure-state-of-charge>
- [BOSCH]: <https://www.boschautoparts.com/documents/647135/1488079/Starting%20Systems.pdf>
- [TIRE]: <https://www.tirereview.com/winter-starting-and-charging-system-maintenance/>
- [BRAKE]: <https://www.brakeandfrontend.com/the-ins-and-outs-of-diagnosing-battery-charging-and-starter-problems/>
- [MOTOR]: <https://legacy-www.motor.com/?p=6182>
- [NHTSA]: <https://static.nhtsa.gov/odi/tsbs/2024/MC-11002531-0001.pdf> (June 2024)
- [MECHMAN]: <https://www.mechman.com/lin-bus-alternator-guide/>
- [REDARC]: <https://redarcelectronics.com/blogs/blog/the-truth-about-alternators>
- [ADAC], through [ACL] <https://autotouring.acl.lu/?p=9455>, [TNW]
  <https://thenextweb.com/news/adac-ev-home-charging-losses-wallbox-socket> and [ZECAR]
  <https://zecar.com/reviews/ev-charging-losses-adac-study>

## Still to check on real cars

- That common adapters read the voltage often enough to catch a start, and which ones restart during it.
- How far the ignition pulls a resting voltage down.
- The 9.6, 10.0 and 13.2 V lines on healthy and worn batteries.
- The estimate against a car whose health is known.
