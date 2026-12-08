package com.obdreader.app

import android.content.Context

/** A point on a vehicle picture, as fractions of its width and height (0..1 from the top left). */
data class PicturePoint(val x: Float, val y: Float)

/**
 * The vehicle from above (Health, Dashboard): its picture, and where the engine and the exhaust are on it.
 * Every top picture is 1:2, nose up, centred and framed the same (with room for its soft shadow), so only how far
 * down the engine (halfway along the bonnet) and the exhaust (the rear bumper) are differs.
 */
class TopView(val picture: Int, engineY: Float, exhaustY: Float) {
    val engine = PicturePoint(0.5f, engineY)
    val exhaust = PicturePoint(0.5f, exhaustY)
}

/**
 * The body type the user picked for a car (UI only): which pictures the app shows for it (from the side on Home,
 * the setup and the widget; from above on Health and the Dashboard), and where the engine and the exhaust are on
 * the side picture (for the warning spots on Home).
 * The saved car itself ([Car]) has no body type, so the choice is kept on the phone, per car id.
 */
enum class VehicleType(
    val label: String,
    val picture: Int,
    val top: TopView,
    // every car picture faces left with the bonnet's front edge and the back corner in about the same place
    val engine: PicturePoint = PicturePoint(0.23f, 0.49f),
    val exhaust: PicturePoint = PicturePoint(0.97f, 0.55f),
) {
    SEDAN("Sedan", R.drawable.vehicle_sedan, TopView(R.drawable.vehicle_top_sedan, 0.17f, 0.90f)),
    HATCHBACK("Hatchback", R.drawable.vehicle_hatchback, TopView(R.drawable.vehicle_top_hatchback, 0.17f, 0.90f)),
    SUV("SUV", R.drawable.vehicle_suv, TopView(R.drawable.vehicle_top_suv, 0.17f, 0.90f)),
    WAGON("Wagon", R.drawable.vehicle_wagon, TopView(R.drawable.vehicle_top_wagon, 0.14f, 0.92f)),
    COUPE("Coupe", R.drawable.vehicle_coupe, TopView(R.drawable.vehicle_top_coupe, 0.19f, 0.90f)),
    CONVERTIBLE("Convertible", R.drawable.vehicle_convertible, TopView(R.drawable.vehicle_top_convertible, 0.18f, 0.90f)),
    MINIVAN("Minivan", R.drawable.vehicle_minivan, TopView(R.drawable.vehicle_top_minivan, 0.14f, 0.91f)),
    PICKUP("Pickup", R.drawable.vehicle_pickup, TopView(R.drawable.vehicle_top_pickup, 0.13f, 0.91f)),
    CARGO_VAN("Cargo van", R.drawable.vehicle_cargo_van, TopView(R.drawable.vehicle_top_cargo_van, 0.12f, 0.91f)),
    // from above, a motorbike's engine is under the tank and its exhaust by the rear mudguard
    MOTORBIKE("Motorbike", R.drawable.vehicle_motorbike, TopView(R.drawable.vehicle_top_motorbike, 0.47f, 0.81f),
        engine = PicturePoint(0.48f, 0.58f), exhaust = PicturePoint(0.64f, 0.70f));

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
