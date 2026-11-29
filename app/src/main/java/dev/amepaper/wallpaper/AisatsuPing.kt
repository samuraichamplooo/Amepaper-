package dev.amepaper.wallpaper

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max

/**
 * Tells the Aisatsu widget (when it's installed) that the home-screen picture just changed — with the picture's
 * vivid colors — so its Follow my wallpaper colors switch at once; the widget does no timed checks of its own.
 * Does nothing when Aisatsu isn't installed. Aisatsu is listed under <queries> in the manifest, so Android lets
 * this reach it.
 */
object AisatsuPing {
    private const val PACKAGE = "com.aisatsu.widget"
    private const val ACTION = "com.aisatsu.widget.WALLPAPER_CHANGED"

    /** [palette]: the picture's colors (from [paletteOf]); [wallpaperId]: the id Android gave a static picture. */
    fun send(context: Context, palette: IntArray? = null, wallpaperId: Int = -1) {
        try {
            val intent = Intent(ACTION).setPackage(PACKAGE)
            if (palette != null && palette.isNotEmpty()) intent.putExtra("colors", palette)
            if (wallpaperId > 0) intent.putExtra("wallpaperId", wallpaperId)
            context.sendBroadcast(intent)
        } catch (_: Throwable) {
        }
    }

    /**
     * Up to five colors that describe how the picture *looks*: its hues weighted by how vivid they are, not by
     * how much of it they cover — so a neon sign in a dark, rainy street counts for more than the gray around it
     * (Android's own wallpaper colors go by area, which makes moody pictures all come out the same gray-blue).
     * Most important first. A picture with no real color gives its average gray.
     */
    fun paletteOf(src: Bitmap): IntArray = try {
        val k = 72f / max(src.width, src.height)
        val small = if (k < 1f) {
            Bitmap.createScaledBitmap(src, max(1, (src.width * k).toInt()), max(1, (src.height * k).toInt()), true)
        } else {
            src
        }
        val px = IntArray(small.width * small.height)
        small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
        if (small !== src) small.recycle()

        val bins = 24 // 15° of hue each
        val weight = FloatArray(bins)
        val rs = FloatArray(bins)
        val gs = FloatArray(bins)
        val bs = FloatArray(bins)
        var grayR = 0f
        var grayG = 0f
        var grayB = 0f
        var grays = 0
        val hsv = FloatArray(3)
        for (c in px) {
            Color.colorToHSV(c, hsv)
            val s = hsv[1]
            val v = hsv[2]
            if (s < 0.12f || v < 0.12f) {
                grayR += Color.red(c)
                grayG += Color.green(c)
                grayB += Color.blue(c)
                grays++
                continue
            }
            val w = s * s * v
            val bin = (hsv[0] / 15f).toInt().coerceIn(0, bins - 1)
            weight[bin] += w
            rs[bin] += Color.red(c) * w
            gs[bin] += Color.green(c) * w
            bs[bin] += Color.blue(c) * w
        }
        val total = weight.sum()
        val chosen = ArrayList<Int>()
        for (i in (0 until bins).sortedByDescending { weight[it] }) {
            if (weight[i] <= 0f || weight[i] < total * 0.04f) break
            // neighbors of a chosen hue are the same color, a shade over
            if (chosen.any { abs(it - i) <= 1 || abs(it - i) >= bins - 1 }) continue
            chosen += i
            if (chosen.size == 5) break
        }
        if (chosen.isEmpty()) {
            val n = max(1, grays)
            intArrayOf(Color.rgb((grayR / n).toInt(), (grayG / n).toInt(), (grayB / n).toInt()))
        } else {
            IntArray(chosen.size) { j ->
                val i = chosen[j]
                Color.rgb((rs[i] / weight[i]).toInt(), (gs[i] / weight[i]).toInt(), (bs[i] / weight[i]).toInt())
            }
        }
    } catch (_: Throwable) {
        IntArray(0)
    }
}
