package com.obdreader.app

import android.content.Context

/** A point on a vehicle picture, as fractions of its width and height (0..1 from the top left). */
data class PicturePoint(val x: Float, val y: Float)

/**
 * The vehicle from above (Health, Dashboard): its picture, and where the engine and the exhaust are on it.
 * Every top picture is 1:2, nose up, centred and framed the same (with room for its soft shadow), so only how far
 * down the engine (halfway along the bonnet) and the exhaust (the rear bumper) are differs. [paint] is its paint
 * mask (see [CarPaint]).
 */
class TopView(val picture: Int, val paint: Int, engineY: Float, exhaustY: Float) {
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
    /** [picture]'s paint mask (see [CarPaint]). */
    val paint: Int,
    val top: TopView,
    // every car picture faces left with the bonnet's front edge and the back corner in about the same place
    val engine: PicturePoint = PicturePoint(0.23f, 0.49f),
    val exhaust: PicturePoint = PicturePoint(0.96f, 0.48f),
) {
    SEDAN("Sedan", R.drawable.vehicle_sedan, R.drawable.vehicle_sedan_paint, TopView(R.drawable.vehicle_top_sedan, R.drawable.vehicle_top_sedan_paint, 0.17f, 0.90f)),
    HATCHBACK("Hatchback", R.drawable.vehicle_hatchback, R.drawable.vehicle_hatchback_paint, TopView(R.drawable.vehicle_top_hatchback, R.drawable.vehicle_top_hatchback_paint, 0.17f, 0.90f)),
    SUV("SUV", R.drawable.vehicle_suv, R.drawable.vehicle_suv_paint, TopView(R.drawable.vehicle_top_suv, R.drawable.vehicle_top_suv_paint, 0.17f, 0.90f)),
    WAGON("Wagon", R.drawable.vehicle_wagon, R.drawable.vehicle_wagon_paint, TopView(R.drawable.vehicle_top_wagon, R.drawable.vehicle_top_wagon_paint, 0.14f, 0.92f)),
    COUPE("Coupe", R.drawable.vehicle_coupe, R.drawable.vehicle_coupe_paint, TopView(R.drawable.vehicle_top_coupe, R.drawable.vehicle_top_coupe_paint, 0.19f, 0.90f)),
    CONVERTIBLE("Convertible", R.drawable.vehicle_convertible, R.drawable.vehicle_convertible_paint, TopView(R.drawable.vehicle_top_convertible, R.drawable.vehicle_top_convertible_paint, 0.18f, 0.90f)),
    MINIVAN("Minivan", R.drawable.vehicle_minivan, R.drawable.vehicle_minivan_paint, TopView(R.drawable.vehicle_top_minivan, R.drawable.vehicle_top_minivan_paint, 0.14f, 0.91f)),
    PICKUP("Pickup", R.drawable.vehicle_pickup, R.drawable.vehicle_pickup_paint, TopView(R.drawable.vehicle_top_pickup, R.drawable.vehicle_top_pickup_paint, 0.13f, 0.91f)),
    CARGO_VAN("Cargo van", R.drawable.vehicle_cargo_van, R.drawable.vehicle_cargo_van_paint, TopView(R.drawable.vehicle_top_cargo_van, R.drawable.vehicle_top_cargo_van_paint, 0.12f, 0.91f)),
    // from above, a motorbike's engine is under the tank and its exhaust by the rear mudguard
    MOTORBIKE("Motorbike", R.drawable.vehicle_motorbike, R.drawable.vehicle_motorbike_paint, TopView(R.drawable.vehicle_top_motorbike, R.drawable.vehicle_top_motorbike_paint, 0.47f, 0.81f),
        engine = PicturePoint(0.56f, 0.60f), exhaust = PicturePoint(0.80f, 0.62f));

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

    /** The paint colour the user picked for a car (null = the picture's own white). The demo car keeps one too. */
    fun colour(ctx: Context, carId: String?): Int? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(colourKey(carId), 0).takeIf { it != 0 }

    fun setColour(ctx: Context, carId: String?, colour: Int?) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (colour == null) remove(colourKey(carId)) else putInt(colourKey(carId), colour)
        }.apply()

    private fun colourKey(carId: String?) = "colour:" + (carId ?: "demo")

    /** The car the app is showing now, for its colour (the demo car has no id). */
    fun currentId(): String? = if (Session.isDemo) null else ObdController.currentCar?.id

    /** The picture for the car the app is showing now. */
    fun current(ctx: Context): VehicleType =
        if (Session.isDemo) VehicleType.DEFAULT else of(ctx, ObdController.currentCar?.id)
}

/**
 * Paints a vehicle picture in the car's colour, through the picture's mask (same size: red = body paint, green = glass).
 * The colour is multiplied over the white body so its shading stays, with the brightest spots kept as a sheen (more on
 * dark colours, so black still looks like paint); glass becomes near-black tinted windows with a faint reflection.
 * Results are kept, so redrawing a screen doesn't paint again.
 */
object CarPaint {
    /** Common car colours, for swatches. The first, white, is what a car without a chosen colour shows. */
    val SWATCHES = listOf(
        "White" to 0xFFF4F4F2.toInt(), "Black" to 0xFF111214.toInt(), "Silver" to 0xFFB9BCC0.toInt(),
        "Grey" to 0xFF5A5D62.toInt(), "Red" to 0xFFB3141B.toInt(), "Blue" to 0xFF1D4FA8.toInt(),
        "Dark blue" to 0xFF14213F.toInt(), "Green" to 0xFF2E5A38.toInt(), "Beige" to 0xFFB8A27E.toInt(),
        "Brown" to 0xFF5B3A26.toInt(), "Orange" to 0xFFE0701A.toInt(), "Yellow" to 0xFFE8C21C.toInt(),
    )
    val WHITE = SWATCHES[0].second

    // enough for the ten small tiles of one colour plus the big pictures
    private val cache = android.util.LruCache<String, android.graphics.Bitmap>(24)

    fun drawable(ctx: Context, picture: Int, paint: Int, colour: Int?) =
        android.graphics.drawable.BitmapDrawable(ctx.resources, painted(ctx, picture, paint, colour ?: WHITE))

    fun painted(ctx: Context, picture: Int, paint: Int, colour: Int): android.graphics.Bitmap {
        val key = "$picture:$colour"
        cache.get(key)?.let { return it }
        val opts = android.graphics.BitmapFactory.Options().apply { inScaled = false }
        val pic = android.graphics.BitmapFactory.decodeResource(ctx.resources, picture, opts)
            .copy(android.graphics.Bitmap.Config.ARGB_8888, true)
        val mask = android.graphics.BitmapFactory.decodeResource(ctx.resources, paint, opts)
        val w = pic.width; val h = pic.height
        val px = IntArray(w * h).also { pic.getPixels(it, 0, w, 0, 0, w, h) }
        val mk = IntArray(w * h).also { mask.getPixels(it, 0, w, 0, 0, w, h) }
        mask.recycle()
        val cr = android.graphics.Color.red(colour) / 255f
        val cg = android.graphics.Color.green(colour) / 255f
        val cb = android.graphics.Color.blue(colour) / 255f
        val sheen = 0.5f * (1 - (0.3f * cr + 0.59f * cg + 0.11f * cb))
        fun mix(orig: Int, target: Float, m: Float): Int =
            ((orig / 255f + (target - orig / 255f) * m) * 255f).toInt().coerceIn(0, 255)
        for (i in px.indices) {
            val m = ((mk[i] shr 16) and 0xFF) / 255f
            val glass = ((mk[i] shr 8) and 0xFF) / 255f
            if (m == 0f && glass == 0f) continue
            val p = px[i]
            val r = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF; val b = p and 0xFF
            var a = (p ushr 24) / 255f
            if (glass > 0f) {
                val v = maxOf(r, g, b) / 255f
                val tint = (24 + 70 * ((v - 0.7f) / 0.3f).coerceIn(0f, 1f)) / 255f
                a += (0.95f - a) * glass
                px[i] = ((a * 255).toInt() shl 24) or (mix(r, tint, glass) shl 16) or (mix(g, tint, glass) shl 8) or mix(b, tint, glass)
                continue
            }
            val l = (r + g + b) / 765f
            val shade = (l / 0.94f).coerceAtMost(1f)
            val s = ((l - 0.86f) / 0.14f).coerceIn(0f, 1f)
            val spec = s * s * sheen
            fun paintOf(c: Float) = c * shade + (1 - c * shade) * spec
            px[i] = (p and 0xFF000000.toInt()) or (mix(r, paintOf(cr), m) shl 16) or (mix(g, paintOf(cg), m) shl 8) or mix(b, paintOf(cb), m)
        }
        pic.setPixels(px, 0, w, 0, 0, w, h)
        cache.put(key, pic)
        return pic
    }
}
