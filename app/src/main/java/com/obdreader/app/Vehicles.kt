package com.obdreader.app

import android.content.Context

/** A point on a vehicle picture, as fractions of its width and height (0..1 from the top left). */
data class PicturePoint(val x: Float, val y: Float)

/**
 * The body type the user picked for a car (UI only): which picture the app shows for it, and where the
 * engine and the exhaust are on that picture (for the warning spots on Home).
 * The saved car itself ([Car]) has no body type, so the choice is kept on the phone, per car id.
 */
enum class VehicleType(
    val label: String,
    val picture: Int,
    // every car picture faces left with the bonnet's front edge and the back corner in about the same place
    val engine: PicturePoint = PicturePoint(0.23f, 0.49f),
    val exhaust: PicturePoint = PicturePoint(0.97f, 0.55f),
) {
    SEDAN("Sedan", R.drawable.vehicle_sedan),
    HATCHBACK("Hatchback", R.drawable.vehicle_hatchback),
    SUV("SUV", R.drawable.vehicle_suv),
    WAGON("Wagon", R.drawable.vehicle_wagon),
    COUPE("Coupe", R.drawable.vehicle_coupe),
    CONVERTIBLE("Convertible", R.drawable.vehicle_convertible),
    MINIVAN("Minivan", R.drawable.vehicle_minivan),
    PICKUP("Pickup", R.drawable.vehicle_pickup),
    CARGO_VAN("Cargo van", R.drawable.vehicle_cargo_van),
    MOTORBIKE("Motorbike", R.drawable.vehicle_motorbike, engine = PicturePoint(0.48f, 0.58f), exhaust = PicturePoint(0.64f, 0.70f));

    companion object {
        val DEFAULT = SEDAN
    }
}

/** Where the body type of each saved car is kept. The demo car and unsaved cars show [VehicleType.DEFAULT]. */
object Vehicles {
    private const val PREFS = "vehicles"

    fun of(ctx: Context, carId: String?): VehicleType {
        if (carId == null) return VehicleType.DEFAULT
        val name = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(carId, null)
        return VehicleType.values().firstOrNull { it.name == name } ?: VehicleType.DEFAULT
    }

    fun set(ctx: Context, carId: String, type: VehicleType) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(carId, type.name).apply()

    fun forget(ctx: Context, carId: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(carId).apply()

    /** The picture for the car the app is showing now. */
    fun current(ctx: Context): VehicleType =
        if (Session.isDemo) VehicleType.DEFAULT else of(ctx, ObdController.currentCar?.id)
}
