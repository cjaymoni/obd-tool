# Maker-specific fault codes

One CSV per car maker: `code,description,applies_to,source_url`, sorted by code, one row per
(code, applies_to). Codes are the maker ranges only: P1xxx, P3000–P33FF and B/C/U 1xxx–2xxx.

## Licence

The repo's MIT License doesn't cover the code meanings in these CSVs. They come from the third-party sites named in
each row's `source_url` (mostly troublecodes.net), reworded, and any rights in them belong to those sources. The MIT
License covers only this project's own work: the CSV format, the `applies_to` grouping and the code that reads it.
If you reuse the rows, check the source site's terms first.

## How to read `applies_to`

- **Empty**: the source gives the meaning without years or models (mostly the per-maker lists on
  troublecodes.net, e.g. `troublecodes.net/fordcodes/`).
- **Years only** (e.g. `1995-2009`): the code had one meaning on every model page of the source
  that lists it, and those pages cover these model years. It's the span the source covers, not
  proof the meaning stops there. Most source pages end at 2008–2009, so newer cars aren't covered.
- **Years plus models** (e.g. `2001-2009 Camry Hybrid, Highlander Hybrid, Prius`): the same code
  means different things on different models. Each meaning gets its own row with the models it
  was listed for. Engine sizes were stripped from model names.
- GM model pages carry no years, so GM rows show models only.

## Files

- `toyota-lexus.csv`: 195 rows. Toyota and Lexus model/year pages on troublecodes.net (dealer-manual style tables), plus its Toyota and Lexus lists for 15 codes. Hybrids (Prius, Camry/Highlander Hybrid) reuse several codes differently (P1120–P1121, P1150). Toyota has few P1 codes after about 2005, so the list is naturally short.
- `honda-acura.csv`: 422 rows. Honda and Acura model/year pages. Passport and SLX rows are Isuzu-built cars with Isuzu/GM meanings, kept apart by `applies_to`. The source's vague transmission rows (P17xx "no gear shift", "lock-up clutch not engaging", "Automatic transmission" alone) were dropped because they read like symptoms, not code meanings.
- `ford-lincoln.csv`: 550 rows. Ford and Lincoln model/year pages (337 rows) plus the troublecodes.net Ford list (213 rows, no years). Some codes changed meaning around 2002–2003 (e.g. P1116/P1117, P1501, P1502, P1537/P1538, P1705); both meanings are kept. P1709 = park/neutral position (or clutch pedal) switch out of self-test range, 1995–2009.
- `gm.csv`: 556 rows. Chevrolet, Buick, Cadillac and GMC model pages plus the GM and Chevrolet lists (157 rows). GM reuses P1xxx heavily between platforms (Catera, 1990s Buick and Chevrolet, newer trucks), so many codes have 2–3 rows. Lowest confidence of the big makers: the pages have no years, and 35 conflicting entries were dropped.
- `chrysler-dodge-jeep-ram.csv`: 441 rows. Chrysler, Dodge and Jeep model/year pages plus the Chrysler list. Sprinter (Mercedes diesel) and Stealth/Avenger/Sebring coupe (Mitsubishi-built) rows have their own meanings, marked in `applies_to`.
- `hyundai-kia.csv`: 529 rows. Hyundai and Kia model/year pages (174 rows) and the Hyundai and Kia lists (355 rows). Kia and Hyundai sometimes differ for the same code before about 2009; both are kept. Many list rows are terse ("IG coil 2, low output", "#3 ion line open"); they were reworded only lightly.
- `nissan-infiniti.csv`: 244 rows. Nissan and Infiniti model/year pages plus the Nissan list. Meanings split around 2002 (valve timing codes P1110–P1145, P1550–P1554); both kept. A few codes only applied to 1996–1997 or 1998 per the source; that's in `applies_to`.
- `vw-audi.csv`: 672 rows. One Audi 1995–2008 page plus the VW and Audi lists. VAG P1xxx codes are shared across the group, so the Audi page is used for VW too. No conflicts were found between the three.
- `mercedes-benz.csv`: 253 rows (182 P, 71 B/C). Single source: the mercedesmedic.com list. Its text is machine-translated, so every row was reworded by hand; Mercedes part numbers like (B40) or (Y3/7y4) are kept because mechanics use them. About 25 entries with unclear or conflicting meanings were left out (e.g. P1162, P1163/P1178 oil sensor, P1223, P1519, P1580). A few matched a second site (obdadvisor.com: P1031, P1177–P1179, P1181, P1185, P1233). Low-medium confidence.
- `bmw-mini.csv`: 812 rows. BMW and Mini model/year pages (577 rows) plus the BMW list (235 rows). Mini Cooper pages gave two meanings for a few codes on the same page (P1128, P1138, P1158, P1618, P1683, P1688); those were dropped.
- `mazda.csv`: 331 rows. One Mazda 1995–2009 page plus the Mazda list. Tribute and B-series trucks use Ford codes; where the source flagged a Tribute-only meaning it's in `applies_to`. 16 same-page conflicts (Tribute vs other models with no clear split) were dropped.
- `mitsubishi.csv`: 133 rows. Thin. The troublecodes.net Mitsubishi list (118 rows) plus 15 codes from myairbags.com and gerritspeek.nl factory definitions (P1500 alternator FR terminal, P1600, P1603, P1715, P1899…). P1115 was dropped: one source says temperature sensors, another says transmission speed sensors.
- `subaru.csv`: 135 rows. Thin. One Subaru 1995–2008 page plus the Subaru list, with P1101 and P1208 from myairbags.com (which uses the same underlying data, so it isn't an independent check).

## Caveats

- The model/year pages on troublecodes.net are scanned manual tables. Scan errors (H02S, 8 for B, joined words) were repaired by rule and by hand, but a few odd wordings may remain.
- When one source page gave two meanings for the same code with nothing to tell them apart, both were dropped (140 entries overall). Different meanings on different pages were kept as separate rows.
- B, C and U codes are sparse everywhere except Mercedes, Hyundai/Kia and BMW. No maker had a clear, sourced body/chassis list.
- Descriptions are short rewordings, not quotes. "Reading out of expected range" stands for the usual "range/performance" wording.
- obd-codes.com, engine-codes.com, autocodes.com and dtcdecode.com block automated reading, so they weren't used. A spot check of dtcdecode.com before it blocked us showed at least one wrong-maker meaning (Toyota P1010), so treat any single-source list with care.

## In the app

`app/build.gradle.kts` packages the CSVs (not this README) in the app as Java resources under `maker-codes/`;
nothing is copied by hand. `tools/dtc_check` reads every row and fails on any it can't use; after changing a
CSV, also update `LISTS_READ` in `DtcDescriptions.kt` (the check fails while it's older than the CSVs' last
commit).

`DtcDescriptions` uses a row only when no cited entry holds for the code on the car, and then:
- `applies_to` years against the VIN's model year; a row the CSV gives no years gets its page's era (the
  years in the page's address, else up to 2009 for troublecodes.net). For European-built cars (VIN S to Z),
  whose VIN's 10th character needn't be the year, and VINs whose year can't be read, the car's saved year is
  used instead; without one they get no year-limited row.
- `applies_to` models against the saved car's model, matched whole (plus a few family names such as F-150 in
  the F-Series). A row the CSV gives no models for, from a troublecodes.net page about some models, holds
  only for that page's models (`PAGE_MODELS` in `MakerCodeList.kt`, which must list every such page: the
  check fails otherwise). The Mazda, Subaru and Mini Cooper pages cover their brand's whole line-up, and the
  Cummins diesel Ram pages reach no car without the CSV naming models.
- A row from one brand's folder (`/acura/`, `/lexuscodes/`…) holds only for that brand's VINs: Acura vs
  Honda, Lexus vs Toyota, Infiniti vs Nissan, Kia vs Hyundai. The Mini page is Mini's only, BMW's pages
  BMW's only.
- Cars built for other markets get no row: European-built Fords (WF0) and Turkish-built ones (NM0), Toyotas
  from Thailand, Indonesia, South Africa and Turkey (MR0, MHF, AHT, NMT), Hyundais and Kias from Czechia,
  Slovakia and India (TMA, U5Y, MAL), and Daewoo-era Korean Chevrolets (KL…, before 2012).
- When the rows that hold disagree, nothing is shown.

## Plain titles (`plain-titles.tsv`)

The driver's wording for every description the app can show (generic codes, the cited maker tables in
`DtcDescriptions.kt` and these lists): `mechanic's description<TAB>plain title`, read by `PlainTitles.kt`.
Screens show the plain title first and the mechanic's description under it; shared reports carry both.
The titles were drafted by AI from fixed rules and are not yet reviewed by a mechanic.

Rules: say only what the description says (no guessed causes or advice); the part in everyday words, then
what's wrong ("Air flow sensor: wiring or part fault", "Cylinder 2 isn't firing properly"); 65 characters at
most; no jargon (circuit, bank, solenoid, O2, EVAP, PCM…); British spelling, "gearbox". When a description
is added or reworded here or in `DtcDescriptions.kt`, add its line: `tools/plain_check/run.sh` fails until
every description has one.
