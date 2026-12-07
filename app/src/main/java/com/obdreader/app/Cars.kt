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
)

/** What the user types for a car. [cleaned] checks it. */
data class CarDetails(val name: String, val make: String? = null, val model: String? = null, val year: Int? = null) {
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
        return CarDetails(n, mk, md, year)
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

    /** Which saved car is connected. */
    sealed class Match {
        data class Saved(val car: Car) : Match()
        /** A real car that matches none of the saved ones: the UI offers to save it. */
        object Unsaved : Match()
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
        return car?.let { Match.Saved(it) } ?: Match.Unsaved
    }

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
