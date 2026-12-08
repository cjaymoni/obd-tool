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

    private val engineRunning: Boolean get() = (rpm() ?: 0.0) > 400

    fun batteryLevel(v: Double? = batteryVolts()): Level = when {
        v == null -> Level.UNKNOWN
        engineRunning && v < 13.0 -> Level.ATTENTION       // not charging properly
        engineRunning && v > 15.0 -> Level.ATTENTION       // charging too hard
        !engineRunning && v < 12.0 -> Level.CRITICAL
        !engineRunning && v < 12.4 -> Level.ATTENTION
        else -> Level.GOOD
    }

    fun batteryNote(v: Double? = batteryVolts()): String = when (batteryLevel(v)) {
        Level.UNKNOWN -> "Not checked"
        Level.GOOD -> if (engineRunning) "Charging well" else "Healthy"
        Level.ATTENTION -> if (engineRunning) "Charging looks off" else "Getting low"
        Level.CRITICAL -> "Very low"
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
            hasSeriousCode() -> Area("Engine", Level.CRITICAL, plural(issueCount, "warning"), R.drawable.ic_engine_line, Target.CODES)
            issueCount > 0 -> Area("Engine", Level.ATTENTION, plural(issueCount, "warning"), R.drawable.ic_engine_line, Target.CODES)
            else -> Area("Engine", Level.GOOD, "No warnings", R.drawable.ic_engine_line, Target.CODES)
        }
        val v = batteryVolts()
        val battery = Area("Battery and charging", batteryLevel(v), v?.let { "%.1f V".format(it) } ?: "Not checked",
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
            null -> Area("Emissions test", Level.UNKNOWN, "Not checked", R.drawable.ic_cloud, Target.READINESS)
            0 -> Area("Emissions test", Level.GOOD, "Ready", R.drawable.ic_cloud, Target.READINESS)
            else -> Area("Emissions test", Level.ATTENTION, "Not ready yet", R.drawable.ic_cloud, Target.READINESS)
        }
        return listOf(engine, battery, temp, perf, emissions)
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
            codes.isNotEmpty() -> area(otherComputersLevel(codes), plural(codes.size, "warning"))
            asked.isEmpty() -> area(Level.UNKNOWN, "Not reachable on this make")
            asked.none { it.outcome == AllComputers.Outcome.ANSWERED } -> area(Level.UNKNOWN, "Didn't answer")
            else -> area(Level.GOOD, "No warnings")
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
