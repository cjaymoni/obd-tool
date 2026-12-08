package com.obdreader.app

import java.net.URI
import java.text.Normalizer
import java.util.Locale

/**
 * The maker code lists: the repo's `maker-codes/<maker>.csv` files (`code,description,applies_to,source_url`),
 * packaged in the app as Java resources. Their meanings come mostly from code-lookup websites, not from maker
 * documents, so [DtcDescriptions] uses one only when no cited entry covers the code for the car, and marks it
 * [DtcDescriptions.Info.fromList].
 *
 * What a row holds for:
 * - `applies_to` (see maker-codes/README.md): empty, model years ("1995-2009", "1998"), years and models
 *   ("2001-2009 Camry Hybrid, Prius"), or models only (GM).
 * - Its page: a troublecodes.net page about some models ("/honda/accord-…-civic-…-1998-2008/") limits a row the
 *   CSV gives no models for to those models ([PAGE_MODELS]). Every troublecodes.net row the CSV gives no years
 *   for (its model pages and its per-maker lists alike) holds for its page's years only: those in its address,
 *   else up to [PAGE_ERA_END] (the site covers cars up to 2008–2009). Other sites' rows have no era.
 * - Its brand: a page in a brand's folder ("/acura/…", "/lexuscodes/") is that brand's only ([Row.brand]; the
 *   caller tells brands apart by VIN).
 *
 * A row limited by year holds only for a car whose model year is known and in the range; a row limited by model
 * only for a saved car whose model matches one of them ([modelKeys], [savedModelKeys]).
 *
 * Pure (no Android): [parse] is given the file's text.
 */
internal object MakerCodeList {

    /** The first line every file must have. */
    const val HEADER = "code,description,applies_to,source_url"

    /**
     * One usable row.
     * @property years the model years it holds for; null = any year
     * @property models model keys ([modelKeys]) it holds for; null = any model; empty = never used (a limit the
     *   app can't check, or a page about cars a saved model can't name, like a diesel engine)
     * @property brand the brand folder its page is in ("acura", "lexus"…), for a row the CSV names no models for;
     *   null = the whole make (or the models say which cars)
     */
    class Row(
        val code: String,
        val text: String,
        val years: IntRange?,
        val models: List<String>?,
        val brand: String?,
        val source: DtcDescriptions.DtcSource,
    )

    /** A row that was skipped, and why. [line] counts from 1 (the header); 0 = the whole file. */
    data class Problem(val file: String, val line: Int, val reason: String) {
        override fun toString() = "maker-codes/$file.csv line $line: $reason"
    }

    /** What [parse] made of one file: the usable rows and the skipped ones. */
    class Parsed(val rows: List<Row>, val problems: List<Problem>)

    /** Model years a row may name: OBD-II starts in the 1990s; anything outside this is a typo. */
    private val YEAR_RANGE = 1980..2100

    /** The last model year a troublecodes.net page covers when its address names none. */
    const val PAGE_ERA_END = 2009

    private val CODE = Regex("[PCBU][0-3][0-9A-F]{3}")
    private val APPLIES_TO = Regex("""(\d{4})(?:-(\d{4}))?(?:\s+(.+))?""")
    private const val MODEL_PAGES_HOST = "troublecodes.net"

    /**
     * The models each troublecodes.net model page is about, read from its address (keyed by the URL's path). A row
     * from one of these pages that the CSV gives no models for (the code was on that page only) holds only for
     * these models: without that a 2000 Civic would get the NSX's meanings, a 2005 Focus the F-Series'. A page
     * with no models here ([NO_MODEL]) never reaches a car by itself: Cummins diesel Rams (a saved model never
     * names the engine). Pages for a brand's whole line-up are in [WHOLE_LINEUP_PAGES]. A model page that's in
     * neither makes its rows a problem (the checks fail), so a new page can't slip through to every car.
     */
    private val PAGE_MODELS: Map<String, List<String>> = mapOf(
        // BMW
        "/bmw/3-seriescompact-e36-e46-5-series-e39-7-series-e38-8-series-e31-x5-4-4l-e53-z3-1992-2002/" to
            listOf("3 Series", "5 Series", "7 Series", "8 Series", "X5", "Z3"),
        // Chrysler, Dodge, Jeep
        "/chrysler/300-aspen-concorde-crossfire-pacifica-pt-cruiser-sebring-convertiblesedan/" to
            listOf("300", "Aspen", "Concorde", "Crossfire", "Pacifica", "PT Cruiser", "Sebring"),
        "/chrysler/300m-cirrus-concorde-lhs-prowler-pt-cruiser-sebring-convertible-sedan/" to
            listOf("300M", "Cirrus", "Concorde", "LHS", "Prowler", "PT Cruiser", "Sebring"),
        "/chrysler/cirrus-2-4l2-5l-concorde-2-7l3-2l-sebring-convertible-2-4l/" to listOf("Cirrus", "Concorde", "Sebring"),
        "/chrysler/sebring-2-02-5convertible-2-5l/" to listOf("Sebring"),
        "/chrysler/sebring-2-02-5l/" to listOf("Sebring"),
        "/chrysler/sebring-coupe-2-43-0l/" to listOf("Sebring Coupe"),
        "/chrysler/town-country-3-33-8l-1998/" to listOf("Town & Country"),
        "/chrysler/town-country-3-33-8l-99-04-voyager-2-43-3l/" to listOf("Town & Country", "Voyager"),
        "/chrysler/town-country-3-33-8l-voyager-2-4l/" to listOf("Town & Country", "Voyager"),
        "/dodge/avenger-caliber-intrepid-neon-sratus-sedan-2003-2008/" to listOf("Avenger", "Caliber", "Intrepid", "Neon", "Stratus"),
        "/dodge/charger-dakota-durango-magnum-nitro-ram-truck-2003-2008/" to
            listOf("Charger", "Dakota", "Durango", "Magnum", "Nitro", "Ram Truck"),
        "/dodge/dakota-durango-ram-truckvanwagon-1998/" to listOf("Dakota", "Durango", "Ram Truck/Van/Wagon"),
        "/dodge/dakota-durango-ran-truckvanwagon-1999-2003/" to listOf("Dakota", "Durango", "Ram Truck/Van/Wagon"),
        "/dodge/dakota-ram-truckvanwagon-1996-1997/" to listOf("Dakota", "Ram Truck/Van/Wagon"),
        "/dodge/ram-truck-5-96-7l-turbo-diesel-2003-2008/" to NO_MODEL,
        "/dodge/ram-truck-5-9l-turbo-diesel-1996-1997/" to NO_MODEL,
        "/dodge/ram-truck-5-9l-turbo-diesel-1999-2002/" to NO_MODEL,
        "/dodge/sprinter-2-7l-cdi3-0l-td3-5l-2003-2007/" to listOf("Sprinter"),
        "/dodge/stealth-3-03-0l-turbo-stratus-coupe-2-43-0l-1996-2001-2005/" to listOf("Stealth", "Stratus Coupe"),
        "/jeep/cherokee-2-54-0l-compass-2-4l-grand-cherokee-liberty-patriot-wrangler/" to
            listOf("Cherokee", "Compass", "Grand Cherokee", "Liberty", "Patriot", "Wrangler"),
        "/jeep/cherokee-2-54-0l-grand-cherokee-4-05-2l-wrangler-2-54-0l-1996-1997/" to listOf("Cherokee", "Grand Cherokee", "Wrangler"),
        // Ford, Lincoln
        "/ford/aerostarbronco-ecolineclub-wagon-escapeexcursion-expeditionexplorer-f-series-ranger-windstar-1995-2002/" to
            listOf("Aerostar", "Bronco", "Econoline", "Escape", "Excursion", "Expedition", "Explorer", "F-Series", "Ranger", "Windstar"),
        "/ford/aspire-contour-crown-victoria-escort-focus-mustang-probe-taurus-thunderbird-1994-2002/" to
            listOf("Aspire", "Contour", "Crown Victoria", "Escort", "Focus", "Mustang", "Probe", "Taurus", "Thunderbird"),
        "/ford/crown-victoria-flex-focus-mustang-2005-2009/" to listOf("Crown Victoria", "Flex", "Focus", "Mustang"),
        "/ford/crown-victoria-focus-mustang-cobragtmach-taurus-thunderbird-2003-2007/" to
            listOf("Crown Victoria", "Focus", "Mustang", "Taurus", "Thunderbird"),
        "/ford/e-serieseconolineclub-wagon-excursion-f-series-2003-2008/" to listOf("E-Series", "Econoline", "Excursion", "F-Series"),
        "/lincoln/continental-ls-mark-viii-navigator-town-car-1995-2002/" to
            listOf("Continental", "LS", "Mark VIII", "Navigator", "Town Car"),
        // Honda, Acura
        "/acura/2-22-3-cl-1997-1999/" to listOf("CL"),
        "/acura/2-5tl-1995-1998/" to listOf("TL"),
        "/acura/3-0cl-1997-1999/" to listOf("CL"),
        "/acura/3-2cl-mdx-3-5l-rsx-2-0l-2000-2006/" to listOf("CL", "MDX", "RSX"),
        "/acura/3-2tl-1999-2003/" to listOf("TL"),
        "/acura/3-2tl-3-5rl-1996-2004/" to listOf("TL", "RL"),
        "/acura/integra-1-8l-1-8l-vtec-1996-2001/" to listOf("Integra"),
        "/acura/nsxnsx-t-3-03-2l-1991-2005/" to listOf("NSX", "NSX-T"),
        "/acura/rdx-2-3l-tl-3-23-5l-tsx-2-4l-2004-2009/" to listOf("RDX", "TL", "TSX"),
        "/acura/rl-3-53-7l-mdx-3-7l-2005-2009/" to listOf("RL", "MDX"),
        "/acura/slx-3-23-5l-1996-1999/" to listOf("SLX"),
        "/honda/accord-2-32-43-0l-civic-1-72-0l-cr-v-2-4l-odyssey-3-5l-s2000-2-22-2l-1998-2008/" to
            listOf("Accord", "Civic", "CR-V", "Odyssey", "S2000"),
        "/honda/accord-2-43-0l-civic-1-82-0l-2005-2009/" to listOf("Accord", "Civic"),
        "/honda/accord-hybrid-3-0l-civic-hybrid-1-3l-insight-1-0l-2000-2009/" to listOf("Accord Hybrid", "Civic Hybrid", "Insight"),
        "/honda/civicdel-sol-1-6l-sohc-1996-2000/" to listOf("Civic", "del Sol"),
        "/honda/cr-v-2-4l-element-2-4l-fit-1-5l-2003-2009/" to listOf("CR-V", "Element", "Fit"),
        "/honda/odyssey-3-5l-pilot-3-5l-ridgeline-3-5l-2005-2009/" to listOf("Odyssey", "Pilot", "Ridgeline"),
        "/honda/passport-3-2l-1996-2002/" to listOf("Passport"),
        "/honda/prelude-2-22-3l-1996-2002/" to listOf("Prelude"),
        // Hyundai, Kia
        "/hyundai/accent-1-51-6l-elantra-1-82-0l-santa-fe-2-42-73-5l-sonata-2-03-02-42-52-7l-tiburon-1-82-02-7l-xg300-3-03-5l-1996-2008/" to
            listOf("Accent", "Elantra", "Santa Fe", "Sonata", "Tiburon", "XG300"),
        "/hyundai/accent-1-6l-azera-3-33-8l-entourage-3-8l-genesis-3-33-84-6l-santa-fe-2-73-3l-tucson-2-02-7l-veracruz-3-8l-2005-2009/" to
            listOf("Accent", "Azera", "Entourage", "Genesis", "Santa Fe", "Tucson", "Veracruz"),
        "/kia/amanti-borrego-optima-rio-rondo-sedona-spectra-sportage-sorento-2004-2009/" to
            listOf("Amanti", "Borrego", "Optima", "Rio", "Rondo", "Sedona", "Spectra", "Sportage", "Sorento"),
        "/kia/amanti-optima-rio-sedona-sephia-sorento-spectra-sportage-1995-2006/" to
            listOf("Amanti", "Optima", "Rio", "Sedona", "Sephia", "Sorento", "Spectra", "Sportage"),
        // Nissan, Infiniti
        "/infiniti/fx35-fx45-g35-g37-m35-m45-qx56-2003-2008/" to listOf("FX35", "FX45", "G35", "G37", "M35", "M45", "QX56"),
        "/infiniti/g20-i30-j30-qx4-1994-2000/" to listOf("G20", "I30", "J30", "QX4"),
        "/infiniti/g20-i30-qx4-1999-2002/" to listOf("G20", "I30", "QX4"),
        "/infiniti/i35-q45-qx4-2002-2006/" to listOf("I35", "Q45", "QX4"),
        "/infiniti/q45-4-14-5l-1996-2001/" to listOf("Q45"),
        "/nissan/200sx-240sx-altima-frontier-pick-up-sentra-xterra-1996-2004/" to
            listOf("200SX", "240SX", "Altima", "Frontier", "Sentra", "Xterra"),
        "/nissan/300zx-turbo-frontier-maxima-pathfinder-quest-xterra-1996-2004/" to
            listOf("300ZX", "Frontier", "Maxima", "Pathfinder", "Quest", "Xterra"),
        "/nissan/350z-armada-maxima-murano-pathfinder-quest-titan-versa-2002-2008/" to
            listOf("350Z", "Armada", "Maxima", "Murano", "Pathfinder", "Quest", "Titan", "Versa"),
        "/nissan/altima-frontier-pathfinder-rogue-sentra-xterra-2002-2008/" to
            listOf("Altima", "Frontier", "Pathfinder", "Rogue", "Sentra", "Xterra"),
        // Toyota, Lexus
        "/lexus/es300es330gs400gs430ls400ls430sc400sc430-1994-2008/" to
            listOf("ES300", "ES330", "GS400", "GS430", "LS400", "LS430", "SC400", "SC430"),
        "/lexus/es350gs350gs460is350is-fls460lx570-2006-2009/" to listOf("ES350", "GS350", "GS460", "IS350", "IS F", "LS460", "LX570"),
        "/lexus/gs300-is250-is300-sc300-1996-2009/" to listOf("GS300", "IS250", "IS300", "SC300"),
        "/lexus/gs450h-ls600h-rx400h-2006-2009/" to listOf("GS450h", "LS600h", "RX400h"),
        "/lexus/gx470-lx470-rx300-rx330-1998-2009/" to listOf("GX470", "LX470", "RX300", "RX330"),
        "/toyota/4runner-2-7l-previa-2-4l-t100-pickup-2-7l-tacoma-2-42-7l-1994-2009/" to listOf("4Runner", "Previa", "T100", "Tacoma"),
        "/toyota/4runner-fj-cruiser-highlander-rav4-t100-pickup-tacoma-tundra-pickup-1995-2009/" to
            listOf("4Runner", "FJ Cruiser", "Highlander", "RAV4", "T100", "Tacoma", "Tundra"),
        "/toyota/4runner-land-cruiser-sequoia-tundra-1998-2009/" to listOf("4Runner", "Land Cruiser", "Sequoia", "Tundra"),
        "/toyota/avalon-camrysolara-echo-sienna-1994-2009/" to listOf("Avalon", "Camry", "Solara", "Echo", "Sienna"),
        "/toyota/camry-hybrid-2-4l-highlander-hybrid-3-3l-prius-1-5l-2001-2009/" to listOf("Camry Hybrid", "Highlander Hybrid", "Prius"),
        "/toyota/camrycelica-corolla-matrix-mr2-paseo-rav4-tercel-1995-2009/" to
            listOf("Camry", "Celica", "Corolla", "Matrix", "MR2", "Paseo", "RAV4", "Tercel"),
        "/toyota/land-cruiser-4-5l-1995-1997/" to listOf("Land Cruiser"),
    )

    /** A page whose rows never reach a car without the CSV naming models. */
    private val NO_MODEL: List<String> get() = emptyList()

    /**
     * Model pages that cover their brand's whole line-up for their years, so their rows hold for any of its cars:
     * Mazda (626 to Tribute), Subaru (Tribeca, Baja, Forester, Impreza, Legacy/Outback) and Mini (every Mini of
     * 2002–2008 was a Cooper).
     */
    private val WHOLE_LINEUP_PAGES = setOf(
        "/mazda/626mx-6-b2300b2500b4000-cx-7cx-9-mazda356-millenia-2-32-5l-mpv-2-53-0l-mx-5-miata-protege-5-rx-8-tribute-1995-2009/",
        "/subaru/b9-tribeca-3-03-5l-baja-forester-impreza-legacyoutback-1995-2008/",
        "/mini/cooper-1-6l-cooper-convertible-1-6l-cooper-s-1-6l-cooper-s-convertible-1-6l-2002-2008/",
    )

    /** What a row's page says about it. */
    private class Page(
        /** The brand folder ("acura", from "/acura/…" or "/acuracodes/"); null on other sites. */
        val brand: String?,
        /** True for a troublecodes.net page about some models (not a brand's whole list or line-up). */
        val isModelPage: Boolean,
        /** The model years in its address ("…-1998-2008/"); null = none named. */
        val era: IntRange?,
    )

    private val ADDRESS_YEAR = Regex("""(?<![0-9a-z])(19|20)\d{2}(?![0-9])""")
    /** A slug naming only years after its prefix ("toyota-1996-2008"): a brand's page when the prefix is the folder. */
    private val YEARS_ONLY_SLUG = Regex("""(.+)-\d{4}-\d{4}""")

    private fun page(source: DtcDescriptions.DtcSource): Page {
        if (source.title != MODEL_PAGES_HOST) return Page(null, false, null)
        val parts = source.documentId.split('/').filter { it.isNotEmpty() }
        val folder = parts.firstOrNull() ?: return Page(null, false, null)
        if (parts.size == 1) return Page(folder.removeSuffix("codes").takeIf { folder.endsWith("codes") }, false, null)
        val slug = parts[1]
        val years = ADDRESS_YEAR.findAll(slug).map { it.value.toInt() }.toList()
        val era = if (years.isEmpty()) null else years.min()..years.max()
        val brandWide = YEARS_ONLY_SLUG.matchEntire(slug)?.groupValues?.get(1) == folder ||
            source.documentId in WHOLE_LINEUP_PAGES
        return Page(folder, !brandWide, era)
    }

    /**
     * Reads one CSV file ([file] is its name without `.csv`). Rows that break the format are left out and
     * listed in [Parsed.problems]; nothing throws.
     * @param read the date the list was taken (ISO), for each row's [DtcDescriptions.DtcSource.read]
     */
    fun parse(file: String, text: String, read: String): Parsed {
        val records = csvRecords(text)
        val problems = mutableListOf<Problem>()
        val header = records.firstOrNull()
        if (header == null || header.fields.joinToString(",") != HEADER) {
            return Parsed(emptyList(), listOf(Problem(file, 1, "first line isn't \"$HEADER\"")))
        }
        val sources = HashMap<String, DtcDescriptions.DtcSource>()
        val scopes = HashMap<String, Scope?>() // many rows share one applies_to
        val pages = HashMap<String, Page>() // and one source page
        val rows = ArrayList<Row>(records.size)
        for (record in records.drop(1)) {
            if (record.error != null) {
                problems += Problem(file, record.line, record.error)
                continue
            }
            when (val result = row(record.fields, read, sources, scopes, pages)) {
                is RowResult.Ok -> rows += result.row
                is RowResult.Bad -> problems += Problem(file, record.line, result.reason)
            }
        }
        return Parsed(rows, problems)
    }

    private sealed class RowResult {
        class Ok(val row: Row) : RowResult()
        class Bad(val reason: String) : RowResult()
    }

    /** What `applies_to` limits a row to: null years = any year, null models = any model. */
    private class Scope(val years: IntRange?, val models: List<String>?)

    private fun row(
        fields: List<String>,
        read: String,
        sources: MutableMap<String, DtcDescriptions.DtcSource>,
        scopes: MutableMap<String, Scope?>,
        pages: MutableMap<String, Page>,
    ): RowResult {
        if (fields.size != 4) return RowResult.Bad("${fields.size} fields, not 4")
        val (code, rawText, appliesTo, url) = fields
        if (!CODE.matches(code) || !DtcDescriptions.isManufacturerSpecific(code)) {
            return RowResult.Bad("\"$code\" isn't a maker's code (P1xxx, P30xx–P33xx, B/C/U 1xxx–2xxx)")
        }
        // NFKC turns the scans' ligatures ("ﬁ") back into plain letters
        val text = (if (rawText.all { it.code < 128 }) rawText else Normalizer.normalize(rawText, Normalizer.Form.NFKC)).trim()
        if (text.isEmpty()) return RowResult.Bad("$code has no description")
        if ('\n' in text || '\r' in text) return RowResult.Bad("$code's description is more than one line")
        val source = sources[url] ?: (source(url, read) ?: return RowResult.Bad("$code's source \"$url\" isn't an https link"))
            .also { sources[url] = it }
        val scope = scopes.getOrPut(appliesTo) { scope(appliesTo.trim()) }
            ?: return RowResult.Bad("$code: can't read applies_to \"$appliesTo\"")
        val page = pages.getOrPut(url) { page(source) }
        val models = scope.models ?: when {
            !page.isModelPage -> null
            else -> PAGE_MODELS[source.documentId]?.flatMap { modelKeys(it) }
                ?: return RowResult.Bad("$code: its page ${source.documentId} is about some models, but isn't in PAGE_MODELS")
        }
        // a row the CSV gives no years for holds for its page's years only, not for every car since: the years in
        // the page's address, else up to PAGE_ERA_END for troublecodes.net (other sites' lists have no era)
        val years = scope.years ?: page.era ?: if (source.title == MODEL_PAGES_HOST) YEAR_RANGE.first..PAGE_ERA_END else null
        // a page's brand limits only rows the CSV gives no models for: named models say which cars by themselves
        // (the CSV lists every model the meaning was seen for; the link is one of those pages)
        val brand = if (scope.models == null) page.brand else null
        return RowResult.Ok(Row(code, text, years, models, brand, source))
    }

    /** The source of a row: the site's name as title, the page's path as its id. Null if [url] isn't https. */
    private fun source(url: String, read: String): DtcDescriptions.DtcSource? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.removePrefix("www.")?.takeIf { it.isNotEmpty() } ?: return null
        if (uri.scheme != "https") return null
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        return DtcDescriptions.DtcSource(host, path, url, read)
    }

    /**
     * `applies_to` read, or null if it can't be. A model list whose names all reduce to nothing (only a note like
     * "(not 2002 Maxima or Sentra)") gives an empty key list: the row is then never used, since the app can't
     * check the note.
     */
    private fun scope(s: String): Scope? {
        if (s.isEmpty()) return Scope(null, null)
        val m = APPLIES_TO.matchEntire(s)
        if (m == null) {
            // models only ("300M, Cirrus"), unless it starts like a mistyped year span ("19x5-2000")
            if (YEAR_LIKE_START.containsMatchIn(s)) return null
            return modelList(s)?.let { Scope(null, it) }
        }
        val from = m.groupValues[1].toInt()
        val to = m.groupValues[2].ifEmpty { m.groupValues[1] }.toInt()
        if (from !in YEAR_RANGE || to !in YEAR_RANGE || from > to) return null
        val models = m.groups[3]?.value?.let { modelList(it) ?: return null }
        return Scope(from..to, models)
    }

    private val YEAR_LIKE_START = Regex("""^\d\w*-\w""")

    /** "Camry/Celica, Prius (2004), Stratus Coupe (1996, 2001)" → model keys. Null if its brackets don't pair up. */
    private fun modelList(s: String): List<String>? {
        val names = mutableListOf<String>()
        var depth = 0
        val current = StringBuilder()
        for (ch in s) {
            when {
                ch == '(' -> { depth++; current.append(ch) }
                ch == ')' -> { depth--; if (depth < 0) return null; current.append(ch) }
                ch == ',' && depth == 0 -> { names += current.toString(); current.clear() }
                else -> current.append(ch)
            }
        }
        if (depth != 0) return null
        names += current.toString()
        return names.flatMap { modelKeys(it) }.distinct()
    }

    // ------------------------------------------------------------------ model names

    /**
     * Words in the lists' model names that name a body, trim or variant rather than another model ("Ram Truck" is
     * a Ram, "Sebring Convertible/Sedan" a Sebring). Only for the lists' names: a saved model is matched whole.
     * "Diesel" stays: a diesel Ram's codes aren't a petrol Ram's.
     */
    private val VARIANT_WORDS = setOf("truck", "van", "wagon", "pickup", "sedan", "convertible", "hatchback", "turbo",
        "sohc", "dohc", "vtec", "cdi", "td", "sport", "trac", "gt", "cobra", "mach", "club")

    /** Misspellings in the source pages' model names. */
    private val TYPOS = mapOf("sratus" to "stratus", "ran" to "ram", "zephr" to "zephyr")

    private val BRACKETS = Regex("""\([^)]*\)""")
    private val ENGINE_SIZE = Regex("""\b\d\.\d(\s*l\b)?""") // "3.0L", and the "3.2" of Acura's "3.2CL"
    private val YEAR_SPAN = Regex("""\b\d{2}-\d{2}\b""")
    private val YEAR = Regex("""\b(19|20)\d{2}\b""")
    private val NOT_ALPHANUMERIC = Regex("[^a-z0-9]+")

    /** Lower case, no accents. */
    private fun plainLower(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        .lowercase(Locale.ROOT)

    /** A list's model name's words: no brackets, engine sizes, years or [VARIANT_WORDS]. */
    private fun listedWords(name: String): List<String> {
        val plain = plainLower(name).replace("pick-up", "pickup")
            .replace(BRACKETS, " ").replace(ENGINE_SIZE, " ").replace(YEAR_SPAN, " ").replace(YEAR, " ")
        return plain.split(NOT_ALPHANUMERIC).filter { it.isNotEmpty() && it !in VARIANT_WORDS }
    }

    /**
     * Keys for one model name as the lists write it: "Camry/Celica" → camry, celica; "Ram Truck/Van/Wagon" → ram;
     * "Town & Country 99-04" → towncountry. Single letters ("Sierra/C/K") aren't models on their own.
     */
    fun modelKeys(name: String): List<String> = name.split('/').mapNotNull { part ->
        listedWords(part).joinToString("").let { TYPOS[it] ?: it }.takeIf { it.length >= 2 }
    }

    /**
     * The lists' name for models a saved car may be called something else ("F-150" is in the F-Series). Only
     * whole names: "Ram ProMaster" isn't a Ram pickup, "Mustang Mach-E" isn't a Mustang, "Transit Connect" isn't
     * a Transit.
     */
    private val ALIASES: List<Pair<Regex, String>> = listOf(
        Regex("f[1-5]50(superduty)?") to "fseries",
        Regex("e[1-4]50") to "eseries",
        Regex("(ram|dodgeram)?[1-3]500") to "ram",
        Regex("silverado[1-3]500(hd)?") to "silverado",
        Regex("sierra[1-3]500(hd)?") to "sierra",
        Regex("grandcaravan") to "caravan",
        Regex("townandcountry") to "towncountry",
    )

    /**
     * Keys a saved car's model matches: its whole name with case, accents, spaces and punctuation ignored
     * ("CR-V", "cr v" → crv), and the lists' name for its family ([ALIASES]). Nothing shorter: a trim or body
     * typed after the model ("Civic EX") isn't matched, since it may be another car ("Montero Sport").
     */
    fun savedModelKeys(model: String?): Set<String> {
        val whole = model?.let { plainLower(it).filter { c -> c in 'a'..'z' || c in '0'..'9' } }.orEmpty()
        if (whole.isEmpty()) return emptySet()
        return setOfNotNull(whole, ALIASES.firstOrNull { (re, _) -> re.matches(whole) }?.second)
    }

    /** Lexus- and Infiniti-style names: letters then a 2–3 digit engine size ("ES300", "G35"); "GS450h" isn't one. */
    private val LETTERS_THEN_SIZE = Regex("([a-z]{1,3})\\d{2,3}")

    /** Whether [row] holds for a car of model [year] (null = unknown or not trusted) whose saved model has [modelKeys]. */
    fun holds(row: Row, year: Int?, modelKeys: Set<String>): Boolean {
        row.years?.let { if (year == null || year !in it) return false }
        val models = row.models ?: return true
        if (models.any { it in modelKeys }) return true
        // a model saved without its engine size ("ES", as the picker names it) matches every non-hybrid size of it
        // ("ES300", "ES350"); "ES 300h" is matched only by the hybrid's own name
        val whole = modelKeys.firstOrNull() ?: return false
        return whole.all { it in 'a'..'z' } && models.any { LETTERS_THEN_SIZE.matchEntire(it)?.groupValues?.get(1) == whole }
    }

    /**
     * The one meaning the [rows] (one make's rows for one code, already narrowed to the car's brand) give a car of
     * model [year] with saved [model]: null when none holds, or when those that hold disagree (a wrong meaning is
     * worse than none). Wording that differs only in case, spaces or punctuation counts as the same meaning.
     */
    fun meaning(rows: List<Row>, year: Int?, model: String?): Row? {
        val keys = savedModelKeys(model)
        val holding = rows.filter { holds(it, year, keys) }
        if (holding.isEmpty()) return null
        return holding.first().takeIf { first -> holding.all { sameMeaning(it.text, first.text) } }
    }

    private fun sameMeaning(a: String, b: String): Boolean = plain(a) == plain(b)
    private fun plain(s: String) = s.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    // ------------------------------------------------------------------ CSV

    /** One CSV record: its fields, the line it starts on, and what's wrong with it (null = fine). */
    private class Record(val fields: List<String>, val line: Int, val error: String?)

    /**
     * RFC 4180 records: commas between fields, quotes around fields with commas or quotes ("" inside is one
     * quote). Blank lines are skipped. A field with text after its closing quote, or a quote left open, is an error.
     */
    private fun csvRecords(text: String): List<Record> {
        val records = mutableListOf<Record>()
        var i = 0
        var line = 1
        val n = text.length
        while (i < n) {
            val start = line
            val fields = mutableListOf<String>()
            var error: String? = null
            val field = StringBuilder()
            var atRecordEnd = false
            while (!atRecordEnd) {
                field.clear()
                if (i < n && text[i] == '"') {
                    i++
                    var closed = false
                    while (i < n) {
                        val c = text[i]
                        if (c == '"') {
                            if (i + 1 < n && text[i + 1] == '"') { field.append('"'); i += 2; continue }
                            i++; closed = true; break
                        }
                        if (c == '\n') line++
                        field.append(c); i++
                    }
                    if (!closed) error = error ?: "a quote is never closed"
                    if (i < n && text[i] != ',' && text[i] != '\n' && text[i] != '\r') {
                        error = error ?: "text after a closing quote"
                        while (i < n && text[i] != ',' && text[i] != '\n') i++
                    }
                } else {
                    while (i < n && text[i] != ',' && text[i] != '\n' && text[i] != '\r') field.append(text[i++])
                }
                fields += field.toString()
                when {
                    i >= n -> atRecordEnd = true
                    text[i] == ',' -> i++
                    else -> { // \r\n or \n
                        if (text[i] == '\r') i++
                        if (i < n && text[i] == '\n') i++
                        line++
                        atRecordEnd = true
                    }
                }
            }
            if (!(fields.size == 1 && fields[0].isEmpty() && error == null)) records += Record(fields, start, error)
        }
        return records
    }
}
