package com.obdreader.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache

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

/** One picture of a body type per [CarColour], in the enum's order. */
class Pictures(private vararg val ids: Int) {
    init { require(ids.size == CarColour.values().size) }
    operator fun get(colour: CarColour): Int = ids[colour.ordinal]
}

/**
 * The vehicle from above (Health, Dashboard): its pictures, and where the engine and the exhaust are on them.
 * Every top picture is 1:2, nose up, centred and framed the same (with room for its soft shadow), so only how far
 * down the engine (halfway along the bonnet) and the exhaust (the rear bumper) are differs.
 */
class TopView(val pictures: Pictures, engineY: Float, exhaustY: Float) {
    val engine = PicturePoint(0.5f, engineY)
    val exhaust = PicturePoint(0.5f, exhaustY)
}

/**
 * The body type the user picked for a car (UI only): which pictures the app shows for it, from the side ([side]: Home,
 * the setup and the widget; 3:2, facing left) and from above ([top]: Health and the Dashboard).
 * The saved car itself ([Car]) has no body type, so the choice is kept on the phone, per car id.
 */
enum class VehicleType(val label: String, val side: Pictures, val top: TopView) {
    SEDAN("Sedan",
        Pictures(R.drawable.vehicle_sedan_white, R.drawable.vehicle_sedan_black, R.drawable.vehicle_sedan_grey, R.drawable.vehicle_sedan_blue, R.drawable.vehicle_sedan_red),
        TopView(Pictures(R.drawable.vehicle_top_sedan_white, R.drawable.vehicle_top_sedan_black, R.drawable.vehicle_top_sedan_grey, R.drawable.vehicle_top_sedan_blue, R.drawable.vehicle_top_sedan_red), 0.17f, 0.92f)),
    HATCHBACK("Hatchback",
        Pictures(R.drawable.vehicle_hatchback_white, R.drawable.vehicle_hatchback_black, R.drawable.vehicle_hatchback_grey, R.drawable.vehicle_hatchback_blue, R.drawable.vehicle_hatchback_red),
        TopView(Pictures(R.drawable.vehicle_top_hatchback_white, R.drawable.vehicle_top_hatchback_black, R.drawable.vehicle_top_hatchback_grey, R.drawable.vehicle_top_hatchback_blue, R.drawable.vehicle_top_hatchback_red), 0.18f, 0.90f)),
    SUV("SUV",
        Pictures(R.drawable.vehicle_suv_white, R.drawable.vehicle_suv_black, R.drawable.vehicle_suv_grey, R.drawable.vehicle_suv_blue, R.drawable.vehicle_suv_red),
        TopView(Pictures(R.drawable.vehicle_top_suv_white, R.drawable.vehicle_top_suv_black, R.drawable.vehicle_top_suv_grey, R.drawable.vehicle_top_suv_blue, R.drawable.vehicle_top_suv_red), 0.17f, 0.92f)),
    WAGON("Wagon",
        Pictures(R.drawable.vehicle_wagon_white, R.drawable.vehicle_wagon_black, R.drawable.vehicle_wagon_grey, R.drawable.vehicle_wagon_blue, R.drawable.vehicle_wagon_red),
        TopView(Pictures(R.drawable.vehicle_top_wagon_white, R.drawable.vehicle_top_wagon_black, R.drawable.vehicle_top_wagon_grey, R.drawable.vehicle_top_wagon_blue, R.drawable.vehicle_top_wagon_red), 0.16f, 0.92f)),
    COUPE("Coupe",
        Pictures(R.drawable.vehicle_coupe_white, R.drawable.vehicle_coupe_black, R.drawable.vehicle_coupe_grey, R.drawable.vehicle_coupe_blue, R.drawable.vehicle_coupe_red),
        TopView(Pictures(R.drawable.vehicle_top_coupe_white, R.drawable.vehicle_top_coupe_black, R.drawable.vehicle_top_coupe_grey, R.drawable.vehicle_top_coupe_blue, R.drawable.vehicle_top_coupe_red), 0.18f, 0.92f)),
    CONVERTIBLE("Convertible",
        Pictures(R.drawable.vehicle_convertible_white, R.drawable.vehicle_convertible_black, R.drawable.vehicle_convertible_grey, R.drawable.vehicle_convertible_blue, R.drawable.vehicle_convertible_red),
        TopView(Pictures(R.drawable.vehicle_top_convertible_white, R.drawable.vehicle_top_convertible_black, R.drawable.vehicle_top_convertible_grey, R.drawable.vehicle_top_convertible_blue, R.drawable.vehicle_top_convertible_red), 0.23f, 0.89f)),
    MINIVAN("Minivan",
        Pictures(R.drawable.vehicle_minivan_white, R.drawable.vehicle_minivan_black, R.drawable.vehicle_minivan_grey, R.drawable.vehicle_minivan_blue, R.drawable.vehicle_minivan_red),
        TopView(Pictures(R.drawable.vehicle_top_minivan_white, R.drawable.vehicle_top_minivan_black, R.drawable.vehicle_top_minivan_grey, R.drawable.vehicle_top_minivan_blue, R.drawable.vehicle_top_minivan_red), 0.14f, 0.91f)),
    PICKUP("Pickup",
        Pictures(R.drawable.vehicle_pickup_white, R.drawable.vehicle_pickup_black, R.drawable.vehicle_pickup_grey, R.drawable.vehicle_pickup_blue, R.drawable.vehicle_pickup_red),
        TopView(Pictures(R.drawable.vehicle_top_pickup_white, R.drawable.vehicle_top_pickup_black, R.drawable.vehicle_top_pickup_grey, R.drawable.vehicle_top_pickup_blue, R.drawable.vehicle_top_pickup_red), 0.16f, 0.92f)),
    CARGO_VAN("Cargo van",
        Pictures(R.drawable.vehicle_cargo_van_white, R.drawable.vehicle_cargo_van_black, R.drawable.vehicle_cargo_van_grey, R.drawable.vehicle_cargo_van_blue, R.drawable.vehicle_cargo_van_red),
        TopView(Pictures(R.drawable.vehicle_top_cargo_van_white, R.drawable.vehicle_top_cargo_van_black, R.drawable.vehicle_top_cargo_van_grey, R.drawable.vehicle_top_cargo_van_blue, R.drawable.vehicle_top_cargo_van_red), 0.13f, 0.92f));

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
}

/**
 * Car pictures as drawables. A picture shown small (a tile, a list row) is decoded at the largest halving that still
 * covers [drawable]'s widthPx, so a row of tiles doesn't hold full-size bitmaps; those are kept for the next redraw.
 */
object CarPictures {
    private val bitmaps = object : LruCache<Long, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }
    private val widths = HashMap<Int, Int>()

    fun drawable(ctx: Context, picture: Int, widthPx: Int? = null): Drawable {
        var sample = 1
        if (widthPx != null) while (widthOf(ctx, picture) / (sample * 2) >= widthPx) sample *= 2
        if (sample == 1) return ctx.getDrawable(picture)!!
        val key = picture.toLong() shl 8 or sample.toLong()
        val bitmap = bitmaps[key] ?: BitmapFactory.decodeResource(ctx.resources, picture,
            BitmapFactory.Options().apply { inScaled = false; inSampleSize = sample }).also { bitmaps.put(key, it) }
        return BitmapDrawable(ctx.resources, bitmap)
    }

    /** A picture's width in pixels, read from its header only. */
    private fun widthOf(ctx: Context, picture: Int): Int = widths.getOrPut(picture) {
        BitmapFactory.Options().apply { inScaled = false; inJustDecodeBounds = true }
            .also { BitmapFactory.decodeResource(ctx.resources, picture, it) }.outWidth
    }
}
