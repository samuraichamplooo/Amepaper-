package dev.amepaper.data

import android.content.SharedPreferences
import org.json.JSONObject

/**
 * How a wallpaper is dressed up, besides the rain. There's one default look (the Look tab) and
 * any picture can have its own instead.
 *
 * [frostArea]: "all" (whole screen), "top" (a strip behind the widgets) or "edges" (top and bottom).
 */
data class Look(
    val rain: Boolean = true,
    val frost: Float = 0f,
    val frostArea: String = "all",
    val strip: Float = 0.26f,
    val shadeTop: Float = 0.45f,
    val shadeBottom: Float = 0f,
    val reach: Float = 0.3f,
    val autoShade: Boolean = true,
    val pop: Float = 0f,
    val depth: Float = 0f,
    val drift: Boolean = false,
    val specks: Float = 0f,
    /** "off", "sakura" (cherry blossoms) or "leaves" (autumn leaves). */
    val petals: String = "off",
    val petalAmt: Float = 0.5f,
    val fireflies: Float = 0f,
    /** Warmer around sunset, cooler and dimmer at night. */
    val dayTint: Boolean = false,
    val parallax: Float = 0f,
    /** "none", "warm", "teal", "noir" or "faded". */
    val grade: String = "none",
    val grain: Float = 0f,
    val leaks: Float = 0f,
) {
    /** Something moves even without rain (frames must keep coming). */
    val moving: Boolean
        get() = drift || specks > 0.001f || (petals != "off" && petalAmt > 0.001f) || fireflies > 0.001f || leaks > 0.001f

    fun toJson(): JSONObject = JSONObject()
        .put("rain", rain).put("frost", frost.toDouble()).put("area", frostArea).put("strip", strip.toDouble())
        .put("st", shadeTop.toDouble()).put("sb", shadeBottom.toDouble()).put("reach", reach.toDouble())
        .put("auto", autoShade).put("pop", pop.toDouble()).put("depth", depth.toDouble())
        .put("drift", drift).put("specks", specks.toDouble())
        .put("petals", petals).put("pa", petalAmt.toDouble()).put("ff", fireflies.toDouble()).put("day", dayTint)
        .put("par", parallax.toDouble()).put("grade", grade).put("grain", grain.toDouble()).put("leaks", leaks.toDouble())

    companion object {
        val GRADES = listOf("none", "warm", "teal", "noir", "faded")

        fun from(o: JSONObject): Look = Look(
            rain = o.optBoolean("rain", true),
            frost = o.optDouble("frost", 0.0).toFloat(),
            frostArea = o.optString("area", "all"),
            strip = o.optDouble("strip", 0.26).toFloat(),
            shadeTop = o.optDouble("st", 0.45).toFloat(),
            shadeBottom = o.optDouble("sb", 0.0).toFloat(),
            reach = o.optDouble("reach", 0.3).toFloat(),
            autoShade = o.optBoolean("auto", true),
            pop = o.optDouble("pop", 0.0).toFloat(),
            depth = o.optDouble("depth", 0.0).toFloat(),
            drift = o.optBoolean("drift", false),
            specks = o.optDouble("specks", 0.0).toFloat(),
            petals = o.optString("petals", "off"),
            petalAmt = o.optDouble("pa", 0.5).toFloat(),
            fireflies = o.optDouble("ff", 0.0).toFloat(),
            dayTint = o.optBoolean("day", false),
            parallax = o.optDouble("par", 0.0).toFloat(),
            grade = o.optString("grade", "none"),
            grain = o.optDouble("grain", 0.0).toFloat(),
            leaks = o.optDouble("leaks", 0.0).toFloat(),
        )

        /** The default look (Look tab). */
        fun defaults(sp: SharedPreferences): Look = Look(
            rain = true,
            frost = sp.get(K.FROST),
            frostArea = sp.get(K.FROST_AREA),
            strip = sp.get(K.FROST_STRIP),
            shadeTop = sp.get(K.SHADE_TOP),
            shadeBottom = sp.get(K.SHADE_BOTTOM),
            reach = sp.get(K.SHADE_REACH),
            autoShade = sp.get(K.SHADE_AUTO),
            pop = sp.get(K.POP),
            depth = sp.get(K.DEPTH),
            drift = sp.get(K.DRIFT),
            specks = sp.get(K.SPECKS),
            petals = sp.get(K.PETALS),
            petalAmt = sp.get(K.PETAL_AMT),
            fireflies = sp.get(K.FIREFLIES),
            dayTint = sp.get(K.DAY_TINT),
            parallax = sp.get(K.PARALLAX),
            grade = sp.get(K.GRADE),
            grain = sp.get(K.GRAIN),
            leaks = sp.get(K.LEAKS),
        )

        fun saveDefaults(sp: SharedPreferences, l: Look) {
            sp.edit()
                .putFloat(K.FROST.name, l.frost).putString(K.FROST_AREA.name, l.frostArea)
                .putFloat(K.FROST_STRIP.name, l.strip).putFloat(K.SHADE_TOP.name, l.shadeTop)
                .putFloat(K.SHADE_BOTTOM.name, l.shadeBottom).putFloat(K.SHADE_REACH.name, l.reach)
                .putBoolean(K.SHADE_AUTO.name, l.autoShade).putFloat(K.POP.name, l.pop)
                .putFloat(K.DEPTH.name, l.depth).putBoolean(K.DRIFT.name, l.drift)
                .putFloat(K.SPECKS.name, l.specks)
                .putString(K.PETALS.name, l.petals).putFloat(K.PETAL_AMT.name, l.petalAmt)
                .putFloat(K.FIREFLIES.name, l.fireflies).putBoolean(K.DAY_TINT.name, l.dayTint)
                .putFloat(K.PARALLAX.name, l.parallax).putString(K.GRADE.name, l.grade)
                .putFloat(K.GRAIN.name, l.grain).putFloat(K.LEAKS.name, l.leaks)
                .apply()
        }

        /** The look a picture uses: its own, or the default. */
        fun of(sp: SharedPreferences, img: WallImage?): Look = img?.look ?: defaults(sp)
    }
}
