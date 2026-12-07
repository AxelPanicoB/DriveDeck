package dev.caraalink.settings

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.preference.PreferenceManager
import dev.caraalink.R

/** One paint the driver can pick; [image] is a picture of that model in that paint, when we have one. */
data class CarPaint(val id: String, @StringRes val name: Int, val argb: Long, @DrawableRes val image: Int? = null)

data class CarModel(val id: String, val name: String, @StringRes val kind: Int, val paints: List<CarPaint> = GENERIC_PAINTS)

data class CarBrand(val id: String, val name: String, val models: List<CarModel>)

/** Paints for models we have no pictures of yet: the common colours, shown on the plain car icon. */
val GENERIC_PAINTS = listOf(
    CarPaint("blanco", R.string.paint_white, 0xFFF1F2F4),
    CarPaint("plata", R.string.paint_silver, 0xFFB8BEC6),
    CarPaint("gris", R.string.paint_grey, 0xFF6B7079),
    CarPaint("negro", R.string.paint_black, 0xFF1C1E22),
    CarPaint("rojo", R.string.paint_red, 0xFFB3262E),
    CarPaint("azul", R.string.paint_blue, 0xFF2C4F8C),
)

/** The generic paints with a picture each, in GENERIC_PAINTS order (blanco, plata, gris, negro, rojo, azul). */
private fun pictured(vararg images: Int) = GENERIC_PAINTS.zip(images.toList()) { p, img -> p.copy(image = img) }

/**
 * The brands AA Bridge users report as working (same head units) and their usual models in Mexico.
 * Models without pictures use [GENERIC_PAINTS] on the plain car icon.
 */
object CarCatalog {
    val brands = listOf(
        CarBrand(
            "geely", "Geely",
            listOf(
                CarModel(
                    "emgrand", "Emgrand", R.string.kind_sedan,
                    listOf(
                        CarPaint("azul_glaciar", R.string.paint_glacier_blue, 0xFF8FB4D6, R.drawable.car_emgrand_azul_glaciar),
                        CarPaint("blanco_polar", R.string.paint_polar_white, 0xFFF1F2F4, R.drawable.car_emgrand_blanco_polar),
                        CarPaint("dorado_arena", R.string.paint_sand_gold, 0xFFC8B48F, R.drawable.car_emgrand_dorado_arena),
                        CarPaint("gris_cenizo", R.string.paint_ash_grey, 0xFF8B9098, R.drawable.car_emgrand_gris_cenizo),
                        CarPaint("azul_nocturno", R.string.paint_night_blue, 0xFF22345C, R.drawable.car_emgrand_azul_nocturno),
                        CarPaint("gris_estelar", R.string.paint_stellar_grey, 0xFF4B5059, R.drawable.car_emgrand_gris_estelar),
                    ),
                ),
                CarModel("coolray", "Coolray", R.string.kind_suv, pictured(R.drawable.car_coolray_blanco, R.drawable.car_coolray_plata, R.drawable.car_coolray_gris, R.drawable.car_coolray_negro, R.drawable.car_coolray_rojo, R.drawable.car_coolray_azul)),
                CarModel("cityray", "Cityray", R.string.kind_suv, pictured(R.drawable.car_cityray_blanco, R.drawable.car_cityray_plata, R.drawable.car_cityray_gris, R.drawable.car_cityray_negro, R.drawable.car_cityray_rojo, R.drawable.car_cityray_azul)),
                CarModel("okavango", "Okavango", R.string.kind_big_suv, pictured(R.drawable.car_okavango_blanco, R.drawable.car_okavango_plata, R.drawable.car_okavango_gris, R.drawable.car_okavango_negro, R.drawable.car_okavango_rojo, R.drawable.car_okavango_azul)),
            ),
        ),
        CarBrand(
            "chery", "Chery",
            listOf(
                CarModel("tiggo2pro", "Tiggo 2 Pro", R.string.kind_suv, pictured(R.drawable.car_tiggo2pro_blanco, R.drawable.car_tiggo2pro_plata, R.drawable.car_tiggo2pro_gris, R.drawable.car_tiggo2pro_negro, R.drawable.car_tiggo2pro_rojo, R.drawable.car_tiggo2pro_azul)),
                CarModel("tiggo4pro", "Tiggo 4 Pro", R.string.kind_suv, pictured(R.drawable.car_tiggo4pro_blanco, R.drawable.car_tiggo4pro_plata, R.drawable.car_tiggo4pro_gris, R.drawable.car_tiggo4pro_negro, R.drawable.car_tiggo4pro_rojo, R.drawable.car_tiggo4pro_azul)),
                CarModel("tiggo7pro", "Tiggo 7 Pro", R.string.kind_suv, pictured(R.drawable.car_tiggo7pro_blanco, R.drawable.car_tiggo7pro_plata, R.drawable.car_tiggo7pro_gris, R.drawable.car_tiggo7pro_negro, R.drawable.car_tiggo7pro_rojo, R.drawable.car_tiggo7pro_azul)),
                CarModel("tiggo8pro", "Tiggo 8 Pro", R.string.kind_big_suv, pictured(R.drawable.car_tiggo8pro_blanco, R.drawable.car_tiggo8pro_plata, R.drawable.car_tiggo8pro_gris, R.drawable.car_tiggo8pro_negro, R.drawable.car_tiggo8pro_rojo, R.drawable.car_tiggo8pro_azul)),
            ),
        ),
        CarBrand(
            "changan", "Changan",
            listOf(
                CarModel("alsvin", "Alsvin", R.string.kind_sedan, pictured(R.drawable.car_alsvin_blanco, R.drawable.car_alsvin_plata, R.drawable.car_alsvin_gris, R.drawable.car_alsvin_negro, R.drawable.car_alsvin_rojo, R.drawable.car_alsvin_azul)),
                CarModel("cs35plus", "CS35 Plus", R.string.kind_suv, pictured(R.drawable.car_cs35plus_blanco, R.drawable.car_cs35plus_plata, R.drawable.car_cs35plus_gris, R.drawable.car_cs35plus_negro, R.drawable.car_cs35plus_rojo, R.drawable.car_cs35plus_azul)),
                CarModel("cs55plus", "CS55 Plus", R.string.kind_suv, pictured(R.drawable.car_cs55plus_blanco, R.drawable.car_cs55plus_plata, R.drawable.car_cs55plus_gris, R.drawable.car_cs55plus_negro, R.drawable.car_cs55plus_rojo, R.drawable.car_cs55plus_azul)),
            ),
        ),
        CarBrand(
            "baic", "BAIC",
            listOf(
                CarModel("x35", "X35", R.string.kind_suv, pictured(R.drawable.car_x35_blanco, R.drawable.car_x35_plata, R.drawable.car_x35_gris, R.drawable.car_x35_negro, R.drawable.car_x35_rojo, R.drawable.car_x35_azul)),
                CarModel("x55", "X55", R.string.kind_suv, pictured(R.drawable.car_x55_blanco, R.drawable.car_x55_plata, R.drawable.car_x55_gris, R.drawable.car_x55_negro, R.drawable.car_x55_rojo, R.drawable.car_x55_azul)),
            ),
        ),
        CarBrand(
            "livan", "Livan",
            listOf(
                CarModel("x3pro", "X3 Pro", R.string.kind_suv, pictured(R.drawable.car_x3pro_blanco, R.drawable.car_x3pro_plata, R.drawable.car_x3pro_gris, R.drawable.car_x3pro_negro, R.drawable.car_x3pro_rojo, R.drawable.car_x3pro_azul)),
                CarModel("livan7", "Livan 7", R.string.kind_suv, pictured(R.drawable.car_livan7_blanco, R.drawable.car_livan7_plata, R.drawable.car_livan7_gris, R.drawable.car_livan7_negro, R.drawable.car_livan7_rojo, R.drawable.car_livan7_azul)),
            ),
        ),
    )

    /** "Otra marca" / "Otro modelo": still lets the driver pick a colour for the plain icon. */
    const val OTHER = "other"
    val otherModel = CarModel(OTHER, "", R.string.kind_other)

    fun brand(id: String?) = brands.firstOrNull { it.id == id }
    fun model(brandId: String?, modelId: String?): CarModel? =
        if (modelId == OTHER || brandId == OTHER) otherModel else brand(brandId)?.models?.firstOrNull { it.id == modelId }
}

/** What the driver told us about their car: brand, model and paint, all optional. */
data class CarProfile(val brandId: String, val modelId: String, val paintId: String) {
    val brand get() = CarCatalog.brand(brandId)
    val model get() = CarCatalog.model(brandId, modelId)
    val paint get() = model?.paints?.firstOrNull { it.id == paintId }

    /** "Geely Emgrand", "Geely", or null when nothing is known. */
    val title: String?
        get() = listOfNotNull(brand?.name, model?.name?.takeIf { it.isNotEmpty() }).joinToString(" ").ifEmpty { null }

    companion object {
        private fun prefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)

        /** The selected car's profile (see [Cars]). */
        fun get(context: Context): CarProfile? {
            val p = prefs(context)
            val s = Cars.suffix(Cars.current(context))
            val brand = p.getString("car_brand$s", null) ?: return null
            return CarProfile(brand, p.getString("car_model$s", null) ?: CarCatalog.OTHER, p.getString("car_paint$s", null) ?: "")
        }

        fun save(context: Context, profile: CarProfile) {
            val s = Cars.suffix(Cars.current(context))
            prefs(context).edit()
                .putString("car_brand$s", profile.brandId).putString("car_model$s", profile.modelId).putString("car_paint$s", profile.paintId)
                .putBoolean("car_asked", true).apply()
        }

        /** The picker shows once after setup; "Ahora no" also counts, it stays in the gear menu. */
        fun asked(context: Context) = prefs(context).getBoolean("car_asked", false)
        fun setAsked(context: Context) = prefs(context).edit().putBoolean("car_asked", true).apply()
    }
}
