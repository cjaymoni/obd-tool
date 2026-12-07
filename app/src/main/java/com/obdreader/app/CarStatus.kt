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
        History.latest(MODULE_VOLTAGE, 120_000) ?: Session.battery.filter { it.isDigit() || it == '.' }.toDoubleOrNull()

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

    fun plural(n: Int, word: String) = "$n $word${if (n == 1) "" else "s"}"

    // colour tokens for a level
    fun fill(l: Level) = when (l) { Level.GOOD -> R.color.green; Level.ATTENTION -> R.color.amber; Level.CRITICAL -> R.color.red; Level.UNKNOWN -> R.color.muted }
    fun textColor(l: Level) = when (l) { Level.GOOD -> R.color.green_text; Level.ATTENTION -> R.color.amber_text; Level.CRITICAL -> R.color.red_text; Level.UNKNOWN -> R.color.muted }
    fun soft(l: Level) = when (l) { Level.GOOD -> R.color.green_bg; Level.ATTENTION -> R.color.amber_bg; Level.CRITICAL -> R.color.red_bg; Level.UNKNOWN -> R.color.surface2 }
    fun hero(l: Level) = when (l) { Level.GOOD -> R.color.hero_green; Level.ATTENTION -> R.color.hero_amber; Level.CRITICAL -> R.color.hero_red; Level.UNKNOWN -> R.color.hero_muted }
    fun icon(l: Level) = when (l) { Level.GOOD -> R.drawable.ic_check; Level.ATTENTION -> R.drawable.ic_warning; Level.CRITICAL -> R.drawable.ic_octagon; Level.UNKNOWN -> R.drawable.ic_question }
}
