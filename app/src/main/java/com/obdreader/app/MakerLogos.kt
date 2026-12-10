package com.obdreader.app

import android.graphics.PorterDuff
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * Car makers' logos, one colour and tinted to the theme, for the make picker and next to a car's name. They aren't
 * in the app: [PictureDownloads] fetches them from logos/v1 when the app opens (128 x 128, white on transparent).
 * Most are from Simple Icons (CC0 icon data), the rest from Wikimedia Commons; Jetour's is cleaned up from a picture
 * of its badge. Each logo is its maker's trademark and is only shown to name the make of the user's own car.
 * Genesis has no free file yet: it gets the first-letter tile, like a logo that hasn't downloaded yet.
 */
object MakerLogos {
    private val LOGOS: Map<String, String> = mapOf(
        "Acura" to "logo_acura",
        "Alfa Romeo" to "logo_alfaromeo",
        "Audi" to "logo_audi",
        "BMW" to "logo_bmw",
        "Buick" to "logo_buick",
        "BYD" to "logo_byd",
        "Cadillac" to "logo_cadillac",
        "Changan" to "logo_changan",
        "Chery" to "logo_chery",
        "Chevrolet" to "logo_chevrolet",
        "Chrysler" to "logo_chrysler",
        "Citroën" to "logo_citroen",
        "Dacia" to "logo_dacia",
        "Daewoo" to "logo_daewoo",
        "Daihatsu" to "logo_daihatsu",
        "Dodge" to "logo_dodge",
        "Fiat" to "logo_fiat",
        "Ford" to "logo_ford",
        "Geely" to "logo_geely",
        "GMC" to "logo_gmc",
        "Great Wall" to "logo_greatwall",
        "Haval" to "logo_haval",
        "Honda" to "logo_honda",
        "Hyundai" to "logo_hyundai",
        "Infiniti" to "logo_infiniti",
        "Isuzu" to "logo_isuzu",
        "Jaguar" to "logo_jaguar",
        "Jeep" to "logo_jeep",
        "Jetour" to "logo_jetour",
        "Kia" to "logo_kia",
        "Land Rover" to "logo_landrover",
        "Lexus" to "logo_lexus",
        "Lincoln" to "logo_lincoln",
        "Mahindra" to "logo_mahindra",
        "Mazda" to "logo_mazda",
        "Mercedes-Benz" to "logo_mercedesbenz",
        "MG" to "logo_mg",
        "Mini" to "logo_mini",
        "Mitsubishi" to "logo_mitsubishi",
        "Nissan" to "logo_nissan",
        "Opel" to "logo_opel",
        "Peugeot" to "logo_peugeot",
        "Porsche" to "logo_porsche",
        "Ram" to "logo_ram",
        "Renault" to "logo_renault",
        "SEAT" to "logo_seat",
        "Škoda" to "logo_skoda",
        "SsangYong" to "logo_ssangyong",
        "Subaru" to "logo_subaru",
        "Suzuki" to "logo_suzuki",
        "Tata" to "logo_tata",
        "Toyota" to "logo_toyota",
        "Vauxhall" to "logo_vauxhall",
        "Volkswagen" to "logo_volkswagen",
        "Volvo" to "logo_volvo",
    ).mapKeys { CarModels.fold(it.key) }

    /** Every logo's picture name, for [PictureDownloads]. */
    val all: List<String> get() = LOGOS.values.toList()

    /** The make's logo picture, or null for a make without one (typed by hand, or not in the list). */
    fun of(make: String?): String? = make?.let { LOGOS[CarModels.fold(it)] }
}

/** The make's logo in the text colour, for beside a car's name (blank until it's downloaded); null when the make has none. */
fun Ui.makerLogo(make: String?, sizeDp: Int, colorRes: Int = R.color.text): ImageView? =
    MakerLogos.of(make)?.let { name ->
        ImageView(c).apply {
            setImageDrawable(Pictures.drawable(c, name))
            setColorFilter(color(colorRes), PorterDuff.Mode.SRC_IN)
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

/** A round tile with the make's logo, or its first letter when there's no logo or it hasn't downloaded yet: the make picker's rows. */
fun Ui.makerTile(make: String, sizeDp: Int = 40): View = FrameLayout(c).apply {
    background = shape(color(R.color.surface2), sizeDp / 2f)
    val logo = makerLogo(make, sizeDp / 2)
    if (logo != null) addView(logo, FrameLayout.LayoutParams(dp(sizeDp / 2), dp(sizeDp / 2), Gravity.CENTER))
    val pending = logo?.drawable as? PendingPicture
    if (logo == null || pending != null) {
        val letter = text(make.trim().take(1).uppercase(), 15f, R.color.text_secondary, Ui.Weight.MEDIUM, center = true)
        addView(letter, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        pending?.onArrived = { letter.visibility = View.GONE }
    }
    layoutParams = android.widget.LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
}
