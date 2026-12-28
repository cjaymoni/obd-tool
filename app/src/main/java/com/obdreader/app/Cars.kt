package com.obdreader.app

/**
 * A car the user saved. Checks and code clears point at it by [id] (see [CheckRecord.carId]).
 * Stored with the check history (see [CheckHistory]), so a backup carries the cars too.
 */
data class Car(
    /** Random, made on the phone that saved the car; a backup keeps it, so the same car keeps its id on another phone. */
    val id: String,
    /** What the user calls it, e.g. "Mum's Corolla". Never blank. */
    val name: String,
    /** 17 characters; null = the car doesn't report one, or it was never read. At most one saved car has a given VIN. */
    val vin: String?,
    val make: String?,
    val model: String?,
    val year: Int?,
    /** [AdapterTarget.key] of the adapter last used with it: how a car without a VIN is recognised. */
    val adapterKey: String?,
    /** Last time it was connected or chosen (ms); 0 = never. */
    val lastUsedMs: Long,
    /** The car said it has no VIN (so a VIN read with its adapter means another car). */
    val reportsNoVin: Boolean = false,
    /** Fuel tank size in litres, as the user gave it (for the range, see [FuelRange]); null = not given. */
    val tankLitres: Double? = null,
    /** What moves it (petrol, diesel, hybrid, plug-in, electric), as the user gave it; null = not given (never [PowerType.UNKNOWN]). */
    val powerType: PowerType? = null,
    /** What its 12V battery is made of, as the user said ([ObdController.setBattery12VType]); null = not said. */
    val battery12V: Battery12VType? = null,
)

/**
 * What the user types for a car. [cleaned] checks it. [tankLitres] is the fuel tank size in litres.
 * [powerType]: null = not given; [ObdController.addCar] saves none, and [ObdController.updateCar] keeps the
 * car's own (so an edit screen that doesn't ask for it doesn't erase it). [PowerType.UNKNOWN] = none:
 * [ObdController.updateCar] clears it.
 */
data class CarDetails(
    val name: String, val make: String? = null, val model: String? = null, val year: Int? = null,
    val tankLitres: Double? = null, val powerType: PowerType? = null,
) {
    /**
     * Trimmed, empty texts as null.
     * @throws IllegalArgumentException with a plain sentence for the user when something can't be saved.
     */
    fun cleaned(): CarDetails {
        val n = name.trim()
        require(n.isNotEmpty()) { "Give the car a name." }
        require(n.length <= Cars.MAX_TEXT) { "The name is too long (at most ${Cars.MAX_TEXT} characters)." }
        val mk = make?.trim()?.ifEmpty { null }
        val md = model?.trim()?.ifEmpty { null }
        require((mk?.length ?: 0) <= Cars.MAX_TEXT && (md?.length ?: 0) <= Cars.MAX_TEXT) {
            "Make and model can be at most ${Cars.MAX_TEXT} characters."
        }
        require(year == null || year in Cars.YEARS) { "The year should be between ${Cars.YEARS.first} and ${Cars.YEARS.last}." }
        require(tankLitres == null || tankLitres in Cars.TANK_LITRES) { "That fuel tank size doesn't look right." }
        return CarDetails(n, mk, md, year, tankLitres, powerType)
    }
}

/** What's known about the connected car's VIN. */
sealed class ConnectedVin {
    data class Known(val vin: String) : ConnectedVin()
    /** The car answered, and has no VIN to give. */
    object NotReported : ConnectedVin()
    /** Not read yet, the read failed, or this adapter skips it. */
    object NotYet : ConnectedVin()

    companion object {
        /** From [Session.vin]. */
        fun of(sessionVin: String): ConnectedVin = when {
            sessionVin.length == Cars.VIN_LENGTH -> Known(sessionVin)
            sessionVin == Session.VIN_NOT_REPORTED -> NotReported
            else -> NotYet
        }
    }
}

/**
 * The rules for saved cars: which one is connected, which one a check belongs to, what the user may
 * attach to what. Pure, so they can be checked on a computer (tools/history_check).
 */
object Cars {
    /** More cars than anyone keeps; a backup with more is refused. */
    const val MAX_CARS = 50
    const val MAX_TEXT = 40
    const val VIN_LENGTH = 17
    val YEARS = 1900..2100
    /** Fuel tank sizes that make sense, in litres: a small motorbike to a big pickup. */
    val TANK_LITRES = 2.0..250.0

    /**
     * The power type to save from what the user typed ([CarDetails.powerType]) for a car that had [current]:
     * null (not asked) keeps [current], [PowerType.UNKNOWN] clears it, anything else replaces it. For a new
     * car pass [current] null.
     */
    fun powerTypeToSave(details: CarDetails, current: PowerType?): PowerType? = when (details.powerType) {
        null -> current
        PowerType.UNKNOWN -> null
        else -> details.powerType
    }

    /** Which saved car is connected. */
    sealed class Match {
        data class Saved(val car: Car) : Match()
        /**
         * A real car that matches none of the saved ones: the UI offers to save it. [likely] = a saved
         * car without a VIN used last with this adapter, probably this one saved before its VIN was read:
         * offer it first. It isn't taken by itself, since the adapter may have moved to another car.
         */
        data class Unsaved(val likely: Car? = null) : Match()
    }

    /**
     * What deciding the connected car comes to. Checks and clears made since the connection started
     * that are under [moveFrom] go under [checkCarId] ([moveFrom] null = none to move); [save] (if any)
     * is stored and takes this drive's checks that have no car.
     */
    data class Outcome(
        val save: Car?,
        val moveFrom: String?,
        /** The car new checks and clears go under (null = none). */
        val checkCarId: String?,
        val unsaved: Boolean,
        val likely: Car? = null,
        /**
         * [checkCarId] is known for sure: by the car's VIN, by the adapter when the car reports no VIN,
         * or because the user said so. A first guess by adapter while the VIN is being read isn't.
         */
        val sure: Boolean = false,
    ) {
        /** True when checks already saved change car. */
        val movesChecks: Boolean get() = save != null || moveFrom != null

        companion object {
            /** Not connected to a real car: no car for new checks, nothing to move. */
            val NONE = Outcome(null, null, null, unsaved = false)
        }
    }

    /**
     * The saved car that is connected: by VIN when the car gives one. Without a VIN, the car last used
     * with this adapter ([adapterKey], null = unknown); once the car has said it has no VIN, only a saved
     * car without one can be it. While the VIN is still being read, the adapter's car is a first guess
     * that the VIN may overturn.
     */
    fun match(cars: List<Car>, vin: ConnectedVin, adapterKey: String?): Match {
        val car = when (vin) {
            is ConnectedVin.Known -> cars.firstOrNull { it.vin == vin.vin }
            ConnectedVin.NotReported -> lastUsedWith(cars.filter { it.vin == null }, adapterKey)
            ConnectedVin.NotYet -> lastUsedWith(cars, adapterKey)
        }
        if (car != null) return Match.Saved(car)
        val likely = if (vin is ConnectedVin.Known) lastUsedWith(cars.filter { it.vin == null && !it.reportsNoVin }, adapterKey) else null
        return Match.Unsaved(likely)
    }

    /**
     * After connecting, once the VIN is read, or after a reconnect: which saved car is connected.
     * [before] = the car new checks went under until now; a different answer moves this drive's checks.
     * A car found again is marked used with this adapter. [beforeSure]: [before] was known for sure, so
     * finding it again without a VIN (a reconnect after a dropout) keeps it sure. Without a VIN, the
     * adapter's car is also sure when it's the only saved car (and was used last with this adapter): there's
     * no other saved car it could be; an unsaved car on this adapter would still count as it. With two or
     * more saved cars it isn't, since a car only remembers the adapter it used last.
     */
    fun matched(
        cars: List<Car>, vin: ConnectedVin, adapterKey: String?, before: String?, nowMs: Long, beforeSure: Boolean = false,
    ): Outcome =
        when (val m = match(cars, vin, adapterKey)) {
            is Match.Saved -> {
                val sure = vin != ConnectedVin.NotYet || (m.car.id == before && beforeSure) || onlyCarWith(cars, adapterKey)
                if (m.car.id == before) Outcome(null, null, before, unsaved = false, sure = sure)
                else Outcome(connected(m.car, vin, adapterKey, nowMs), before, m.car.id, unsaved = false, sure = sure)
            }
            is Match.Unsaved -> Outcome(null, before, null, unsaved = true, likely = m.likely)
        }

    /**
     * The user said [car] (saved, or just made) is the connected car. Check [refusalToConnect] first.
     * It takes the VIN and adapter, and this drive's checks go under it, wherever they were.
     */
    fun confirmed(car: Car, vin: ConnectedVin, adapterKey: String?, before: String?, nowMs: Long): Outcome =
        Outcome(connected(car, vin, adapterKey, nowMs), before?.takeIf { it != car.id }, car.id, unsaved = false, sure = true)

    /** The only saved car, and it was used last with [adapterKey]: no other saved car can be connected. */
    private fun onlyCarWith(cars: List<Car>, adapterKey: String?): Boolean =
        adapterKey != null && cars.singleOrNull()?.adapterKey == adapterKey

    private fun lastUsedWith(cars: List<Car>, adapterKey: String?): Car? =
        adapterKey?.let { key -> cars.filter { it.adapterKey == key }.maxByOrNull { it.lastUsedMs } }

    /**
     * Why [car] can't be the connected car, as a sentence for the user, or null if it can. A car can't
     * take a VIN that another saved car has, or that differs from its own.
     */
    fun refusalToConnect(car: Car, cars: List<Car>, vin: ConnectedVin): String? = when (vin) {
        is ConnectedVin.Known -> {
            val owner = cars.firstOrNull { it.vin == vin.vin && it.id != car.id }
            when {
                owner != null -> "The connected car is already saved as ${owner.name}."
                car.vin != null && car.vin != vin.vin -> "${car.name} has a different VIN from the connected car."
                else -> null
            }
        }
        ConnectedVin.NotReported -> if (car.vin != null) "${car.name} has a VIN, and the connected car doesn't report one." else null
        ConnectedVin.NotYet -> null
    }

    /** [car] as the connected car: takes the VIN (if it had none) and the adapter, and is marked used now. */
    fun connected(car: Car, vin: ConnectedVin, adapterKey: String?, nowMs: Long): Car = car.copy(
        vin = car.vin ?: (vin as? ConnectedVin.Known)?.vin,
        adapterKey = adapterKey ?: car.adapterKey,
        lastUsedMs = nowMs,
        reportsNoVin = car.reportsNoVin || vin == ConnectedVin.NotReported,
    )

    /**
     * Whether an unassigned check now belongs to [car]: any real (not demo) check with the car's VIN,
     * and any made since [sinceMs] (this connection) that has no other VIN. [sinceMs] null = only by VIN.
     */
    fun claims(car: Car, check: CheckRecord, sinceMs: Long?): Boolean {
        if (check.carId != null || check.demo) return false
        if (car.vin != null && check.vin == car.vin) return true
        return sinceMs != null && check.timeMs >= sinceMs && (check.vin == null || check.vin == car.vin)
    }

    /** Whether [check] may be put under [car] by hand: not a demo check, and no VIN that says it's another car. */
    fun canHold(car: Car, check: CheckRecord): Boolean =
        !check.demo && (check.vin == null || car.vin == null || check.vin == car.vin)
}
