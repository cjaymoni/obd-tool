package com.obdreader.app

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Display units. Everything inside the app stays metric (readings, alert thresholds, history, trip,
 * recordings); this turns a metric value into what the user wants to see, with its unit and number of
 * decimals. The UI calls these instead of converting numbers itself.
 *
 * Pure (no Android). [current] is read from any thread; [ObdController.units] stores the choice.
 *
 * Pressures are shown as the car reports them: gauge or absolute isn't marked (the value's label says,
 * e.g. "Rail pressure (abs.)"), so "psi" here can mean psia or psig like on any workshop tool.
 */
object Units {

    enum class Temperature(val unit: String) { CELSIUS("°C"), FAHRENHEIT("°F") }

    /** Speed and distance go together: km/h and km, or mph and miles. */
    enum class Distance(val speedUnit: String, val distanceUnit: String) { KILOMETRES("km/h", "km"), MILES("mph", "mi") }

    /**
     * Pressure. PSI also gives the other imperial units that go with it in a workshop: small
     * pressures (EVAP, metric Pa) in inches of water and torque in lb-ft.
     */
    enum class Pressure(val unit: String) { KPA("kPa"), PSI("psi"), BAR("bar") }

    /** Fuel economy. MPG_UK is miles per UK (imperial) gallon. */
    enum class Economy(val unit: String) { L_PER_100KM("L/100 km"), KM_PER_L("km/L"), MPG_US("mpg"), MPG_UK("mpg") }

    /** Fuel volume (fuel used, fuel rate). Separate from economy: UK pumps sell litres but cars quote mpg. */
    enum class Volume(val unit: String) { LITRES("L"), US_GALLONS("gal"), UK_GALLONS("gal") }

    data class Settings(
        val temperature: Temperature,
        val distance: Distance,
        val pressure: Pressure,
        val economy: Economy,
        val volume: Volume,
    )

    /** Ready-made choices for a settings screen. */
    enum class Preset(val label: String, val settings: Settings) {
        METRIC("Metric (°C, km/h, L/100 km)", Settings(Temperature.CELSIUS, Distance.KILOMETRES, Pressure.KPA, Economy.L_PER_100KM, Volume.LITRES)),
        US("US (°F, mph, mpg)", Settings(Temperature.FAHRENHEIT, Distance.MILES, Pressure.PSI, Economy.MPG_US, Volume.US_GALLONS)),
        UK("UK (°C, mph, mpg)", Settings(Temperature.CELSIUS, Distance.MILES, Pressure.PSI, Economy.MPG_UK, Volume.LITRES));

        companion object {
            /** The preset matching [s], or null if the units were mixed by hand. */
            fun of(s: Settings): Preset? = entries.firstOrNull { it.settings == s }
        }
    }

    /**
     * The units in use. Metric until [ObdController] loads the saved choice. Only [ObdController.units]
     * sets it (that also saves it); UI code sets that, never this.
     */
    @Volatile var current: Settings = Preset.METRIC.settings

    /**
     * A value ready to show: [text] is the number with its unit, e.g. "203 °F", or "—" for no value
     * (null, or not a number / infinite from a bad calculation).
     */
    data class Reading(val value: Double?, val unit: String, val decimals: Int) {
        private val hasValue: Boolean get() = value != null && value.isFinite()
        /** Just the number (no unit), "—" for no value. */
        val number: String get() = if (hasValue) formatNumber(value!!, decimals) else NO_VALUE
        val text: String get() = if (!hasValue) NO_VALUE else if (unit.isEmpty()) number else "$number $unit"
    }

    const val NO_VALUE = "—"
    /** Most decimals any value is shown with. */
    const val MAX_DECIMALS = 6
    private const val KM_PER_MILE = 1.609344
    private const val KPA_PER_PSI = 6.894757
    private const val L_PER_US_GAL = 3.785411784
    private const val L_PER_UK_GAL = 4.54609
    private const val PA_PER_INCH_WATER = 249.08891
    private const val NM_PER_LB_FT = 1.3558179483

    // ------------------------------------------------------------------ single quantities

    fun temperature(celsius: Double?, s: Settings = current, decimals: Int = 0): Reading =
        Reading(celsius?.let { if (s.temperature == Temperature.FAHRENHEIT) it * 9 / 5 + 32 else it }, s.temperature.unit, decimals)

    fun speed(kmh: Double?, s: Settings = current, decimals: Int = 0): Reading =
        Reading(kmh?.let { perKm(it, s) }, s.distance.speedUnit, decimals)

    fun distance(km: Double?, s: Settings = current, decimals: Int = 1): Reading =
        Reading(km?.let { perKm(it, s) }, s.distance.distanceUnit, decimals)

    /** Pressure from kPa; [decimals] null = a sensible default for the unit (psi 1, bar 2). */
    fun pressure(kpa: Double?, s: Settings = current, decimals: Int? = null): Reading {
        val v = kpa?.let {
            when (s.pressure) { Pressure.KPA -> it; Pressure.PSI -> it / KPA_PER_PSI; Pressure.BAR -> it / 100 }
        }
        val d = decimals ?: when (s.pressure) { Pressure.KPA -> 0; Pressure.PSI -> 1; Pressure.BAR -> 2 }
        return Reading(v, s.pressure.unit, d)
    }

    /** Fuel volume (fuel used on a trip). */
    fun volume(litres: Double?, s: Settings = current, decimals: Int = 2): Reading =
        Reading(litres?.let { toVolume(it, s) }, s.volume.unit, decimals)

    /** Litres from a fuel volume the user typed in their unit (e.g. a tank size in gallons). */
    fun litres(volume: Double, s: Settings = current): Double = when (s.volume) {
        Volume.US_GALLONS -> volume * L_PER_US_GAL
        Volume.UK_GALLONS -> volume * L_PER_UK_GAL
        Volume.LITRES -> volume
    }

    /** Fuel flow (fuel rate, or use while stopped). */
    fun fuelRate(litresPerHour: Double?, s: Settings = current, decimals: Int = 2): Reading =
        Reading(litresPerHour?.let { toVolume(it, s) }, "${s.volume.unit}/h", decimals)

    /**
     * Fuel economy from L/100 km. Distance per fuel (mpg, km/L) is the inverse, so 0 or less (no
     * fuel used, or a bad estimate) has no value rather than infinity.
     */
    fun economy(lPer100km: Double?, s: Settings = current, decimals: Int = 1): Reading {
        val v = lPer100km?.let { l ->
            when (s.economy) {
                Economy.L_PER_100KM -> l
                else -> if (l <= 0.0) null else when (s.economy) {
                    Economy.KM_PER_L -> 100 / l
                    Economy.MPG_US -> 100 / l * L_PER_US_GAL / KM_PER_MILE
                    else -> 100 / l * L_PER_UK_GAL / KM_PER_MILE
                }
            }
        }
        return Reading(v, s.economy.unit, decimals)
    }

    /**
     * Small pressure from Pa (EVAP system): inches of water with psi, else Pa. An inch of water is
     * about 250 Pa, so it gets more decimals, or a 5 Pa reading and a 6 Pa limit would look the same.
     */
    fun smallPressure(pa: Double?, s: Settings = current, decimals: Int = 0): Reading =
        if (s.pressure == Pressure.PSI) Reading(pa?.let { it / PA_PER_INCH_WATER }, "inH2O", (decimals + 2).coerceIn(2, 4))
        else Reading(pa, "Pa", decimals)

    /** Torque from Nm: lb-ft with psi, else Nm. */
    fun torque(nm: Double?, s: Settings = current, decimals: Int = 0): Reading =
        if (s.pressure == Pressure.PSI) Reading(nm?.let { it / NM_PER_LB_FT }, "lb-ft", decimals)
        else Reading(nm, "Nm", decimals)

    // ------------------------------------------------------------------ values with a metric unit

    /** The kind of quantity a value is, from the metric unit it's given in. */
    private enum class Kind { TEMPERATURE, SPEED, DISTANCE, PRESSURE, SMALL_PRESSURE, SMALL_PRESSURE_RATE, TORQUE, VOLUME, FUEL_RATE, OTHER }

    private fun kindOf(metricUnit: String): Kind = when (metricUnit) {
        "°C" -> Kind.TEMPERATURE
        "km/h" -> Kind.SPEED
        "km" -> Kind.DISTANCE
        "kPa" -> Kind.PRESSURE
        "Pa" -> Kind.SMALL_PRESSURE
        "Pa/s" -> Kind.SMALL_PRESSURE_RATE
        "Nm" -> Kind.TORQUE
        "L" -> Kind.VOLUME
        "L/h" -> Kind.FUEL_RATE
        else -> Kind.OTHER // %, rpm, V, g/s, λ, ° (crank angle), ms…: the same everywhere
    }

    /**
     * Any metric [value] given with its [metricUnit] (e.g. a self-test result: [TestResult.value],
     * [TestResult.min], [TestResult.max] with [TestResult.unit]) in the chosen units. Units the app
     * doesn't convert come back unchanged. Temperatures are taken as readings, not differences.
     */
    fun of(value: Double?, metricUnit: String, decimals: Int, s: Settings = current): Reading = when (kindOf(metricUnit)) {
        Kind.TEMPERATURE -> temperature(value, s, decimals)
        Kind.SPEED -> speed(value, s, decimals)
        Kind.DISTANCE -> distance(value, s, decimals)
        Kind.PRESSURE -> pressure(value, s, pressureDecimals(decimals, s))
        Kind.SMALL_PRESSURE -> smallPressure(value, s, decimals)
        Kind.SMALL_PRESSURE_RATE -> smallPressure(value, s, decimals).let { it.copy(unit = it.unit + "/s") }
        Kind.TORQUE -> torque(value, s, decimals)
        Kind.VOLUME -> volume(value, s, decimals)
        Kind.FUEL_RATE -> fuelRate(value, s, decimals)
        Kind.OTHER -> Reading(value, metricUnit, decimals)
    }

    /** A number with no unit (rpm, %, a count), with plain digits whatever the phone's language. */
    fun number(value: Double?, decimals: Int = 0): String = Reading(value, "", decimals).number

    // ------------------------------------------------------------------ live values

    /** A live reading ([value] as reported by [onLiveValue][ObdView.onLiveValue], metric) in the chosen units. */
    fun live(p: Pid, value: Double?, s: Settings = current): Reading {
        if (kindOf(p.unit) != Kind.PRESSURE || s.pressure == Pressure.KPA) return of(value, p.unit, p.decimals, s)
        // fuel rail pressure runs to thousands of psi: a decimal there is noise
        val top = pressure(p.max, s, 0).value ?: 0.0
        return pressure(value, s, if (top >= 1000) 0 else pressureDecimals(p.decimals, s))
    }

    /** The unit a live value is shown in. */
    fun liveUnit(p: Pid, s: Settings = current): String = live(p, null, s).unit

    /**
     * A live value's [Pid.min]..[Pid.max] in the chosen units, for dials and bars. Converted exactly
     * (100..200 km/h becomes 62.1..124.3 mph); a dial may round the ends outward to whole numbers.
     */
    fun liveRange(p: Pid, s: Settings = current): ClosedFloatingPointRange<Double> =
        (live(p, p.min, s).value ?: p.min)..(live(p, p.max, s).value ?: p.max)

    /** psi and bar are bigger units than kPa, so they need more decimals than the kPa value had. */
    private fun pressureDecimals(kpaDecimals: Int, s: Settings): Int = when (s.pressure) {
        Pressure.KPA -> kpaDecimals
        Pressure.PSI -> (kpaDecimals + 1).coerceIn(1, 3)
        Pressure.BAR -> (kpaDecimals + 2).coerceIn(2, 3)
    }

    // ------------------------------------------------------------------ helpers

    private fun perKm(v: Double, s: Settings) = if (s.distance == Distance.MILES) v / KM_PER_MILE else v

    private fun toVolume(litres: Double, s: Settings) = when (s.volume) {
        Volume.US_GALLONS -> litres / L_PER_US_GAL
        Volume.UK_GALLONS -> litres / L_PER_UK_GAL
        Volume.LITRES -> litres
    }

    /** Fixed decimals with "." and plain ASCII digits (the phone's locale could give other digits); no "-0". */
    private fun formatNumber(v: Double, decimals: Int): String {
        val d = decimals.coerceIn(0, MAX_DECIMALS)
        val scale = 10.0.pow(d)
        val rounded = (abs(v) * scale).roundToLong()
        val sign = if (v < 0 && rounded != 0L) "-" else ""
        if (d == 0) return sign + rounded.toString()
        val whole = rounded / scale.toLong()
        val frac = (rounded % scale.toLong()).toString().padStart(d, '0')
        return "$sign$whole.$frac"
    }

    private const val SETTINGS_FIELDS = 5

    /** For storage: the settings as a short string, and back (unknown or damaged text gives metric). */
    fun encode(s: Settings): String = listOf(s.temperature, s.distance, s.pressure, s.economy, s.volume).joinToString(",") { it.name }

    fun decode(text: String?): Settings {
        val parts = text?.split(",") ?: return Preset.METRIC.settings
        if (parts.size != SETTINGS_FIELDS) return Preset.METRIC.settings
        return try {
            Settings(
                Temperature.valueOf(parts[0]), Distance.valueOf(parts[1]), Pressure.valueOf(parts[2]),
                Economy.valueOf(parts[3]), Volume.valueOf(parts[4]),
            )
        } catch (e: IllegalArgumentException) {
            Preset.METRIC.settings // a name from a newer or older app version: start from metric
        }
    }
}
