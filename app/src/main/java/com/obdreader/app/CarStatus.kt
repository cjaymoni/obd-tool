package com.obdreader.app

/**
 * Read-only interpretation of [Session] for the health screens (UI side): turns codes and readings
 * into the four health states and five health areas the screens show. It never talks to the adapter.
 *
 * It only reports what the car's computer says; a "Good" result never means the whole car is fine.
 */
object CarStatus {
    enum class Level { GOOD, ATTENTION, CRITICAL, UNKNOWN }

    enum class Target { CODES, BATTERY, LIVE, READINESS }

    data class Area(val name: String, val level: Level, val detail: String, val iconRes: Int, val target: Target)

    private const val COOLANT = 0x05
    private const val MODULE_VOLTAGE = 0x42
    private const val SHORT_TRIM = 0x06
    private const val LONG_TRIM = 0x07

    val stored: List<String> get() = Session.codes?.first.orEmpty()
    val pending: List<String> get() = Session.codes?.second.orEmpty()
    val scanned: Boolean get() = Session.codes != null
    /** Codes found by the last scan; before a scan, the count the check-engine light reports. */
    val issueCount: Int get() = if (scanned) (stored + pending).distinct().size else Session.mil.second

    /** Check-engine light is on but the codes haven't been read yet. */
    val lightOnUnread: Boolean get() = !scanned && Session.mil.first == true

    fun coolant(): Double? = History.latest(COOLANT, 120_000)

    fun rpm(): Double? = History.latest(Pids.RPM, 10_000)

    /**
     * Battery volts: the car's live module voltage (last 2 minutes), else the adapter's own reading.
     * Live first, because the adapter's reading is taken once at connect and goes stale: a battery
     * that stops charging mid-drive must show here the same as in the driving alert.
     */
    fun batteryVolts(): Double? =
        liveBattery() ?: Session.battery.filter { it.isDigit() || it == '.' }.toDoubleOrNull()

    /** True while [batteryVolts] comes from a live reading (false = the adapter's reading at connect, or none). */
    fun batteryIsLive(): Boolean = liveBattery() != null

    /** How long a live module-voltage reading counts as current. */
    private const val LIVE_BATTERY_MS = 120_000L

    /** The live module voltage, if one arrived within [LIVE_BATTERY_MS]; shared so both callers agree. */
    private fun liveBattery(): Double? = History.latest(MODULE_VOLTAGE, LIVE_BATTERY_MS)

    val engineRunning: Boolean get() = (rpm() ?: 0.0) > AlertMonitor.RUNNING_RPM

    /** The 12V battery should be charging: the engine runs, or an electric car or hybrid is driving. */
    val carOn: Boolean get() = engineRunning ||
        ObdController.powerType.hasTractionBattery && (History.latest(Pids.SPEED, 10_000) ?: 0.0) > AlertMonitor.DRIVING_KMH

    /** What one 12V voltage says, by the same limits as the 12V checks and the driving alerts. */
    fun battery12V(v: Double? = batteryVolts()): Battery12VLive = Battery12V.live(v, carOn, ObdController.battery12VType)

    fun batteryLevel(v: Double? = batteryVolts()): Level = when (battery12V(v)) {
        Battery12VLive.NONE, Battery12VLive.NOT_JUDGED, Battery12VLive.CHARGING_UNCLEAR -> Level.UNKNOWN
        Battery12VLive.CHARGING, Battery12VLive.OFF_OK -> Level.GOOD
        Battery12VLive.NOT_CHARGING, Battery12VLive.TOO_HIGH, Battery12VLive.OFF_LOW -> Level.ATTENTION
        Battery12VLive.OFF_VERY_LOW -> Level.CRITICAL
    }

    fun batteryNote(v: Double? = batteryVolts()): String = when (battery12V(v)) {
        Battery12VLive.NONE -> "Not read yet"
        Battery12VLive.NOT_JUDGED -> "Not judged"
        Battery12VLive.CHARGING -> "Charging"
        Battery12VLive.CHARGING_UNCLEAR -> "Can't tell yet"
        Battery12VLive.NOT_CHARGING -> "May not be charging"
        Battery12VLive.TOO_HIGH -> "Too high"
        Battery12VLive.OFF_OK -> "Fine"
        Battery12VLive.OFF_LOW -> "Low"
        Battery12VLive.OFF_VERY_LOW -> "Very low"
    }

    fun coolantLevel(v: Double? = coolant()): Level = when {
        v == null -> Level.UNKNOWN
        v >= 110 -> Level.CRITICAL
        v >= 104 -> Level.ATTENTION
        else -> Level.GOOD
    }

    fun coolantNote(v: Double? = coolant()): String = when (coolantLevel(v)) {
        Level.UNKNOWN -> "Not checked"
        Level.GOOD -> if ((v ?: 0.0) < 70) "Warming up" else "Normal"
        Level.ATTENTION -> "Running warm"
        Level.CRITICAL -> "Too hot"
    }

    private fun fuelMixOff(): Boolean {
        val s = History.latest(SHORT_TRIM, 60_000) ?: return false
        val l = History.latest(LONG_TRIM, 60_000) ?: 0.0
        return kotlin.math.abs(s + l) > 10
    }

    /** Misfire codes P0300–P0312 count as serious. */
    private fun hasSeriousCode() = stored.any { it.startsWith("P030") || it.startsWith("P031") }

    private fun readinessIncomplete(): Int? = Session.readiness?.second?.count { it.state == Readiness.State.INCOMPLETE }

    fun overall(): Level = when {
        coolantLevel() == Level.CRITICAL || hasSeriousCode() -> Level.CRITICAL
        !scanned && Session.mil.first == null -> Level.UNKNOWN
        issueCount > 0 || Session.mil.first == true -> Level.ATTENTION
        else -> Level.GOOD
    }

    /** True when the problem dots should show on the engine / the exhaust in the car drawing. */
    fun engineIssue() = (stored + pending).any { !it.startsWith("P04") } || coolantLevel() == Level.CRITICAL
    fun exhaustIssue() = (stored + pending).any { it.startsWith("P04") }

    fun areas(): List<Area> {
        val engine = when {
            !scanned -> Area("Engine", Level.UNKNOWN, "Not checked yet", R.drawable.ic_engine_line, Target.CODES)
            hasSeriousCode() -> Area("Engine", Level.CRITICAL, plural(issueCount, "issue"), R.drawable.ic_engine_line, Target.CODES)
            issueCount > 0 -> Area("Engine", Level.ATTENTION, plural(issueCount, "issue"), R.drawable.ic_engine_line, Target.CODES)
            else -> Area("Engine", Level.GOOD, "No issues", R.drawable.ic_engine_line, Target.CODES)
        }
        val v = batteryVolts()
        val battery = Area("12V battery", batteryLevel(v), v?.let { "%.1f V".format(it) } ?: "Not checked",
            R.drawable.ic_battery, Target.BATTERY)
        val c = coolant()
        val temp = Area("Engine temperature", coolantLevel(c), c?.let { Units.temperature(it).text } ?: "Not checked",
            R.drawable.ic_thermo, Target.LIVE)
        val perf = when {
            History.latest(SHORT_TRIM, 60_000) == null -> Area("Engine performance", Level.UNKNOWN, "Not checked", R.drawable.ic_gauge, Target.LIVE)
            fuelMixOff() -> Area("Engine performance", Level.ATTENTION, "Fuel mix is off", R.drawable.ic_gauge, Target.LIVE)
            else -> Area("Engine performance", Level.GOOD, "Running normally", R.drawable.ic_gauge, Target.LIVE)
        }
        val inc = readinessIncomplete()
        val emissions = when (inc) {
            null -> Area("Emissions self-checks", Level.UNKNOWN, "Not checked", R.drawable.ic_cloud, Target.READINESS)
            0 -> Area("Emissions self-checks", Level.GOOD, "Ready", R.drawable.ic_cloud, Target.READINESS)
            else -> Area("Emissions self-checks", Level.ATTENTION, "Not ready yet", R.drawable.ic_cloud, Target.READINESS)
        }
        return listOf(engine, battery, temp, perf, emissions)
    }

    // ------------------------------------------------------------------ oil and fuel (Home's reading cards)

    private const val OIL = 0x5C
    private const val FUEL = 0x2F

    fun oil(): Double? = History.latest(OIL, 120_000)
    fun fuel(): Double? = History.latest(FUEL, 120_000)

    /** Oil runs hotter than coolant; the driving alert goes off at 130 °C. */
    fun oilLevel(v: Double? = oil()): Level = when {
        v == null -> Level.UNKNOWN
        v >= 130 -> Level.CRITICAL
        v >= 120 -> Level.ATTENTION
        else -> Level.GOOD
    }

    fun oilNote(v: Double? = oil()): String = when (oilLevel(v)) {
        Level.UNKNOWN -> "Not checked"
        Level.GOOD -> if ((v ?: 0.0) < 70) "Warming up" else "Normal"
        Level.ATTENTION -> "Running warm"
        Level.CRITICAL -> "Too hot"
    }

    fun fuelLevel(v: Double? = fuel()): Level = when {
        v == null -> Level.UNKNOWN
        v <= 10 -> Level.ATTENTION
        else -> Level.GOOD
    }

    // ------------------------------------------------------------------ parts of the car (Home's map, Issues)

    /** The parts of the car issues are grouped under, in the order Home and Issues list them. */
    enum class Part(val label: String, val iconRes: Int) {
        ENGINE("Engine", R.drawable.ic_tt_engine),
        EXHAUST("Exhaust", R.drawable.ic_exhaust),
        GEARBOX("Gearbox", R.drawable.ic_gearbox),
        OTHERS(OTHER_COMPUTERS, R.drawable.ic_wrench),
    }

    /** One part's state: how serious, a short note ("2 issues", "No issues") and its codes, most serious first. */
    data class PartStatus(val part: Part, val level: Level, val note: String, val codes: List<Dtc>)

    /**
     * The part a code is about: the other computers' codes (ABS, airbags, body) together; the gearbox's own
     * computer and the gearbox range (P07–P09); the exhaust and emissions range (P04); the engine for the rest.
     */
    fun partOf(d: Dtc): Part = when {
        isOtherComputer(d.address) -> Part.OTHERS
        d.system == Dtc.System.TRANSMISSION || d.code.startsWith("P07") || d.code.startsWith("P08") || d.code.startsWith("P09") -> Part.GEARBOX
        d.code.startsWith("P04") -> Part.EXHAUST
        else -> Part.ENGINE
    }

    /** How serious one code is, from its urgency: "see a mechanic today" is red, the rest amber. */
    fun codeLevel(d: Dtc): Level = if (urgencyOf(d).step == 2) Level.CRITICAL else Level.ATTENTION

    /** Every part with its codes ([allWarnings] split by [partOf]). */
    fun parts(all: List<Dtc> = allWarnings()): List<PartStatus> {
        val byPart = all.groupBy(::partOf)
        return Part.values().map { part ->
            val codes = byPart[part].orEmpty()
            val other = if (part == Part.OTHERS) otherComputers(codes) else null
            when {
                codes.isNotEmpty() -> PartStatus(part, if (codes.any { codeLevel(it) == Level.CRITICAL }) Level.CRITICAL else Level.ATTENTION,
                    plural(codes.size, "issue"), codes)
                part == Part.ENGINE && coolantLevel() == Level.CRITICAL -> PartStatus(part, Level.CRITICAL, "Too hot", codes)
                part == Part.OTHERS -> PartStatus(part, other?.level ?: Level.UNKNOWN, other?.detail ?: "Not checked yet", codes)
                !scanned -> PartStatus(part, Level.UNKNOWN, "Not checked yet", codes)
                else -> PartStatus(part, Level.GOOD, "No issues", codes)
            }
        }
    }

    /** The emissions self-checks ("7 of 8 ready"), or null when they haven't been read. */
    fun readinessNote(): Pair<Level, String>? {
        val tested = Session.readiness?.second?.filter { it.state != Readiness.State.NOT_SUPPORTED } ?: return null
        val ready = tested.count { it.state == Readiness.State.COMPLETE }
        return (if (ready == tested.size) Level.GOOD else Level.ATTENTION) to "$ready of ${tested.size} ready"
    }

    // ------------------------------------------------------------------ other computers (ABS, airbags, body…)

    /** The Health row for the computers a normal check doesn't reach. */
    const val OTHER_COMPUTERS = "Brakes, airbags and body"

    /** Reply addresses of the standard diagnostic range (7E8–7EF): the computers the emissions scan reaches too. */
    private val ENGINE_RANGE: Set<String> = AllComputers.STANDARD.map { it.reply }.toSet()

    /** True for a computer outside the engine range (ABS, airbags, body, instruments), by its reply address. */
    fun isOtherComputer(replyAddress: String?): Boolean = replyAddress != null && replyAddress !in ENGINE_RANGE

    /**
     * The emissions scan's codes plus those read from each computer, once each, most serious kind first. A code
     * an engine-range computer also gave in the computer read shows once, as the emissions scan's (that one has
     * the freeze frame and the history); the same code from two other computers shows under each.
     */
    fun mergeWarnings(emissions: List<Dtc>, fromComputers: List<Dtc>): List<Dtc> {
        val emissionCodes = emissions.map { it.code }.toSet()
        val extra = fromComputers.filter { isOtherComputer(it.address) || it.code !in emissionCodes }
        return (emissions + extra).sortedBy { it.kind.ordinal }.distinctBy { it.code to it.address }
    }

    /**
     * Every warning code from the last emissions scan, once each, stored first. A car often reports a code as
     * both confirmed and seen once (and two computers can report the same one): it keeps the most
     * serious kind, so lists match the issue count.
     */
    fun warningList(): List<Dtc> = Session.dtcList.ifEmpty {
        stored.map { Dtc(it, Dtc.Kind.STORED, "") } + pending.map { Dtc(it, Dtc.Kind.PENDING, "") } +
            Session.permanent.map { Dtc(it, Dtc.Kind.PERMANENT, "") }
    }.sortedBy { it.kind.ordinal }.distinctBy { it.code }

    /**
     * Every warning code: the emissions scan's ([warningList]) and those read from each computer with "Check other
     * computers" ([Session.computerScan]), most serious kind first. See [mergeWarnings].
     */
    fun allWarnings(): List<Dtc> = mergeWarnings(warningList(), Session.computerScan?.codes.orEmpty())

    /** The codes from the computers a normal check doesn't reach (ABS, airbags, body, instruments). */
    fun otherWarnings(): List<Dtc> = allWarnings().filter { isOtherComputer(it.address) }

    /**
     * The car's overall level with the other computers' codes counted: [overall] for the engine, raised to
     * [otherComputersLevel] when that is more serious (and used alone when only the other computers were read).
     * Everything that states one overall status (Home, the bell, the shared report) uses this, so they agree
     * with the Health card.
     */
    fun overallWithOthers(others: List<Dtc> = otherWarnings()): Level {
        val engine = overall()
        if (others.isEmpty()) return engine
        val fromOthers = otherComputersLevel(others)
        return when {
            engine == Level.CRITICAL || fromOthers == Level.CRITICAL -> Level.CRITICAL
            else -> Level.ATTENTION // the other computers' codes are at least worth a look, whatever the engine says
        }
    }

    /** True when the overall level is serious only because of the other computers (the engine itself isn't). */
    fun seriousOnlyElsewhere(others: List<Dtc> = otherWarnings()): Boolean =
        overall() != Level.CRITICAL && overallWithOthers(others) == Level.CRITICAL

    /** [issueCount] plus the other computers' codes: the number beside [overallWithOthers]. */
    fun totalIssueCount(others: List<Dtc> = otherWarnings()): Int = issueCount + others.size

    /**
     * How serious one code from the other computers (ABS, airbags, body, instruments) is: red only when that
     * computer has its warning light on for it; confirmed with the light off, or pending, is amber. The one rule
     * for these codes: the Health row, Home, the code's card and detail, the to-do and the report all go by it.
     */
    fun otherCodeLevel(d: Dtc): Level = if (d.warningLightOn == true) Level.CRITICAL else Level.ATTENTION

    /** The other computers' codes together: the most serious of [otherCodeLevel], green for none. */
    fun otherComputersLevel(codes: List<Dtc>): Level = when {
        codes.any { otherCodeLevel(it) == Level.CRITICAL } -> Level.CRITICAL
        codes.isNotEmpty() -> Level.ATTENTION
        else -> Level.GOOD
    }

    /** The other computers asked in the last read of every computer (none before a read). */
    private fun otherReports(): List<AllComputers.Report> =
        Session.computerScan?.reports.orEmpty().filter { isOtherComputer(it.computer.reply) }

    /**
     * The other computers as a health area, or null when there's nothing to say yet (no code scan and no
     * computer read). "Not checked yet" until they're read, so no codes there never reads as all fine.
     */
    fun otherComputers(codes: List<Dtc> = otherWarnings()): Area? {
        val scan = Session.computerScan
        fun area(level: Level, detail: String) = Area(OTHER_COMPUTERS, level, detail, R.drawable.ic_wrench, Target.CODES)
        if (scan == null) return when {
            ObdController.otherComputersUnavailable != null -> area(Level.UNKNOWN, "Can't be read on this car")
            scanned -> area(Level.UNKNOWN, "Not checked yet")
            else -> null
        }
        val asked = otherReports()
        return when {
            codes.isNotEmpty() -> area(otherComputersLevel(codes), plural(codes.size, "issue"))
            asked.isEmpty() -> area(Level.UNKNOWN, "Not reachable on this make")
            asked.none { it.outcome == AllComputers.Outcome.ANSWERED } -> area(Level.UNKNOWN, "Didn't answer")
            else -> area(Level.GOOD, "No issues")
        }
    }

    /**
     * One short line saying which computers a check covered, for a "no warnings" state: without it, no codes
     * would read as all fine when the brakes and airbags were never asked.
     */
    fun checkedLine(): String {
        val scan = Session.computerScan
            ?: return if (ObdController.otherComputersUnavailable != null) "Only the engine's codes can be read on this car."
                else "Only the engine and gearbox were checked, not the brakes, airbags or body."
        val asked = otherReports()
        if (!scan.knowsMake || asked.isEmpty()) return "The engine and gearbox were checked. The brakes and airbags can't be reached on this make yet."
        val (answered, silent) = asked.partition { it.outcome == AllComputers.Outcome.ANSWERED }
        return buildString {
            append("Checked the engine and gearbox")
            if (answered.isNotEmpty()) append(", and the ${systemWords(answered.map { it.computer.system })}")
            append(".")
            if (silent.isNotEmpty()) append(" The ${systemWords(silent.map { it.computer.system })} couldn't be read.")
        }
    }

    /** "brakes (ABS), airbags and instruments": each system once, as words in a sentence. Empty for none. */
    fun systemWords(systems: List<Dtc.System>): String {
        val names = systems.distinct().map { it.label.replaceFirstChar { c -> c.lowercase() } }
        return if (names.size <= 1) names.firstOrNull().orEmpty() else names.dropLast(1).joinToString(", ") + " and " + names.last()
    }

    fun plural(n: Int, word: String) = "$n $word${if (n == 1) "" else "s"}"

    // colour tokens for a level
    fun fill(l: Level) = when (l) { Level.GOOD -> R.color.green; Level.ATTENTION -> R.color.amber; Level.CRITICAL -> R.color.red; Level.UNKNOWN -> R.color.muted }
    fun textColor(l: Level) = when (l) { Level.GOOD -> R.color.green_text; Level.ATTENTION -> R.color.amber_text; Level.CRITICAL -> R.color.red_text; Level.UNKNOWN -> R.color.muted }
    fun soft(l: Level) = when (l) { Level.GOOD -> R.color.green_bg; Level.ATTENTION -> R.color.amber_bg; Level.CRITICAL -> R.color.red_bg; Level.UNKNOWN -> R.color.surface2 }
    fun hero(l: Level) = when (l) { Level.GOOD -> R.color.hero_green; Level.ATTENTION -> R.color.hero_amber; Level.CRITICAL -> R.color.hero_red; Level.UNKNOWN -> R.color.hero_muted }
    fun icon(l: Level) = when (l) { Level.GOOD -> R.drawable.ic_check; Level.ATTENTION -> R.drawable.ic_warning; Level.CRITICAL -> R.drawable.ic_octagon; Level.UNKNOWN -> R.drawable.ic_question }
}
