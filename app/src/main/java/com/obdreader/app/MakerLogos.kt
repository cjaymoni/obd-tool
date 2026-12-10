package com.obdreader.app

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout

/**
 * Car makers' logos, one colour and tinted to the theme, for the make picker and next to a car's name.
 * Most are from Simple Icons (CC0 icon data, res/drawable/logo_*.xml; Dodge's is drawn from a public-domain
 * Wikimedia Commons file); the rest from Wikimedia Commons (res/drawable-nodpi/logo_*.webp, white with the logo
 * as its alpha). Each logo is its maker's trademark and is only shown to name the make of the user's own car.
 * Genesis has no free file yet: it gets the first-letter tile.
 */
object MakerLogos {
    private val LOGOS: Map<String, Int> = mapOf(
        "Acura" to R.drawable.logo_acura,
        "Alfa Romeo" to R.drawable.logo_alfaromeo,
        "Audi" to R.drawable.logo_audi,
        "BMW" to R.drawable.logo_bmw,
        "Buick" to R.drawable.logo_buick,
        "BYD" to R.drawable.logo_byd,
        "Cadillac" to R.drawable.logo_cadillac,
        "Changan" to R.drawable.logo_changan,
        "Chery" to R.drawable.logo_chery,
        "Chevrolet" to R.drawable.logo_chevrolet,
        "Chrysler" to R.drawable.logo_chrysler,
        "Citroën" to R.drawable.logo_citroen,
        "Dacia" to R.drawable.logo_dacia,
        "Daewoo" to R.drawable.logo_daewoo,
        "Daihatsu" to R.drawable.logo_daihatsu,
        "Dodge" to R.drawable.logo_dodge,
        "Fiat" to R.drawable.logo_fiat,
        "Ford" to R.drawable.logo_ford,
        "Geely" to R.drawable.logo_geely,
        "GMC" to R.drawable.logo_gmc,
        "Great Wall" to R.drawable.logo_greatwall,
        "Haval" to R.drawable.logo_haval,
        "Honda" to R.drawable.logo_honda,
        "Hyundai" to R.drawable.logo_hyundai,
        "Infiniti" to R.drawable.logo_infiniti,
        "Isuzu" to R.drawable.logo_isuzu,
        "Jaguar" to R.drawable.logo_jaguar,
        "Jeep" to R.drawable.logo_jeep,
        "Kia" to R.drawable.logo_kia,
        "Land Rover" to R.drawable.logo_landrover,
        "Lexus" to R.drawable.logo_lexus,
        "Lincoln" to R.drawable.logo_lincoln,
        "Mahindra" to R.drawable.logo_mahindra,
        "Mazda" to R.drawable.logo_mazda,
        "Mercedes-Benz" to R.drawable.logo_mercedesbenz,
        "MG" to R.drawable.logo_mg,
        "Mini" to R.drawable.logo_mini,
        "Mitsubishi" to R.drawable.logo_mitsubishi,
        "Nissan" to R.drawable.logo_nissan,
        "Opel" to R.drawable.logo_opel,
        "Peugeot" to R.drawable.logo_peugeot,
        "Porsche" to R.drawable.logo_porsche,
        "Ram" to R.drawable.logo_ram,
        "Renault" to R.drawable.logo_renault,
        "SEAT" to R.drawable.logo_seat,
        "Škoda" to R.drawable.logo_skoda,
        "SsangYong" to R.drawable.logo_ssangyong,
        "Subaru" to R.drawable.logo_subaru,
        "Suzuki" to R.drawable.logo_suzuki,
        "Tata" to R.drawable.logo_tata,
        "Toyota" to R.drawable.logo_toyota,
        "Vauxhall" to R.drawable.logo_vauxhall,
        "Volkswagen" to R.drawable.logo_volkswagen,
        "Volvo" to R.drawable.logo_volvo,
    ).mapKeys { CarModels.fold(it.key) }

    /** The make's logo, or null for a make without one (typed by hand, or not in the list). */
    fun of(make: String?): Int? = make?.let { LOGOS[CarModels.fold(it)] }
}

/** The make's logo in the text colour, for beside a car's name; null when the make has none. */
fun Ui.makerLogo(make: String?, sizeDp: Int, colorRes: Int = R.color.text): View? =
    MakerLogos.of(make)?.let { icon(it, colorRes, sizeDp) }

/** A round tile with the make's logo, or its first letter when there's no logo: the make picker's rows. */
fun Ui.makerTile(make: String, sizeDp: Int = 40): View = FrameLayout(c).apply {
    background = shape(color(R.color.surface2), sizeDp / 2f)
    val logo = makerLogo(make, sizeDp / 2)
    if (logo != null) addView(logo, FrameLayout.LayoutParams(dp(sizeDp / 2), dp(sizeDp / 2), Gravity.CENTER))
    else addView(text(make.trim().take(1).uppercase(), 15f, R.color.text_secondary, Ui.Weight.MEDIUM, center = true),
        FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    layoutParams = android.widget.LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
}
