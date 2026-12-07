package com.obdreader.app

import android.content.Context

/**
 * Range: how far the car can still go on the fuel in its tank. The fuel left is the car's fuel level
 * (PID 2F, %) of the tank size the user gave for the car ([Car.tankLitres]); it lasts as long as the
 * car's recent fuel use says. That use is learned per car from the trip computer over its last
 * [WINDOW_KM] of driving and kept on the phone, so the range is steady from the start of a drive. A car
 * with nothing learned yet uses this drive's once it has gone [MIN_KM].
 *
 * Idling counts: the trip computer adds fuel whenever the engine runs, so time spent stopped with the engine
 * on (traffic, waiting with the air conditioning on) adds litres without distance and shortens the range in
 * proportion to how much this car usually idles. Idling fuel is saved every [SAVE_L] as well as every
 * [SAVE_KM], so a drive that ends with a long idle still counts it.
 *
 * Cars that report neither fuel rate nor air flow (see [Trip.fuelRate]) have no fuel use, so no range.
 * The rules ([Use], [rangeKm]) are pure, so they can be checked on a computer (tools/range_check).
 */
object FuelRange {
    /** The demo car's tank, so the range can be tried without a car. */
    const val DEMO_TANK_L = 50.0
    /** What the demo car's fuel use is learned under. */
    const val DEMO_KEY = "demo"
    /** Fuel use follows about this much recent driving. */
    const val WINDOW_KM = 500.0
    /** Less driving than this says too little about fuel use. */
    const val MIN_KM = 3.0
    /** The learned figure is saved after each this much driving… */
    const val SAVE_KM = 1.0
    /** …or this much fuel, which idling burns without any distance (about 6–10 minutes of it). */
    const val SAVE_L = 0.1

    /** Fuel use: [litres] over [km] of driving (idling included, since it burns fuel too). */
    data class Use(val km: Double, val litres: Double) {
        /** L/100 km, or null when there's too little driving to tell or no fuel was counted. */
        val lPer100km: Double? get() = if (km >= MIN_KM && litres > 0) litres / km * 100 else null

        /** With [more] driving added; past [WINDOW_KM] the older driving fades out in proportion. */
        operator fun plus(more: Use): Use {
            val k = km + more.km
            val l = litres + more.litres
            return if (k <= WINDOW_KM) Use(k, l) else Use(WINDOW_KM, l * WINDOW_KM / k)
        }
    }

    /**
     * The car whose driving teaches fuel use, or null to learn nothing: the demo car, or the saved car
     * [carId] once [carIsSure] (found by its VIN, a car that reports none, or picked by the user). A first
     * guess by adapter alone isn't enough: with one adapter moved between cars it may be the other car, and
     * an adapter that skips the VIN read would keep that guess for the whole drive.
     */
    fun learningKey(isDemo: Boolean, carId: String?, carIsSure: Boolean): String? = when {
        isDemo -> DEMO_KEY
        carIsSure -> carId
        else -> null
    }

    /** Whether [more] driving or idling since the last save is enough to save: [SAVE_KM] or [SAVE_L]. */
    fun dueToSave(more: Use) = more.km >= SAVE_KM || more.litres >= SAVE_L

    /** How far [fuelPct] % of a [tankL] litre tank goes at [use], in km; null when any of them is unknown. */
    fun rangeKm(fuelPct: Double?, tankL: Double?, use: Use?): Double? {
        val per100 = use?.lPer100km ?: return null
        if (fuelPct == null || !fuelPct.isFinite() || tankL == null) return null
        return fuelPct.coerceIn(0.0, 100.0) / 100 * tankL / per100 * 100
    }

    // ---------------------------------------------------------------- learning, per car, on the phone

    private const val PREFS = "obd_fuel_use"
    /** The car the trip's driving is counted for, and how much of the trip is already in its figure. */
    private var key: String? = null
    private var countedKm = 0.0
    private var countedL = 0.0

    /**
     * With the trip computer, about once a second while live data runs. [carKey] = the car being driven
     * ([Car.id], [DEMO_KEY]; null = a car that isn't saved, so nothing is learned). Adds the driving since
     * the last save to the car's figure every [SAVE_KM] or [SAVE_L] (see [dueToSave]). A new car, or a trip
     * that starts again, counts from there.
     */
    @Synchronized
    fun track(ctx: Context, carKey: String?, trip: TripStats) {
        val fuel = trip.fuelUsedL
        if (carKey == null || fuel == null) { key = null; return }
        if (carKey != key || trip.distanceKm < countedKm || fuel < countedL) {
            key = carKey; countedKm = trip.distanceKm; countedL = fuel
            return
        }
        val more = Use(trip.distanceKm - countedKm, fuel - countedL)
        if (!dueToSave(more)) return
        save(ctx, carKey, load(ctx, carKey)?.plus(more) ?: more)
        countedKm = trip.distanceKm; countedL = fuel
    }

    /** [carKey]'s fuel use: what was learned before, plus this drive's driving not saved yet. Null = unknown. */
    @Synchronized
    fun use(ctx: Context, carKey: String?, trip: TripStats): Use? {
        if (carKey == null) return null
        val saved = load(ctx, carKey)
        val fuel = trip.fuelUsedL
        val unsaved = if (carKey == key && fuel != null) Use(trip.distanceKm - countedKm, fuel - countedL)
            .takeIf { it.km >= 0 && it.litres >= 0 } else null
        return when {
            saved == null -> unsaved
            unsaved == null -> saved
            else -> saved + unsaved
        }
    }

    /** Forget a deleted car's fuel use. */
    @Synchronized
    fun forget(ctx: Context, carKey: String) {
        prefs(ctx).edit().remove("$carKey.km").remove("$carKey.l").apply()
        if (key == carKey) key = null
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load(ctx: Context, carKey: String): Use? {
        val p = prefs(ctx)
        val km = p.getFloat("$carKey.km", 0f).toDouble()
        val litres = p.getFloat("$carKey.l", 0f).toDouble()
        return if (km > 0 || litres > 0) Use(km, litres) else null   // idling before any driving is fuel too
    }

    private fun save(ctx: Context, carKey: String, use: Use) {
        prefs(ctx).edit().putFloat("$carKey.km", use.km.toFloat()).putFloat("$carKey.l", use.litres.toFloat()).apply()
    }
}
