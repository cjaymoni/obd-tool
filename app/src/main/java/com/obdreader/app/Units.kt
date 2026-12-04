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
 */
object Units {

    enum class Temperature(val unit: String) { CELSIUS("°C"), FAHRENHEIT("°F") }

    /** Speed and distance go together: km/h and km, or mph and miles. */
    enum class Distance(val speedUnit: String, val distanceUnit: String) { KILOMETRES("km/h", "km"), MILES("mph", "mi") }

    enum class Pressure(val unit: String) { KPA("kPa"), PSI("psi"), BAR("bar") }

    /** Fuel economy; the fuel volume unit follows it (litres, US gallons or UK gallons). */
    enum class Economy(val unit: String, val volumeUnit: String) {
        L_PER_100KM("L/100 km", "L"), KM_PER_L("km/L", "L"), MPG_US("mpg", "gal"), MPG_UK("mpg", "gal")
    }

    data class Settings(
        val temperature: Temperature,
        val distance: Distance,
        val pressure: Pressure,
        val economy: Economy,
    )

    /** Ready-made choices for a settings screen. */
    enum class Preset(val label: String, val settings: Settings) {
        METRIC("Metric (°C, km/h, L/100 km)", Settings(Temperature.CELSIUS, Distance.KILOMETRES, Pressure.KPA, Economy.L_PER_100KM)),
        US("US (°F, mph, mpg)", Settings(Temperature.FAHRENHEIT, Distance.MILES, Pressure.PSI, Economy.MPG_US)),
        UK("UK (°C, mph, mpg)", Settings(Temperature.CELSIUS, Distance.MILES, Pressure.PSI, Economy.MPG_UK));

        companion object {
            /** The preset matching [s], or null if the units were mixed by hand. */
            fun of(s: Settings): Preset? = entries.firstOrNull { it.settings == s }
        }
    }

    /** The units in use. Metric until [ObdController] loads the saved choice. */
    @Volatile var current: Settings = Preset.METRIC.settings

    /** A value ready to show: [text] is the number with its unit, e.g. "203 °F" or "—" for no value. */
    data class Reading(val value: Double?, val unit: String, val decimals: Int) {
        /** Just the number (no unit), "—" for no value. */
        val number: String get() = value?.let { formatNumber(it, decimals) } ?: NO_VALUE
        val text: String get() = if (value == null) NO_VALUE else if (unit.isEmpty()) number else "$number $unit"
    }

    const val NO_VALUE = "—"
    private const val KM_PER_MILE = 1.609344
    private const val KPA_PER_PSI = 6.894757
    private const val L_PER_US_GAL = 3.785411784
    private const val L_PER_UK_GAL = 4.54609

    // ------------------------------------------------------------------ single quantities

    fun temperature(celsius: Double?, s: Settings = current, decimals: Int = 0): Reading =
        Reading(celsius?.let { if (s.temperature == Temperature.FAHRENHEIT) it * 9 / 5 + 32 else it }, s.temperature.unit, decimals)

    fun speed(kmh: Double?, s: Settings = current, decimals: Int = 0): Reading =
        Reading(kmh?.let { perKm(it, s) }, s.distance.speedUnit, decimals)

    fun distance(km: Double?, s: Settings = current, decimals: Int = 1): Reading =
        Reading(km?.let { perKm(it, s) }, s.distance.distanceUnit, decimals)

    fun pressure(kpa: Double?, s: Settings = current, decimals: Int? = null): Reading {
        val v = kpa?.let {
            when (s.pressure) { Pressure.KPA -> it; Pressure.PSI -> it / KPA_PER_PSI; Pressure.BAR -> it / 100 }
        }
        val d = decimals ?: when (s.pressure) { Pressure.KPA -> 0; Pressure.PSI -> 1; Pressure.BAR -> 2 }
        return Reading(v, s.pressure.unit, d)
    }

    /** Fuel volume (fuel used on a trip). */
    fun volume(litres: Double?, s: Settings = current, decimals: Int = 2): Reading =
        Reading(litres?.let { toVolume(it, s) }, s.economy.volumeUnit, decimals)

    /** Fuel flow (fuel rate, or use while stopped). */
    fun fuelRate(litresPerHour: Double?, s: Settings = current, decimals: Int = 2): Reading =
        Reading(litresPerHour?.let { toVolume(it, s) }, "${s.economy.volumeUnit}/h", decimals)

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

    // ------------------------------------------------------------------ live values

    /** The kind of quantity a live value is, from the unit it's defined in ([Pid.unit], always metric). */
    private enum class Kind { TEMPERATURE, SPEED, DISTANCE, PRESSURE, FUEL_RATE, OTHER }

    private fun kindOf(p: Pid): Kind = when (p.unit) {
        "°C" -> Kind.TEMPERATURE
        "km/h" -> Kind.SPEED
        "km" -> Kind.DISTANCE
        "kPa" -> Kind.PRESSURE
        "L/h" -> Kind.FUEL_RATE
        else -> Kind.OTHER // %, rpm, V, g/s, Pa (EVAP), Nm, λ…: the same everywhere
    }

    /** A live reading ([value] as reported by [onLiveValue][ObdView.onLiveValue], metric) in the chosen units. */
    fun live(p: Pid, value: Double?, s: Settings = current): Reading = when (kindOf(p)) {
        Kind.TEMPERATURE -> temperature(value, s, p.decimals)
        Kind.SPEED -> speed(value, s, p.decimals)
        Kind.DISTANCE -> distance(value, s, p.decimals)
        Kind.PRESSURE -> pressure(value, s, pressureDecimals(p, s))
        Kind.FUEL_RATE -> fuelRate(value, s, p.decimals)
        Kind.OTHER -> Reading(value, p.unit, p.decimals)
    }

    /** The unit a live value is shown in. */
    fun liveUnit(p: Pid, s: Settings = current): String = live(p, null, s).unit

    /** A live value's [Pid.min]..[Pid.max] in the chosen units, for dials and bars. */
    fun liveRange(p: Pid, s: Settings = current): ClosedFloatingPointRange<Double> =
        (live(p, p.min, s).value ?: p.min)..(live(p, p.max, s).value ?: p.max)

    /** Pressures in psi or bar are small numbers: show a decimal unless the scale is in the thousands. */
    private fun pressureDecimals(p: Pid, s: Settings): Int {
        if (s.pressure == Pressure.KPA) return p.decimals
        val top = pressure(p.max, s, 0).value ?: return p.decimals
        return if (top >= 1000) 0 else if (s.pressure == Pressure.PSI) 1 else 2
    }

    // ------------------------------------------------------------------ helpers

    private fun perKm(v: Double, s: Settings) = if (s.distance == Distance.MILES) v / KM_PER_MILE else v

    private fun toVolume(litres: Double, s: Settings) = when (s.economy) {
        Economy.MPG_US -> litres / L_PER_US_GAL
        Economy.MPG_UK -> litres / L_PER_UK_GAL
        else -> litres
    }

    /** Fixed decimals with "." and plain ASCII digits (the phone's locale could give other digits); no "-0". */
    private fun formatNumber(v: Double, decimals: Int): String {
        val d = decimals.coerceIn(0, 6)
        val scale = 10.0.pow(d)
        val rounded = (abs(v) * scale).roundToLong()
        val sign = if (v < 0 && rounded != 0L) "-" else ""
        if (d == 0) return sign + rounded.toString()
        val whole = rounded / scale.toLong()
        val frac = (rounded % scale.toLong()).toString().padStart(d, '0')
        return "$sign$whole.$frac"
    }

    /** For storage: the settings as a short string, and back (unknown or damaged text gives metric). */
    fun encode(s: Settings): String = listOf(s.temperature, s.distance, s.pressure, s.economy).joinToString(",") { it.name }

    fun decode(text: String?): Settings {
        val parts = text?.split(",") ?: return Preset.METRIC.settings
        if (parts.size != 4) return Preset.METRIC.settings
        return try {
            Settings(Temperature.valueOf(parts[0]), Distance.valueOf(parts[1]), Pressure.valueOf(parts[2]), Economy.valueOf(parts[3]))
        } catch (e: IllegalArgumentException) {
            Preset.METRIC.settings // a name from a newer or older app version: start from metric
        }
    }
}
