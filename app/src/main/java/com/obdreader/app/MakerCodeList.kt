package com.obdreader.app

import java.net.URI
import java.text.Normalizer
import java.util.Locale

/**
 * The maker code lists: the repo's `maker-codes/<maker>.csv` files (`code,description,applies_to,source_url`),
 * shipped in the app as [MakerCodeData]. Their meanings come mostly from code-lookup websites, not from maker
 * documents, so [DtcDescriptions] uses one only when no cited entry covers the code for the car, and marks it
 * [DtcDescriptions.Info.fromList].
 *
 * `applies_to` (see maker-codes/README.md) is empty (the maker's cars), model years ("1995-2009" or "1998"),
 * years and models ("2001-2009 Camry Hybrid, Prius"), or models only (GM). A row limited by year holds only for
 * a car whose model year is known and in the range; a row limited by model only for a saved car whose model
 * matches one of them ([modelKeys], [savedModelKeys]).
 *
 * Pure (no Android): [parse] is given the file's text.
 */
internal object MakerCodeList {

    /** The first line every file must have. */
    const val HEADER = "code,description,applies_to,source_url"

    /**
     * One usable row.
     * @property years the model years it holds for; null = any year
     * @property models model keys ([modelKeys]) it holds for; null = any model; empty = a model limit the app
     *   can't read, so the row is never used
     */
    class Row(
        val code: String,
        val text: String,
        val years: IntRange?,
        val models: List<String>?,
        val source: DtcDescriptions.DtcSource,
    )

    /** A row that was skipped, and why. [line] counts from 1 (the header). */
    data class Problem(val file: String, val line: Int, val reason: String) {
        override fun toString() = "maker-codes/$file.csv line $line: $reason"
    }

    /** What [parse] made of one file: the usable rows and the skipped ones. */
    class Parsed(val rows: List<Row>, val problems: List<Problem>)

    /** Model years a row may name: OBD-II starts in the 1990s; anything outside this is a typo. */
    private val YEAR_RANGE = 1980..2100

    private val CODE = Regex("[PCBU][0-3][0-9A-F]{3}")
    private val APPLIES_TO = Regex("""(\d{4})(?:-(\d{4}))?(?:\s+(.+))?""")

    /**
     * Pages about cars other than the make's usual ones, whose rows the CSV gives only years for (the code was on
     * that page alone): they hold only for these models. Without this they'd reach every car of the make in those
     * years: a Sprinter's (Mercedes diesel) or a Stealth's (Mitsubishi) meaning on a Neon, an Isuzu-built
     * Passport's on a Civic, a hybrid's or a Cummins diesel's on any other car. Keyed by the source URL's path.
     */
    private val PAGE_MODELS: Map<String, List<String>> = mapOf(
        "/dodge/sprinter-2-7l-cdi3-0l-td3-5l-2003-2007/" to listOf("Sprinter"),
        "/dodge/stealth-3-03-0l-turbo-stratus-coupe-2-43-0l-1996-2001-2005/" to listOf("Stealth", "Stratus Coupe"),
        "/chrysler/sebring-coupe-2-43-0l/" to listOf("Sebring Coupe"),
        "/dodge/ram-truck-5-9l-turbo-diesel-1999-2002/" to listOf("Ram Truck"),
        "/dodge/ram-truck-5-96-7l-turbo-diesel-2003-2008/" to listOf("Ram Truck"),
        "/honda/passport-3-2l-1996-2002/" to listOf("Passport"),
        "/acura/slx-3-23-5l-1996-1999/" to listOf("SLX"),
        "/honda/accord-hybrid-3-0l-civic-hybrid-1-3l-insight-1-0l-2000-2009/" to listOf("Accord Hybrid", "Civic Hybrid", "Insight"),
        "/toyota/camry-hybrid-2-4l-highlander-hybrid-3-3l-prius-1-5l-2001-2009/" to listOf("Camry Hybrid", "Highlander Hybrid", "Prius"),
        "/lexus/gs450h-ls600h-rx400h-2006-2009/" to listOf("GS450h", "LS600h", "RX400h"),
    )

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
        val rows = ArrayList<Row>(records.size)
        for (record in records.drop(1)) {
            if (record.error != null) {
                problems += Problem(file, record.line, record.error)
                continue
            }
            when (val result = row(record.fields, read, sources, scopes)) {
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
        val models = scope.models ?: PAGE_MODELS[source.documentId]?.flatMap { modelKeys(it) }
        return RowResult.Ok(Row(code, text, scope.years, models, source))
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

    /** Words that name a body, trim or engine of a model rather than another model ("Ram Truck" is a Ram). */
    private val VARIANT_WORDS = setOf("truck", "van", "wagon", "pickup", "sedan", "convertible", "hatchback", "turbo",
        "diesel", "sohc", "dohc", "vtec", "cdi", "td", "sport", "trac", "gt", "cobra", "mach", "club")

    /** Words that make another car of a model, with its own codes: "Camry Hybrid" isn't a Camry here. */
    private val DISTINCT_WORDS = setOf("hybrid", "coupe", "electric", "ev", "phev", "plugin")

    /** Misspellings in the source pages' model names. */
    private val TYPOS = mapOf("sratus" to "stratus", "ran" to "ram", "zephr" to "zephyr")

    private val BRACKETS = Regex("""\([^)]*\)""")
    private val ENGINE_SIZE = Regex("""\b\d\.\d(\s*l\b)?""") // "3.0L", and the "3.2" of Acura's "3.2CL"
    private val YEAR_SPAN = Regex("""\b\d{2}-\d{2}\b""")
    private val YEAR = Regex("""\b(19|20)\d{2}\b""")
    private val NOT_ALPHANUMERIC = Regex("[^a-z0-9]+")

    /** A model name's words: lower case, no accents, brackets, engine sizes, years or [VARIANT_WORDS]. */
    private fun words(name: String): List<String> {
        val plain = Normalizer.normalize(name, Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            .lowercase(Locale.ROOT)
            .replace("pick-up", "pickup")
            .replace(BRACKETS, " ").replace(ENGINE_SIZE, " ").replace(YEAR_SPAN, " ").replace(YEAR, " ")
        return plain.split(NOT_ALPHANUMERIC).filter { it.isNotEmpty() && it !in VARIANT_WORDS }
    }

    /**
     * Keys for one model name as the lists write it: "Camry/Celica" → camry, celica; "Ram Truck/Van/Wagon" → ram;
     * "Town & Country 99-04" → towncountry. Single letters ("Sierra/C/K") aren't models on their own.
     */
    fun modelKeys(name: String): List<String> = name.split('/').mapNotNull { part ->
        words(part).joinToString("").let { TYPOS[it] ?: it }.takeIf { it.length >= 2 }
    }

    /**
     * Keys a saved car's model can match: the whole name ("Silverado 1500" → silverado1500), each shorter start of
     * it (silverado) unless the words left out make another car ("Camry Hybrid" isn't a Camry), and the list's name
     * for a model family ("F-150" → fseries, "1500" → ram).
     */
    fun savedModelKeys(model: String?): Set<String> {
        val w = model?.let { words(it) }.orEmpty()
        if (w.isEmpty()) return emptySet()
        val keys = linkedSetOf(w.joinToString(""))
        for (n in w.size - 1 downTo 1) {
            if (w.drop(n).none { it in DISTINCT_WORDS }) keys += w.take(n).joinToString("")
        }
        return keys.flatMap { listOfNotNull(it, FAMILIES.firstOrNull { (re, _) -> re.matches(it) }?.second) }.toSet()
    }

    /** Model names a saved car may have for a family the lists name as one. */
    private val FAMILIES = listOf(Regex("f[1-7]50") to "fseries", Regex("e[1-4]50") to "eseries", Regex("[1-5]500") to "ram")

    /** Lexus- and Infiniti-style names: letters then a 2–3 digit engine size ("ES300", "G35"); "GS450h" isn't one. */
    private val LETTERS_THEN_SIZE = Regex("([a-z]{1,3})\\d{2,3}")

    /** Whether [row] holds for a car of model [year] (null = unknown) whose saved model has [modelKeys]. */
    fun holds(row: Row, year: Int?, modelKeys: Set<String>): Boolean {
        row.years?.let { if (year == null || year !in it) return false }
        val models = row.models ?: return true
        if (models.any { it in modelKeys }) return true
        // a model saved without its engine size ("ES") matches every size of it ("ES300", "ES350")
        val first = modelKeys.firstOrNull() ?: return false
        return first.all { it.isLetter() } && models.any { LETTERS_THEN_SIZE.matchEntire(it)?.groupValues?.get(1) == first }
    }

    /**
     * The one meaning the [rows] (one make's rows for one code) give a car of model [year] with saved [model]:
     * null when none holds, or when those that hold disagree (a wrong meaning is worse than none). Wording that
     * differs only in case, spaces or punctuation counts as the same meaning.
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
