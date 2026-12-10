package com.obdreader.app

import android.content.Context

/** A point on a vehicle picture, as fractions of its width and height (0..1 from the top left). */
data class PicturePoint(val x: Float, val y: Float)

/**
 * The paint colours a car can be shown in. Every body type has a photo in each, from the side and from above, so a
 * colour is a choice of picture, not something painted on. [swatch] is the paint as a flat colour, for the picker.
 */
enum class CarColour(val label: String, val swatch: Int) {
    WHITE("White", 0xFFF1F2F3.toInt()),
    BLACK("Black", 0xFF1C1E21.toInt()),
    GREY("Grey", 0xFF85878C.toInt()),
    BLUE("Blue", 0xFF1F4E8F.toInt()),
    RED("Red", 0xFFA7212A.toInt());

    companion object {
        val DEFAULT = WHITE

        /** Colours saved before there were only these five, by their old swatch, mapped to the closest one. */
        private val LEGACY = mapOf(
            0xFFF4F4F2.toInt() to WHITE, 0xFF111214.toInt() to BLACK, 0xFFB9BCC0.toInt() to GREY,
            0xFF5A5D62.toInt() to GREY, 0xFFB3141B.toInt() to RED, 0xFF1D4FA8.toInt() to BLUE,
            0xFF14213F.toInt() to BLUE, 0xFF2E5A38.toInt() to GREY, 0xFFB8A27E.toInt() to WHITE,
            0xFF5B3A26.toInt() to BLACK, 0xFFE0701A.toInt() to RED, 0xFFE8C21C.toInt() to WHITE,
        )

        /** The colour saved as [argb]: one of these by its swatch, else an old one by [LEGACY]. */
        fun of(argb: Int): CarColour = values().firstOrNull { it.swatch == argb } ?: LEGACY[argb] ?: DEFAULT
    }
}

/** A body type's pictures, one per [CarColour], named [stem]_<colour> (see [PictureDownloads]). */
class ColourPictures(private val stem: String) {
    operator fun get(colour: CarColour): String = stem + "_" + colour.name.lowercase()
}

/**
 * The vehicle from above (Health, Dashboard): its pictures, and where the engine and the exhaust are on them.
 * Every top picture is 1:2, nose up, centred and framed the same (with room for its soft shadow), so only how far
 * down the engine (halfway along the bonnet) and the exhaust (the rear bumper) are differs.
 */
class TopView(val pictures: ColourPictures, engineY: Float, exhaustY: Float) {
    val engine = PicturePoint(0.5f, engineY)
    val exhaust = PicturePoint(0.5f, exhaustY)
}

/**
 * The body type the user picked for a car (UI only): which pictures the app shows for it, from the side ([side]: Home,
 * the setup and the widget; 3:2, facing left) and from above ([top]: Health and the Dashboard).
 * The saved car itself ([Car]) has no body type, so the choice is kept on the phone, per car id.
 */
enum class VehicleType(val label: String, val side: ColourPictures, val top: TopView) {
    SEDAN("Sedan",
        ColourPictures("vehicle_sedan"),
        TopView(ColourPictures("vehicle_top_sedan"), 0.17f, 0.92f)),
    HATCHBACK("Hatchback",
        ColourPictures("vehicle_hatchback"),
        TopView(ColourPictures("vehicle_top_hatchback"), 0.18f, 0.90f)),
    SUV("SUV",
        ColourPictures("vehicle_suv"),
        TopView(ColourPictures("vehicle_top_suv"), 0.17f, 0.92f)),
    WAGON("Wagon",
        ColourPictures("vehicle_wagon"),
        TopView(ColourPictures("vehicle_top_wagon"), 0.16f, 0.92f)),
    COUPE("Coupe",
        ColourPictures("vehicle_coupe"),
        TopView(ColourPictures("vehicle_top_coupe"), 0.18f, 0.92f)),
    CONVERTIBLE("Convertible",
        ColourPictures("vehicle_convertible"),
        TopView(ColourPictures("vehicle_top_convertible"), 0.23f, 0.89f)),
    MINIVAN("Minivan",
        ColourPictures("vehicle_minivan"),
        TopView(ColourPictures("vehicle_top_minivan"), 0.14f, 0.91f)),
    PICKUP("Pickup",
        ColourPictures("vehicle_pickup"),
        TopView(ColourPictures("vehicle_top_pickup"), 0.16f, 0.92f)),
    CARGO_VAN("Cargo van",
        ColourPictures("vehicle_cargo_van"),
        TopView(ColourPictures("vehicle_top_cargo_van"), 0.13f, 0.92f));

    companion object {
        val DEFAULT = SEDAN
    }
}

/**
 * Where the body type and colour of each saved car are kept. The demo car and unsaved cars show [VehicleType.DEFAULT],
 * and so does a car saved as a type the app no longer offers (the motorbike, taken out while the app is for cars only).
 */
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

    /** The colour the user picked for a car ([CarColour.DEFAULT] when none). The demo car keeps one too. */
    fun colour(ctx: Context, carId: String?): CarColour =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(colourKey(carId), 0)
            .let { if (it == 0) CarColour.DEFAULT else CarColour.of(it) }

    fun setColour(ctx: Context, carId: String?, colour: CarColour) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(colourKey(carId), colour.swatch).apply()

    private fun colourKey(carId: String?) = "colour:" + (carId ?: "demo")

    /** The car the app is showing now, for its colour (the demo car has no id). */
    fun currentId(): String? = if (Session.isDemo) null else ObdController.currentCar?.id

    /** The body type of the car the app is showing now. */
    fun current(ctx: Context): VehicleType =
        if (Session.isDemo) VehicleType.DEFAULT else of(ctx, ObdController.currentCar?.id)

    /** The colour of the car the app is showing now. */
    fun currentColour(ctx: Context): CarColour = colour(ctx, currentId())

    /** The pictures to download first: this car's, then every body type in its colour (the body-type picker). */
    fun firstPictures(ctx: Context): List<String> {
        val type = current(ctx)
        val colour = currentColour(ctx)
        return listOf(type.side[colour], type.top.pictures[colour]) + VehicleType.values().map { it.side[colour] }
    }
}
