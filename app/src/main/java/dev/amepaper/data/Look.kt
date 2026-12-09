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
    /** Depth blur strength; how much of it the top and bottom get; how far it reaches towards the middle; how gradual it fades. */
    val depth: Float = 0f,
    val depthTop: Float = 1f,
    val depthBottom: Float = 1f,
    val depthReach: Float = 0.8f,
    val depthSmooth: Float = 1f,
    val drift: Boolean = false,
    val specks: Float = 0f,
    /** "off" or "sakura" (cherry blossoms). */
    val petals: String = "off",
    val petalAmt: Float = 0.5f,
    val fireflies: Float = 0f,
    /** Warmer around sunset, cooler and dimmer at night. */
    val dayTint: Boolean = false,
    val parallax: Float = 0f,
    /** Subtle cinematic film grain. */
    val grain: Float = 0f,
    val mist: Float = 0f,
    val stars: Boolean = false,
    val dust: Float = 0f,
    val breath: Float = 0f,
) {
    /** Something moves even without rain (frames must keep coming). */
    val moving: Boolean
        get() = drift || specks > 0.001f || (petals == "sakura" && petalAmt > 0.001f) || fireflies > 0.001f ||
            mist > 0.001f || stars || dust > 0.001f || breath > 0.001f

    fun toJson(): JSONObject = JSONObject()
        .put("rain", rain).put("frost", frost.toDouble()).put("area", frostArea).put("strip", strip.toDouble())
        .put("st", shadeTop.toDouble()).put("sb", shadeBottom.toDouble()).put("reach", reach.toDouble())
        .put("auto", autoShade).put("pop", pop.toDouble()).put("depth", depth.toDouble())
        .put("dt", depthTop.toDouble()).put("db", depthBottom.toDouble())
        .put("dr", depthReach.toDouble()).put("ds", depthSmooth.toDouble())
        .put("drift", drift).put("specks", specks.toDouble())
        .put("petals", petals).put("pa", petalAmt.toDouble()).put("ff", fireflies.toDouble()).put("day", dayTint)
        .put("par", parallax.toDouble()).put("grain", grain.toDouble())
        .put("mist", mist.toDouble()).put("stars", stars).put("dust", dust.toDouble()).put("breath", breath.toDouble())

    /**
     * How much depth blur a row gets (0..1, [y] 0 = top), the same curve as the shader's depthAmount:
     * the most at the edge, easing off to nothing [depthReach] of the way to the middle.
     */
    fun depthAt(y: Float): Float {
        if (depth < 0.001f) return 0f
        val len = 0.5f * maxOf(depthReach, 0.02f)
        val w = 0.2f + 0.8f * depthSmooth.coerceIn(0f, 1f)
        fun ramp(x: Float): Float {
            val t = ((x - (1f - w)) / w).coerceIn(0f, 1f)
            return 1f - t * t * (3f - 2f * t)
        }
        return depth * maxOf(depthTop * ramp(y / len), depthBottom * ramp((1f - y) / len))
    }

    companion object {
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
            depthTop = o.optDouble("dt", 1.0).toFloat(),
            depthBottom = o.optDouble("db", 1.0).toFloat(),
            depthReach = o.optDouble("dr", 0.8).toFloat(),
            depthSmooth = o.optDouble("ds", 1.0).toFloat(),
            drift = o.optBoolean("drift", false),
            specks = o.optDouble("specks", 0.0).toFloat(),
            petals = if (o.optString("petals", "off") == "sakura") "sakura" else "off",
            petalAmt = o.optDouble("pa", 0.5).toFloat(),
            fireflies = o.optDouble("ff", 0.0).toFloat(),
            dayTint = o.optBoolean("day", false),
            parallax = o.optDouble("par", 0.0).toFloat(),
            grain = o.optDouble("grain", 0.0).toFloat(),
            mist = o.optDouble("mist", 0.0).toFloat(),
            stars = o.optBoolean("stars", false),
            dust = o.optDouble("dust", 0.0).toFloat(),
            breath = o.optDouble("breath", 0.0).toFloat(),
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
            depthTop = sp.get(K.DEPTH_TOP),
            depthBottom = sp.get(K.DEPTH_BOTTOM),
            depthReach = sp.get(K.DEPTH_REACH),
            depthSmooth = sp.get(K.DEPTH_SMOOTH),
            drift = sp.get(K.DRIFT),
            specks = sp.get(K.SPECKS),
            petals = if (sp.get(K.PETALS) == "sakura") "sakura" else "off",
            petalAmt = sp.get(K.PETAL_AMT),
            fireflies = sp.get(K.FIREFLIES),
            dayTint = sp.get(K.DAY_TINT),
            parallax = sp.get(K.PARALLAX),
            grain = sp.get(K.GRAIN),
            mist = sp.get(K.MIST),
            stars = sp.get(K.STARS),
            dust = sp.get(K.DUST),
            breath = sp.get(K.BREATH),
        )

        fun saveDefaults(sp: SharedPreferences, l: Look) {
            sp.edit()
                .putFloat(K.FROST.name, l.frost).putString(K.FROST_AREA.name, l.frostArea)
                .putFloat(K.FROST_STRIP.name, l.strip).putFloat(K.SHADE_TOP.name, l.shadeTop)
                .putFloat(K.SHADE_BOTTOM.name, l.shadeBottom).putFloat(K.SHADE_REACH.name, l.reach)
                .putBoolean(K.SHADE_AUTO.name, l.autoShade).putFloat(K.POP.name, l.pop)
                .putFloat(K.DEPTH.name, l.depth).putBoolean(K.DRIFT.name, l.drift)
                .putFloat(K.DEPTH_TOP.name, l.depthTop).putFloat(K.DEPTH_BOTTOM.name, l.depthBottom)
                .putFloat(K.DEPTH_REACH.name, l.depthReach).putFloat(K.DEPTH_SMOOTH.name, l.depthSmooth)
                .putFloat(K.SPECKS.name, l.specks)
                .putString(K.PETALS.name, l.petals).putFloat(K.PETAL_AMT.name, l.petalAmt)
                .putFloat(K.FIREFLIES.name, l.fireflies).putBoolean(K.DAY_TINT.name, l.dayTint)
                .putFloat(K.PARALLAX.name, l.parallax).putFloat(K.GRAIN.name, l.grain)
                .putFloat(K.MIST.name, l.mist).putBoolean(K.STARS.name, l.stars)
                .putFloat(K.DUST.name, l.dust).putFloat(K.BREATH.name, l.breath)
                .apply()
        }

        /** The look a picture uses: its own, or the default. */
        fun of(sp: SharedPreferences, img: WallImage?): Look = img?.look ?: defaults(sp)
    }
}
