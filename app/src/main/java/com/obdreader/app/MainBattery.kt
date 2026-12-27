package com.obdreader.app

import kotlin.math.ceil
import kotlin.math.floor

/**
 * The main (high-voltage) battery of an electric car or plug-in hybrid: its health worked out from a charge the
 * user made. Pure, so it can be checked on a computer (tools/battery_check). Sources for the losses:
 * docs/battery-health.md.
 */

/** Where a main-battery figure comes from; [label] goes next to every one. Figures from two sources are never averaged. */
enum class BatterySource(val label: String) {
    CAR("Read from your car"),
    ESTIMATE("Estimate"),
}

/** What measured the energy the user typed in. */
enum class EnergyMeter(val label: String) {
    CHARGER("The charger"),
    METER("An electricity meter"),
    CAR("The car's screen"),
}

/**
 * How the car was charged, with the share of the energy that never reaches the battery ([lossMin]..[lossMax]),
 * as ADAC measured it on five electric cars in 2026.
 */
enum class ChargeType(val label: String, val lossMin: Double, val lossMax: Double) {
    /** 2.3 kW. */
    SOCKET("Household socket", 0.127, 0.242),
    /** From the lowest at 11–22 kW to the highest at 4.1 kW: public and home AC chargers lie between. */
    AC("Wallbox or AC charger", 0.051, 0.128),
    /** From a warm battery (lowest) to ADAC's highest overall loss. */
    DC("DC fast charger", 0.01, 0.15),
}

/** What the user types in after a charge. */
data class ChargeInput(
    /** The battery's usable capacity when the car was new, in kWh. */
    val originalKwh: Double,
    val startPercent: Double,
    val endPercent: Double,
    /** Energy charged, in kWh, as [meter] showed it. */
    val addedKwh: Double,
    val meter: EnergyMeter,
    /** How it was charged; not needed for the car's own figure. */
    val chargeType: ChargeType?,
)

/** Health as a range, in whole percent of the original capacity. */
data class HealthRange(val low: Int, val high: Int) {
    val text: String get() = if (low == high) "$low %" else "$low–$high %"
}

object ChargeEstimate {
    /** A smaller charge makes the rounding of the percentages count for too much. */
    const val MIN_ADDED_PERCENT = 50.0
    /** Usable sizes that exist, from a small plug-in hybrid to a big pickup. */
    val ORIGINAL_KWH = 4.0..250.0
    /** A result entirely outside this means a typing mistake, not a battery. */
    private val POSSIBLE_HEALTH = 40..115
    /** The percentages come from a screen that rounds to whole ones: each can be this far off. */
    private const val PERCENT_ROUNDING = 0.5

    /** Shown wherever an estimate is. */
    const val DISCLAIMER = "This is an estimate from the figures you typed, not a measurement. It isn't proof of the " +
        "battery's condition for buying or selling a car."

    /** Why [i] can't be used, as a sentence for the user; null = fine. */
    fun problem(i: ChargeInput): String? {
        val numbers = listOf(i.originalKwh, i.startPercent, i.endPercent, i.addedKwh)
        return when {
            numbers.any { !it.isFinite() } -> "Fill in every number."
            i.originalKwh !in ORIGINAL_KWH -> "The original capacity should be between ${ORIGINAL_KWH.start.toInt()} and ${ORIGINAL_KWH.endInclusive.toInt()} kWh."
            i.startPercent !in 0.0..100.0 || i.endPercent !in 0.0..100.0 -> "The start and end should be between 0 and 100 %."
            i.endPercent <= i.startPercent -> "The end should be higher than the start."
            i.endPercent - i.startPercent < MIN_ADDED_PERCENT -> "The charge has to add at least ${MIN_ADDED_PERCENT.toInt()} points, for example from 20 to 80 %."
            i.addedKwh <= 0 -> "The energy added should be more than 0 kWh."
            i.meter != EnergyMeter.CAR && i.chargeType == null -> "Choose how you charged."
            i.meter == EnergyMeter.METER && i.chargeType == ChargeType.DC -> "A DC fast charger shows its own figure. Choose \"${EnergyMeter.CHARGER.label}\"."
            else -> range(i).let {
                if (it.high < POSSIBLE_HEALTH.first || it.low > POSSIBLE_HEALTH.last)
                    "These numbers don't fit together: they'd mean a health of ${it.text}. Check the original capacity and the energy added."
                else null
            }
        }
    }

    /**
     * Health = energy stored / (percent added / 100) / original capacity × 100, worked out at both ends: the most and
     * the least that charging can lose, with the start and end percentages rounded against and in favour. Rounded
     * outwards. Only for an [i] with no [problem].
     */
    fun range(i: ChargeInput): HealthRange {
        val loss = losses(i)
        val added = i.endPercent - i.startPercent
        fun health(stored: Double, percentAdded: Double) = stored / (percentAdded / 100) / i.originalKwh * 100
        val low = health(i.addedKwh * (1 - loss.endInclusive), added + 2 * PERCENT_ROUNDING)
        val high = health(i.addedKwh * (1 - loss.start), added - 2 * PERCENT_ROUNDING)
        return HealthRange(floor(low).toInt(), ceil(high).toInt())
    }

    /** The share of the typed energy that didn't reach the battery. The car's own figure is taken as what did. */
    fun losses(i: ChargeInput): ClosedFloatingPointRange<Double> =
        if (i.meter == EnergyMeter.CAR) 0.0..0.0 else requireNotNull(i.chargeType).let { it.lossMin..it.lossMax }

    /** What the range allows for, for the result: "Allows for 5–13 % lost while charging…". */
    fun explanation(i: ChargeInput): String {
        val loss = losses(i)
        val rounding = "the car rounding its percentages"
        return if (i.meter == EnergyMeter.CAR) "Takes the car's figure as energy that reached the battery, and allows for $rounding. " +
            "Some cars show what they drew from the charger instead; then this reads too high."
        else "Allows for ${floor(loss.start * 100).toInt()}–${ceil(loss.endInclusive * 100).toInt()} % lost while charging (ADAC, 2026, " +
            "five electric cars) and for $rounding."
    }
}

/** A saved estimate. Only what was typed is kept: the result always comes from [ChargeEstimate], so it can't be out of date. */
data class CapacityEstimate(
    val id: Long,                 // = time in ms, like CheckRecord
    val timeMs: Long,
    val demo: Boolean,
    val input: ChargeInput,
    val carId: String? = null,    // the saved car it belongs to; null = not under a car
) {
    val health: HealthRange get() = ChargeEstimate.range(input)
}
